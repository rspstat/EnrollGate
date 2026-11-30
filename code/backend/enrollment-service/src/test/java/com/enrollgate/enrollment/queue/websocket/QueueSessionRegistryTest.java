package com.enrollgate.enrollment.queue.websocket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

class QueueSessionRegistryTest {

    private final QueueSessionRegistry registry = new QueueSessionRegistry();
    private final QueueWebSocketHandler handler = new QueueWebSocketHandler(registry);

    private WebSocketSession session(String sessionId) {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(sessionId);
        when(session.getAttributes()).thenReturn(Map.of("courseId", 1L, "userId", 2L));
        return session;
    }

    @Test
    void closingReplacedSession_keepsTheNewOneRegistered() {
        WebSocketSession oldSession = session("old");
        WebSocketSession newSession = session("new");
        handler.afterConnectionEstablished(oldSession);
        handler.afterConnectionEstablished(newSession);

        handler.afterConnectionClosed(oldSession, CloseStatus.NORMAL);

        assertThat(registry.find(1L, 2L)).get().extracting(WebSocketSession::getId).isEqualTo("new");
    }

    @Test
    void closingCurrentSession_unregistersIt() {
        WebSocketSession current = session("current");
        handler.afterConnectionEstablished(current);

        handler.afterConnectionClosed(current, CloseStatus.NORMAL);

        assertThat(registry.find(1L, 2L)).isEmpty();
    }
}
