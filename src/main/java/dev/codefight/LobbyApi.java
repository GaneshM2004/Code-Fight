package dev.codefight;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

import static dev.codefight.Sessions.COOKIE;

@RestController
@RequestMapping("/api")
class LobbyApi {
    record NewGuest(@NotNull @Pattern(regexp = "[a-zA-Z0-9_]{2,24}") String handle) {}
    record Redeem(@NotNull @Pattern(regexp = "[A-Za-z0-9_-]{43}") String token) {}
    record Options(String difficulty, Integer minutes) {
        Lobby.Settings settings() {
            if (minutes != null && minutes != 10 && minutes != 20 && minutes != 30 && minutes != 60)
                throw new LobbyFailure(org.springframework.http.HttpStatus.BAD_REQUEST,"Choose 10, 20, 30 or 60 minutes");
            return new Lobby.Settings(Difficulty.parse(difficulty),minutes);
        }
    }
    enum Update { heartbeat, cancel }

    private final Sessions sessions;
    private final RateLimiter limits;
    private final Lobby lobby;

    private final int entryBurst;

    LobbyApi(Sessions sessions, RateLimiter limits, Lobby lobby, @Value("${arena.entry-burst:5}") int entryBurst) {
        this.entryBurst = entryBurst;
        this.sessions = sessions;
        this.limits = limits;
        this.lobby = lobby;
    }

    @PostMapping("/guests")
    ResponseEntity<Void> enter(@Valid @RequestBody NewGuest body, HttpServletRequest request,
                               @CookieValue(name = COOKIE, required = false) String token) {
        if (sessions.find(token).isPresent()) return ResponseEntity.noContent().build();
        if (!limits.allow("enter:" + request.getRemoteAddr(),entryBurst,30))
            throw new LobbyFailure(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS,"Too many new guests. Try again shortly.");
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, sessions.create(body.handle()).toString()).build();
    }

    @GetMapping("/lobby")
    Lobby.View state(@CookieValue(name = COOKIE, required = false) String token) {
        return lobby.view(sessions.require(token));
    }

    private Guest admitting(String token, HttpServletResponse response) {
        Guest guest = sessions.require(token);
        limits.require("join:" + guest.id());
        sessions.coverRound(guest,token,response);
        return guest;
    }

    @PostMapping("/queue")
    Lobby.View join(@CookieValue(name = COOKIE, required = false) String token,
                    @RequestBody(required=false) Options options, HttpServletResponse response) {
        Guest guest = admitting(token,response);
        lobby.join(guest.id(), options == null ? Difficulty.ANY : Difficulty.parse(options.difficulty()));
        return lobby.view(guest);
    }

    @PostMapping("/queue/{ticket}/{action}")
    Lobby.View queue(@CookieValue(name = COOKIE, required = false) String token,
                     @PathVariable UUID ticket, @PathVariable Update action, HttpServletResponse response) {
        Guest guest = sessions.require(token);
        lobby.updateQueue(guest.id(), ticket, action == Update.cancel);
        if (action == Update.heartbeat) sessions.coverRound(guest,token,response);
        return lobby.view(guest);
    }

    @PostMapping("/invites")
    Lobby.Link create(@CookieValue(name = COOKIE, required = false) String token,
                      @RequestBody(required=false) Options options, HttpServletResponse response) {
        return lobby.host(admitting(token,response).id(),(options == null ? new Options(null,null) : options).settings());
    }

    @PostMapping("/invites/preview")
    Lobby.Settings preview(@Valid @RequestBody Redeem body, HttpServletRequest request) {
        if (!limits.allow("preview:" + request.getRemoteAddr(),30,30))
            throw new LobbyFailure(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS,"Try again shortly");
        return lobby.preview(body.token());
    }

    @PostMapping("/invites/{id}/{action}")
    Lobby.View invite(@CookieValue(name = COOKIE, required = false) String token,
                      @PathVariable UUID id, @PathVariable Update action) {
        Guest guest = sessions.require(token);
        lobby.updateInvite(guest.id(), id, action == Update.cancel);
        return lobby.view(guest);
    }

    @PostMapping("/invites/redeem")
    Lobby.View redeem(@CookieValue(name = COOKIE, required = false) String token,
                      @Valid @RequestBody Redeem body, HttpServletResponse response) {
        Guest guest = admitting(token,response);
        lobby.redeem(guest.id(), body.token());
        return lobby.view(guest);
    }

    @PostMapping("/matches/{id}/leave")
    Lobby.View leave(@CookieValue(name = COOKIE, required = false) String token, @PathVariable UUID id) {
        Guest guest = sessions.require(token);
        lobby.leave(guest.id(), id);
        return lobby.view(guest);
    }
}
