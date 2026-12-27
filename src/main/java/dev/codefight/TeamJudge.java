package dev.codefight;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.springframework.http.HttpStatus.*;

@Service
@Transactional
class TeamJudge {
    record Result(long revision,String language,boolean hidden,String status,int passed,String output) {}
    private final JdbcTemplate db;
    private final SourceVault vault;
    private final ProblemBank bank;
    private final JudgeQueue queue;
    private final org.springframework.context.ApplicationEventPublisher events;

    TeamJudge(JdbcTemplate db,SourceVault vault,ProblemBank bank,JudgeQueue queue,
              org.springframework.context.ApplicationEventPublisher events) {
        this.db=db;
        this.vault=vault;
        this.bank=bank;
        this.queue=queue;
        this.events=events;
    }

    void enqueue(UUID session,long revision,Judge.Language language,String source,boolean hidden) {
        if (source.isBlank()) throw new LobbyFailure(BAD_REQUEST,"Write a solution first.");
        if (!queue.available() || db.queryForObject(
                "SELECT count(*) FROM practice_job WHERE status='RUNNING'",Integer.class)>=32)
            throw new LobbyFailure(SERVICE_UNAVAILABLE,"Judge busy. Try again shortly.");
        var id=UUID.randomUUID();
        db.update("DELETE FROM practice_job WHERE session_id=? AND status<>'RUNNING'",session);
        if (db.update("""
                INSERT INTO practice_job(session_id,id,revision,language,source_enc,hidden)
                VALUES (?,?,?,?,?,?) ON CONFLICT DO NOTHING
                """,session,id,revision,language.name(),vault.seal(id,source.getBytes(UTF_8)),hidden)==0)
            throw new LobbyFailure(CONFLICT,"A team run is already in progress.");
    }

    Result result(UUID session) {
        return db.query("""
                SELECT revision,language,hidden,status,passed,output_enc,id FROM practice_job WHERE session_id=?
                """,(rs,i)->new Result(rs.getLong(1),rs.getString(2),rs.getBoolean(3),rs.getString(4),rs.getInt(5),
                rs.getBytes(6)==null ? "" : new String(vault.open(rs.getObject(7,UUID.class),rs.getBytes(6)),UTF_8)),
                session).stream().findFirst().orElse(null);
    }

    private ProblemBank.Manifest tests(UUID session) {
        return db.queryForObject("""
                SELECT p.id,p.generator_ref,p.input_kind FROM practice s JOIN problem_revision p ON p.id=s.problem_id
                WHERE s.id=?
                """,(rs,i)->bank.generate(session,rs.getString(1),ProblemBank.Generator.valueOf(rs.getString(2)),
                ProblemBank.Input.valueOf(rs.getString(3))),session);
    }

    Judge.Task take() {
        var lease=UUID.randomUUID();
        return db.query("""
                UPDATE practice_job SET lease=? WHERE id=(
                  SELECT j.id FROM practice_job j JOIN practice s ON s.id=j.session_id
                  WHERE j.status='RUNNING' AND j.lease IS NULL AND s.expires_at>now()
                  AND j.created_at>now()-interval '60 seconds'
                  ORDER BY j.created_at LIMIT 1 FOR UPDATE OF j SKIP LOCKED)
                RETURNING id,session_id,language,source_enc,hidden
                """,(rs,i)->{
            var job=rs.getObject(1,UUID.class);
            var session=rs.getObject(2,UUID.class);
            String input=rs.getBoolean(5) ? Judge.stdin(tests(session)) :
                    db.queryForObject("""
                            SELECT sample_input FROM practice s JOIN problem_revision p ON p.id=s.problem_id
                            WHERE s.id=?
                            """,String.class,session).strip()+"\n";
            return new Judge.Task(job,lease,"team",Judge.Language.valueOf(rs.getString(3)),
                    vault.open(job,rs.getBytes(4)),input);
        },lease).stream().findFirst().orElse(null);
    }

    boolean report(Judge.Report report) {
        record Job(UUID session,UUID room,boolean hidden) {}
        var row=db.query("""
                SELECT j.session_id,s.room_id,j.hidden FROM practice_job j JOIN practice s ON s.id=j.session_id
                WHERE j.id=? AND j.lease=? AND j.status='RUNNING' AND s.expires_at>now()
                    AND j.created_at>now()-interval '60 seconds' FOR UPDATE OF j
                """,(rs,i)->new Job(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getBoolean(3)),
                report.id(),report.lease()).stream().findFirst().orElse(null);
        if (row==null) return false;
        var result=report.result();
        if (result.status()==Judge.Signal.PROGRESS) return true;
        var score=row.hidden ? Judge.compare(tests(row.session),result) : new Judge.Score(0,result.status().name());
        // Only a public sample run may echo stdout. Never expose hidden inputs through program output.
        String text=result.status()==Judge.Signal.CE ? result.diagnostic() :
                !row.hidden && result.status()==Judge.Signal.OUTPUT ? new String(result.data(),UTF_8) : "";
        if (text.length()>4096) text=text.substring(0,4096)+"\n[truncated]";
        db.update("""
                UPDATE practice_job SET status=?,passed=?,source_enc=NULL,lease=NULL,output_enc=? WHERE id=?
                """,score.status(),score.passed(),vault.seal(report.id(),text.getBytes(UTF_8)),report.id());
        events.publishEvent(new Groups.Change(row.room));
        return true;
    }
}
