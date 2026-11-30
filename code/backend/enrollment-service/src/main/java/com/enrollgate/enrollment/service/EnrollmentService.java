package com.enrollgate.enrollment.service;

import com.enrollgate.common.contract.CourseCapacityPort;
import com.enrollgate.common.contract.CourseCapacityPort.CourseSnapshot;
import com.enrollgate.enrollment.domain.Enrollment;
import com.enrollgate.enrollment.domain.EnrollmentStatus;
import com.enrollgate.enrollment.queue.domain.WaitingQueueEntry;
import com.enrollgate.enrollment.queue.domain.WaitingQueueStatus;
import com.enrollgate.enrollment.queue.service.NoActiveQueueEntryException;
import com.enrollgate.enrollment.queue.service.QueueConfirmExpiredException;
import com.enrollgate.enrollment.queue.service.QueueService;
import com.enrollgate.enrollment.queue.websocket.QueueNotificationService;
import com.enrollgate.enrollment.repository.EnrollmentRepository;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 신청/취소/대기열(confirm, leave, status, 만료 스윕)을 아우르는 오케스트레이터. 정원 카운터를 건드리는 모든 경로는
 * {@link CourseCapacityPort}를 통해서만 이뤄진다 — 이 서비스는 Course 엔티티/리포지토리를 전혀 알지 못한다
 * (3단계 MSA 분리 경계). 실제 락 방식(비관적 락 vs Redis 원자 연산)은 course-service의 포트 구현이 결정한다.
 *
 * <p>이미 있는 신청·대기 항목의 상태를 바꾸는 메서드는 모두 <b>과목 잠금 → 항목 조회 → 상태 확인</b> 순서를 따른다
 * ({@link CourseCapacityPort}의 잠금 규칙). 같은 좌석이 두 번 반납되는 것을 막는 지점이다.
 */
@Service
@RequiredArgsConstructor
public class EnrollmentService {

    private final EnrollmentRepository enrollmentRepository;
    private final QueueService queueService;
    private final CourseCapacityPort courseCapacityPort;
    private final QueueNotificationService queueNotificationService;

    @Value("${queue.confirm-window-seconds:60}")
    private long confirmWindowSeconds;

    @Transactional
    public EnrollmentOutcome enroll(Long userId, Long courseId) {
        // 재신청 미허용 정책(enrollments 테이블 유니크 제약과 일치): 과거 취소 이력이 있어도 재신청 불가.
        // Course 조회가 필요 없는 확인이라 락 획득 전에 먼저 걸러낸다.
        if (enrollmentRepository.existsByUserIdAndCourseId(userId, courseId)) {
            throw new AlreadyEnrolledException(userId, courseId);
        }

        // 정원 확인과 예약을 한 번의 잠금 아래 원자적으로 처리한다. getSnapshot()을 따로 먼저 호출하지 않는 이유는
        // CourseCapacityPort 문서 참고 — 같은 트랜잭션에서 잠금 없이 읽은 뒤 잠금으로 다시 읽으면 Hibernate
        // 1차 캐시 때문에 실제 DB 락으로 이어지지 않을 수 있다.
        CourseCapacityPort.ReservationAttempt attempt = courseCapacityPort.attemptReservation(courseId);
        CourseSnapshot snapshot = attempt.snapshot();

        LocalDateTime now = LocalDateTime.now();
        if (now.isBefore(snapshot.enrollmentStartAt()) || now.isAfter(snapshot.enrollmentEndAt())) {
            // 롤백되면서 위의 예약도 함께 취소된다
            throw new EnrollmentPeriodClosedException(courseId);
        }

        if (!attempt.reserved()) {
            return queueService.enterQueue(userId, courseId);
        }

        try {
            Enrollment enrollment = enrollmentRepository.save(
                    Enrollment.builder().userId(userId).courseId(courseId).build());
            return new EnrollmentOutcome.Enrolled(enrollment.getId(), enrollment.getEnrolledAt());
        } catch (DataIntegrityViolationException ex) {
            // 동시 중복 신청이 유니크 제약에 걸린 경우. 예약은 롤백으로 취소된다. 제약 위반 뒤의 PostgreSQL
            // 트랜잭션은 추가 쿼리를 거부하므로 여기서 DB를 더 건드리지 않는다.
            throw new AlreadyEnrolledException(userId, courseId);
        }
    }

