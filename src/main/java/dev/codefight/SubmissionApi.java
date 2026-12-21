package dev.codefight;

import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
class SubmissionApi {
    private final Sessions sessions;
    private final Rounds rounds;
    private final RateLimiter limits;

    SubmissionApi(Sessions sessions, Rounds rounds, RateLimiter limits) {
        this.sessions = sessions;
        this.rounds = rounds;
        this.limits = limits;
    }

    @PostMapping("/api/matches/{id}/submissions")
    Rounds.Receipt submit(@CookieValue(name = Sessions.COOKIE, required = false) String token,
                          @PathVariable UUID id, @RequestBody @Valid MockJudge.Request request) {
        var guest = sessions.require(token);
        limits.require("mock:" + guest.id());
        return rounds.submit(id, guest.id(), request);
    }
}
