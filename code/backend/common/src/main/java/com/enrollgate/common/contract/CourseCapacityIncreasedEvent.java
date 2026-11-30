package com.enrollgate.common.contract;

/**
 * 관리자가 과목 정원을 늘렸을 때 course-service가 발행하는 이벤트. enrollment-service가 같은 트랜잭션 안에서
 * 동기적으로 받아 대기자를 먼저 승격한다 — course row 잠금이 풀리기 전에 처리해야 나중에 온 신청자가
 * 새로 생긴 자리를 가로채지 못한다.
 */
public record CourseCapacityIncreasedEvent(Long courseId) {
}
