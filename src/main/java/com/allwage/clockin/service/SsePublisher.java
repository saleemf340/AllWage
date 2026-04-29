package com.allwage.clockin.service;

import com.allwage.clockin.model.ClockEventDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages SSE (Server-Sent Events) subscriptions for the real-time dashboard.
 *
 * Clients connect via GET /api/clocks/stream and receive clock events as they
 * are processed. SSE is preferred over WebSocket here because the dashboard
 * is read-only — the server pushes data, clients only consume it.
 * SSE also handles reconnection automatically in the browser.
 *
 * Each connected client gets its own SseEmitter. When a clock event is processed,
 * it is broadcast to all active emitters. Stale emitters (disconnected clients)
 * are removed on send failure.
 *
 * Known limitation: emitters are in-memory and process-local. In a multi-instance
 * deployment, a client connected to Instance A will not receive events processed
 * by Instance B. Production fix: use a shared pub/sub channel (Redis, Kafka).
 */
@Component
public class SsePublisher {

    private static final Logger log = LoggerFactory.getLogger(SsePublisher.class);

    private final Map<String, SseEmitter> emitters = new ConcurrentHashMap<>();

    /**
     * Registers a new SSE emitter for a connecting dashboard client.
     *
     * @param clientId A unique identifier for this client connection.
     * @return The SseEmitter the client should hold open.
     */
    public SseEmitter subscribe(String clientId) {
        SseEmitter emitter = new SseEmitter(Long.MAX_VALUE);
        emitters.put(clientId, emitter);

        emitter.onCompletion(() -> emitters.remove(clientId));
        emitter.onTimeout(()    -> emitters.remove(clientId));
        emitter.onError(e       -> emitters.remove(clientId));

        log.info("SSE client connected: {}", clientId);
        return emitter;
    }

    /**
     * Broadcasts a clock event to all connected dashboard clients.
     * Clients that fail to receive the event (disconnected) are removed.
     *
     * @param event The clock event to broadcast.
     */
    public void publish(ClockEventDocument event) {
        emitters.forEach((clientId, emitter) -> {
            try {
                emitter.send(SseEmitter.event()
                        .name("clock-event")
                        .data(event));
            } catch (IOException e) {
                log.warn("SSE client {} disconnected — removing emitter", clientId);
                emitters.remove(clientId);
            }
        });
    }
}
