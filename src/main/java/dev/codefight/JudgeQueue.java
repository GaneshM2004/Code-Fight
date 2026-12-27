package dev.codefight;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

@Component
class JudgeQueue {
    static final String ONLINE = "judge:online";
    static final String STREAM = "judge:{jobs}:stream";
    record Delivery(String entry, UUID job) {}
    private final JdbcTemplate db;
    private final StringRedisTemplate redis;
    private final DefaultRedisScript<String> read = new DefaultRedisScript<>();
    private final DefaultRedisScript<Long> ack = new DefaultRedisScript<>("""
            redis.call('XACK',KEYS[1],'judge',ARGV[1])
            return redis.call('XDEL',KEYS[1],ARGV[1])
            """, Long.class);

    JudgeQueue(JdbcTemplate db, StringRedisTemplate redis) {
        this.db = db;
        this.redis = redis;
        read.setLocation(new ClassPathResource("redis/judge.lua"));
        read.setResultType(String.class);
    }

    boolean available() {
        return Boolean.TRUE.equals(redis.hasKey(ONLINE))
                && db.queryForObject("SELECT count(*) FROM judge_outbox", Integer.class) < 128;
    }

    @Transactional
    public void publish() {
        var due = db.queryForList("""
                SELECT q.job_id FROM judge_outbox q JOIN submission s ON s.id=q.job_id
                WHERE q.due_at<=now() AND (
                    SELECT count(*) FROM submission earlier WHERE earlier.match_id=s.match_id
                    AND earlier.status='RUNNING' AND earlier.ordinal<s.ordinal
                ) < 2
                ORDER BY q.due_at,s.ordinal LIMIT 16 FOR UPDATE OF q SKIP LOCKED
                """, UUID.class);
        for (UUID id : due) {
            redis.opsForStream().add(STREAM, java.util.Map.of("job", id.toString()));
            db.update("UPDATE judge_outbox SET due_at=clock_timestamp()+interval '46 seconds' WHERE job_id=?", id);
        }
    }

    void heartbeat() {
        redis.opsForValue().set(ONLINE, "1", Duration.ofSeconds(12));
    }

    Delivery take() {
        String raw = redis.execute(read, List.of(STREAM, "judge:{jobs}:cursor"));
        if (raw == null || raw.isEmpty()) return null;
        String[] fields = raw.split("[|]");
        return new Delivery(fields[0], UUID.fromString(fields[1]));
    }

    void acknowledge(String entry) {
        redis.execute(ack, List.of(STREAM), entry);
    }
}
