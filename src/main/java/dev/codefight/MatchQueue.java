package dev.codefight;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Component
class MatchQueue {
    private static final String STATE = "mm:{in}:state";
    private static final String FIFO = "mm:{in}:fifo";
    private static final String EXPIRY = "mm:{in}:expiry";
    private static final String STREAM = "mm:{in}:pairs";
    private static final String GROUP = "seats";
    private static final List<String> QUEUE_KEYS = List.of(FIFO, STATE, EXPIRY, "mm:{in}:seq");
    private static final List<String> PAIR_KEYS = List.of(FIFO, STATE, EXPIRY, STREAM);
    private static final DefaultRedisScript<String> QUEUE = script("queue", String.class);
    private static final DefaultRedisScript<String> PAIR = script("pair", String.class);
    private static final DefaultRedisScript<Long> ACK = script("ack", Long.class);
    private static final DefaultRedisScript<List> READ = script("read", List.class);
    private final StringRedisTemplate redis;
    private String cursor = "0-0";

    MatchQueue(StringRedisTemplate redis) {
        this.redis = redis;
    }

    private static <T> DefaultRedisScript<T> script(String name, Class<T> type) {
        var script = new DefaultRedisScript<T>();
        script.setLocation(new ClassPathResource("redis/" + name + ".lua"));
        script.setResultType(type);
        return script;
    }

    enum Action { JOIN, BEAT, CANCEL, STATUS }

    String apply(Action action, UUID guest, UUID ticket) {
        return redis.execute(QUEUE, QUEUE_KEYS, action.name(), guest.toString(),
                ticket == null ? "" : ticket.toString());
    }

    String status(UUID guest) {
        return apply(Action.STATUS, guest, null);
    }

    void pair(int maxCalls) {
        for (int i = 0; i < maxCalls; i++) {
            if ("WAIT".equals(redis.execute(PAIR, PAIR_KEYS, UUID.randomUUID().toString()))) return;
        }
    }

    record Proposal(String entry, UUID id, UUID first, UUID second) {
        static Proposal parse(String encoded) {
            String[] fields = encoded.split("[|]");
            return new Proposal(fields[0], UUID.fromString(fields[1]),
                    UUID.fromString(fields[2]), UUID.fromString(fields[3]));
        }
    }

    synchronized List<Proposal> read(long retryMillis) {
        List<?> batch = redis.execute(READ, List.of(STREAM), GROUP, Long.toString(retryMillis), cursor);
        cursor = (String) batch.getFirst();
        return batch.stream().skip(1).map(row -> Proposal.parse((String) row)).toList();
    }

    void acknowledge(Proposal p) {
        redis.execute(ACK, List.of(STATE, STREAM), p.id.toString(), p.first.toString(),
                p.second.toString(), p.entry(), GROUP);
    }
}
