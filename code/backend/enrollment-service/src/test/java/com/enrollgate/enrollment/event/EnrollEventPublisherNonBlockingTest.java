package com.enrollgate.enrollment.event;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Redis가 연결만 받고 응답하지 않는 장애에서도 신청 요청 스레드가 붙잡히지 않는지 검증한다(실제 Redis 불필요). */
class EnrollEventPublisherNonBlockingTest {

    @Test
    void publish_returnsImmediately_whenRedisDoesNotRespond() throws IOException {
        try (ServerSocket unresponsiveRedis = new ServerSocket(0)) {
            LettuceConnectionFactory factory = new LettuceConnectionFactory(
                    new RedisStandaloneConfiguration("127.0.0.1", unresponsiveRedis.getLocalPort()));
            factory.afterPropertiesSet();
            StringRedisTemplate template = new StringRedisTemplate(factory);
            template.afterPropertiesSet();
            EnrollEventPublisher publisher = new EnrollEventPublisher(template);

            long startedAt = System.nanoTime();
            for (int i = 0; i < 3; i++) {
                publisher.publish(1L, 1L, "Mozilla/5.0", "ENROLLED");
            }

            assertThat(Duration.ofNanos(System.nanoTime() - startedAt)).isLessThan(Duration.ofSeconds(1));
            factory.destroy();
        }
    }
}
