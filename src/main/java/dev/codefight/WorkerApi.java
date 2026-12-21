package dev.codefight;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/judge")
class WorkerApi {
    private final Rounds rounds;
    private final JudgeQueue queue;

    WorkerApi(Rounds rounds, JudgeQueue queue) {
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
        if (delivery == null) return null;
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
                || !report.entry().matches("[0-9]+-[0-9]+"))
            throw new LobbyFailure(HttpStatus.BAD_REQUEST,"Invalid verdict");
        boolean current = rounds.report(report);
        if (result.status() != Judge.Signal.PROGRESS) queue.acknowledge(report.entry());
        return current;
    }
}
