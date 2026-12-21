package dev.codefight;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static dev.codefight.Judge.*;

/** Separate process. No database or Redis credentials, no inbound port. */
final class JudgeWorker {
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(2)).build();
    private final String token;
    private final URI base;
    private final DockerPool pool;

    private JudgeWorker(DockerPool pool) throws IOException {
        this.pool = pool;
        base = URI.create(System.getenv().getOrDefault("JUDGE_API","http://127.0.0.1:8080") + "/internal/judge/");
        if (!"https".equals(base.getScheme()) && !"127.0.0.1".equals(base.getHost()))
            throw new IllegalArgumentException("Remote judge connections require HTTPS");
        token = WorkerKey.credential();
    }

    private <T> T post(String path, Object payload, Class<T> type) throws IOException, InterruptedException {
        var req = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(4))
                .header("Authorization","Bearer " + token).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(payload))).build();
        var reply = client.send(req,HttpResponse.BodyHandlers.ofByteArray());
        if (reply.statusCode()!=200) throw new IOException(path + " returned " + reply.statusCode());
        return reply.body().length==0 ? null : mapper.readValue(reply.body(),type);
    }

    private boolean send(Task task, Result result) throws Exception {
        return post("report",new Report(task.id(),task.lease(),task.entry(),
                pool.imageIds(task.language()),result),Boolean.class);
    }

    private void loop() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                Task task = post("next",null,Task.class);
                if (task == null) {
                    Thread.sleep(150);
                    continue;
                }
                long start = System.nanoTime();
                Result result;
                try {
                    result = pool.execute(task.language(),task.source(),task.input(), progress -> {
                        try {
                            if (!send(task,progress)) throw new IllegalStateException("Expired attempt");
                        } catch (Exception failure) { throw new IllegalStateException(failure); }
                    });
                } catch (Exception failure) {
                    System.err.println("Execution infrastructure failure for " + task.id() + ": " + failure.getClass());
                    result = new Result(Signal.ERROR,new byte[0],"",0,0);
                }
                send(task,result);
                System.out.printf("job=%s language=%s signal=%s duration_ms=%d%n", task.id(),task.language(),
                        result.status(),(System.nanoTime()-start)/1000000);
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
            } catch (Exception failure) {
                System.err.println("Worker retry: " + failure.getClass().getSimpleName());
                try { Thread.sleep(1500); } catch (InterruptedException stop) { return; }
            }
        }
    }

    static void run() throws Exception {
        try (var pool = new DockerPool(); var threads = Executors.newScheduledThreadPool(3)) {
            var worker = new JudgeWorker(pool);
            Runtime.getRuntime().addShutdownHook(new Thread(pool::close));
            while (!pool.ready()) Thread.sleep(200);
            System.out.println("All sandbox profiles passed preflight");
            threads.scheduleWithFixedDelay(() -> {
                try { worker.post("heartbeat",null,Void.class); }
                catch (Exception failure) { System.err.println("Judge heartbeat unavailable: " + failure.getMessage()); }
            },0,3,TimeUnit.SECONDS);
            threads.submit(worker::loop);
            worker.loop();
        }
    }
}
