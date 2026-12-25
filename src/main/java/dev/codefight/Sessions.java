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
        return cookie(token);
    }

    // A returning guest must still be able to submit at the end of an hour-long duel.
    void coverRound(Guest guest, String token, jakarta.servlet.http.HttpServletResponse response) {
        var now = Instant.now();
        if (guest.expiresAt().isBefore(now.plus(Duration.ofMinutes(75)))
                && guests.extend(guest.id(),now,now.plus(TTL)) == 1) {
            response.addHeader("Set-Cookie",cookie(token).toString());
        }
    }

    private ResponseCookie cookie(String token) {
        return ResponseCookie.from(COOKIE, token)
                .path("/").httpOnly(true).sameSite("Strict").secure(secure).maxAge(TTL).build();
    }
}
