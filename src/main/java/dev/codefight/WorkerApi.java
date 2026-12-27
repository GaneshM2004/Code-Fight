package dev.codefight;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/judge")
class WorkerApi {
    private final Rounds rounds;
    private final JudgeQueue queue;

    private final CodeRuns runs;

    private final TeamJudge team;

    WorkerApi(Rounds rounds, JudgeQueue queue, CodeRuns runs, TeamJudge team) {
        this.team = team;
        this.runs = runs;
        this.rounds = rounds;
        this.queue = queue;
    }

    @PostMapping("/heartbeat")
    void heartbeat(@RequestAttribute("workerAuthenticated") boolean authenticated) {
        queue.heartbeat();
    }

    @PostMapping("/next")
    Judge.Task take(@RequestAttribute("workerAuthenticated") boolean authenticated) {
        var delivery = queue.take();
        if (delivery == null) {
            var run = runs.take();
            return run != null ? run : team.take();
        }
        var task = rounds.claim(delivery);
        if (task == null) queue.acknowledge(delivery.entry());
        return task;
    }

    @PostMapping("/report")
    boolean report(@RequestAttribute("workerAuthenticated") boolean authenticated, @RequestBody Judge.Report report) {
        var result = report.result();
        if (result == null || result.status() == null || result.status()==Judge.Signal.BUILT
                || result.data()==null || result.data().length>262144 || result.cpu()<0 || result.peak()<0
                || result.diagnostic()==null || result.diagnostic().length()>4096
                || report.entry()==null || !report.entry().matches("team|run|[0-9]+-[0-9]+"))
            throw new LobbyFailure(HttpStatus.BAD_REQUEST,"Invalid verdict");
        if ("team".equals(report.entry())) return team.report(report);
        if ("run".equals(report.entry())) return runs.report(report);
        boolean current = rounds.report(report);
        if (result.status() != Judge.Signal.PROGRESS) queue.acknowledge(report.entry());
        return current;
    }
}
