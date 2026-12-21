package dev.codefight;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.springframework.http.HttpStatus.UNAUTHORIZED;

@Service
class Sessions {
    static final String COOKIE = "cf_session";
    private static final Duration TTL = Duration.ofHours(2);
    private final GuestRepository guests;
    private final boolean secure;

    Sessions(GuestRepository guests, @Value("${arena.secure-cookie}") boolean secure) {
        this.guests = guests;
        this.secure = secure;
    }

    Optional<Guest> find(String token) {
        if (token == null || token.length() != 43) return Optional.empty();
        return guests.findByTokenDigestAndExpiresAtAfter(Tokens.digest(token), Instant.now());
    }

    Guest require(String token) {
        return find(token).orElseThrow(() -> new LobbyFailure(UNAUTHORIZED, "Session expired"));
    }

    ResponseCookie create(String handle) {
        String token = Tokens.issue();
        guests.save(new Guest(handle, token, Instant.now().plus(TTL)));
        return ResponseCookie.from(COOKIE, token)
                .path("/").httpOnly(true).sameSite("Strict").secure(secure).maxAge(TTL).build();
    }
}
