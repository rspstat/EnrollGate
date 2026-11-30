package com.enrollgate.course.service;

import com.enrollgate.course.domain.Course;
import com.enrollgate.course.repository.CourseRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 1단계 베이스라인: JPA {@code @Lock(PESSIMISTIC_WRITE)} → SELECT ... FOR UPDATE로 과목 행을 잠근 뒤
 * 정원 확인과 카운터 증가를 원자적으로 처리한다.
 */
@Service
@ConditionalOnProperty(name = "enrollment.concurrency-strategy", havingValue = "pessimistic-lock", matchIfMissing = true)
public class PessimisticLockCourseCapacityAdapter extends AbstractCourseCapacityAdapter {

    public PessimisticLockCourseCapacityAdapter(CourseRepository courseRepository) {
        super(courseRepository);
    }

    @Override
    @Transactional
    public ReservationAttempt attemptReservation(Long courseId) {
        Course course = findForUpdate(courseId);
        CourseSnapshot snapshot = toSnapshot(course);
        if (course.remainingSeats() <= 0) {
            return new ReservationAttempt(snapshot, false);
        }
        course.increaseEnrolledCount();
        return new ReservationAttempt(snapshot, true);
    }
}
