package dev.codefight;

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
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Component
class GroupSocket extends TextWebSocketHandler implements HandshakeInterceptor {
    private record Member(UUID guest, UUID room) {}
    private record Client(Member member, WebSocketSession socket) {}

    private final Map<String, Client> clients = new ConcurrentHashMap<>();
    private final Groups groups;
    private final Sessions sessions;
    private final ObjectMapper mapper;
    private final RateLimiter limits;
    private final org.springframework.data.redis.core.StringRedisTemplate redis;
    static final String CHANNEL="group:changes";

    GroupSocket(Sessions sessions,Groups groups,ObjectMapper mapper,RateLimiter limits,
                org.springframework.data.redis.core.StringRedisTemplate redis) {
        this.sessions=sessions;
        this.groups=groups;
        this.mapper=mapper;
        this.limits=limits;
        this.redis=redis;
    }

    // Pub/Sub carries only the room ID. Resolve a fresh, authorized snapshot for each recipient.
    @org.springframework.transaction.event.TransactionalEventListener
    public void publish(Groups.Change event) {
        try { redis.convertAndSend(CHANNEL,event.room().toString()); }
        catch (org.springframework.dao.DataAccessException ignored) { /* SYNC recovers a missed change. */ }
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
            groups.authorize(room,guest.get().id());
            attributes.put("member",new Member(guest.get().id(),room));
            return true;
        } catch (IllegalArgumentException | LobbyFailure invalidId) {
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
        var client = new Client(member, new ConcurrentWebSocketSessionDecorator(socket, 3000, 524288));
        clients.put(socket.getId(), client);
        sync(client);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session,TextMessage message) throws IOException {
        var client=clients.get(session.getId());
        if (client==null) return;
        if (!message.getPayload().equals("SYNC") || !limits.allow("group-sync:"+client.member.guest,12,10)) {
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        sync(client);
    }

    void broadcast(UUID room) {
        clients.values().forEach(client->{ if (client.member.room.equals(room)) sync(client); });
    }

    private void sync(Client client) {
        try {
            var state=groups.state(client.member.room,client.member.guest);
            client.socket.sendMessage(new TextMessage(mapper.writeValueAsString(state)));
        } catch (IOException | RuntimeException error) {
            clients.remove(client.socket.getId());
            try { client.socket.close(error instanceof LobbyFailure ? CloseStatus.POLICY_VIOLATION : CloseStatus.SERVER_ERROR); }
            catch (IOException ignored) { /* disconnected */ }
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session,CloseStatus status) {
        clients.remove(session.getId());
    }
}
