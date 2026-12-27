package dev.codefight;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.*;
import java.util.*;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import static dev.codefight.ReplayPolicy.*;
import static org.springframework.http.HttpStatus.*;

@Service
class ReplayStore {
    record Batch(int first, List<Event> events) {}
    record Ack(int through) {}
    record Film(List<Event> events, String badge, int policy, Integer acceptedSeq) {}
    record Summary(UUID id, String title, long ended, String outcome) {}
    private static final int MAX_RAW = 1_048_576;
    private final JdbcTemplate db;
    private final SourceVault vault;
    private final ReplayPolicy policy;
    private final ObjectMapper json;

    ReplayStore(JdbcTemplate db, SourceVault vault, ReplayPolicy policy, ObjectMapper json) {
        this.db = db;
        this.vault = vault;
        this.policy = policy;
        this.json = json;
    }

    private static LobbyFailure missing() {
        return new LobbyFailure(NOT_FOUND,"Replay unavailable");
    }

    private byte[] pack(UUID id, byte[] raw) throws IOException {
        var buffer = new ByteArrayOutputStream();
        try (var zip = new GZIPOutputStream(buffer)) { zip.write(raw); }
        return vault.seal(id, buffer.toByteArray());
    }

    private List<Event> unpack(UUID id, byte[] payload, int size) {
        try (var zip = new GZIPInputStream(new ByteArrayInputStream(vault.open(id,payload)))) {
            if (size < 1 || size > 400000) throw missing();
            var raw = zip.readNBytes(size+1);
            if (raw.length != size) throw missing();
            return Arrays.asList(json.readValue(raw, Event[].class));
        } catch (IOException | IllegalStateException e) {
            throw missing();
        }
    }

    @Transactional
    Ack append(UUID match, UUID guest, Batch batch) throws IOException {
        var events = batch.events;
        if (batch.first < 1 || batch.first > 12000 || events == null || events.isEmpty()
                || events.size() > 32 || batch.first+events.size()-1 > 12000) throw invalid();
        // Serialize one player's writers independently of the match admission lock.
        var seats = db.queryForList("""
                SELECT s.seat_no FROM seat s JOIN arena_match m ON m.id=s.match_id
                WHERE s.match_id=? AND s.guest_id=? AND m.starts_at<=clock_timestamp()
                AND (m.phase IN ('LIVE','SETTLING') OR m.ended_at>now()-interval '15 seconds')
                FOR UPDATE OF s
                """,Integer.class,match,guest);
        if (seats.isEmpty()) throw missing();
        int seat = seats.getFirst();
        record Tail(int seq, int ms, int len, int bytes, int chunks) {}
        Tail tail = db.query("""
                SELECT last_seq,last_ms,model_length,sum(raw_bytes) OVER (),count(*) OVER ()
                FROM replay_chunk WHERE match_id=? AND seat_no=? ORDER BY first_seq DESC LIMIT 1
                """,(rs,i)->new Tail(rs.getInt(1),rs.getInt(2),rs.getInt(3),rs.getInt(4),rs.getInt(5)),
                match,seat).stream().findFirst().orElse(new Tail(0,0,-1,0,0));
        if (batch.first != tail.seq+1) {
            var stored = db.query("""
                    SELECT id,payload,raw_bytes FROM replay_chunk WHERE match_id=? AND seat_no=? AND first_seq=?
                    """,(rs,i)->unpack(rs.getObject(1,UUID.class),rs.getBytes(2),rs.getInt(3)),match,seat,batch.first);
            if (!stored.isEmpty() && events.equals(stored.getFirst())) return new Ack(tail.seq);
            throw new LobbyFailure(CONFLICT,"Unexpected replay sequence");
        }
        int len = tail.len, ms = tail.ms;
        for (var event : events) {
            if (event == null) throw invalid();
            len = event.validate(len,ms);
            ms = event.ms();
        }
        byte[] raw = json.writeValueAsBytes(events);
        if (raw.length > 400000 || raw.length+tail.bytes > MAX_RAW || tail.chunks >= 3800)
            throw new LobbyFailure(PAYLOAD_TOO_LARGE,"Replay budget reached");
        UUID id = UUID.randomUUID();
        int through = tail.seq + events.size();
        db.update("""
                INSERT INTO replay_chunk(id,match_id,seat_no,first_seq,last_seq,last_ms,model_length,raw_bytes,payload)
                VALUES (?,?,?,?,?,?,?,?,?)
                """,id,match,seat,batch.first,through,ms,len,raw.length,pack(id,raw));
        return new Ack(through);
    }

