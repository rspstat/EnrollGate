package com.enrollgate.enrollment.queue.service;

import com.enrollgate.common.contract.CourseCapacityIncreasedEvent;
import com.enrollgate.enrollment.service.EnrollmentService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** 정원이 늘면 같은 트랜잭션(과목 잠금 유지) 안에서 대기자를 먼저 승격한다. */
@Component
@RequiredArgsConstructor
public class CourseCapacityIncreasedListener {

    private final EnrollmentService enrollmentService;

    @EventListener
    public void onCapacityIncreased(CourseCapacityIncreasedEvent event) {
        enrollmentService.promoteWaitersIntoVacantSeats(event.courseId());
    }
}
