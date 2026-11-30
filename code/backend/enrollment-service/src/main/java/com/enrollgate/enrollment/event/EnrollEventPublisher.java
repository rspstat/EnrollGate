package com.enrollgate.enrollment.event;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 신청 시도마다(성공/대기열/거부 모두) 요청 특징을 Redis Stream으로 발행해 AI Service(ai-service 모듈)가
 * 비동기로 봇/매크로 의심 점수를 매기도록 한다. Architecture 문서: "Enrollment → AI Service: 비동기(메시지 큐)".
 * Kafka 대신 Redis Streams로 간소화했다(PRD/Architecture Open Question 결정).
 *
 * <p>봇 탐지 파이프라인 장애가 신청 처리를 막거나 늦추면 안 된다(PRD 6.4). 그래서 Redis 호출은 요청 스레드가 아닌
 * 전용 스레드에서 하고, 예외는 밖으로 던지지 않는다. Redis가 오래 응답하지 않아 대기 이벤트가 한도를 넘으면
 * 새 이벤트를 버린다. 전용 스레드가 하나라 발행 순서는 접수 순서와 같다.
 */
@Component
public class EnrollEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(EnrollEventPublisher.class);
    private static final String STREAM_KEY = "enrollgate:enroll-events";
    private static final int MAX_PENDING_EVENTS = 10_000;
    private static final List<String> SUSPICIOUS_UA_MARKERS =
            List.of("bot", "curl", "python-requests", "scrapy", "wget", "httpclient", "okhttp", "java/");

    private final StringRedisTemplate redisTemplate;
    private final Executor executor;

    @Autowired
    public EnrollEventPublisher(StringRedisTemplate redisTemplate) {
        this(redisTemplate, newPublishExecutor());
    }

    EnrollEventPublisher(StringRedisTemplate redisTemplate, Executor executor) {
        this.redisTemplate = redisTemplate;
        this.executor = executor;
    }

    public void publish(Long userId, Long courseId, String userAgent, String outcome) {
        // 요청 간격은 발행 시점이 아니라 요청이 들어온 시점 기준이어야 한다
        long requestedAtMillis = System.currentTimeMillis();
        try {
            executor.execute(() -> send(userId, courseId, userAgent, outcome, requestedAtMillis));
        } catch (RejectedExecutionException ex) {
            log.warn("봇 탐지 이벤트 버림(발행 대기 한도 초과): userId={}, courseId={}", userId, courseId);
        }
    }

    @PreDestroy
    void shutdown() {
        if (executor instanceof ExecutorService service) {
            service.shutdown();
        }
    }

    private void send(Long userId, Long courseId, String userAgent, String outcome, long requestedAtMillis) {
        try {
            Long intervalMillis = computeIntervalMillis(userId, requestedAtMillis);
            int repeatedCount = incrementAndGetRepeatedCount(userId, courseId);
            boolean uaSuspicious = isUserAgentSuspicious(userAgent);

            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("userId", String.valueOf(userId));
            fields.put("courseId", String.valueOf(courseId));
            fields.put("outcome", outcome == null ? "UNKNOWN" : outcome);
            fields.put("intervalSeconds", intervalMillis == null ? "" : String.valueOf(intervalMillis / 1000.0));
            fields.put("repeatedCount1Min", String.valueOf(repeatedCount));
            fields.put("userAgentSuspicious", String.valueOf(uaSuspicious));
            fields.put("timestamp", String.valueOf(requestedAtMillis));

            redisTemplate.opsForStream().add(STREAM_KEY, fields);
        } catch (Exception ex) {
            log.warn("봇 탐지 이벤트 발행 실패(신청 처리에는 영향 없음): userId={}, courseId={}, cause={}",
                    userId, courseId, ex.getMessage());
        }
    }

    private Long computeIntervalMillis(Long userId, long nowMillis) {
        String key = "enrollgate:bot-detect:last-request:" + userId;
        String previous = redisTemplate.opsForValue().getAndSet(key, String.valueOf(nowMillis));
        redisTemplate.expire(key, Duration.ofMinutes(10));
        return previous == null ? null : nowMillis - Long.parseLong(previous);
    }

    private int incrementAndGetRepeatedCount(Long userId, Long courseId) {
        String key = "enrollgate:bot-detect:req-count:" + userId + ":" + courseId;
        Long count = redisTemplate.opsForValue().increment(key);
        redisTemplate.expire(key, Duration.ofMinutes(1));
        return count == null ? 1 : count.intValue();
    }

    private boolean isUserAgentSuspicious(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) {
            return true;
        }
        String lower = userAgent.toLowerCase(Locale.ROOT);
        return SUSPICIOUS_UA_MARKERS.stream().anyMatch(lower::contains);
    }

    private static ExecutorService newPublishExecutor() {
        return new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(MAX_PENDING_EVENTS),
                task -> {
                    Thread thread = new Thread(task, "enroll-event-publisher");
                    thread.setDaemon(true);
                    return thread;
                });
    }
}
