package dev.codefight;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.springframework.http.HttpStatus.*;

/** All actions lock the same room row as race admission, leave and start. */
@Service
@Transactional
class Groups {
    record Change(UUID room) {}
    record Person(UUID id,int slot,String handle,boolean host,boolean shared,boolean online,
                  boolean requested,boolean voted,boolean silenced) {}
    record Draft(UUID session,ArenaFrame.Problem problem,Judge.Language language,long revision,
                 long generation,UUID writer,boolean leased,String source,TeamJudge.Result result) {}
    record State(long stamp,UUID me,List<Person> members,boolean locked,List<GroupChat.Line> messages,Draft draft) {}
    record Command(UUID session,long generation,long revision,String source,Judge.Language language,
                   UUID target,UUID retry,String text,String line) {}
    enum Action { edit, renew, ask, give, claim, language, vote, run, submit, chat, report, remove, silence, kick }
    private record Access(UUID room,UUID guest,Person me,List<Person> people,boolean locked,Difficulty tier) {
        Person target(UUID id) {
            return people.stream().filter(p->p.id.equals(id)).findFirst().orElseThrow(Groups::denied);
        }
    }

    private final boolean enabled;
    private final JdbcTemplate db;
    private final GroupChat chat;
    private final TeamJudge team;
    private final SourceVault vault;
    private final ApplicationEventPublisher events;
    private final RateLimiter limits;
    private final JsonNode starters;

    Groups(JdbcTemplate db,GroupChat chat,TeamJudge team,SourceVault vault,ApplicationEventPublisher events,
           RateLimiter limits,ObjectMapper mapper,@Value("${arena.practice.enabled:true}") boolean enabled) throws IOException {
        this.db=db;
        this.chat=chat;
        this.team=team;
        this.vault=vault;
        this.events=events;
        this.limits=limits;
        this.enabled=enabled;
        try (var input=new ClassPathResource("starters.json").getInputStream()) {
            starters=mapper.readTree(input);
        }
    }

    boolean enabled() { return enabled; }
    void changed(UUID room) { events.publishEvent(new Change(room)); }
    private LobbyFailure conflict(String text) { return new LobbyFailure(CONFLICT,text); }
    private static LobbyFailure denied() { return new LobbyFailure(FORBIDDEN,"No access to this room action."); }
    boolean started(UUID room) {
        return db.queryForObject("SELECT EXISTS(SELECT FROM practice WHERE room_id=? AND expires_at>now())",Boolean.class,room);
    }

    void finish(UUID room) {
        db.update("DELETE FROM practice WHERE room_id=?",room);
        db.update("UPDATE race_member SET shared=false,voted=false,requested=false WHERE room_id=?",room);
        changed(room);
    }

    void clear(UUID room) {
        finish(room);
        if (enabled) chat.clear(room);
    }

    void sweep() {
        db.queryForList("""
                SELECT r.id FROM race_room r JOIN practice p ON p.room_id=r.id
                WHERE p.expires_at<=now() FOR UPDATE OF r SKIP LOCKED
                """,UUID.class).forEach(this::finish);
        db.update("""
                UPDATE practice_job SET status='ERROR',source_enc=NULL,lease=NULL
                WHERE status='RUNNING' AND created_at<=now()-interval '60 seconds'
                """);
    }

    void begin(UUID room,Difficulty tier) {
        if (started(room)) throw conflict("Practice already started.");
        var host=db.queryForList("""
                SELECT m.member_id FROM race_room r JOIN race_member m ON r.host=m.guest_id AND r.id=m.room_id
                WHERE r.id=? AND r.practice AND m.shared AND
                (SELECT count(*) FROM race_member WHERE room_id=r.id AND shared AND seen_at>now()-interval '30 seconds')>=2
                AND NOT EXISTS(SELECT FROM race_member WHERE room_id=r.id AND NOT shared)
                """,UUID.class,room);
        if (host.isEmpty()) throw conflict("At least two players must be online and everyone must confirm sharing.");
        next(room,host.getFirst(),tier);
    }

