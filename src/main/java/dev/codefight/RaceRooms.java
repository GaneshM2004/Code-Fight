package dev.codefight;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static org.springframework.http.HttpStatus.*;

/** Room membership outlives any one match. Serialize membership and roster changes on the room row. */
@Service
@Transactional
class RaceRooms {
    record Ticket(UUID id,String fragment) {}
    record Preview(Difficulty difficulty,int capacity,int members,boolean playing,boolean practice) {}
    record Member(int slot,String handle,boolean ready,boolean online,boolean host,boolean me,boolean shared) {}
    record Snapshot(UUID id,Difficulty difficulty,int capacity,int round,List<Member> members,
                    UUID match,Integer seat,boolean playing,Long linkExpiry,
                    List<ArenaFrame.Player> results,String reason,String fragment,boolean practice,boolean practicing,boolean collaboration) {}
    enum Action { sync, ready, unready, start, rotate, revoke, leave, difficulty, practice, consent, begin, finish }
    record Command(Integer round,String difficulty) {}
    private record Room(UUID id,UUID host,int capacity,Difficulty difficulty,int round,boolean practice) {}
    private final JdbcTemplate db;
    private final Lobby lobby;
    private final RoomViews views;

    private final Groups groups;
    RaceRooms(JdbcTemplate db,Lobby lobby,RoomViews views,Groups groups) {
        this.groups=groups;
        this.db=db;
        this.lobby=lobby;
        this.views=views;
    }

    private LobbyFailure gone() { return new LobbyFailure(GONE,"Race room or invite unavailable"); }
    private LobbyFailure conflict(String message) { return new LobbyFailure(CONFLICT,message); }

    Ticket create(UUID guest,Difficulty tier,int capacity) {
        return create(guest,tier,capacity,false);
    }

    Ticket create(UUID guest,Difficulty tier,int capacity,boolean practice) {
        if (practice && (!groups.enabled() || capacity>6)) throw conflict("Practice supports up to six teammates");
        if (capacity<2 || capacity>8) throw new LobbyFailure(BAD_REQUEST,"Choose 2 to 8 players");
        lobby.requireAvailable(guest);
        var id=UUID.randomUUID();
        db.update("INSERT INTO race_room(id,host,capacity,difficulty,practice) VALUES (?,?,?,?,?)",id,guest,capacity,tier.name(),practice);
        db.update("INSERT INTO race_member(room_id,guest_id,slot) VALUES (?,?,1)",id,guest);
        return new Ticket(id,rotate(id));
    }

    private String rotate(UUID id) {
        var secret=Tokens.issue();
        db.update("""
                INSERT INTO race_invite(room_id,digest,expires_at) VALUES (?,?,clock_timestamp()+interval '15 minutes')
                ON CONFLICT (room_id) DO UPDATE SET digest=excluded.digest,expires_at=excluded.expires_at
                """,id,Tokens.digest(secret));
        return "#race="+secret;
    }

    @Transactional(readOnly=true)
    Preview preview(String token) {
        return db.query("""
                SELECT r.difficulty,r.capacity,(SELECT count(*) FROM race_member WHERE room_id=r.id),
                    EXISTS(SELECT FROM arena_match WHERE race_id=r.id AND ended_at IS NULL),r.practice
                FROM race_invite i JOIN race_room r ON r.id=i.room_id
                WHERE i.digest=? AND i.expires_at>clock_timestamp() AND r.closed_at IS NULL
                """,(rs,i)->new Preview(Difficulty.valueOf(rs.getString(1)),rs.getInt(2),rs.getInt(3),
                rs.getBoolean(4),rs.getBoolean(5)),Tokens.digest(token)).stream().findFirst().orElseThrow(this::gone);
    }

    private Room lock(UUID id) {
        return db.query("""
                SELECT host,capacity,difficulty,round_no,practice FROM race_room WHERE id=? AND closed_at IS NULL FOR UPDATE
                """,(rs,i)->new Room(id,rs.getObject(1,UUID.class),rs.getInt(2),
                Difficulty.valueOf(rs.getString(3)),rs.getInt(4),rs.getBoolean(5)),id).stream().findFirst().orElseThrow(this::gone);
    }

    Ticket join(UUID guest,String token) {
        byte[] digest=Tokens.digest(token);
        var id=db.queryForList("SELECT room_id FROM race_invite WHERE digest=?",UUID.class,digest)
                .stream().findFirst().orElseThrow(this::gone);
        var room=lock(id);
        if (db.queryForList("""
                SELECT room_id FROM race_invite WHERE room_id=? AND digest=? AND expires_at>clock_timestamp()
                """,UUID.class,id,digest).isEmpty()) throw gone();
        if (room.practice && !groups.enabled()) throw gone();
        if (member(id,guest)) return new Ticket(id,null);
        lobby.requireAvailable(guest);
        Integer slot=db.queryForObject("""
                SELECT min(n) FROM generate_series(1,?) n WHERE NOT EXISTS (
                    SELECT FROM race_member WHERE room_id=? AND slot=n)
                """,Integer.class,room.capacity,id);
        if (slot==null) throw conflict("Race room is full");
        db.update("INSERT INTO race_member(room_id,guest_id,slot) VALUES (?,?,?)",id,guest,slot);
        groups.changed(id);
        return new Ticket(id,null);
    }

