# EnrollGate — 디자인 조사와 적용

> 조사일 2026-11-30. 대상 화면: `code/frontend`(수동 테스트용 웹 페이지).
> 출처 옆의 **[원문]**은 해당 페이지를 직접 열어 확인한 것, **[요약]**은 검색 결과 요약만 확인한 것이다.

## 1. 결론

| 원칙 | 핵심 근거 |
|---|---|
| 단순하고 익숙한 구조 | 시각 복잡도가 낮고 전형적인 레이아웃일수록 첫인상 평가가 높다 |
| 색은 상태에만 | 흑백 바탕 위에서 잔여석·마감·의심 같은 상태만 색으로 구분한다 |
| 대기 상황은 항상 보이게 | 순번·예상 시간·자동 갱신·제한 시간을 미리 알린다 |
| 한 화면에서 신청 흐름 완결 | 검색·신청·대기·확정을 화면 이동 없이 처리한다 |
| 테마는 사용자가 선택 | 기본은 시스템 설정, 버튼으로 전환하고 선택을 기억한다 |

## 2. 수상작과 심사 기준

### 대학·교육 분야 수상작

| 시상식 | 확인한 수상작 | 확인한 평가 내용 | 출처 |
|---|---|---|---|
| 웹어워드 코리아 2025, 대학 분야 대상 | 세종대학교 국문 홈페이지(2025년 7월 개편) | 정돈된 브랜드 톤과 명확한 정보 전달 중심 UI, 이용자 중심 정보 구조 | [이뉴스투데이](http://www.enewstoday.co.kr/news/articleView.html?idxno=2376242) [원문] |
| 웹어워드 코리아 2025, 대학 분야 최우수 | 한림대학교 홈페이지 | 학교가 밝힌 개편 항목: 메뉴·정보 구조 재편, 반응형, 웹 접근성, 통합 스타일 가이드 | [아시아경제](https://www.asiae.co.kr/article/2025121814103220785) [원문] |
| Webby 2025, School/University | VCUarts(수상), Indiana University Indianapolis(Honoree) | 페이지에 구체적인 디자인 평가는 없음 | [VCUarts](https://arts.vcu.edu/news/vcuarts-communications-team-earns-national-and-international-awards) [요약], [Webby](https://winners.webbyawards.com/2025/websites-and-mobile-sites/general-desktop-mobile-sites/schooluniversity/334032/indiana-university-indianapolis-website) [원문] |
| 앤어워드 2025, 디지털 서비스 교육 분야 골드 | 아이스크림미디어 AI 디지털 교육자료 | 교사·학생 모드를 로그인 단계부터 분리 | [아시아투데이](https://www.asiatoday.co.kr/kn/view.php?key=20260305010001229) [요약] |

### 심사 기준

| 시상식 | 기준 | 출처 |
|---|---|---|
| Awwwards | 디자인 40%, 사용성 30%, 창의성 20%, 콘텐츠 10% | [About evaluation](https://awwwards.com/about-evaluation) [요약] |
| Webby (웹사이트) | 콘텐츠, 구조·내비게이션, 시각 디자인, 기능, 상호작용, 혁신, 전반적 경험 | [Judging criteria](https://www.webbyawards.com/judging-criteria/) [요약] |
| 웹어워드 코리아 | 비주얼, UI, 기술, 콘텐츠, 서비스, 마케팅의 6개 영역 18개 지표 | [아시아경제](https://www.asiae.co.kr/article/2025121814103220785) [원문] |

**읽어낸 점**: 업무형 사이트의 수상 평에서는 화려한 연출보다 **정보가 명확하게 전달되는 구조**, 반응형, 접근성, 일관된 스타일이 반복해서 언급된다. Awwwards도 디자인 다음으로 사용성의 비중이 크다.

**찾지 못한 것**: 수강신청이나 등록 서비스 자체가 iF, Red Dot, UX Design Awards 등에서 수상한 사례는 확인하지 못했다. 위 수상작은 대부분 대학 홈페이지나 교육 서비스이므로, 신청 화면의 구체적 설계는 3절의 사용자 연구를 우선 근거로 삼았다.

## 3. 사용자 선호와 불편

### 첫인상: 단순함과 익숙함
Google 연구([블로그](https://research.google/blog/users-love-simple-and-familiar-designs-why-websites-need-to-make-a-great-first-impression/) [원문], [논문](https://research.google/pubs/pub38315/) [요약], 2012)에서 참가자는 17~50ms 노출만으로도 미적 판단을 내렸고, **시각 복잡도가 낮고 전형적인** 디자인을 가장 아름답다고 평가했다. 이 결과는 미적 인상에 관한 것이며 사용성을 측정한 것은 아니다.

### 다크 모드
[NN/g](https://www.nngroup.com/articles/dark-mode/) [원문] (2020, 문헌 검토):
- 정상 시력에서는 대체로 라이트 모드의 수행이 낫고, 글자가 작을수록 차이가 커진다.
- 일반 대상 서비스에서 다크 모드를 기본값으로 두는 것은 권하지 않는다.
- 원하는 사용자가 전환할 수 있게 하는 것은 강하게 권하며, 운영체제 설정을 활용하라고 한다.

순수 검정 위의 순수 흰 글자는 번져 보일 수 있어 어두운 배경과 약간 낮춘 흰색을 권하는 것이 디자인 업계의 관례다([Superhuman](https://blog.superhuman.com/how-to-design-delightful-dark-themes/) [요약]). 통제된 연구 근거는 약하다.

### 대기열
[NN/g 가상 대기열 13가지 원칙](https://www.nngroup.com/articles/virtual-queue-best-practices/) [원문] (2023) 중 이 화면에 해당하는 것을 적용했다(4절).

### 수강신청에서 반복되는 불편

| 불편 | 출처 |
|---|---|
| 접속 대기, 세션 오류, 느린 반응(설문 585명). 여러 창을 평균 5.1개 띄워 우회 | [서울시립대신문](http://press.uos.ac.kr/news/articleView.html?idxno=10106) [요약] |
| 개편 후 불편 62.8%(설문 172명), 대기 순번 오류 | [부산대 채널PNU](https://channelpnu.pusan.ac.kr/news/articleView.html?idxno=32484) [요약] |
| 전 과정을 한 화면에서 처리하고 레이아웃은 단순해야 한다 | [대학 수강신청 웹사이트 사용성 평가 연구](https://www.kci.go.kr/kciportal/ci/sereArticleSearch/ciSereArtiView.kci?sereArticleSearchBean.artiId=ART002076934) [요약] |
| 일관성 없는 레이아웃, 학과·유형별로 좁히기 어려운 검색 | [Stanford GSB 사용성 평가](https://www.qed42.com/insights/validating-design-solutions-with-usability-testing-for-stanford) [요약] |
| 화면마다 다른 구성, 오래된 정보로 인한 혼잡 | [NYU Usability Lab](https://sites.google.com/nyu.edu/nyuusabilitylab/usability-services/case-studies/nyu-albert-student-course-registration) [요약] |

## 4. 근거에서 구현으로

| 근거 | 적용 |
|---|---|
| 낮은 시각 복잡도 | 과목마다 버튼 4개를 두던 표를, **지금 할 수 있는 행동 하나만** 보여 주는 목록으로 변경 |
| 익숙한 구조 | 상단 메뉴, 검색·필터 줄, 목록의 일반적인 배치 |
| 한 화면 처리, 좁혀 찾기 | 검색(과목명·코드·교수), 학기·학과 필터, 잔여석 필터. 신청·대기·확정이 같은 화면 |
| 정보를 명확하게 | 정원 게이지: 인원 수치 + 상태 문구(`18석 남음`, `마감 임박 6석`, `마감`). 색만으로 구분하지 않음 |
| 대기 상황 표시, 이해하기 쉬운 단위 | `내 대기열` 카드에 순번과 `약 30초`·`약 2분` 형식의 예상 시간 |
| 새로고침 없이 갱신, 마지막 갱신 시각 | WebSocket push(끊기면 재연결, 그동안 주기 확인), `실시간` 표시와 `마지막 확인` 시각 |
| 이탈 시 어떻게 되는지, 제한 시간 사전 고지 | "창을 닫아도 순번은 유지됩니다. 차례가 오면 제한 시간 안에 확정해야 합니다" |
| 돌아오기 쉽게 | 대기 항목을 목록 위에 고정 표시, 과목 줄의 버튼이 대기 카드로 이동 |
| 중요한 변화 알림 | 차례가 되면 카드 강조, 카운트다운, 알림, 브라우저 탭 제목 변경 |
| 조건을 미리 알림 | 취소 전 "다시 신청할 수 없습니다" 확인, 취소한 과목은 `재신청 불가` 표시 |
| 역할 분리 | 관리자 메뉴는 관리자에게만 표시 |
| 반응형·접근성 | 좁은 화면 재배치(로그는 카드형), 키보드 초점 표시, 게이지의 보조 기술용 값, 움직임 줄이기 설정 존중 |
| 테마 선택 | 첫 방문은 시스템 설정, 버튼으로 전환, 선택 저장, 첫 화면 깜빡임 방지 |

## 5. 디자인 토큰

| 역할 | 라이트(화이트 기반) | 다크(블랙 기반) |
|---|---|---|
| 배경 | `#ffffff` | `#0a0a0a` |
| 카드 | `#ffffff` | `#111113` |
| 본문 글자 | `#111114` | `#ededef` |
| 보조 글자 | `#53545c` | `#adaeb6` |
| 주 버튼 | `#111114` 바탕 | `#ededef` 바탕 |
| 여유(게이지) | `#257de0` | `#338ced` |
| 마감 임박 | `#c78600` | `#fbb315` |
| 마감·위험 | `#d33637` | `#e05152` |

- **글꼴**: [Pretendard](https://github.com/orioncactus/pretendard)(OFL-1.1) 가변 폰트를 jsDelivr에서 불러온다. 연결할 수 없으면 시스템 글꼴을 쓴다. 숫자 열은 고정폭 숫자.
- **대비**: 글자·버튼 조합은 두 테마 모두 WCAG AA 4.5:1 이상, 게이지 채움은 카드 배경 대비 3:1 이상으로 계산해 확인했다.

## 6. 적용하지 않은 것과 한계

- **신청 시작 전 대기실, 시작 시각 안내**: 과목 조회 API가 신청 기간을 내려주지 않아 넣지 않았다. 기간 밖 신청은 서버 안내 문구로 알린다.
- **브라우저 푸시 알림**: 권한 요청이 필요해 넣지 않았다. 탭 제목과 화면 알림으로 대신한다.
- **시간표**: 과목에 요일·시간 데이터가 없다.
- **접근성 감사**: 대비 계산과 키보드·보조 기술 속성은 넣었지만, 화면 낭독기로 직접 시험하지는 않았다.
- **근거의 강도**: 수강신청 설문은 표본이 작고 대학 언론·사례 글이 많으며, [요약] 표시 자료는 원문을 확인하지 않았다. 이 화면 자체의 사용자 테스트는 하지 않았다.
