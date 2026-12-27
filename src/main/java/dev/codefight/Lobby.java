package dev.codefight;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static dev.codefight.MatchQueue.Action;
import static org.springframework.http.HttpStatus.*;

@Service
@Transactional
class Lobby {
    enum State { IDLE, QUEUED, PAIRING, HOSTING, PAIRED, RACING }

    record Room(UUID id, String mode, int seat, String opponent) {}
    record View(String handle, State state, UUID ticket, UUID inviteId, Room match, Settings settings, UUID raceId) {
        View(String handle,State state,UUID ticket,UUID inviteId,Room match,Settings settings) {
            this(handle,state,ticket,inviteId,match,settings,null);
        }
    }
    record Settings(Difficulty difficulty, Integer minutes) {
        Settings {
            if (minutes == null) minutes = difficulty.minutes;
        }
    }
    record Link(UUID inviteId, String fragment) {}

    private final JdbcTemplate db;
    private final MatchQueue queue;

    private final Rounds rounds;

    Lobby(JdbcTemplate db, MatchQueue queue, Rounds rounds) {
        this.db = db;
        this.queue = queue;
        this.rounds = rounds;
    }

    @Transactional(readOnly = true)
    View view(Guest guest) {
        // Read Redis first. Once a P reservation disappears its seat decision is committed.
        String state = queue.status(guest.id());
        var race = db.queryForList("SELECT room_id FROM race_member WHERE guest_id=?",UUID.class,guest.id());
        if (!race.isEmpty()) return new View(guest.handle(),State.RACING,null,null,null,null,race.getFirst());
        var rooms = db.query("""
                SELECT m.id, m.mode, s.seat_no, other.handle
                FROM seat s JOIN arena_match m ON m.id=s.match_id
                JOIN seat rival ON rival.match_id=m.id AND rival.seat_no<>s.seat_no
                JOIN guest other ON other.id=rival.guest_id
                WHERE s.guest_id=? AND s.released_at IS NULL AND m.race_id IS NULL
                """, (rs, i) -> new Room(rs.getObject(1, UUID.class), rs.getString(2),
                rs.getInt(3), rs.getString(4)), guest.id());
        if (!rooms.isEmpty()) return new View(guest.handle(), State.PAIRED, null, null, rooms.getFirst(), null);
        if (state.startsWith("P:")) return new View(guest.handle(), State.PAIRING, null, null, null, null);
        if (state.startsWith("Q:")) {
            var parts = state.split(":");
            Difficulty tier = parts.length == 3 ? Difficulty.valueOf(parts[2]) : Difficulty.ANY;
            return new View(guest.handle(), State.QUEUED, UUID.fromString(parts[1]), null, null, new Settings(tier,null));
        }
        var invites = db.query("""
                SELECT id,difficulty,minutes FROM invite WHERE host=? AND closed_at IS NULL AND expires_at>clock_timestamp()
                """, (rs,i) -> new View(guest.handle(), State.HOSTING, null, rs.getObject(1,UUID.class),
                        null, new Settings(Difficulty.valueOf(rs.getString(2)),rs.getObject(3,Integer.class))),guest.id());
        return invites.isEmpty() ? new View(guest.handle(), State.IDLE, null, null, null, null) : invites.getFirst();
    }

    // All paths that create seats or change modes acquire the same locks in UUID order.
    private int lock(UUID a, UUID b) {
        return db.queryForList("""
                SELECT id FROM guest WHERE id IN (?,?) AND expires_at>clock_timestamp()
                ORDER BY id FOR UPDATE
                """, UUID.class, a, b).size();
    }