    private boolean member(UUID room,UUID guest) {
        return Boolean.TRUE.equals(db.queryForObject(
                "SELECT EXISTS(SELECT FROM race_member WHERE room_id=? AND guest_id=?)",Boolean.class,room,guest));
    }

    // Prefer the current host while present, then the longest-present active member.
    private Room maintain(Room room) {
        UUID id=room.id;
        db.update("""
                DELETE FROM race_member p WHERE room_id=? AND seen_at<now()-interval '2 minutes'
                  AND NOT EXISTS(SELECT FROM seat WHERE guest_id=p.guest_id AND released_at IS NULL)
                """,id);
        db.update("UPDATE race_member SET ready=false WHERE room_id=? AND ready AND seen_at<now()-interval '30 seconds'",id);
        var candidates=db.queryForList("""
                SELECT p.guest_id FROM race_member p JOIN guest g ON g.id=p.guest_id
                WHERE room_id=? AND g.expires_at>now()
                ORDER BY (seen_at>=now()-interval '30 seconds') DESC,(guest_id=?) DESC,joined_at,slot LIMIT 1
                """,UUID.class,id,room.host);
        if (candidates.isEmpty()) {
            db.update("DELETE FROM race_invite WHERE room_id=?",id);
            db.update("DELETE FROM race_member WHERE room_id=?",id);
            groups.clear(id);
            db.update("UPDATE race_room SET host=NULL,closed_at=now() WHERE id=?",id);
            return null;
        }
        if (candidates.getFirst().equals(room.host)) return room;
        groups.changed(id);
        db.update("UPDATE race_room SET host=? WHERE id=?",candidates.getFirst(),id);
        db.update("DELETE FROM race_invite WHERE room_id=?",id);
        return lock(id);
    }

    void sweep() {
        var rooms=db.queryForList("""
                SELECT id FROM race_room r WHERE closed_at IS NULL AND EXISTS (
                    SELECT FROM race_member p WHERE p.room_id=r.id AND p.seen_at<now()-interval '30 seconds'
                    AND (p.guest_id=r.host OR p.ready OR p.seen_at<now()-interval '2 minutes'))
                ORDER BY id LIMIT 64 FOR UPDATE SKIP LOCKED
                """,UUID.class);
        for (var id:rooms) maintain(lock(id));
        groups.sweep();
    }

    Snapshot update(UUID id,UUID guest,Action action,Command command) {
        Room room=lock(id);
        if (!member(id,guest)) throw gone();
        room=maintain(room);
        if (room==null || db.update("UPDATE race_member SET seen_at=clock_timestamp() WHERE room_id=? AND guest_id=?",
                id,guest)==0) throw gone();
        if (action!=Action.sync) groups.changed(id);
        if (action==Action.leave) {
            // A solver can leave the group without giving up a recorded place.
            db.update("""
                    UPDATE seat s SET released_at=clock_timestamp()
                    WHERE guest_id=? AND released_at IS NULL AND EXISTS (
                        SELECT FROM submission a JOIN arena_match m ON m.id=a.match_id
                        WHERE a.match_id=s.match_id AND a.seat_no=s.seat_no AND m.race_id=? AND a.status='AC')
                    """,guest,id);
            if (!db.queryForList("SELECT seat_no FROM seat WHERE guest_id=? AND released_at IS NULL",
                    Integer.class,guest).isEmpty()) throw conflict("Withdraw from the race first");
            db.update("DELETE FROM race_member WHERE room_id=? AND guest_id=?",id,guest);
            maintain(room);
            return null;
        }
        boolean host=room.host.equals(guest);
        if (!host && action!=Action.sync && action!=Action.ready && action!=Action.unready && action!=Action.consent)
            throw new LobbyFailure(FORBIDDEN,"Only the host can do that");
        String fragment=null;
        if (room.practice && !groups.enabled() && action!=Action.sync)
            throw conflict("Practice is paused");
        if (action==Action.rotate) fragment=rotate(id);
        else if (action==Action.revoke) db.update("DELETE FROM race_invite WHERE room_id=?",id);
        else if (action!=Action.sync) {
            if (!Objects.equals(command.round,room.round) || !db.queryForList(
                    "SELECT id FROM arena_match WHERE race_id=? AND ended_at IS NULL",UUID.class,id).isEmpty())
                throw conflict("Round has changed. Refresh the roster.");
            if (action==Action.practice) {
                if (!groups.enabled() || room.practice) throw conflict("Practice unavailable");
                if (db.queryForObject("SELECT max(slot) FROM race_member WHERE room_id=?",Integer.class,id)>6)
                    throw conflict("Practice needs seats 1 to 6. Create a new practice group.");
                db.update("UPDATE race_room SET practice=true,capacity=least(capacity,6) WHERE id=?",id);
                db.update("UPDATE race_member SET ready=false,shared=false WHERE room_id=?",id);
                db.update("DELETE FROM race_invite WHERE room_id=?",id);
                room=lock(id);
            } else if (action==Action.consent && room.practice && groups.enabled()) {
                db.update("UPDATE race_member SET shared=true WHERE guest_id=?",guest);
            } else if (action==Action.begin && room.practice && groups.enabled()) {
                groups.begin(id,room.difficulty);
            } else if (action==Action.finish && room.practice) {
                groups.finish(id);
            } else if (action==Action.difficulty && !groups.started(id)) {
                var tier=Difficulty.parse(command.difficulty);
                db.update("UPDATE race_room SET difficulty=? WHERE id=?",tier.name(),id);
                db.update("UPDATE race_member SET ready=false WHERE room_id=?",id);
                room=lock(id);
            } else {
                if (room.practice) throw conflict("This is a practice group");
                if (!room.difficulty.name().equals(command.difficulty)) throw conflict("Difficulty changed");
                if (action==Action.start) {
                    start(room);
                    room=lock(id);
                } else db.update("UPDATE race_member SET ready=? WHERE guest_id=?",action==Action.ready,guest);
            }
        }
        return snapshot(room,guest,fragment);
    }

