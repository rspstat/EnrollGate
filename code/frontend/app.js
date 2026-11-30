'use strict';

const API_BASE = 'http://localhost:8080';
const WS_BASE = API_BASE.replace(/^http/, 'ws');
const TOKEN_KEY = 'enrollgate_token';
const THEME_KEY = 'enrollgate_theme';
const BASE_TITLE = document.title;
const COURSE_REFRESH_MS = 15000;

const state = {
  token: null,
  userId: null,
  role: null,
  view: 'courses',
  courses: [],
  enrollments: [],
  loaded: false,
  signature: '',
  queue: new Map(), // courseId -> 대기 항목
  notQueued: new Set(), // 대기 중이 아님을 이미 확인한 과목(주기 갱신 때 다시 묻지 않는다)
  filters: { query: '', semester: '', department: '', openOnly: false },
};

const $ = (selector) => document.querySelector(selector);

// ---- 도우미 ----

/** 요소를 만든다. 서버에서 온 문자열은 항상 텍스트로만 들어간다(innerHTML을 쓰지 않는다). */
function h(tag, props = {}, ...children) {
  const node = document.createElement(tag);
  for (const [key, value] of Object.entries(props)) {
    if (value === null || value === undefined || value === false) continue;
    if (key === 'class') node.className = value;
    else if (key === 'style') node.style.cssText = value;
    else if (key.startsWith('on')) node.addEventListener(key.slice(2), value);
    else node.setAttribute(key, value === true ? '' : value);
  }
  node.append(...children.flat().filter((child) => child !== null && child !== undefined && child !== false));
  return node;
}

function readStorage(key) {
  try {
    return localStorage.getItem(key);
  } catch {
    return null;
  }
}

function writeStorage(key, value) {
  try {
    if (value === null) localStorage.removeItem(key);
    else localStorage.setItem(key, value);
  } catch {
    // 저장소를 쓸 수 없는 환경에서는 이번 방문 동안만 유지한다
  }
}

/** 서버의 시간 값(시간대 없는 ISO 문자열)을 밀리초로. 소수점 이하 3자리를 넘는 값은 잘라 낸다. */
function parseServerTime(value) {
  return new Date(value.replace(/(\.\d{3})\d+/, '$1')).getTime();
}

