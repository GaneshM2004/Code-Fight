package dev.codefight;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/groups")
class GroupApi {
    private final Sessions sessions;
    private final Groups groups;
    private final RateLimiter limits;

    GroupApi(Sessions sessions,Groups groups,RateLimiter limits) {
        this.sessions=sessions;
        this.groups=groups;
        this.limits=limits;
    }

    @GetMapping
    boolean available() { return groups.enabled(); }

    @PostMapping("/{id}/{action}")
    long act(@CookieValue(name=Sessions.COOKIE,required=false) String token,
             @PathVariable UUID id,@PathVariable Groups.Action action,@RequestBody Groups.Command command) {
        var guest=sessions.require(token);
        if (!limits.allow("group:"+guest.id(),80,10))
            throw new LobbyFailure(HttpStatus.TOO_MANY_REQUESTS,"Too many changes. Wait a moment.");
        return groups.act(id,guest.id(),action,command);
    }
}