    private void next(UUID room,UUID writer,Difficulty tier) {
        String problem=db.queryForObject("""
                SELECT id FROM problem_revision WHERE published AND (?='ANY' OR difficulty=?)
                ORDER BY CASE WHEN id=(SELECT problem_id FROM practice WHERE room_id=?) THEN 1 ELSE 0 END,
                         random() LIMIT 1
                """,String.class,tier.name(),tier.name(),room);
        db.update("DELETE FROM practice WHERE room_id=?",room);
        db.update("INSERT INTO practice(room_id,id,problem_id,writer) VALUES (?,?,?,?)",room,UUID.randomUUID(),problem,writer);
        db.update("UPDATE race_member SET requested=false,voted=false WHERE room_id=?",room);
    }

    private Access access(UUID room,UUID guest) {
        if (!enabled) throw denied();
        var tier=db.query("SELECT difficulty FROM race_room WHERE id=? AND closed_at IS NULL FOR UPDATE",
                (rs,i)->Difficulty.valueOf(rs.getString(1)),room).stream().findFirst().orElseThrow(Groups::denied);
        record Member(UUID guest,Person person) {}
        var people=db.query("""
                SELECT m.member_id,m.slot,g.handle,r.host=m.guest_id,m.shared,
                    m.seen_at>now()-interval '30 seconds',m.requested,m.voted,m.silenced,m.guest_id
                FROM race_member m JOIN race_room r ON r.id=m.room_id JOIN guest g ON g.id=m.guest_id
                WHERE m.room_id=? AND g.expires_at>clock_timestamp() ORDER BY m.slot
                """,(rs,i)->new Member(rs.getObject(10,UUID.class),new Person(rs.getObject(1,UUID.class),rs.getInt(2),
                rs.getString(3),rs.getBoolean(4),rs.getBoolean(5),rs.getBoolean(6),rs.getBoolean(7),
                rs.getBoolean(8),rs.getBoolean(9))),room);
        var me=people.stream().filter(m->m.guest.equals(guest)).findFirst().orElseThrow(Groups::denied).person;
        boolean locked=db.queryForObject("""
                SELECT EXISTS(SELECT FROM arena_match WHERE race_id=? AND ended_at IS NULL)
                """,Boolean.class,room);
        return new Access(room,guest,me,people.stream().map(Member::person).toList(),locked,tier);
    }

    void authorize(UUID room,UUID guest) { access(room,guest); }

    private Draft draft(UUID room) {
        return db.query("""
                SELECT s.id AS session,s.language,s.revision,s.generation,s.writer,s.lease_until>clock_timestamp() leased,
                       p.*, (SELECT source_enc FROM practice_edit WHERE session_id=s.id AND language=s.language
                             ORDER BY revision DESC LIMIT 1) AS source
                FROM practice s JOIN problem_revision p ON p.id=s.problem_id
                WHERE s.room_id=? AND s.expires_at>clock_timestamp()
                """,(rs,i)->{
            var session=rs.getObject("session",UUID.class);
            var language=Judge.Language.valueOf(rs.getString("language"));
            var problem=RoomViews.problem(rs);
            var encrypted=rs.getBytes("source");
            String source=encrypted==null ? starters.get(problem.inputKind().name()).get(language.name()).asText()
                    : new String(vault.open(session,encrypted),UTF_8);
            return new Draft(session,problem,language,rs.getLong("revision"),rs.getLong("generation"),
                    rs.getObject("writer",UUID.class),rs.getBoolean("leased"),source,team.result(session));
        },room).stream().findFirst().orElse(null);
    }

    State state(UUID room,UUID guest) {
        var a=access(room,guest);
        long stamp=db.queryForObject("SELECT (extract(epoch FROM clock_timestamp())*1000000)::bigint",Long.class);
        return new State(stamp,a.me.id,a.people,a.locked,a.locked ? List.of() : chat.read(room,a.me.host),
                a.me.shared && !a.locked ? draft(room) : null);
    }

