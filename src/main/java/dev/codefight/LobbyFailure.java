package dev.codefight;

import org.springframework.http.HttpStatus;

final class LobbyFailure extends RuntimeException {
    final HttpStatus status;

    LobbyFailure(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    static LobbyFailure busy() {
        return new LobbyFailure(HttpStatus.CONFLICT, "Already queued, hosting or paired");
    }
}
