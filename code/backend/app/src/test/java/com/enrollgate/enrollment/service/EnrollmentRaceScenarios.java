package com.enrollgate.enrollment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.enrollgate.course.domain.Course;
import com.enrollgate.course.repository.CourseRepository;
import com.enrollgate.course.service.CourseCommandService;
import com.enrollgate.enrollment.queue.service.QueueConfirmExpiredException;
import com.enrollgate.enrollment.queue.service.QueueExpirySweeper;
import com.enrollgate.enrollment.queue.websocket.QueueSessionRegistry;
import com.enrollgate.user.domain.User;
import com.enrollgate.user.domain.UserRole;
import com.enrollgate.user.repository.UserRepository;
import com.enrollgate.user.service.AuthService;
import java.io.IOException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * 좌석 반납/승격 경로의 동시성·정합성 시나리오. 어떤 순서로 요청이 겹쳐도 다음 불변식이 유지되어야 한다:
 * <b>정원 카운터 = ENROLLED 신청 수 + 확정 대기(NOTIFIED) 수 ≤ 정원</b>.
 *
 * <p>같은 값으로 동시에 가입하는 경합도 함께 검증한다(유니크 제약 위반의 동작은 DB마다 달라 같은 환경에서 돌린다).
 *
 * <p>같은 시나리오를 환경별 하위 클래스(H2, 실제 PostgreSQL, Redis 원자 연산 전략)에서 반복 실행한다.
 * 실제 PostgreSQL의 FK 제약을 만족해야 하므로 사용자도 실제 행으로 만든다.
 */
abstract class EnrollmentRaceScenarios {

    @Autowired
    protected EnrollmentService enrollmentService;

    @Autowired
    private QueueExpirySweeper sweeper;

    @Autowired
    private CourseCommandService courseCommandService;

    @Autowired
    private CourseRepository courseRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private QueueSessionRegistry sessionRegistry;

    @Autowired
    protected JdbcTemplate jdbc;

    @Autowired
    private AuthService authService;

    /** 전략별 외부 상태(Redis 카운터 등)를 초기화하는 훅. */
    protected void onCourseCreated(Long courseId) {
    }

