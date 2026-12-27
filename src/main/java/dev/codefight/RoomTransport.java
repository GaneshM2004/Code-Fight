package dev.codefight;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

import java.nio.charset.StandardCharsets;
import java.util.List;

@Configuration
@EnableWebSocket
class RoomTransport implements WebSocketConfigurer {
    private static final Logger log = LoggerFactory.getLogger(RoomTransport.class);
    private static final String CHANNEL = "arena:events";
    private static final DefaultRedisScript<Long> PUBLISH = new DefaultRedisScript<>("""
            local last = tonumber(redis.call('HGET', KEYS[1], 'rev') or '-1')
            if last >= tonumber(ARGV[1]) then return 0 end
            redis.call('HSET', KEYS[1], 'rev', ARGV[1], 'frame', ARGV[2])
            redis.call('EXPIRE', KEYS[1], 1200)
            return redis.call('PUBLISH', ARGV[3], ARGV[2])
            """, Long.class);

    private final RoomSocket socket;
    private final GroupSocket groups;
    private final String origin;
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;

    RoomTransport(RoomSocket socket,GroupSocket groups, @Value("${arena.origin}") String origin,
                  StringRedisTemplate redis, ObjectMapper mapper) {
        this.socket = socket;
        this.groups = groups;
        this.origin = origin;
        this.redis = redis;
        this.mapper = mapper;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(groups, "/api/group-ws/*").addInterceptors(groups).setAllowedOrigins(origin);
        registry.addHandler(socket, "/api/ws/*").addInterceptors(socket).setAllowedOrigins(origin);
    }

    @TransactionalEventListener
    public void publish(ArenaFrame event) {
        try {
            String json = mapper.writeValueAsString(event);
            redis.execute(PUBLISH, List.of("room:{" + event.id() + "}:snapshot"),
                    Long.toString(event.revision()), json, CHANNEL);
        } catch (JsonProcessingException | RuntimeException error) {
            // Already committed. SYNC and reconnect fetch the authoritative database snapshot.
            log.warn("Could not broadcast room {} revision {}", event.id(), event.revision(), error);
        }
    }

    @Bean
    RedisMessageListenerContainer roomEvents(RedisConnectionFactory factory) {
        var container = new RedisMessageListenerContainer();
        container.setConnectionFactory(factory);
        container.addMessageListener((message, pattern) -> {
            String json = new String(message.getBody(), StandardCharsets.UTF_8);
            try {
                var frame = mapper.readValue(json, ArenaFrame.class);
                socket.broadcast(frame.id(), mapper.writeValueAsString(frame));
            } catch (JsonProcessingException invalid) {
                log.warn("Invalid arena event");
            }
        }, new ChannelTopic(CHANNEL));
        container.addMessageListener((message, pattern) -> {
            try { groups.broadcast(java.util.UUID.fromString(new String(message.getBody(),StandardCharsets.UTF_8))); }
            catch (IllegalArgumentException invalid) { log.warn("Invalid group change"); }
        }, new ChannelTopic(GroupSocket.CHANNEL));
        return container;
    }
}
