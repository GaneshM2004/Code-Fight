package dev.codefight;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "arena.worker", matchIfMissing = true)
class PairWorker {
    private static final Logger log = LoggerFactory.getLogger(PairWorker.class);
    private final MatchQueue queue;
    private final Lobby lobby;

    PairWorker(MatchQueue queue, Lobby lobby) {
        this.queue = queue;
        this.lobby = lobby;
    }

    @Scheduled(fixedDelay = 100)
    void drain() {
        queue.pair(32);
        for (var proposal : queue.read(10_000)) {
            try {
                lobby.accept(proposal);
                // accept() is a separate transactional bean. A crash before ACK is replayable.
                queue.acknowledge(proposal);
            } catch (RuntimeException failure) {
                log.error("Will retry proposal {}", proposal.id(), failure);
            }
        }
    }

    @Scheduled(fixedDelay = 5000)
    void expire() {
        lobby.expire();
    }
}
