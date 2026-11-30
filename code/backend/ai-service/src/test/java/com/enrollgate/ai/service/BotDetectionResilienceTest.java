package com.enrollgate.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.enrollgate.ai.repository.BotDetectionLogRepository;
import com.enrollgate.ai.service.BotDetectionScorer.BotRequestFeatures;
import com.enrollgate.ai.service.BotDetectionScorer.ScoringResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

/** 봇 탐지의 외부 의존성(Python 서비스, Redis)이 늦거나 나중에 살아나는 상황을 검증한다. */
class BotDetectionResilienceTest {

    @Test
    void pythonScorerThatNeverResponds_fallsBackToHeuristic() throws IOException {
        try (ServerSocket unresponsivePython = new ServerSocket(0)) {
            PythonModelBotDetectionScorer scorer = new PythonModelBotDetectionScorer(
                    new RestTemplateBuilder(), "http://127.0.0.1:" + unresponsivePython.getLocalPort() + "/score");

            ScoringResult result = assertTimeoutPreemptively(Duration.ofSeconds(8),
                    () -> scorer.score(new BotRequestFeatures(1L, 100L, 0.1, 10, true, "ENROLLED")));

            assertThat(result.actionTaken()).isEqualTo("FLAGGED");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void consumerGroup_isCreatedAgain_afterRedisWasUnavailable() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
        doReturn(streamOps).when(redisTemplate).opsForStream();
        when(streamOps.createGroup(anyString(), any(ReadOffset.class), anyString()))
                .thenThrow(new IllegalStateException("Redis 연결 실패"))
                .thenReturn("OK");
        when(streamOps.read(any(Consumer.class), any(StreamReadOptions.class), any(StreamOffset.class)))
                .thenThrow(new IllegalStateException("NOGROUP"))
                .thenReturn(List.of());
        EnrollEventConsumer consumer = new EnrollEventConsumer(
                redisTemplate, mock(BotDetectionScorer.class), mock(BotDetectionLogRepository.class), new ObjectMapper());

        consumer.poll(); // Redis 다운: 그룹 생성도 읽기도 실패
        consumer.poll(); // 복구: 그룹을 다시 만들고 읽기 성공
        consumer.poll(); // 정상 상태: 더 만들지 않음

        verify(streamOps, times(2)).createGroup(anyString(), any(ReadOffset.class), anyString());
    }
}
