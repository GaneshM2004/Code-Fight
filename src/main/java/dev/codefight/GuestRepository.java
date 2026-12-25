package dev.codefight;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

interface GuestRepository extends JpaRepository<Guest, UUID> {
    @Transactional
    @Modifying
    @Query("update Guest g set g.expiresAt = :until where g.id = :id and g.expiresAt > :now and g.expiresAt < :until")
    int extend(java.util.UUID id, Instant now, Instant until);

    Optional<Guest> findByTokenDigestAndExpiresAtAfter(byte[] tokenDigest, Instant now);
}
