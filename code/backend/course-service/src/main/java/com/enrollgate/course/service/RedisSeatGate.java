package com.enrollgate.course.service;

import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Redis의 과목별 신청 인원 카운터를 {@code EVAL}(Lua script)로 원자적으로 조작한다.
 * 정원 동시성 제어 용도로 Redis에 접근하는 유일한 지점이다 — redis-atomic 전략이
 * 비활성화된 기본 설정(pessimistic-lock)에서는 이 빈 자체가 생성되지 않는다.
 */
@Component
@ConditionalOnProperty(name = "enrollment.concurrency-strategy", havingValue = "redis-atomic")
public class RedisSeatGate {

    private static final String KEY_PREFIX = "enrollgate:course:";
    private static final String KEY_SUFFIX = ":enrolled-count";

    private final StringRedisTemplate redisTemplate;
    private final RedisScript<Long> reserveScript;
    private final RedisScript<Long> releaseScript;
    private final RedisScript<Long> occupyScript;

    public RedisSeatGate(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
        this.reserveScript = script("scripts/reserve_seat.lua");
        this.releaseScript = script("scripts/release_seat.lua");
        this.occupyScript = script("scripts/occupy_seat.lua");
    }

    /**
     * 정원 한 자리를 원자적으로 예약한다. 카운터가 아직 없으면(신규 과목) currentDbCount로 시딩한 뒤 한 번 재시도한다.
     */
    public boolean tryReserve(Long courseId, int capacity, int currentDbCount) {
        Long result = reserve(courseId, capacity);
        if (result != null && result == -1L) {
            redisTemplate.opsForValue().setIfAbsent(countKey(courseId), String.valueOf(currentDbCount));
            result = reserve(courseId, capacity);
        }
        return result != null && result == 1L;
    }

    /** 한 자리를 반납한다. 카운터가 없거나 0이면 아무것도 하지 않는다. */
    public void release(Long courseId) {
        redisTemplate.execute(releaseScript, List.of(countKey(courseId)));
    }

    /** 정원 확인이 이미 DB에서 끝난 점유(대기자 승격)를 카운터에 반영한다. 카운터가 없으면 아무것도 하지 않는다. */
    public void occupy(Long courseId) {
        redisTemplate.execute(occupyScript, List.of(countKey(courseId)));
    }

    /** 카운터를 버린다. 다음 예약 때 DB 값으로 다시 시딩된다. */
    public void reset(Long courseId) {
        redisTemplate.delete(countKey(courseId));
    }

    private Long reserve(Long courseId, int capacity) {
        return redisTemplate.execute(reserveScript, List.of(countKey(courseId)), String.valueOf(capacity));
    }

    private static RedisScript<Long> script(String path) {
        return RedisScript.of(new ClassPathResource(path), Long.class);
    }

    private static String countKey(Long courseId) {
        return KEY_PREFIX + courseId + KEY_SUFFIX;
    }
}