    @Transactional
    public void cancel(Long userId, Long enrollmentId) {
        // 소유자 확인을 겸해 과목 ID만 먼저 읽는다. 엔티티를 잠금 전에 읽으면 1차 캐시에 남아, 잠금을 기다리는 동안
        // 다른 트랜잭션이 취소한 것을 보지 못한다. 존재 여부를 노출하지 않기 위해 소유자가 아닐 때도 404다.
        Long courseId = enrollmentRepository.findCourseIdByIdAndUserId(enrollmentId, userId)
                .orElseThrow(() -> new EnrollmentNotFoundException(enrollmentId));
        courseCapacityPort.lockCourse(courseId);

        Enrollment enrollment = enrollmentRepository.findById(enrollmentId)
                .orElseThrow(() -> new EnrollmentNotFoundException(enrollmentId));
        if (enrollment.getStatus() == EnrollmentStatus.CANCELLED) {
            throw new EnrollmentAlreadyCancelledException(enrollmentId);
        }

        enrollment.cancel();
        releaseSeatOrPromote(courseId);
    }

    @Transactional(readOnly = true)
    public List<EnrollmentSummary> listMine(Long userId) {
        return enrollmentRepository.findAllByUserIdOrderByEnrolledAtDesc(userId).stream()
                .map(enrollment -> {
                    CourseSnapshot snapshot = safeSnapshot(enrollment.getCourseId());
                    String courseCode = snapshot != null ? snapshot.courseCode() : null;
                    String courseName = snapshot != null ? snapshot.name() : null;
                    return EnrollmentSummary.of(enrollment, courseCode, courseName);
                })
                .toList();
    }

    /**
     * 만료나 중복 신청으로 거절할 때도 대기 항목 정리와 좌석 반납은 커밋해야 한다 — 거절 예외로 롤백하면 항목이
     * 확정 대기 상태로 남고 다음 순번 승격도 취소된다.
     */
    @Transactional(noRollbackFor = {QueueConfirmExpiredException.class, AlreadyEnrolledException.class})
    public EnrollmentOutcome.Enrolled confirmQueue(Long userId, Long courseId) {
        courseCapacityPort.lockCourse(courseId);
        WaitingQueueEntry entry = queueService.findNotified(userId, courseId)
                .orElseThrow(() -> new NoActiveQueueEntryException(userId, courseId));

        if (entry.isExpired(LocalDateTime.now())) {
            expireAndReleaseSeat(entry);
            throw new QueueConfirmExpiredException(courseId);
        }

        if (enrollmentRepository.existsByUserIdAndCourseId(userId, courseId)) {
            // 이미 신청 이력이 있는데 남아 있던 대기 항목: 잡아 둔 좌석을 돌려주고 닫는다
            entry.cancel();
            releaseSeatOrPromote(courseId);
            throw new AlreadyEnrolledException(userId, courseId);
        }

        entry.confirm();
        Enrollment enrollment = enrollmentRepository.save(
                Enrollment.builder().userId(userId).courseId(courseId).build());
        return new EnrollmentOutcome.Enrolled(enrollment.getId(), enrollment.getEnrolledAt());
    }

    @Transactional
    public void leaveQueue(Long userId, Long courseId) {
        courseCapacityPort.lockCourse(courseId);
        WaitingQueueEntry entry = queueService.findActive(userId, courseId)
                .orElseThrow(() -> new NoActiveQueueEntryException(userId, courseId));

        boolean wasNotified = entry.getStatus() == WaitingQueueStatus.NOTIFIED;
        entry.cancel();
        if (wasNotified) {
            releaseSeatOrPromote(courseId);
        } else {
            broadcastPositionUpdates(courseId);
        }
    }