    private boolean seated(UUID id) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT FROM seat WHERE guest_id=? AND released_at IS NULL)
                    OR EXISTS(SELECT FROM race_member WHERE guest_id=?)
                """, Boolean.class, id, id));
    }

    private boolean hosts(UUID id) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT FROM invite WHERE host=? AND closed_at IS NULL AND expires_at>clock_timestamp())
                """, Boolean.class, id));
    }

    private void requireFree(UUID id) {
        if (lock(id, id) != 1) throw new LobbyFailure(UNAUTHORIZED, "Session expired");
        if (seated(id) || hosts(id)) throw LobbyFailure.busy();
    }

    void requireAvailable(UUID guest) {
        requireFree(guest);
        if (!"IDLE".equals(queue.status(guest))) throw LobbyFailure.busy();
    }

    void join(UUID guest) { join(guest,Difficulty.ANY); }

    void join(UUID guest, Difficulty difficulty) {
        requireFree(guest);
        queue.apply(Action.JOIN, guest, UUID.randomUUID(), difficulty);
        queue.pair(1);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void updateQueue(UUID guest, UUID ticket, boolean cancel) {
        String result = queue.apply(cancel ? Action.CANCEL : Action.BEAT, guest, ticket);
        if ("STALE".equals(result)) throw new LobbyFailure(CONFLICT, "Queue ticket changed");
    }

    void accept(MatchQueue.Proposal p) {
        int live = lock(p.first(), p.second());
        if (Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT FROM arena_match WHERE id=?)",
                Boolean.class, p.id()))) return;
        String expected = "P:" + p.id();
        if (live != 2 || seated(p.first()) || seated(p.second()) || hosts(p.first()) || hosts(p.second())
                || !expected.equals(queue.status(p.first())) || !expected.equals(queue.status(p.second()))) {
            // A durable negative decision also makes replay safe after an unrelated match ends.
            db.update("""
                    INSERT INTO arena_match(id,mode,phase,ended_at)
                    VALUES (?,'RANDOM','VOID',clock_timestamp()) ON CONFLICT DO NOTHING
                    """, p.id());
            return;
        }
        seat(p.id(), "RANDOM", p.first(), p.second(),new Settings(p.difficulty(),null));
    }

    private void seat(UUID id, String mode, UUID a, UUID b, Settings settings) {
        db.update("INSERT INTO arena_match(id,mode,phase,difficulty,minutes) VALUES (?,?,'PREPARING',?,?)",
                id, mode, settings.difficulty().name(), settings.minutes());
        db.update("INSERT INTO seat(match_id,seat_no,guest_id) VALUES (?,1,?),(?,2,?)", id, a, id, b);
    }

    Link host(UUID guest) { return host(guest,new Settings(Difficulty.ANY,null)); }

    Link host(UUID guest, Settings settings) {
        requireAvailable(guest);
        db.update("UPDATE invite SET closed_at=clock_timestamp() WHERE host=? AND closed_at IS NULL", guest);
        String token = Tokens.issue();
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO invite(id,token_digest,host,expires_at,ready_until,difficulty,minutes)
                VALUES (?,?,?,clock_timestamp()+interval '10 minutes',clock_timestamp()+interval '15 seconds',?,?)
                """, id, Tokens.digest(token), guest, settings.difficulty().name(),settings.minutes());
        return new Link(id, "#invite=" + token);
    }

    void updateInvite(UUID guest, UUID invite, boolean cancel) {
        if (cancel) {
            db.update("""
                    UPDATE invite SET closed_at=clock_timestamp()
                    WHERE host=? AND id=? AND closed_at IS NULL
                    """, guest, invite);
        } else {
            db.update("""
                    UPDATE invite SET ready_until=clock_timestamp()+interval '15 seconds'
                    WHERE host=? AND id=? AND closed_at IS NULL AND expires_at>clock_timestamp()
                    """, guest, invite);
        }
    }

    @Transactional(readOnly=true)
    Settings preview(String token) {
        return db.query("""
                SELECT difficulty,minutes FROM invite WHERE token_digest=? AND closed_at IS NULL
                AND expires_at>clock_timestamp() AND ready_until>clock_timestamp()
                """,(rs,i)->new Settings(Difficulty.valueOf(rs.getString(1)),rs.getObject(2,Integer.class)),Tokens.digest(token))
                .stream().findFirst().orElseThrow(this::unavailable);
    }

    void redeem(UUID guest, String token) {
        byte[] digest = Tokens.digest(token);
        var owners = db.queryForList("SELECT host FROM invite WHERE token_digest=?", UUID.class, digest);
        if (owners.isEmpty()) throw unavailable();
        UUID host = owners.getFirst();
        if (host.equals(guest)) throw new LobbyFailure(CONFLICT, "You cannot join your own room");
        if (lock(host, guest) != 2) throw unavailable();
        var ids = db.queryForList("""
                SELECT id FROM invite WHERE token_digest=? AND closed_at IS NULL
                AND expires_at>clock_timestamp() AND ready_until>clock_timestamp() FOR UPDATE
                """, UUID.class, digest);
        if (ids.isEmpty()) throw unavailable();
        if (seated(host) || seated(guest) || hosts(guest)
                || !"IDLE".equals(queue.status(host)) || !"IDLE".equals(queue.status(guest))) {
            throw LobbyFailure.busy();
        }
        UUID match = UUID.randomUUID();
        seat(match, "PRIVATE", host, guest,preview(token));
        db.update("UPDATE invite SET closed_at=clock_timestamp(), redeemed_match=? WHERE id=?",
                match, ids.getFirst());
    }

    private LobbyFailure unavailable() {
        return new LobbyFailure(GONE, "Invite expired, used or host offline");
    }

    void leave(UUID guest, UUID match) {
        rounds.leave(guest, match);
    }

    void expire() {
        // Bound each sweep and let replicas divide the work without a leader.
        db.update("""
                WITH expired AS (
                  SELECT id FROM arena_match WHERE phase='PREPARING' AND wake_at IS NULL
                    AND created_at < now()-interval '2 minutes'
                  ORDER BY created_at LIMIT 250 FOR UPDATE SKIP LOCKED
                ), ended AS (
                  UPDATE arena_match SET phase='VOID',ended_at=now(),revision=revision+1,reason='NOT_READY'
                  WHERE id IN (SELECT id FROM expired) RETURNING id
                )
                UPDATE seat SET released_at=now() WHERE match_id IN (SELECT id FROM ended)
                """);
        db.update("""
                DELETE FROM invite WHERE id IN (SELECT id FROM invite WHERE expires_at < now()
                  ORDER BY expires_at LIMIT 250 FOR UPDATE SKIP LOCKED)
                """);
        db.update("""
                DELETE FROM guest WHERE id IN (
                  SELECT g.id FROM guest g WHERE expires_at < now()-interval '1 day'
                  AND NOT EXISTS(SELECT FROM seat WHERE guest_id=g.id)
                  AND NOT EXISTS(SELECT FROM race_member WHERE guest_id=g.id)
                  AND NOT EXISTS(SELECT FROM race_room WHERE host=g.id)
                  AND NOT EXISTS(SELECT FROM invite WHERE host=g.id)
                  ORDER BY expires_at LIMIT 250 FOR UPDATE SKIP LOCKED)
                """);
        db.update("""
                UPDATE guest SET handle='expired_guest' WHERE id IN (
                  SELECT id FROM guest WHERE expires_at < now()-interval '1 day'
                    AND handle <> 'expired_guest'
                  ORDER BY expires_at LIMIT 250 FOR UPDATE SKIP LOCKED)
                """);
    }
}
