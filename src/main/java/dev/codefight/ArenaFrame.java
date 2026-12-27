package dev.codefight;

import java.util.List;
import java.util.UUID;

// This allowlist is the entire public wire format. Never serialize persistence rows to sockets.
record ArenaFrame(UUID id, long revision, String phase, long serverTime, Long startsAt, Long deadline,
                  Integer winner, String reason, Problem problem, List<Player> players, int total) {
    record Problem(String difficulty, String title, String statement, String constraints, String input, String output,
                   ProblemBank.Input inputKind, String explanation) {}
    record Player(int seat, String handle, boolean ready, Long ordinal, int passed, String status,
                  Integer place, boolean provisional, boolean withdrawn) {}
}
