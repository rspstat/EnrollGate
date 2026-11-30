package com.enrollgate.enrollment.service;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 같은 시나리오를 실제 PostgreSQL + Flyway 마이그레이션(운영과 같은 스키마, ddl-auto=validate)에서 실행한다.
 * 데이터를 쓰기 때문에 개발 DB를 실수로 건드리지 않도록 {@code ENROLLGATE_TEST_POSTGRES_URL}을 지정한 경우에만 돈다.
 * 비어 있는 테스트 전용 DB를 지정할 것. CI(.github/workflows/ci.yml)는 서비스 컨테이너로 항상 실행한다.
 */
@EnabledIfEnvironmentVariable(named = "ENROLLGATE_TEST_POSTGRES_URL", matches = ".+")
@SpringBootTest(properties = "queue.expiry-sweep-interval-ms=3600000")
class PostgresEnrollmentRaceTest extends EnrollmentRaceScenarios {

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("ENROLLGATE_TEST_POSTGRES_URL"));
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.datasource.username",
                () -> System.getenv().getOrDefault("ENROLLGATE_TEST_POSTGRES_USER", "enrollgate"));
        registry.add("spring.datasource.password",
                () -> System.getenv().getOrDefault("ENROLLGATE_TEST_POSTGRES_PASSWORD", "enrollgate"));
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }
}