    private void start(Room room) {
        UUID match=UUID.randomUUID();
        db.update("""
                INSERT INTO arena_match(id,mode,race_id,round_no,phase,difficulty,minutes,wake_at)
                VALUES (?,'PRIVATE',?,?,'PREPARING',?,?,clock_timestamp()+interval '30 seconds')
                """,match,room.id,room.round+1,room.difficulty.name(),room.difficulty.minutes);
        var participants=db.queryForList("""
                INSERT INTO seat(match_id,seat_no,guest_id)
                SELECT ?,p.slot,p.guest_id FROM race_member p JOIN guest g ON g.id=p.guest_id
                WHERE p.room_id=? AND p.ready AND p.seen_at>=now()-interval '30 seconds'
                  AND g.expires_at>now() RETURNING guest_id
                """,UUID.class,match,room.id);
        if (participants.size()<2 || !participants.contains(room.host))
            throw conflict("The host and at least one other player must be ready");
        db.update("UPDATE race_room SET round_no=round_no+1 WHERE id=?",room.id);
        db.update("UPDATE race_member SET ready=false WHERE room_id=?",room.id);
    }

    private Snapshot snapshot(Room room,UUID guest,String fragment) {
        var members=db.query("""
                SELECT slot,handle,ready,seen_at>=now()-interval '30 seconds',guest_id,shared
                FROM race_member JOIN guest ON guest.id=guest_id WHERE room_id=? ORDER BY slot
                """,(rs,i)->new Member(rs.getInt(1),rs.getString(2),rs.getBoolean(3),rs.getBoolean(4),
                room.host.equals(rs.getObject(5)),guest.equals(rs.getObject(5)),rs.getBoolean(6)),room.id);
        Long expiry=db.queryForObject("""
                SELECT extract(epoch FROM max(expires_at))*1000 FROM race_invite
                WHERE room_id=? AND expires_at>clock_timestamp()
                """,Long.class,room.id);
        record Last(UUID id,boolean playing,Integer seat,String reason) {}
        var last=db.query("""
                SELECT m.id,m.ended_at IS NULL,s.seat_no,m.reason FROM arena_match m
                LEFT JOIN seat s ON s.match_id=m.id AND s.guest_id=? AND s.released_at IS NULL
                WHERE m.race_id=? AND m.round_no=?
                """,(rs,i)->new Last(rs.getObject(1,UUID.class),rs.getBoolean(2),
                rs.getObject(3,Integer.class),rs.getString(4)),guest,room.id,room.round)
                .stream().findFirst().orElse(null);
        boolean playing=last!=null && last.playing;
        return new Snapshot(room.id,room.difficulty,room.capacity,room.round,members,
                last==null ? null : last.id,playing ? last.seat : null,playing,expiry,
                last!=null && !playing ? views.read(last.id).players() : List.of(),
                last==null ? null : last.reason,fragment,room.practice,room.practice && groups.started(room.id),groups.enabled());
    }
}
