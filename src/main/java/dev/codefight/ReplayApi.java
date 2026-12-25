package dev.codefight;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api")
class ReplayApi {
    private final ReplayStore store;
    private final Sessions sessions;
    private final RateLimiter limiter;

    ReplayApi(ReplayStore store, Sessions sessions, RateLimiter limiter) {
        this.store = store;
        this.sessions = sessions;
        this.limiter = limiter;
    }

    private UUID owner(String token, boolean write) {
        var guest = sessions.require(token).id();
        if (!limiter.allow((write ? "record:" : "watch:")+guest,write ? 60 : 12,30))
            throw new LobbyFailure(HttpStatus.TOO_MANY_REQUESTS,"Replay request limit reached");
        return guest;
    }

    @PostMapping("/matches/{id}/replay")
    ReplayStore.Ack append(@CookieValue(name=Sessions.COOKIE,required=false) String token,
                           @PathVariable UUID id, @RequestBody ReplayStore.Batch batch) throws IOException {
        return store.append(id,owner(token,true),batch);
    }

    @GetMapping("/matches/{id}/replay")
    ReplayStore.Film watch(@CookieValue(name=Sessions.COOKIE,required=false) String token, @PathVariable UUID id) {
        return store.watch(id,owner(token,false));
    }

    @GetMapping("/replays")
    List<ReplayStore.Summary> history(@CookieValue(name=Sessions.COOKIE,required=false) String token) {
        return store.history(owner(token,false));
    }
}