    @Transactional(readOnly = true)
    public QueueStatusResult queueStatus(Long userId, Long courseId) {
        WaitingQueueEntry entry = queueService.findActive(userId, courseId)
                .orElseThrow(() -> new NoActiveQueueEntryException(userId, courseId));

        if (entry.isExpired(LocalDateTime.now())) {
            // 실제 만료 처리(EXPIRED 전이 + 다음 순번 승격)는 QueueExpirySweeper가 담당한다.
            throw new NoActiveQueueEntryException(userId, courseId);
        }

        if (entry.getStatus() == WaitingQueueStatus.WAITING) {
            long position = queueService.position(entry);
            return QueueStatusResult.waiting(position, position * QueueService.ESTIMATED_SECONDS_PER_QUEUE_SLOT);
        }
        return QueueStatusResult.notified(entry.getExpiresAt());
    }

    /** 확정 시한이 지난 대기 항목(스윕 대상). */
    @Transactional(readOnly = true)
    public List<WaitingQueueEntry> findOverdueQueueEntries() {
        return queueService.findExpiredNotified(LocalDateTime.now());
    }

    @Transactional
    public void expireQueueEntry(Long entryId, Long courseId) {
        courseCapacityPort.lockCourse(courseId);
        // 잠금을 기다리는 동안 확정·이탈됐을 수 있으므로 잠근 뒤에 다시 읽어 판단한다
        queueService.findById(entryId)
                .filter(entry -> entry.isExpired(LocalDateTime.now()))
                .ifPresent(this::expireAndReleaseSeat);
    }

    /** 대기자가 있는데 빈자리도 있는 과목. 정상 흐름에서는 곧바로 승격되므로 생기지 않으며, 생기면 스윕이 보정한다. */
    @Transactional(readOnly = true)
    public List<Long> findCoursesWithVacancyAndWaiters() {
        return queueService.findCourseIdsWithWaitingEntries().stream()
                .filter(courseId -> courseCapacityPort.getSnapshot(courseId).remainingSeats() > 0)
                .toList();
    }

    /** 빈자리만큼 대기자를 앞에서부터 승격한다. 정원 증가 시에는 관리자 수정 트랜잭션에 참여한다. */
    @Transactional
    public void promoteWaitersIntoVacantSeats(Long courseId) {
        courseCapacityPort.fillVacantSeats(courseId, () -> promoteNextWaiter(courseId));
        broadcastPositionUpdates(courseId);
    }

    private void expireAndReleaseSeat(WaitingQueueEntry entry) {
        entry.expire();
        queueNotificationService.notifyExpired(entry.getCourseId(), entry.getUserId());
        releaseSeatOrPromote(entry.getCourseId());
    }

    private void releaseSeatOrPromote(Long courseId) {
        courseCapacityPort.releaseSeatOrElse(courseId, () -> promoteNextWaiter(courseId));
        broadcastPositionUpdates(courseId);
    }

    private boolean promoteNextWaiter(Long courseId) {
        Optional<WaitingQueueEntry> promoted =
                queueService.promoteNext(courseId, Duration.ofSeconds(confirmWindowSeconds));
        promoted.ifPresent(entry ->
                queueNotificationService.notifyYourTurn(courseId, entry.getUserId(), entry.getExpiresAt()));
        return promoted.isPresent();
    }

    /** 승격/이탈로 대기 순번이 당겨진 나머지 대기자들에게 갱신된 순번을 push한다. */
    private void broadcastPositionUpdates(Long courseId) {
        List<WaitingQueueEntry> waiting = queueService.findWaitingEntriesInOrder(courseId);
        for (int index = 0; index < waiting.size(); index++) {
            long position = index + 1L;
            queueNotificationService.notifyPositionUpdate(courseId, waiting.get(index).getUserId(), position,
                    position * QueueService.ESTIMATED_SECONDS_PER_QUEUE_SLOT);
        }
    }

    private CourseSnapshot safeSnapshot(Long courseId) {
        try {
            return courseCapacityPort.getSnapshot(courseId);
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