    List<Summary> history(UUID guest) {
        return db.query("""
                SELECT m.id,p.title,m.ended_at,CASE WHEN m.phase='VOID' THEN 'Void'
                  WHEN s.withdrawn THEN 'Withdrew'
                  WHEN m.race_id IS NOT NULL AND m.winner IS NULL THEN 'No winner'
                  WHEN m.winner IS NULL THEN 'Draw'
                  WHEN m.winner=s.seat_no THEN 'Win' ELSE 'Loss' END
                FROM seat s JOIN arena_match m ON m.id=s.match_id JOIN problem_revision p ON p.id=m.problem_id
                WHERE s.guest_id=? AND s.released_at IS NOT NULL AND m.ended_at>now()-interval '2 hours'
                AND EXISTS (SELECT FROM replay_chunk c WHERE c.match_id=m.id AND c.seat_no=s.seat_no)
                ORDER BY s.released_at DESC LIMIT 20
                """,(rs,i)->new Summary(rs.getObject(1,UUID.class),rs.getString(2),
                rs.getTimestamp(3).getTime(),rs.getString(4)),guest);
    }

    @Transactional(readOnly=true)
    Film watch(UUID match, UUID guest) {
        var events = new ArrayList<Event>();
        db.query("""
                SELECT c.id,c.payload,c.raw_bytes,c.first_seq FROM replay_chunk c
                JOIN seat s USING (match_id,seat_no) JOIN arena_match m ON m.id=s.match_id
                WHERE s.match_id=? AND s.guest_id=? AND s.released_at IS NOT NULL
                AND m.ended_at>now()-interval '2 hours' ORDER BY c.first_seq
                """,rs -> {
            if (rs.getInt(4) != events.size()+1) throw missing();
            events.addAll(unpack(rs.getObject(1,UUID.class),rs.getBytes(2),rs.getInt(3)));
        },match,guest);
        if (events.isEmpty()) throw missing();
        var solve = db.query("""
                SELECT CASE WHEN EXISTS (
                    SELECT FROM replay_chunk c WHERE c.match_id=a.match_id AND c.seat_no=a.seat_no
                    AND a.replay_seq BETWEEN c.first_seq AND c.last_seq
                    AND c.created_at BETWEEN a.received_at-interval '3 seconds' AND a.received_at+interval '3 seconds'
                ) THEN a.replay_seq END,a.language,a.digest,extract(epoch from a.received_at-m.starts_at)*1000
                FROM submission a JOIN seat s USING (match_id,seat_no) JOIN arena_match m ON m.id=s.match_id
                WHERE s.match_id=? AND s.guest_id=? AND a.status='AC' ORDER BY a.ordinal LIMIT 1
                """,(rs,i)->new Solve(rs.getInt(1),Judge.Language.valueOf(rs.getString(2)),
                rs.getBytes(3),rs.getLong(4)),match,guest).stream().findFirst().orElse(null);
        var input = db.queryForObject("""
                SELECT p.input_kind FROM arena_match m JOIN problem_revision p ON p.id=m.problem_id WHERE m.id=?
                """, String.class,match);
        return new Film(events,policy.badge(events,solve,ProblemBank.Input.valueOf(input)),1,solve == null || solve.seq() < 1 ? null : solve.seq());
    }

    @Scheduled(fixedDelay = 60000)
    @Transactional
    public void purge() {
        db.update("""
                DELETE FROM replay_chunk WHERE id IN (
                    SELECT c.id FROM replay_chunk c JOIN seat s USING (match_id,seat_no)
                    JOIN guest g ON g.id=s.guest_id WHERE g.expires_at<=now() OR c.created_at<=now()-interval '2 hours'
                    ORDER BY c.created_at LIMIT 2000 FOR UPDATE OF c SKIP LOCKED)
                """);
        db.update("""
                UPDATE submission SET diagnostic=NULL WHERE id IN (SELECT id FROM submission
                WHERE diagnostic IS NOT NULL AND finished_at<now()-interval '2 hours'
                ORDER BY finished_at LIMIT 500 FOR UPDATE SKIP LOCKED)
                """);
    }
}
