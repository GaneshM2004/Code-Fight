package dev.codefight;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/races")
class RaceApi {
    record Create(String difficulty,int capacity,boolean practice) {}

    private final Sessions sessions;
    private final RaceRooms rooms;
    private final RateLimiter limits;
    private final boolean enabled;

    RaceApi(Sessions sessions,RaceRooms rooms,RateLimiter limits,@Value("${arena.races.enabled:true}") boolean enabled) {
        this.sessions=sessions;
        this.rooms=rooms;
        this.limits=limits;
        this.enabled=enabled;
    }

    @GetMapping
    boolean available() { return enabled; }

    private void requireEnabled() {
        if (!enabled) throw new LobbyFailure(HttpStatus.SERVICE_UNAVAILABLE,"Race admissions are paused");
    }

    private UUID admit(String token,HttpServletResponse response) {
        requireEnabled();
        var guest=sessions.require(token);
        limits.require("join:"+guest.id());
        sessions.coverRound(guest,token,response);
        return guest.id();
    }

    @PostMapping
    RaceRooms.Ticket create(@CookieValue(name=Sessions.COOKIE,required=false) String token,
                            @RequestBody Create body,HttpServletResponse response) {
        return rooms.create(admit(token,response),Difficulty.parse(body.difficulty),body.capacity,body.practice);
    }

    @PostMapping("/preview")
    RaceRooms.Preview preview(@Valid @RequestBody LobbyApi.Redeem body,HttpServletRequest request) {
        requireEnabled();
        if (!limits.allow("preview:"+request.getRemoteAddr(),30,30))
            throw new LobbyFailure(HttpStatus.TOO_MANY_REQUESTS,"Try again shortly");
        return rooms.preview(body.token());
    }

    @PostMapping("/join")
    RaceRooms.Ticket join(@CookieValue(name=Sessions.COOKIE,required=false) String token,
                          @Valid @RequestBody LobbyApi.Redeem body,HttpServletResponse response) {
        return rooms.join(admit(token,response),body.token());
    }

    @PostMapping("/{id}/{action}")
    RaceRooms.Snapshot update(@CookieValue(name=Sessions.COOKIE,required=false) String token,
                              @PathVariable UUID id,@PathVariable RaceRooms.Action action,
                              @RequestBody RaceRooms.Command command,HttpServletResponse response) {
        var guest=sessions.require(token);
        if (!limits.allow("race:"+guest.id(),35,10))
            throw new LobbyFailure(HttpStatus.TOO_MANY_REQUESTS,"Try again shortly");
        var snapshot=rooms.update(id,guest.id(),action,command);
        if (snapshot!=null && !snapshot.playing()) sessions.coverRound(guest,token,response);
        return snapshot;
    }
}
