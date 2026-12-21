package dev.codefight;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
class RateLimiter {
    private final StringRedisTemplate redis;
    private final DefaultRedisScript<Long> bucket = new DefaultRedisScript<>();

    RateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
        bucket.setLocation(new ClassPathResource("redis/bucket.lua"));
        bucket.setResultType(Long.class);
    }

    boolean allow(String subject, int capacity, int seconds) {
        return Long.valueOf(1).equals(redis.execute(bucket, List.of("rl:" + subject),
                Integer.toString(capacity), Integer.toString(seconds * 1000)));
    }

    void require(String subject) {
        if (!allow(subject, 5, 30)) {
            throw new LobbyFailure(HttpStatus.TOO_MANY_REQUESTS, "Too many attempts. Try again shortly.");
        }
    }
}