const dateTimeFormat = new Intl.DateTimeFormat('ko-KR', { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' });
const clockFormat = new Intl.DateTimeFormat('ko-KR', { hour: '2-digit', minute: '2-digit', second: '2-digit' });

const formatDateTime = (value) => (value ? dateTimeFormat.format(parseServerTime(value)) : '-');

function formatDuration(seconds) {
  if (seconds < 60) return `약 ${seconds}초`;
  if (seconds < 3600) return `약 ${Math.round(seconds / 60)}분`;
  return `약 ${Math.floor(seconds / 3600)}시간 ${Math.round((seconds % 3600) / 60)}분`;
}

const findCourse = (courseId) => state.courses.find((course) => course.id === courseId);
const courseName = (courseId) => findCourse(courseId)?.name ?? `과목 #${courseId}`;

// ---- 알림, 대화상자 ----

function toast(message, kind = 'info') {
  const container = $('#toasts');
  const node = h('div', { class: `toast toast-${kind}` }, message);
  container.append(node);
  while (container.children.length > 3) container.firstElementChild.remove();
  setTimeout(() => node.remove(), kind === 'error' ? 6000 : 4000);
}

function report(error) {
  if (!error.handled) toast(error.message, 'error');
}

function askConfirm({ title, message, okLabel }) {
  const dialog = $('#confirm-dialog');
  $('#dialog-title').textContent = title;
  $('#dialog-message').textContent = message;
  $('#dialog-ok').textContent = okLabel;
  dialog.returnValue = '';
  dialog.showModal();
  return new Promise((resolve) => {
    dialog.addEventListener('close', () => resolve(dialog.returnValue === 'ok'), { once: true });
  });
}

/** 요청이 끝날 때까지 버튼을 잠가 중복 요청을 막는다. */
async function withBusy(button, task) {
  if (button.disabled) return;
  button.disabled = true;
  button.setAttribute('aria-busy', 'true');
  try {
    await task();
  } catch (error) {
    report(error);
  } finally {
    button.disabled = false;
    button.removeAttribute('aria-busy');
  }
}

function actionButton(label, variant, task, props = {}) {
  return h('button', {
    type: 'button',
    class: `btn ${variant}`,
    ...props,
    onclick: (event) => withBusy(event.currentTarget, task),
  }, label);
}

/** 먼저 확인 대화상자를 여는 버튼. 사용자가 고르는 동안에는 로딩 표시를 하지 않는다. */
function confirmButton(label, variant, task) {
  return h('button', { type: 'button', class: `btn ${variant}`, onclick: () => task().catch(report) }, label);
}

// ---- 테마 ----

const systemDark = window.matchMedia('(prefers-color-scheme: dark)');

function applyTheme(theme) {
  document.documentElement.dataset.theme = theme;
  const label = theme === 'dark' ? '라이트 모드로 전환' : '다크 모드로 전환';
  const toggle = $('#theme-toggle');
  toggle.setAttribute('aria-label', label);
  toggle.title = label;
  $('meta[name="theme-color"]').content = theme === 'dark' ? '#0a0a0a' : '#ffffff';
}

function bindTheme() {
  applyTheme(document.documentElement.dataset.theme || 'light');
  $('#theme-toggle').addEventListener('click', () => {
    const next = document.documentElement.dataset.theme === 'dark' ? 'light' : 'dark';
    writeStorage(THEME_KEY, next);
    applyTheme(next);
  });
  // 직접 고른 적이 없으면 시스템 설정 변화를 따른다
  systemDark.addEventListener('change', (event) => {
    if (!readStorage(THEME_KEY)) applyTheme(event.matches ? 'dark' : 'light');
  });
  window.addEventListener('storage', (event) => {
    if (event.key === THEME_KEY && event.newValue) applyTheme(event.newValue);
  });
}

// ---- API, 세션 ----

class ApiError extends Error {
  constructor(message, status, code) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

async function api(path, { method = 'GET', body, auth = true } = {}) {
  const headers = {};
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  if (auth && state.token) headers.Authorization = `Bearer ${state.token}`;

  let response;
  try {
    response = await fetch(API_BASE + path, {
      method,
      headers,
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch {
    throw new ApiError('서버에 연결할 수 없습니다. 백엔드가 실행 중인지 확인해 주세요.', 0, 'NETWORK');
  }

  const text = await response.text();
  let data = null;
  try {
    data = text ? JSON.parse(text) : null;
  } catch {
    // JSON이 아닌 오류 응답은 상태 코드만으로 안내한다
  }

  if (!response.ok) {
    const error = new ApiError(data?.message || `요청에 실패했습니다 (HTTP ${response.status})`, response.status, data?.error);
    if (auth && response.status === 401) {
      endSession('로그인이 만료됐습니다. 다시 로그인해 주세요.');
      error.handled = true;
    }
    throw error;
  }
  return data;
}

function decodeJwt(token) {
  const base64 = token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/');
  const bytes = Uint8Array.from(atob(base64.padEnd(Math.ceil(base64.length / 4) * 4, '=')), (c) => c.charCodeAt(0));
  return JSON.parse(new TextDecoder().decode(bytes));
}

function startSession(token) {
  const claims = decodeJwt(token);
  if (claims.exp && claims.exp * 1000 <= Date.now()) throw new Error('만료된 토큰');
  state.token = token;
  state.userId = Number(claims.sub);
  state.role = claims.role;
  writeStorage(TOKEN_KEY, token);
  showView('courses');
}

function endSession(message) {
  if (!state.token) return;
  state.token = null;
  state.userId = null;
  state.role = null;
  state.courses = [];
  state.enrollments = [];
  state.loaded = false;
  state.signature = '';
  for (const courseId of [...state.queue.keys()]) removeQueueEntry(courseId);
  writeStorage(TOKEN_KEY, null);
  if ($('#confirm-dialog').open) $('#confirm-dialog').close();
  clearScreens();
  renderShell();
  if (message) toast(message);
}

// ---- 화면 전환 ----

/** 다음 사용자에게 이전 사용자의 내용이 보이지 않도록 화면에 남은 데이터와 필터를 비운다. */
function clearScreens() {
  for (const id of ['#course-list', '#enrollment-list', '#bot-logs-body']) $(id).replaceChildren();
  for (const id of ['#course-summary', '#enrollment-summary', '#log-summary']) $(id).textContent = '';
  state.filters = { query: '', semester: '', department: '', openOnly: false };
  $('#filter-query').value = '';
  $('#filter-open').checked = false;
  state.notQueued.clear();
}

function renderShell() {
  const loggedIn = Boolean(state.token);
  $('#auth-view').hidden = loggedIn;
  $('#nav').hidden = !loggedIn;
  $('#user-menu').hidden = !loggedIn;
  $('#nav-admin').hidden = state.role !== 'ADMIN';
  $('#user-label').textContent = loggedIn ? `${state.role === 'ADMIN' ? '관리자' : '학생'} #${state.userId}` : '';
  for (const view of ['courses', 'enrollments', 'admin']) {
    $(`#view-${view}`).hidden = !loggedIn || state.view !== view;
  }
  for (const item of document.querySelectorAll('.nav-item')) {
    item.setAttribute('aria-current', item.dataset.view === state.view ? 'page' : 'false');
  }
}

function showView(view) {
  state.view = view;
  renderShell();
  refreshAll();
  if (view === 'admin') {
    setCourseFormDefaults();
    loadBotLogs().catch(report);
  }
}

// ---- 데이터 ----

let refreshSequence = 0;

async function refreshAll() {
  if (!state.token) return;
  const sequence = ++refreshSequence;
  if (!state.loaded) renderCourseSkeleton();
  try {
    const [{ courses }, enrollments] = await Promise.all([api('/api/v1/courses'), api('/api/v1/enrollments/me')]);
    if (sequence !== refreshSequence || !state.token) return;
    const signature = JSON.stringify([courses, enrollments]);
    const changed = !state.loaded || signature !== state.signature;
    state.courses = courses;
    state.enrollments = enrollments;
    state.signature = signature;
    state.loaded = true;
    // 바뀐 것이 없으면 다시 그리지 않는다(주기 갱신 중에 키보드 초점이 사라지지 않도록)
    if (changed) {
      renderFilters();
      renderCourses();
      renderEnrollments();
      renderQueue();
    }
    await syncQueue();
  } catch (error) {
    report(error);
    if (!state.loaded && state.token) {
      $('#course-summary').textContent = '';
      $('#course-list').replaceChildren(emptyItem('과목을 불러오지 못했습니다', '새로고침을 눌러 다시 시도해 주세요.'));
    }
  }
}

/** 사용자가 직접 새로고침했거나 창으로 돌아온 경우: 다른 곳에서 대기열에 들어갔는지도 다시 확인한다. */
function reload() {
  state.notQueued.clear();
  return refreshAll();
}

// ---- 과목 목록 ----

function emptyItem(title, description) {
  return h('li', { class: 'empty' }, h('strong', {}, title), description);
}

function renderCourseSkeleton() {
  const bar = (width, extra = '') => h('div', { class: 'skeleton', style: `width:${width};${extra}` });
  $('#course-list').replaceChildren(...Array.from({ length: 4 }, () =>
    h('li', { class: 'row course-row', 'aria-hidden': 'true' },
      h('div', { class: 'row-info' }, bar('42%'), bar('68%', 'margin-top:9px')),
      h('div', { class: 'seat' }, bar('100%')),
      bar('60%'),
      bar('100%'))));
}

function fillSelect(select, allLabel, values, key) {
  if (!values.includes(state.filters[key])) state.filters[key] = '';
  select.replaceChildren(h('option', { value: '' }, allLabel), ...values.map((value) => h('option', { value }, value)));
  select.value = state.filters[key];
}

function renderFilters() {
  const unique = (key) => [...new Set(state.courses.map((course) => course[key]))];
  fillSelect($('#filter-semester'), '전체 학기', unique('semester').sort().reverse(), 'semester');
  fillSelect($('#filter-department'), '전체 학과', unique('department').sort((a, b) => a.localeCompare(b, 'ko')), 'department');
}

function visibleCourses() {
  const { semester, department, openOnly } = state.filters;
  const query = state.filters.query.trim().toLowerCase();
  return state.courses.filter((course) =>
    (!query || [course.name, course.courseCode, course.professorName].some((v) => v.toLowerCase().includes(query)))
    && (!semester || course.semester === semester)
    && (!department || course.department === department)
    && (!openOnly || course.remainingSeats > 0));
}

function renderCourses() {
  if (!state.loaded) return;
  const open = state.courses.filter((course) => course.remainingSeats > 0).length;
  $('#course-summary').textContent = `과목 ${state.courses.length}개 · 잔여석 있는 과목 ${open}개`;

  const courses = visibleCourses();
  if (courses.length) {
    $('#course-list').replaceChildren(...courses.map(courseRow));
    return;
  }
  let empty;
  if (state.courses.length) empty = emptyItem('조건에 맞는 과목이 없습니다', '검색어나 필터를 바꿔 보세요.');
  else if (state.role === 'ADMIN') empty = emptyItem('등록된 과목이 없습니다', '관리자 메뉴에서 과목을 등록하세요.');
  else empty = emptyItem('등록된 과목이 없습니다', '관리자가 과목을 등록하면 여기에 표시됩니다.');
  $('#course-list').replaceChildren(empty);
}

function courseRow(course) {
  const meta = [course.courseCode, course.department, `${course.professorName} 교수`, `${course.credit}학점`, course.semester];
  return h('li', { class: 'row course-row' },
    h('div', { class: 'row-info' },
      h('div', { class: 'row-title' }, course.name),
      h('div', { class: 'row-meta' }, meta.map((text) => h('span', {}, text)))),
    seatMeter(course),
    h('div', { class: course.queueLength > 0 ? 'queue-count' : 'queue-count none' },
      course.queueLength > 0 ? `대기 ${course.queueLength}명` : '대기 없음'),
    h('div', { class: 'row-action' }, courseAction(course)));
}

function seatMeter(course) {
  const { capacity, currentEnrolledCount: used, remainingSeats: left } = course;
  const ratio = capacity > 0 ? Math.min(1, used / capacity) : 0;
  const full = left <= 0;
  const low = !full && ratio >= 0.8;
  let label = `${left}석 남음`;
  if (full) label = '마감';
  else if (low) label = `마감 임박 ${left}석`;
  return h('div', { class: `seat${full ? ' is-full' : ''}${low ? ' is-low' : ''}` },
    h('div', { class: 'seat-line' },
      h('span', { class: 'seat-count' }, `${used} / ${capacity}명`),
      h('span', { class: 'seat-left' }, label)),
    h('div', {
      class: 'meter',
      role: 'meter',
      'aria-label': `${course.name} 신청 인원`,
      'aria-valuemin': 0,
      'aria-valuemax': capacity,
      'aria-valuenow': used,
      'aria-valuetext': `정원 ${capacity}명 중 ${used}명, ${label}`,
    }, h('i', { style: `width:${ratio * 100}%` })));
}

/** 과목마다 지금 할 수 있는 행동 하나만 보여 준다. */
function courseAction(course) {
  const mine = state.enrollments.find((enrollment) => enrollment.courseId === course.id);
  if (mine?.status === 'ENROLLED') return h('span', { class: 'badge badge-good' }, '✓ 신청 완료');
  if (mine) return h('span', { class: 'row-note', title: '취소한 과목은 다시 신청할 수 없습니다' }, '재신청 불가');

  const entry = state.queue.get(course.id);
  if (entry) {
    const turn = entry.status === 'NOTIFIED';
    return h('button', {
      type: 'button',
      class: `btn ${turn ? 'btn-primary' : 'btn-secondary'}`,
      onclick: () => $('#queue-panel').scrollIntoView({ behavior: 'smooth' }),
    }, turn ? '지금 확정하기' : `대기 ${entry.position}번째`);
  }
  const full = course.remainingSeats <= 0;
  const label = full ? '대기열 신청' : '신청';
  return actionButton(label, full ? 'btn-secondary' : 'btn-primary', () => enroll(course.id),
    { 'aria-label': `${course.name} ${label}` });
}

async function enroll(courseId) {
  const name = courseName(courseId);
  try {
    const result = await api(`/api/v1/courses/${courseId}/enroll`, { method: 'POST' });
    if (result.status === 'ENROLLED') {
      toast(`${name} 신청이 완료됐습니다.`, 'success');
    } else {
      toast(`정원이 차서 대기열에 들어갔습니다. ${result.queuePosition}번째입니다.`);
      upsertQueueEntry(courseId, {
        status: 'WAITING',
        position: result.queuePosition,
        estimatedWaitSeconds: result.estimatedWaitSeconds,
      });
    }
  } finally {
    await refreshAll();
  }
}

// ---- 대기열 ----

/** 대기 인원이 있는 과목과 이미 알고 있는 항목의 내 상태를 확인한다. */
async function syncQueue() {
  const candidates = new Set(state.queue.keys());
  for (const course of state.courses) {
    if (course.queueLength > 0 && !state.notQueued.has(course.id)) candidates.add(course.id);
  }
  await Promise.all([...candidates].map(refreshQueueEntry));
}

async function refreshQueueEntry(courseId) {
  const token = state.token;
  if (!token) return;
  const entry = state.queue.get(courseId);
  // 응답을 기다리는 사이에 로그아웃·확정·포기로 상황이 바뀌었으면 늦게 온 응답은 버린다
  const outdated = () => token !== state.token || state.queue.get(courseId) !== entry;
  try {
    const status = await api(`/api/v1/courses/${courseId}/queue/status`);
    if (!outdated()) upsertQueueEntry(courseId, status);
  } catch (error) {
    if (outdated() || error.code !== 'QUEUE_ENTRY_NOT_FOUND') {
      return; // 일시적인 오류는 다음 확인 때 다시 시도한다
    }
    if (!entry) {
      state.notQueued.add(courseId);
      return;
    }
    const expired = entry.status === 'NOTIFIED' && entry.deadline < Date.now();
    removeQueueEntry(courseId);
    if (expired) notifyExpired(courseId);
    await refreshAll();
  }
}

function upsertQueueEntry(courseId, data) {
  state.notQueued.delete(courseId);
  let entry = state.queue.get(courseId);
  const isNew = !entry;
  if (isNew) {
    entry = { courseId, live: false, socket: null, retryDelay: 1000, retryTimer: 0, nextPollAt: 0 };
    state.queue.set(courseId, entry);
  }
  const before = `${entry.status}|${entry.position}|${entry.deadline}`;
  const wasTurn = entry.status === 'NOTIFIED';

  entry.status = data.status;
  entry.position = data.position;
  entry.estimatedWaitSeconds = data.estimatedWaitSeconds;
  if (data.confirmDeadline) {
    const deadline = parseServerTime(data.confirmDeadline);
    if (deadline !== entry.deadline) {
      entry.deadline = deadline;
      entry.window = Math.max(60000, deadline - Date.now());
    }
  }
  entry.updatedAt = new Date();
  entry.nextPollAt = Date.now() + (entry.live ? 10000 : 4000);
  if (isNew) connectSocket(entry);

  if (before !== `${entry.status}|${entry.position}|${entry.deadline}`) {
    renderQueue();
    renderCourses();
  } else {
    renderQueueUpdatedAt();
  }
  if (entry.status === 'NOTIFIED' && !wasTurn) {
    const message = `${courseName(courseId)} 차례가 됐습니다. 제한 시간 안에 확정해 주세요.`;
    toast(message, 'success');
    $('#announcer').textContent = message;
  }
}

function removeQueueEntry(courseId) {
  const entry = state.queue.get(courseId);
  if (!entry) return;
  state.queue.delete(courseId);
  clearTimeout(entry.retryTimer);
  entry.socket?.close();
  renderQueue();
  renderCourses();
}

function notifyExpired(courseId) {
  toast(`${courseName(courseId)} 확정 시간이 지나 대기열에서 제외됐습니다.`, 'error');
}

/** 실시간 push 연결. 끊기면 간격을 늘려 가며 다시 연결하고, 그동안은 주기 확인이 대신한다. */
function connectSocket(entry) {
  if (!state.token || state.queue.get(entry.courseId) !== entry) return;
  const socket = new WebSocket(`${WS_BASE}/ws/queue/${entry.courseId}?token=${encodeURIComponent(state.token)}`);
  entry.socket = socket;
  socket.addEventListener('open', () => {
    entry.live = true;
    entry.retryDelay = 1000;
    renderQueue();
    refreshQueueEntry(entry.courseId); // 연결 전에 놓친 변화를 확인한다
  });
  socket.addEventListener('message', (event) => handlePush(entry.courseId, event.data));
  socket.addEventListener('close', () => {
    if (entry.socket !== socket || state.queue.get(entry.courseId) !== entry) return;
    if (entry.live) {
      entry.live = false;
      renderQueue();
    }
    entry.retryTimer = setTimeout(() => connectSocket(entry), entry.retryDelay);
    entry.retryDelay = Math.min(entry.retryDelay * 2, 15000);
  });
}

function handlePush(courseId, raw) {
  if (!state.queue.has(courseId)) return;
  let message;
  try {
    message = JSON.parse(raw);
  } catch {
    return;
  }
  if (message.type === 'POSITION_UPDATE') {
    upsertQueueEntry(courseId, {
      status: 'WAITING',
      position: message.position,
      estimatedWaitSeconds: message.estimatedWaitSeconds,
    });
  } else if (message.type === 'YOUR_TURN') {
    upsertQueueEntry(courseId, { status: 'NOTIFIED', confirmDeadline: message.confirmDeadline });
  } else if (message.type === 'EXPIRED') {
    removeQueueEntry(courseId);
    notifyExpired(courseId);
    refreshAll();
  }
}

function renderQueue() {
  const entries = [...state.queue.values()]
    .sort((a, b) => Number(b.status === 'NOTIFIED') - Number(a.status === 'NOTIFIED'));
  $('#queue-panel').hidden = entries.length === 0;
  $('#queue-list').replaceChildren(...entries.map(queueCard));
  renderQueueUpdatedAt();
  updateCountdowns();
}

function renderQueueUpdatedAt() {
  const latest = Math.max(0, ...[...state.queue.values()].map((entry) => entry.updatedAt?.getTime() ?? 0));
  $('#queue-updated').textContent = latest ? `마지막 확인 ${clockFormat.format(latest)}` : '';
}

function queueCard(entry) {
  const head = h('div', { class: 'queue-card-head' },
    h('h3', {}, courseName(entry.courseId)),
    h('span', { class: `live small muted${entry.live ? ' on' : ''}` }, entry.live ? '실시간' : '주기 확인'));
  const leave = () => leaveQueue(entry.courseId);

  if (entry.status === 'NOTIFIED') {
    return h('li', { class: 'queue-card is-turn' }, head,
      h('div', {},
        h('span', { class: 'badge badge-accent' }, '지금 내 차례입니다'),
        h('div', { class: 'queue-big', 'data-countdown': entry.courseId, style: 'margin-top:10px' }, h('b'), h('span')),
        h('div', { class: 'meter', 'aria-hidden': 'true', style: 'margin-top:12px' }, h('i'))),
      h('div', { class: 'queue-actions' },
        actionButton('신청 확정', 'btn-primary', () => confirmSeat(entry.courseId)),
        confirmButton('포기', 'btn-ghost', leave)));
  }
  return h('li', { class: 'queue-card' }, head,
    h('div', {},
      h('div', { class: 'queue-big' }, h('b', {}, entry.position), h('span', {}, '번째 대기')),
      h('p', { class: 'muted small', style: 'margin-top:8px' }, `예상 대기 ${formatDuration(entry.estimatedWaitSeconds)}`)),
    h('div', { class: 'queue-actions' }, confirmButton('대기 포기', 'btn-secondary', leave)));
}

function updateCountdowns() {
  for (const node of document.querySelectorAll('[data-countdown]')) {
    const entry = state.queue.get(Number(node.dataset.countdown));
    if (!entry?.deadline) continue;
    const remaining = entry.deadline - Date.now();
    // 서버와 브라우저의 시간대가 다르면 남은 시간이 엉뚱하게 계산되므로, 그때는 마감 시각을 그대로 보여 준다
    const reliable = remaining <= 15 * 60000 && remaining >= -15000;
    const seconds = Math.max(0, Math.ceil(remaining / 1000));
    node.firstElementChild.textContent = reliable
      ? `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`
      : clockFormat.format(entry.deadline);
    node.lastElementChild.textContent = reliable ? '안에 확정해 주세요' : '까지 확정해 주세요';
    const ratio = reliable ? Math.max(0, Math.min(1, remaining / entry.window)) : 1;
    node.parentElement.querySelector('.meter > i').style.width = `${ratio * 100}%`;
  }
  const hasTurn = [...state.queue.values()].some((entry) => entry.status === 'NOTIFIED');
  document.title = hasTurn ? `● 내 차례입니다 · ${BASE_TITLE}` : BASE_TITLE;
}

async function confirmSeat(courseId) {
  const name = courseName(courseId);
  try {
    await api(`/api/v1/courses/${courseId}/queue/confirm`, { method: 'POST' });
    removeQueueEntry(courseId);
    toast(`${name} 신청이 확정됐습니다.`, 'success');
  } catch (error) {
    if (['QUEUE_CONFIRM_EXPIRED', 'QUEUE_ENTRY_NOT_FOUND', 'ALREADY_ENROLLED'].includes(error.code)) {
      removeQueueEntry(courseId);
    }
    throw error;
  } finally {
    await refreshAll();
  }
}

async function leaveQueue(courseId) {
  const confirmed = await askConfirm({
    title: '대기를 포기할까요?',
    message: `${courseName(courseId)} · 지금 순번은 사라지고, 다시 신청하면 맨 뒤에서 시작합니다.`,
    okLabel: '대기 포기',
  });
  if (!confirmed) return;
  try {
    await api(`/api/v1/courses/${courseId}/queue`, { method: 'DELETE' });
    removeQueueEntry(courseId);
    toast('대기열에서 나왔습니다.');
  } finally {
    await refreshAll();
  }
}

// ---- 내 신청내역 ----

function renderEnrollments() {
  const active = state.enrollments.filter((enrollment) => enrollment.status === 'ENROLLED');
  const credits = active.reduce((sum, enrollment) => sum + (findCourse(enrollment.courseId)?.credit ?? 0), 0);
  $('#enrollment-summary').textContent = `신청 중 ${active.length}과목 · ${credits}학점`;

  if (!state.enrollments.length) {
    $('#enrollment-list').replaceChildren(emptyItem('신청한 과목이 없습니다', '수강신청 메뉴에서 과목을 신청해 보세요.'));
    return;
  }
  $('#enrollment-list').replaceChildren(...state.enrollments.map((enrollment) => {
    const cancelled = enrollment.status !== 'ENROLLED';
    return h('li', { class: 'row enrollment-row' },
      h('div', { class: 'row-info' },
        h('div', { class: 'row-title' }, enrollment.courseName ?? `과목 #${enrollment.courseId}`),
        h('div', { class: 'row-meta' },
          h('span', {}, enrollment.courseCode ?? '-'),
          h('span', {}, `${formatDateTime(enrollment.enrolledAt)} 신청`),
          cancelled && h('span', {}, `${formatDateTime(enrollment.cancelledAt)} 취소`))),
      h('span', { class: cancelled ? 'badge' : 'badge badge-good' }, cancelled ? '취소됨' : '✓ 신청 완료'),
      h('div', { class: 'row-action' },
        !cancelled && confirmButton('신청 취소', 'btn-secondary', () => cancelEnrollment(enrollment))));
  }));
}

async function cancelEnrollment(enrollment) {
  const confirmed = await askConfirm({
    title: '신청을 취소할까요?',
    message: `${enrollment.courseName ?? '이 과목'} · 취소한 과목은 다시 신청할 수 없습니다. 대기자가 있으면 자리가 바로 넘어갑니다.`,
    okLabel: '신청 취소',
  });
  if (!confirmed) return;
  try {
    await api(`/api/v1/enrollments/${enrollment.enrollmentId}`, { method: 'DELETE' });
    toast('신청을 취소했습니다.');
  } finally {
    await refreshAll();
  }
}

// ---- 관리자 ----

const OUTCOME_LABELS = {
  ENROLLED: '신청 성공',
  QUEUED: '대기열 진입',
  ALREADY_ENROLLED: '중복 신청',
  ALREADY_QUEUED: '중복 대기',
  ENROLLMENT_PERIOD_CLOSED: '기간 외',
};

async function loadBotLogs() {
  if (state.role !== 'ADMIN') return;
  const logs = await api('/api/v1/admin/bot-detection/logs');
  const flagged = logs.filter((log) => log.actionTaken === 'FLAGGED').length;
  $('#log-summary').textContent = logs.length ? `최근 ${logs.length}건 중 의심 ${flagged}건` : '';
  const rows = logs.length
    ? logs.map(logRow)
    : [h('tr', {}, h('td', { colspan: 6, class: 'empty' }, '기록이 없습니다. 신청 요청이 들어오면 여기에 쌓입니다.'))];
  $('#bot-logs-body').replaceChildren(...rows);
}

function parseFeatures(raw) {
  try {
    const parsed = JSON.parse(raw);
    return typeof parsed === 'string' ? JSON.parse(parsed) : parsed;
  } catch {
    return {};
  }
}

function logRow(log) {
  const flagged = log.actionTaken === 'FLAGGED';
  const features = parseFeatures(log.requestFeatures);
  const score = log.suspicionScore.toFixed(2);
  const signals = [
    features.outcome && h('span', { class: 'badge' }, OUTCOME_LABELS[features.outcome] ?? features.outcome),
    h('span', { class: 'badge' }, features.intervalSeconds == null ? '첫 요청' : `간격 ${Number(features.intervalSeconds).toFixed(1)}초`),
    features.repeatedCount1Min != null && h('span', { class: 'badge' }, `1분 ${features.repeatedCount1Min}회`),
    features.userAgentSuspicious && h('span', { class: 'badge badge-warning' }, 'UA 의심'),
  ];
  return h('tr', {},
    h('td', {}, h('span', { class: flagged ? 'badge badge-critical' : 'badge' }, flagged ? '⚠ 의심' : '기록')),
    h('td', {}, h('div', { class: flagged ? 'score is-flagged' : 'score' },
      h('div', { class: 'meter', 'aria-hidden': 'true' }, h('i', { style: `width:${Math.min(1, log.suspicionScore) * 100}%` })),
      h('span', {}, score))),
    h('td', {}, `#${log.userId}`),
    h('td', {}, log.courseId == null ? '-' : courseName(log.courseId)),
    h('td', {}, h('div', { class: 'chips' }, signals)),
    h('td', {}, formatDateTime(log.createdAt)));
}

function toLocalInput(date) {
  const pad = (n) => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

function setCourseFormDefaults() {
  const { elements } = $('#create-course-form');
  const now = new Date();
  if (!elements.enrollmentStartAt.value) elements.enrollmentStartAt.value = toLocalInput(now);
  if (!elements.enrollmentEndAt.value) {
    elements.enrollmentEndAt.value = toLocalInput(new Date(now.getTime() + 7 * 24 * 60 * 60 * 1000));
  }
}

// ---- 이벤트 연결 ----

function onSubmit(selector, task) {
  $(selector).addEventListener('submit', (event) => {
    event.preventDefault();
    const form = event.currentTarget;
    withBusy(form.querySelector('[type="submit"]'), () => task(form, Object.fromEntries(new FormData(form))));
  });
}

function selectAuthTab(name) {
  for (const tab of ['login', 'signup']) {
    $(`#tab-${tab}`).setAttribute('aria-selected', String(tab === name));
    $(`#${tab}-form`).hidden = tab !== name;
  }
}

function bindEvents() {
  for (const tab of ['login', 'signup']) {
    $(`#tab-${tab}`).addEventListener('click', () => selectAuthTab(tab));
    $(`#tab-${tab}`).addEventListener('keydown', (event) => {
      if (event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') return;
      const other = tab === 'login' ? 'signup' : 'login';
      selectAuthTab(other);
      $(`#tab-${other}`).focus();
    });
  }

  onSubmit('#login-form', async (form, body) => {
    const { accessToken } = await api('/api/v1/auth/login', { method: 'POST', auth: false, body });
    form.reset();
    startSession(accessToken);
  });

  onSubmit('#signup-form', async (form, body) => {
    await api('/api/v1/auth/signup', { method: 'POST', auth: false, body });
    form.reset();
    selectAuthTab('login');
    $('#login-form').elements.email.value = body.email;
    $('#login-form').elements.password.focus();
    toast('가입이 완료됐습니다. 로그인해 주세요.', 'success');
  });

  onSubmit('#create-course-form', async (form, body) => {
    if (body.enrollmentEndAt <= body.enrollmentStartAt) {
      throw new Error('신청 종료는 시작보다 뒤여야 합니다.');
    }
    const result = await api('/api/v1/admin/courses', {
      method: 'POST',
      body: {
        ...body,
        credit: Number(body.credit),
        capacity: Number(body.capacity),
        enrollmentStartAt: `${body.enrollmentStartAt}:00`,
        enrollmentEndAt: `${body.enrollmentEndAt}:00`,
      },
    });
    toast(`과목을 등록했습니다 (#${result.courseId}).`, 'success');
    form.reset();
    setCourseFormDefaults();
    await refreshAll();
  });

  $('#logout-btn').addEventListener('click', () => endSession('로그아웃했습니다.'));
  for (const item of document.querySelectorAll('.nav-item')) {
    item.addEventListener('click', () => showView(item.dataset.view));
  }
  $('#refresh-courses').addEventListener('click', (event) => withBusy(event.currentTarget, reload));
  $('#refresh-enrollments').addEventListener('click', (event) => withBusy(event.currentTarget, reload));
  $('#refresh-bot-logs').addEventListener('click', (event) => withBusy(event.currentTarget, loadBotLogs));

  const bindFilter = (selector, key, eventName, read) => {
    $(selector).addEventListener(eventName, (event) => {
      state.filters[key] = read(event.target);
      renderCourses();
    });
  };
  bindFilter('#filter-query', 'query', 'input', (target) => target.value);
  bindFilter('#filter-semester', 'semester', 'change', (target) => target.value);
  bindFilter('#filter-department', 'department', 'change', (target) => target.value);
  bindFilter('#filter-open', 'openOnly', 'change', (target) => target.checked);

  document.addEventListener('visibilitychange', () => {
    if (!document.hidden) reload();
  });
}

function startTimers() {
  setInterval(() => {
    const now = Date.now();
    for (const entry of state.queue.values()) {
      if (now >= entry.nextPollAt) {
        entry.nextPollAt = now + 4000;
        refreshQueueEntry(entry.courseId);
      }
    }
    updateCountdowns();
  }, 500);

  // 다른 사람의 신청으로 바뀌는 잔여석을 따라간다
  setInterval(() => {
    if (!document.hidden && state.view === 'courses') refreshAll();
  }, COURSE_REFRESH_MS);
}

function init() {
  bindTheme();
  bindEvents();
  startTimers();
  const saved = readStorage(TOKEN_KEY);
  if (saved) {
    try {
      startSession(saved);
      return;
    } catch {
      writeStorage(TOKEN_KEY, null);
    }
  }
  renderShell();
}

init();
