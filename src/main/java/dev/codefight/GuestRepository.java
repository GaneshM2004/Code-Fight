package dev.codefight;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

interface GuestRepository extends JpaRepository<Guest, UUID> {
    Optional<Guest> findByTokenDigestAndExpiresAtAfter(byte[] tokenDigest, Instant now);
}
