package com.enrollgate.enrollment.service;

import org.springframework.boot.test.context.SpringBootTest;

/**
 * H2에서 도는 기본 실행. 다른 테스트 컨텍스트의 만료 스케줄러가 끼어들지 않도록 전용 인메모리 DB를 쓰고,
 * 스케줄러 주기는 사실상 꺼 둔다(필요한 시나리오에서만 직접 호출).
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:enrollgate-race;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "queue.expiry-sweep-interval-ms=3600000"
})
class EnrollmentRaceTest extends EnrollmentRaceScenarios {
}
