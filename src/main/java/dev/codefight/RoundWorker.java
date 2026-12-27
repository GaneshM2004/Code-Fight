package dev.codefight;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Component
@ConditionalOnProperty(name = "arena.worker", matchIfMissing = true)
class RoundWorker {
    private final JdbcTemplate db;
    private final Rounds rounds;

    private final RaceRooms races;

    RoundWorker(JdbcTemplate db, Rounds rounds, RaceRooms races) {
        this.races = races;
        this.db = db;
        this.rounds = rounds;
    }

    @Scheduled(fixedDelay=5000)
    void cleanRooms() {
        races.sweep();
        db.update("DELETE FROM code_run WHERE expires_at<=now()");
    }

    // Timers live in PostgreSQL so another replica can take over after a crash.
    @Scheduled(fixedDelay = 75)
    @Transactional
    public void advance() {
        db.queryForList("""
                SELECT id FROM arena_match WHERE wake_at<=now()
                ORDER BY wake_at LIMIT 16 FOR UPDATE SKIP LOCKED
                """, UUID.class).forEach(rounds::tick);
    }
}
