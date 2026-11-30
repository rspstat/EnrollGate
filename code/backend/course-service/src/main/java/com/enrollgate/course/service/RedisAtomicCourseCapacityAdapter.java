package com.enrollgate.course.service;

import com.enrollgate.course.domain.Course;
import com.enrollgate.course.repository.CourseRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 2단계 성능 개선안: 과목 행을 미리 잠그지 않고 Redis EVAL(Lua script)로 "잔여 정원 확인 + 증가"를 원자적으로
 * 처리한 뒤 DB에는 단일 조건부 UPDATE(선행 SELECT FOR UPDATE 없음)로 반영한다.
 *
 * <p>Redis 카운터는 빠른 1차 관문이고 최종 기준은 DB다. 두 값을 다음 원칙으로 맞춘다.
 * <ul>
 *   <li>DB UPDATE는 {@code current_enrolled_count < capacity} 조건을 함께 건다 — Redis가 어떤 이유로든 DB보다
 *       낮게 어긋나도 정원 초과 판매는 발생하지 않는다.</li>
 *   <li>예약한 트랜잭션이 롤백되면 Redis 자리도 돌려준다.</li>
 *   <li>취소/만료로 좌석이 비면 커밋이 확정된 뒤 Redis 카운터도 줄인다(커밋 전에 줄이면 롤백 시 낮게 어긋난다).</li>
 * </ul>
 * Redis 갱신이 실패해 카운터가 높게 남는 경우에는 대기열 스윕({@code QueueExpirySweeper})이 DB 기준으로
 * 빈자리를 대기자에게 채운다.
 */
@Service
@ConditionalOnProperty(name = "enrollment.concurrency-strategy", havingValue = "redis-atomic")
public class RedisAtomicCourseCapacityAdapter extends AbstractCourseCapacityAdapter {

    private static final Logger log = LoggerFactory.getLogger(RedisAtomicCourseCapacityAdapter.class);

    private final RedisSeatGate redisSeatGate;

    public RedisAtomicCourseCapacityAdapter(CourseRepository courseRepository, RedisSeatGate redisSeatGate) {
        super(courseRepository);
        this.redisSeatGate = redisSeatGate;
    }

    @Override
    @Transactional
    public ReservationAttempt attemptReservation(Long courseId) {
        Course course = find(courseId);
        CourseSnapshot snapshot = toSnapshot(course);
        boolean reserved = redisSeatGate.tryReserve(courseId, course.getCapacity(), course.getCurrentEnrolledCount())
                && claimInDatabase(courseId);
        return new ReservationAttempt(snapshot, reserved);
    }

    private boolean claimInDatabase(Long courseId) {
        int updated;
        try {
            updated = courseRepository.incrementEnrolledCountIfAvailable(courseId);
        } catch (RuntimeException ex) {
            releaseRedisSeat(courseId);
            throw ex;
        }
        if (updated == 0) {
            // Redis 카운터가 DB와 어긋난 상태. 거절하고, 다음 요청에서 DB 값으로 다시 시딩되도록 지운다.
            redisSeatGate.reset(courseId);
            return false;
        }
        releaseRedisSeatIfRolledBack(courseId);
        return true;
    }

    @Override
    protected void onSeatReleased(Long courseId) {
        runAfterCommit(() -> releaseRedisSeat(courseId));
    }

    @Override
    protected void onSeatTaken(Long courseId) {
        try {
            redisSeatGate.occupy(courseId);
        } catch (RuntimeException ex) {
            // 낮게 어긋나는 방향이라 DB의 조건부 UPDATE가 막아 준다
            log.warn("Redis 좌석 점유 반영 실패: courseId={}, cause={}", courseId, ex.getMessage());
            return;
        }
        releaseRedisSeatIfRolledBack(courseId);
    }

    private void releaseRedisSeat(Long courseId) {
        try {
            redisSeatGate.release(courseId);
        } catch (RuntimeException ex) {
            log.warn("Redis 좌석 반납 실패(카운터가 DB보다 높게 남음): courseId={}, cause={}", courseId, ex.getMessage());
        }
    }

    private void releaseRedisSeatIfRolledBack(Long courseId) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    releaseRedisSeat(courseId);
                }
            }
        });
    }

    private void runAfterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }
}
