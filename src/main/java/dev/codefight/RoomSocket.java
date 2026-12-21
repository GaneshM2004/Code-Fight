package dev.codefight;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Component
class RoomSocket extends TextWebSocketHandler implements HandshakeInterceptor {
    private record Member(UUID guest, UUID room) {}
    private record Client(Member member, WebSocketSession socket) {}

    private final Map<String, Client> clients = new ConcurrentHashMap<>();
    private final Map<UUID, Set<Client>> rooms = new ConcurrentHashMap<>();
    private final Sessions sessions;
    private final RoomViews views;
    private final Rounds rounds;
    private final ObjectMapper mapper;
    private final RateLimiter limits;

    RoomSocket(Sessions sessions, RoomViews views, Rounds rounds, ObjectMapper mapper, RateLimiter limits) {
        this.sessions = sessions;
        this.views = views;
        this.rounds = rounds;
        this.mapper = mapper;
        this.limits = limits;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest req, ServerHttpResponse res,
                                   WebSocketHandler handler, Map<String,Object> attributes) {
        var servlet = ((ServletServerHttpRequest) req).getServletRequest();
        String token = null;
        if (servlet.getCookies() != null) {
            for (Cookie cookie : servlet.getCookies()) {
                if (Sessions.COOKIE.equals(cookie.getName())) token = cookie.getValue();
            }
        }
        var guest = sessions.find(token);
        if (guest.isEmpty() || req.getHeaders().getOrigin() == null) {
            res.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        String path = req.getURI().getPath();
        try {
            UUID room = UUID.fromString(path.substring(path.lastIndexOf('/') + 1));
            if (views.participant(room, guest.get().id())) {
                attributes.put("member", new Member(guest.get().id(), room));
                return true;
            }
        } catch (IllegalArgumentException invalidId) {
            // Same response for a malformed ID and a room the guest cannot access.
        }
        res.setStatusCode(HttpStatus.NOT_FOUND);
        return false;
    }

    @Override
    public void afterHandshake(ServerHttpRequest req, ServerHttpResponse res,
                               WebSocketHandler handler, Exception failure) {}

    @Override
    public void afterConnectionEstablished(WebSocketSession socket) {
        socket.setTextMessageSizeLimit(128);
        var member = (Member) socket.getAttributes().get("member");
        var client = new Client(member, new ConcurrentWebSocketSessionDecorator(socket, 3000, 65536));
        clients.put(socket.getId(), client);
        rooms.compute(member.room, (key, subscribers) -> {
            if (subscribers == null) subscribers = ConcurrentHashMap.newKeySet();
            subscribers.add(client);
            return subscribers;
        });
        // Register before reading. Clients drop older revisions if a broadcast races the snapshot.
        sync(client);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws IOException {
        Client client = clients.get(session.getId());
        if (client == null) return;
        var member = client.member;
        if (!limits.allow("socket:" + member.guest, 20, 10)) {
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        switch (message.getPayload()) {
            case "READY" -> rounds.ready(member.room, member.guest);
            case "SYNC" -> sync(client);
            default -> session.close(CloseStatus.BAD_DATA);
        }
    }

    private void sync(Client client) {
        try {
            send(client, new TextMessage(mapper.writeValueAsString(views.read(client.member.room))));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    void broadcast(UUID room, String json) {
        var message = new TextMessage(json);
        rooms.getOrDefault(room, Set.of()).forEach(client -> send(client, message));
    }

    private void send(Client client, TextMessage message) {
        try {
            if (client.socket.isOpen()) client.socket.sendMessage(message);
        } catch (IOException | IllegalStateException unavailable) {
            unregister(client.socket.getId());
            try { client.socket.close(CloseStatus.SERVER_ERROR); }
            catch (IOException ignored) { /* already disconnected */ }
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        unregister(session.getId());
    }

    private void unregister(String id) {
        Client client = clients.remove(id);
        if (client == null) return;
        rooms.computeIfPresent(client.member.room, (key, subscribers) -> {
            subscribers.remove(client);
            return subscribers.isEmpty() ? null : subscribers;
        });
    }
}
