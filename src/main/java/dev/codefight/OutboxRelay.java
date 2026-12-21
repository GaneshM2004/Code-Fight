package dev.codefight;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="arena.worker", matchIfMissing=true)
class OutboxRelay {
    private final JudgeQueue queue;

    OutboxRelay(JudgeQueue queue) { this.queue = queue; }

    @Scheduled(fixedDelay=100)
    void dispatch() { queue.publish(); }
}
