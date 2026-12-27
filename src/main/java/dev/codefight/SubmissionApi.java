package dev.codefight;

import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
class SubmissionApi {
    private final Sessions sessions;
    private final Rounds rounds;
    private final RateLimiter limits;

    private final CodeRuns runs;

    SubmissionApi(Sessions sessions, Rounds rounds, RateLimiter limits, CodeRuns runs) {
        this.runs = runs;
        this.sessions = sessions;
        this.rounds = rounds;
        this.limits = limits;
    }

    @PostMapping("/api/matches/{id}/runs")
    CodeRuns.Ticket run(@CookieValue(name = Sessions.COOKIE, required = false) String token,
                        @PathVariable UUID id, @RequestBody @Valid CodeRuns.Request request) {
        var guest = sessions.require(token);
        limits.require("run:" + guest.id());
        return runs.start(id, guest.id(), request);
    }

    @GetMapping("/api/matches/{id}/runs/{run}")
    CodeRuns.Feedback result(@CookieValue(name = Sessions.COOKIE, required = false) String token,
                             @PathVariable UUID id, @PathVariable UUID run) {
        return runs.read(id, sessions.require(token).id(), run);
    }

    @PostMapping("/api/matches/{id}/submissions")
    Rounds.Receipt submit(@CookieValue(name = Sessions.COOKIE, required = false) String token,
                          @PathVariable UUID id, @RequestBody @Valid Judge.Request request) {
        var guest = sessions.require(token);
        limits.require("submit:" + guest.id());
        return rounds.submit(id, guest.id(), request);
    }

    @GetMapping("/api/matches/{id}/submissions/{ordinal}")
    Rounds.Feedback feedback(@CookieValue(name = Sessions.COOKIE, required = false) String token,
                             @PathVariable UUID id, @PathVariable long ordinal) {
        return rounds.feedback(id, sessions.require(token).id(), ordinal);
    }
}
