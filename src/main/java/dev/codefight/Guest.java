package dev.codefight;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;

import java.time.Instant;
import java.util.UUID;

@Entity
class Guest {
    @Id
    private UUID id;
    private String handle;
    @Column(name = "token_digest")
    private byte[] tokenDigest;
    private Instant expiresAt;

    protected Guest() {}

    Guest(String handle, String token, Instant expiresAt) {
        this.id = UUID.randomUUID();
        this.handle = handle;
        this.tokenDigest = Tokens.digest(token);
        this.expiresAt = expiresAt;
    }

    Instant expiresAt() { return expiresAt; }
    UUID id() { return id; }
    String handle() { return handle; }
}
