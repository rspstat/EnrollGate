package com.enrollgate.enrollment.queue.websocket;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

/**
 * 과목별 대기열 WebSocket 세션을 (courseId, userId) 키로 보관한다. 같은 키로 다시 연결하면 새 세션이 대체한다.
 * 단일 인스턴스 기준 구현 — 여러 인스턴스로 수평 확장하려면 Redis Pub/Sub으로 순번 이벤트를 인스턴스 간에
 * 동기화해야 한다(Architecture 문서 Open Question, 2단계 이후 과제로 남겨둠).
 */
@Component
public class QueueSessionRegistry {

    private static final int SEND_TIME_LIMIT_MS = 5_000;
    private static final int SEND_BUFFER_LIMIT_BYTES = 64 * 1024;

    private final Map<Long, Map<Long, WebSocketSession>> sessionsByCourse = new ConcurrentHashMap<>();

    public void register(Long courseId, Long userId, WebSocketSession session) {
        // push는 여러 요청 스레드에서 올 수 있는데 WebSocketSession 자체는 동시 전송을 허용하지 않는다
        WebSocketSession threadSafe =
                new ConcurrentWebSocketSessionDecorator(session, SEND_TIME_LIMIT_MS, SEND_BUFFER_LIMIT_BYTES);
        sessionsByCourse.computeIfAbsent(courseId, key -> new ConcurrentHashMap<>()).put(userId, threadSafe);
    }

    /** 닫힌 세션이 현재 등록된 세션일 때만 제거한다 — 재연결 뒤에 이전 연결의 종료가 늦게 도착할 수 있다. */
    public void unregister(Long courseId, Long userId, WebSocketSession session) {
        Map<Long, WebSocketSession> sessions = sessionsByCourse.get(courseId);
        if (sessions != null) {
            sessions.computeIfPresent(userId,
                    (key, current) -> current.getId().equals(session.getId()) ? null : current);
        }
    }

    public Optional<WebSocketSession> find(Long courseId, Long userId) {
        Map<Long, WebSocketSession> sessions = sessionsByCourse.get(courseId);
        return sessions == null ? Optional.empty() : Optional.ofNullable(sessions.get(userId));
    }
}