    private static String uniqueKey() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 20);
    }

    protected Long newUser() {
        String key = uniqueKey();
        return userRepository.save(User.builder()
                .email(key + "@race.test")
                .passwordHash("unused")
                .name("학생")
                .studentNumber(key)
                .role(UserRole.STUDENT)
                .build()).getId();
    }

    protected Long newCourse(int capacity) {
        return newCourse(capacity, LocalDateTime.now().minusMinutes(1));
    }

    protected Long newCourse(int capacity, LocalDateTime enrollmentStartAt) {
        Long courseId = courseRepository.save(Course.builder()
                .courseCode("RACE")
                .name("동시성 테스트 과목")
                .professorName("김OO")
                .department("CSE")
                .credit(3)
                .capacity(capacity)
                .semester("race")
                .enrollmentStartAt(enrollmentStartAt)
                .enrollmentEndAt(LocalDateTime.now().plusDays(1))
                .build()).getId();
        onCourseCreated(courseId);
        return courseId;
    }

    protected Long enrollOk(Long userId, Long courseId) {
        EnrollmentOutcome outcome = enrollmentService.enroll(userId, courseId);
        assertThat(outcome).isInstanceOf(EnrollmentOutcome.Enrolled.class);
        return ((EnrollmentOutcome.Enrolled) outcome).enrollmentId();
    }

    protected void enrollQueued(Long userId, Long courseId) {
        assertThat(enrollmentService.enroll(userId, courseId)).isInstanceOf(EnrollmentOutcome.Queued.class);
    }

    /** 정원 1~N석을 채운 뒤 대기자를 한 명 두고, 신청 하나를 취소해 그 대기자를 확정 대기 상태로 만든다. */
    private Long promotedWaiter(Long courseId, int capacity) {
        Long owner = newUser();
        Long enrollmentId = enrollOk(owner, courseId);
        for (int i = 1; i < capacity; i++) {
            enrollOk(newUser(), courseId);
        }
        Long waiter = newUser();
        enrollQueued(waiter, courseId);
        enrollmentService.cancel(owner, enrollmentId);
        assertThat(queueStatus(waiter, courseId)).isEqualTo("NOTIFIED");
        return waiter;
    }

    private int counter(Long courseId) {
        return jdbc.queryForObject("select current_enrolled_count from courses where id = ?", Integer.class, courseId);
    }

    private int enrolledRows(Long courseId) {
        return jdbc.queryForObject(
                "select count(*) from enrollments where course_id = ? and status = 'ENROLLED'", Integer.class, courseId);
    }

    private String queueStatus(Long userId, Long courseId) {
        return jdbc.queryForObject(
                "select status from waiting_queue where course_id = ? and user_id = ?", String.class, courseId, userId);
    }

    private void expireNow(Long userId, Long courseId) {
        jdbc.update("update waiting_queue set expires_at = ? where course_id = ? and user_id = ?",
                Timestamp.valueOf(LocalDateTime.now().minusSeconds(5)), courseId, userId);
    }

    protected void assertSeatInvariant(Long courseId) {
        int notified = jdbc.queryForObject(
                "select count(*) from waiting_queue where course_id = ? and status = 'NOTIFIED'", Integer.class, courseId);
        int capacity = jdbc.queryForObject("select capacity from courses where id = ?", Integer.class, courseId);
        assertThat(counter(courseId))
                .as("정원 카운터 = 신청 수 + 확정 대기 수")
                .isEqualTo(enrolledRows(courseId) + notified)
                .isLessThanOrEqualTo(capacity);
    }

    /** 모든 작업을 동시에 출발시키고, 작업별 결과("OK" 또는 예외 클래스명)를 돌려준다. */
    private List<String> race(List<Runnable> tasks) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch ready = new CountDownLatch(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();
        for (Runnable task : tasks) {
            futures.add(executor.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    task.run();
                    return "OK";
                } catch (RuntimeException ex) {
                    return ex.getClass().getSimpleName();
                }
            }));
        }
        ready.await();
        start.countDown();
        List<String> results = new ArrayList<>();
        for (Future<String> future : futures) {
            results.add(future.get(30, TimeUnit.SECONDS));
        }
        executor.shutdown();
        return results;
    }

    /** 대기열 WebSocket 세션을 흉내 내, push가 도착한 시점에 {@code probe}가 관측한 값을 기록한다. */
    private List<String> recordPushes(Long courseId, Long userId, Supplier<String> probe) throws IOException {
        List<String> received = new CopyOnWriteArrayList<>();
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(UUID.randomUUID().toString());
        when(session.isOpen()).thenReturn(true);
        doAnswer(invocation -> {
            TextMessage message = invocation.getArgument(0);
            received.add(message.getPayload() + " " + probe.get());
            return null;
        }).when(session).sendMessage(any());
        sessionRegistry.register(courseId, userId, session);
        return received;
    }

    @Test
    void concurrentCancelOfSameEnrollment_releasesSeatOnlyOnce() throws Exception {
        Long courseId = newCourse(5);
        Long owner = newUser();
        Long enrollmentId = enrollOk(owner, courseId);
        for (int i = 0; i < 4; i++) {
            enrollOk(newUser(), courseId);
        }

        List<String> results = race(Collections.nCopies(8, () -> enrollmentService.cancel(owner, enrollmentId)));

        assertThat(results).containsOnlyOnce("OK").containsOnly("OK", "EnrollmentAlreadyCancelledException");
        assertThat(counter(courseId)).isEqualTo(4);
        for (int i = 0; i < 5; i++) {
            enrollmentService.enroll(newUser(), courseId);
        }
        // 빈자리는 정확히 하나: 신규 신청자 중 한 명만 들어와야 한다
        assertThat(enrolledRows(courseId)).isEqualTo(5);
        assertSeatInvariant(courseId);
    }

    @Test
    void concurrentLeaveOfNotifiedEntry_releasesSeatOnlyOnce() throws Exception {
        Long courseId = newCourse(3);
        Long waiter = promotedWaiter(courseId, 3);

        List<String> results = race(Collections.nCopies(8, () -> enrollmentService.leaveQueue(waiter, courseId)));

        assertThat(results).containsOnlyOnce("OK").containsOnly("OK", "NoActiveQueueEntryException");
        assertThat(counter(courseId)).isEqualTo(2);
        assertSeatInvariant(courseId);
    }

    @Test
    void expirySweepRacingWithLeaveAndConfirm_releasesSeatOnlyOnce() throws Exception {
        Long courseId = newCourse(3);
        Long waiter = promotedWaiter(courseId, 3);
        expireNow(waiter, courseId);

        List<Runnable> tasks = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            tasks.add(sweeper::sweep);
            tasks.add(() -> enrollmentService.leaveQueue(waiter, courseId));
            tasks.add(() -> enrollmentService.confirmQueue(waiter, courseId));
        }
        race(tasks);

        assertThat(queueStatus(waiter, courseId)).isIn("EXPIRED", "CANCELLED");
        assertThat(counter(courseId)).isEqualTo(2);
        assertSeatInvariant(courseId);
    }

    @Test
    void confirmAfterDeadline_commitsExpiry_andPromotesNextWaiter() {
        Long courseId = newCourse(1);
        Long first = newUser();
        Long enrollmentId = enrollOk(first, courseId);
        Long second = newUser();
        Long third = newUser();
        enrollQueued(second, courseId);
        enrollQueued(third, courseId);
        enrollmentService.cancel(first, enrollmentId);
        expireNow(second, courseId);

        assertThatThrownBy(() -> enrollmentService.confirmQueue(second, courseId))
                .isInstanceOf(QueueConfirmExpiredException.class);

        assertThat(queueStatus(second, courseId)).isEqualTo("EXPIRED");
        assertThat(queueStatus(third, courseId)).isEqualTo("NOTIFIED");
        assertSeatInvariant(courseId);
    }

    @Test
    void concurrentConfirm_createsExactlyOneEnrollment() throws Exception {
        Long courseId = newCourse(1);
        Long waiter = promotedWaiter(courseId, 1);

        List<String> results = race(Collections.nCopies(4, () -> enrollmentService.confirmQueue(waiter, courseId)));

        assertThat(results).containsOnlyOnce("OK").containsOnly("OK", "NoActiveQueueEntryException");
        assertThat(enrolledRows(courseId)).isEqualTo(1);
        assertSeatInvariant(courseId);
    }

    @Test
    void concurrentDuplicateEnroll_createsExactlyOneEnrollment() throws Exception {
        Long courseId = newCourse(10);
        Long userId = newUser();

        List<String> results = race(Collections.nCopies(8, () -> enrollmentService.enroll(userId, courseId)));

        assertThat(results).containsOnlyOnce("OK").containsOnly("OK", "AlreadyEnrolledException");
        assertThat(enrolledRows(courseId)).isEqualTo(1);
        assertSeatInvariant(courseId);
    }

    @Test
    void capacityIncrease_promotesWaitersInOrder_beforeNewcomers() {
        Long courseId = newCourse(1);
        enrollOk(newUser(), courseId);
        Long second = newUser();
        Long third = newUser();
        enrollQueued(second, courseId);
        enrollQueued(third, courseId);

        courseCommandService.update(courseId, null, null, null, null, 2, null, null);

        assertThat(queueStatus(second, courseId)).isEqualTo("NOTIFIED");
        assertThat(queueStatus(third, courseId)).isEqualTo("WAITING");
        enrollQueued(newUser(), courseId);
        assertSeatInvariant(courseId);
    }

    @Test
    void sweeper_promotesWaiter_whenSeatIsVacant() {
        Long courseId = newCourse(1);
        enrollOk(newUser(), courseId);
        Long waiter = newUser();
        enrollQueued(waiter, courseId);
        // 승격 경로를 거치지 않고 빈자리가 생긴 상황(전략 간 경합 등)을 DB 직접 수정으로 재현
        jdbc.update("update courses set capacity = 2 where id = ?", courseId);

        sweeper.sweep();

        assertThat(queueStatus(waiter, courseId)).isEqualTo("NOTIFIED");
        assertSeatInvariant(courseId);
    }

    @Test
    void yourTurnPush_isDeliveredOnlyAfterCommit() throws Exception {
        Long courseId = newCourse(1);
        Long first = newUser();
        Long enrollmentId = enrollOk(first, courseId);
        Long waiter = newUser();
        enrollQueued(waiter, courseId);
        // push를 받은 즉시 다른 DB 커넥션에서 보이는 상태를 기록한다
        List<String> received = recordPushes(courseId, waiter,
                () -> CompletableFuture.supplyAsync(() -> queueStatus(waiter, courseId)).join());

        enrollmentService.cancel(first, enrollmentId);

        assertThat(received).singleElement().asString().contains("YOUR_TURN").endsWith(" NOTIFIED");
    }

    @Test
    void concurrentSignupWithSameEmail_createsOneAccount() throws Exception {
        String key = uniqueKey();
        AtomicInteger sequence = new AtomicInteger();

        List<String> results = race(Collections.nCopies(6, () -> authService.signup(
                key + "@race.test", "password123", "학생", key + "-" + sequence.incrementAndGet())));

        assertThat(results).containsOnlyOnce("OK").containsOnly("OK", "DuplicateEmailException");
    }

    @Test
    void concurrentSignupWithSameStudentNumber_createsOneAccount() throws Exception {
        String key = uniqueKey();
        AtomicInteger sequence = new AtomicInteger();

        List<String> results = race(Collections.nCopies(6, () -> authService.signup(
                key + "-" + sequence.incrementAndGet() + "@race.test", "password123", "학생", key)));

        assertThat(results).containsOnlyOnce("OK").containsOnly("OK", "DuplicateStudentNumberException");
    }

    @Test
    void leavingWhileWaiting_pushesNewPositionToThoseBehind() throws Exception {
        Long courseId = newCourse(1);
        enrollOk(newUser(), courseId);
        Long second = newUser();
        Long third = newUser();
        enrollQueued(second, courseId);
        enrollQueued(third, courseId);
        List<String> received = recordPushes(courseId, third, () -> "");

        enrollmentService.leaveQueue(second, courseId);

        assertThat(received).singleElement().asString().contains("POSITION_UPDATE").contains("\"position\":1");
    }
}
