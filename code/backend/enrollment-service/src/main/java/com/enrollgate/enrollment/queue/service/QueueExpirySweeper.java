package com.enrollgate.enrollment.queue.service;

import com.enrollgate.enrollment.queue.domain.WaitingQueueEntry;
import com.enrollgate.enrollment.service.EnrollmentService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 확정 대기 시간(queue.confirm-window-seconds) 내에 확정되지 않은 NOTIFIED 항목을 주기적으로 만료 처리하고
 * 다음 대기자에게 순번을 넘긴다. 1단계(DB 폴링 수준) 대기열에서 만료 트리거 방식으로 스케줄러를 채택했다
 * (아키텍처 문서 Open Question: 스케줄러 vs 이벤트 기반 → 스케줄러로 결정).
 *
 * <p>빈자리가 있는데 대기자가 남은 과목(Redis 전략에서 대기열 진입과 취소가 겹치는 경우 등)도 함께 보정한다.
 * 항목·과목마다 별도 트랜잭션으로 처리해 과목 잠금을 짧게 잡고, 하나가 실패해도 나머지는 계속 처리한다.
 */
@Component
@RequiredArgsConstructor
public class QueueExpirySweeper {

    private static final Logger log = LoggerFactory.getLogger(QueueExpirySweeper.class);

    private final EnrollmentService enrollmentService;

    @Scheduled(fixedDelayString = "${queue.expiry-sweep-interval-ms:5000}")
    public void sweep() {
        for (WaitingQueueEntry entry : enrollmentService.findOverdueQueueEntries()) {
            try {
                enrollmentService.expireQueueEntry(entry.getId(), entry.getCourseId());
            } catch (RuntimeException ex) {
                log.warn("대기열 만료 처리 실패(다음 주기에 재시도): entryId={}", entry.getId(), ex);
            }
        }
        for (Long courseId : enrollmentService.findCoursesWithVacancyAndWaiters()) {
            try {
                enrollmentService.promoteWaitersIntoVacantSeats(courseId);
            } catch (RuntimeException ex) {
                log.warn("빈자리 승격 실패(다음 주기에 재시도): courseId={}", courseId, ex);
            }
        }
    }
}
