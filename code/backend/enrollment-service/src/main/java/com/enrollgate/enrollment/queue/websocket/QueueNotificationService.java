package com.enrollgate.enrollment.queue.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.socket.TextMessage;

/**
 * ERD-API-Spec 3.4의 WebSocket 메시지 포맷(POSITION_UPDATE / YOUR_TURN / EXPIRED)으로 push한다.
 * 연결이 없거나 끊긴 사용자는 조용히 무시한다 — 폴링 API(GET /queue/status)가 항상 폴백으로 존재하므로
 * WebSocket push 실패가 기능 자체를 막지는 않는다(best-effort).
 *
 * <p>트랜잭션 안에서 호출되면 <b>커밋된 뒤에</b> 보낸다. 커밋 전에 보내면 알림을 받자마자 확정을 요청한 사용자가
 * 아직 이전 상태를 보게 되고, 롤백되는 경우에는 일어나지 않은 일을 알리게 된다. 덕분에 느린 클라이언트로의 전송이
 * 과목 잠금을 붙잡지도 않는다.
 */
@Component
@RequiredArgsConstructor
public class QueueNotificationService {

    private static final Logger log = LoggerFactory.getLogger(QueueNotificationService.class);

    private final QueueSessionRegistry sessionRegistry;
    private final ObjectMapper objectMapper;

    public void notifyPositionUpdate(Long courseId, Long userId, long position, long estimatedWaitSeconds) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("type", "POSITION_UPDATE");
        message.put("position", position);
        message.put("estimatedWaitSeconds", estimatedWaitSeconds);
        send(courseId, userId, message);
    }

    public void notifyYourTurn(Long courseId, Long userId, LocalDateTime confirmDeadline) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("type", "YOUR_TURN");
        message.put("confirmDeadline", confirmDeadline);
        message.put("confirmUrl", "/api/v1/courses/" + courseId + "/queue/confirm");
        send(courseId, userId, message);
    }

    public void notifyExpired(Long courseId, Long userId) {
        send(courseId, userId, Map.of("type", "EXPIRED"));
    }

    private void send(Long courseId, Long userId, Object payload) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            deliver(courseId, userId, payload);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deliver(courseId, userId, payload);
            }
        });
    }

    private void deliver(Long courseId, Long userId, Object payload) {
        sessionRegistry.find(courseId, userId).ifPresent(session -> {
            try {
                if (session.isOpen()) {
                    session.sendMessage(new TextMessage(objectMapper.writeValueAsString(payload)));
                }
            } catch (IOException | RuntimeException ex) {
                // best-effort push: 이미 커밋된 요청을 실패로 만들지 않는다. 폴링 API로 대체 가능하다.
                log.debug("대기열 push 실패: courseId={}, userId={}, cause={}", courseId, userId, ex.getMessage());
            }
        });
    }
}
