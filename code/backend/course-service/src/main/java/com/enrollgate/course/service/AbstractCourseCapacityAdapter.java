package com.enrollgate.course.service;

import com.enrollgate.common.contract.CourseCapacityPort;
import com.enrollgate.course.domain.Course;
import com.enrollgate.course.repository.CourseRepository;
import java.util.function.Supplier;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 두 동시성 전략이 공유하는 부분. 좌석을 반납하거나 대기자에게 넘기는 경로는 전략과 무관하게 course row 비관적
 * 락으로 직렬화한다. 전략마다 다른 것은 신청 예약({@link #attemptReservation})과, DB 카운터가 바뀔 때
 * 함께 맞춰야 하는 외부 상태({@link #onSeatReleased}, {@link #onSeatTaken})뿐이다.
 */
public abstract class AbstractCourseCapacityAdapter implements CourseCapacityPort {

    protected final CourseRepository courseRepository;

    protected AbstractCourseCapacityAdapter(CourseRepository courseRepository) {
        this.courseRepository = courseRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public CourseSnapshot getSnapshot(Long courseId) {
        return toSnapshot(find(courseId));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockCourse(Long courseId) {
        findForUpdate(courseId);
    }

    @Override
    @Transactional
    public void releaseSeatOrElse(Long courseId, Supplier<Boolean> promotionAttempt) {
        Course course = findForUpdate(courseId);
        boolean promoted = promotionAttempt.get();
        if (!promoted) {
            course.decreaseEnrolledCount();
            onSeatReleased(courseId);
        }
    }

    @Override
    @Transactional
    public void fillVacantSeats(Long courseId, Supplier<Boolean> promotionAttempt) {
        Course course = findForUpdate(courseId);
        while (course.remainingSeats() > 0 && promotionAttempt.get()) {
            course.increaseEnrolledCount();
            onSeatTaken(courseId);
        }
    }

    /** DB 카운터를 1 줄인 직후(아직 커밋 전) 호출된다. */
    protected void onSeatReleased(Long courseId) {
    }

    /** 대기자 승격으로 DB 카운터를 1 늘린 직후(아직 커밋 전) 호출된다. */
    protected void onSeatTaken(Long courseId) {
    }

    protected Course find(Long courseId) {
        return courseRepository.findById(courseId)
                .orElseThrow(() -> new CourseNotFoundException(courseId));
    }

    protected Course findForUpdate(Long courseId) {
        return courseRepository.findByIdForUpdate(courseId)
                .orElseThrow(() -> new CourseNotFoundException(courseId));
    }

    protected static CourseSnapshot toSnapshot(Course course) {
        return new CourseSnapshot(course.getId(), course.getCourseCode(), course.getName(), course.getCapacity(),
                course.getCurrentEnrolledCount(), course.getEnrollmentStartAt(), course.getEnrollmentEndAt());
    }
}
