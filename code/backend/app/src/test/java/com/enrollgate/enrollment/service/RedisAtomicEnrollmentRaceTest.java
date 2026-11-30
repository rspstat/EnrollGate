package com.enrollgate.enrollment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 같은 시나리오를 {@code redis-atomic} 전략으로 실행하고, Redis 카운터와 DB의 정합성 시나리오를 추가로 검증한다.
 * localhost:6379에 테스트용 Redis가 있고 {@code ENROLLGATE_TEST_REDIS=true}일 때만 돈다(CI는 항상 실행).
 */
@EnabledIfEnvironmentVariable(named = "ENROLLGATE_TEST_REDIS", matches = "true")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:enrollgate-race-redis;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "queue.expiry-sweep-interval-ms=3600000",
        "enrollment.concurrency-strategy=redis-atomic"
})
class RedisAtomicEnrollmentRaceTest extends EnrollmentRaceScenarios {

    @Autowired
    private StringRedisTemplate redisTemplate;

    private static String countKey(Long courseId) {
        return "enrollgate:course:" + courseId + ":enrolled-count";
    }

    @Override
    protected void onCourseCreated(Long courseId) {
        // 인메모리 DB의 과목 ID는 실행마다 다시 1부터라, 이전 실행이 남긴 카운터를 지운다
        redisTemplate.delete(countKey(courseId));
    }

    @Test
    void redisCounterLowerThanDb_neverOversells() {
        Long courseId = newCourse(1);
        enrollOk(newUser(), courseId);
        redisTemplate.opsForValue().set(countKey(courseId), "0");

        enrollQueued(newUser(), courseId);

        assertSeatInvariant(courseId);
    }

    @Test
    void rejectedRequest_givesRedisSeatBack() {
        Long courseId = newCourse(1, LocalDateTime.now().plusHours(1));

        assertThatThrownBy(() -> enrollmentService.enroll(newUser(), courseId))
                .isInstanceOf(EnrollmentPeriodClosedException.class);

        assertThat(redisTemplate.opsForValue().get(countKey(courseId))).isEqualTo("0");
    }
}