    long act(UUID room,UUID guest,Action action,Command c) {
        var a=access(room,guest);
        if (a.locked) throw conflict("Chat is paused until race results are final.");
        switch (action) {
            case chat -> chat.send(room,guest,a.me,c.retry,c.text);
            case report -> chat.moderate(room,guest,c.line,false);
            case remove -> {
                if (!a.me.host) throw denied();
                chat.moderate(room,guest,c.line,true);
            }
            case silence, kick -> {
                if (!a.me.host || a.target(c.target).host) throw denied();
                if (action==Action.kick) {
                    db.update("DELETE FROM race_member WHERE room_id=? AND member_id=?",room,c.target);
                    db.update("DELETE FROM race_invite WHERE room_id=?",room);
                } else db.update("UPDATE race_member SET silenced=NOT silenced WHERE member_id=?",c.target);
            }
            default -> {
                if (!a.me.shared) throw denied();
                var d=draft(room);
                if (d==null || !d.session.equals(c.session)) throw conflict("Question changed. Resync the room.");
                long revision=practice(a,d,action,c);
                if (action!=Action.renew) changed(room);
                return revision;
            }
        }
        changed(room);
        return 0;
    }

    private long practice(Access a,Draft d,Action action,Command c) {
        if (action==Action.ask) {
            db.update("UPDATE race_member SET requested=true WHERE member_id=?",a.me.id);
            return d.revision;
        }
        if (action==Action.vote) {
            db.update("UPDATE race_member SET voted=true WHERE member_id=?",a.me.id);
            var active=a.people.stream().filter(p->p.shared && p.online).toList();
            if (active.size()>=2 && active.stream().filter(p->p.voted || p.id.equals(a.me.id)).count()>active.size()/2)
                next(a.room,a.me.id,a.tier);
            return d.revision;
        }
        if (d.generation!=c.generation) throw conflict("Control changed. Resync the room.");
        if (action==Action.give || action==Action.claim) {
            if (action==Action.give && !a.me.host && !(d.writer.equals(a.me.id) && d.leased)) throw denied();
            if (action==Action.claim && !a.me.host && d.leased && a.people.stream().anyMatch(p->p.id.equals(d.writer)))
                throw denied();
            var to=action==Action.give ? a.target(c.target) : a.me;
            if (!to.shared || !to.online) throw conflict("Choose an online teammate who confirmed sharing.");
            db.update("""
                    UPDATE practice SET writer=?,generation=generation+1,lease_until=clock_timestamp()+interval '15 seconds'
                    WHERE id=?
                    """,to.id,d.session);
            db.update("UPDATE race_member SET requested=false WHERE member_id=?",to.id);
            return d.revision;
        }
        if (!d.writer.equals(a.me.id) || !d.leased) throw conflict("Editing control expired or changed.");
        if (action!=Action.renew && c.revision!=d.revision) throw conflict("Draft changed. Resync before editing.");
        if (db.update("""
                UPDATE practice SET lease_until=clock_timestamp()+interval '15 seconds'
                WHERE id=? AND lease_until>clock_timestamp() AND expires_at>clock_timestamp()
                """,d.session)==0) throw conflict("Editing control expired.");
        switch (action) {
            case edit -> {
                if (c.source==null || c.source.getBytes(UTF_8).length>65536)
                    throw new LobbyFailure(PAYLOAD_TOO_LARGE,"Maximum draft size is 64 KiB.");
                db.update("INSERT INTO practice_edit VALUES (?,?,?,?)",d.session,d.language.name(),d.revision+1,
                        vault.seal(d.session,c.source.getBytes(UTF_8)));
                db.update("""
                        DELETE FROM practice_edit WHERE session_id=? AND language=? AND revision IN
                          (SELECT revision FROM practice_edit WHERE session_id=? AND language=? ORDER BY revision DESC OFFSET 5)
                        """,d.session,d.language.name(),d.session,d.language.name());
                db.update("UPDATE practice SET revision=revision+1 WHERE id=?",d.session);
            }
            case language -> {
                if (c.language==null) throw new LobbyFailure(BAD_REQUEST,"Choose a language.");
                db.update("UPDATE practice SET language=?,revision=revision+1 WHERE id=?",c.language.name(),d.session);
            }
            case run, submit -> {
                limits.require("team:"+a.guest);
                team.enqueue(d.session,d.revision,d.language,d.source,action==Action.submit);
                return d.revision;
            }
            case renew -> { return d.revision; }
            default -> throw denied();
        }
        return d.revision+1;
    }
}
