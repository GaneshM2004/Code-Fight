package dev.codefight;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

import static dev.codefight.Judge.*;
import static java.util.concurrent.TimeUnit.SECONDS;

/** Worker process only. No guest-provided data appears in a Docker argument or file on the host. */
final class DockerPool implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    record Phase(String image, Language language, boolean build, int mb, int cpuMs, int wallMs) {}
    private record Packet(byte[] data, String input) {}
    private record Slot(String name, Process process, BufferedInputStream output) {}
    private final Map<String,String> images = new HashMap<>();
    private final Map<Phase,BlockingQueue<Slot>> warm = new HashMap<>();
    private final Set<Slot> active = ConcurrentHashMap.newKeySet();
    private final ExecutorService io = Executors.newVirtualThreadPerTaskExecutor();
    private volatile boolean closing;

    private static List<Phase> stages(Language lang) {
        return switch (lang) {
            case c -> List.of(new Phase("gcc",lang,true,512,2000,4000),
                    new Phase("runtime",lang,false,256,600,1200));
            case cpp20 -> List.of(new Phase("gcc",lang,true,1024,5000,8000),
                    new Phase("runtime",lang,false,256,600,1200));
            case java21 -> List.of(new Phase("javac",lang,true,768,4000,6000),
                    new Phase("jvm",lang,false,512,1200,2000));
            case python3 -> List.of(new Phase("runtime",lang,false,256,1800,3000));
            case pypy3 -> List.of(new Phase("pypy",lang,false,384,1800,3000));
        };
    }

    DockerPool() throws Exception {
        for (var lang : Language.values()) {
            for (Phase p : stages(lang)) {
                warm.put(p, new ArrayBlockingQueue<>(1));
                if (images.containsKey(p.image)) continue;
                Process proc = new ProcessBuilder("docker","image","inspect","--format","{{.Id}}",
                        "codefight-" + p.image).redirectError(ProcessBuilder.Redirect.INHERIT).start();
                if (!proc.waitFor(10, SECONDS)) {
                    proc.destroyForcibly();
                    throw new IOException("Docker image lookup timed out");
                }
                String digest = proc.inputReader().readLine();
                if (digest == null || !digest.matches("sha256:[a-f0-9]{64}"))
                    throw new IOException("Missing image codefight-" + p.image);
                images.put(p.image, digest);
            }
        }
        warm.forEach((p, queue) -> io.submit(() -> replenish(p, queue)));
    }

    String imageIds(Language language) {
        return String.join(",", stages(language).stream().map(p -> images.get(p.image)).toList());
    }

    boolean ready() {
        return warm.values().stream().allMatch(q -> q.peek() != null && q.peek().process.isAlive());
    }

    private void replenish(Phase phase, BlockingQueue<Slot> queue) {
        while (!closing) {
            try {
                Slot slot = queue.peek();
                if (slot != null && !slot.process.isAlive() && queue.remove(slot)) active.remove(slot);
                if (queue.isEmpty()) {
                    Slot fresh = start(phase);
                    if (closing || !queue.offer(fresh)) destroy(fresh);
                }
                Thread.sleep(100);
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception error) {
                System.err.println("Sandbox unavailable " + phase + ": " + error.getMessage());
                try { Thread.sleep(3000); } catch (InterruptedException stop) { return; }
            }
        }
    }

    private Slot start(Phase p) throws Exception {
        String name = "cf-" + UUID.randomUUID();
        String phase = p.build ? "build" : "run";
        String profile = Path.of("runner", phase + ".json").toAbsolutePath().toString();
        String memory = p.mb + "m";
        var args = new ArrayList<>(List.of("docker","run","--rm","--pull=never","-i",
                "--name",name,"--label","codefight.sandbox=true","--log-driver=none",
                "--network=none","--read-only","--user=65532:65532","--cap-drop=ALL",
                "--security-opt=no-new-privileges=true","--security-opt=seccomp=" + profile,
                "--cgroupns=private","--ipc=private","--cpus=1","--memory=" + memory,
                "--memory-swap=" + memory,"--pids-limit=64","--ulimit=nofile=128:128",
                "--ulimit=core=0:0","--ulimit=fsize=8388608:8388608","--shm-size=4m",
                "--tmpfs=/work:rw,noexec,nosuid,nodev,size=32m,mode=1777",
                "--tmpfs=/tmp:rw,noexec,nosuid,nodev,size=32m,mode=1777",
                images.get(p.image),phase,p.language.name(),""+p.mb,""+p.cpuMs,""+p.wallMs));
        Process process = new ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        var slot = new Slot(name, process, new BufferedInputStream(process.getInputStream()));
        active.add(slot);
        try {
            String banner = io.submit(() -> line(slot.output)).get(30, SECONDS);
            if (!"READY".equals(banner)) throw new IOException("Sandbox failed preflight");
            return slot;
        } catch (Exception error) {
            destroy(slot);
            throw error;
        }
    }

    private static String line(InputStream input) throws IOException {
        var data = new ByteArrayOutputStream();
        while (data.size() < 3 * 1024 * 1024) {
            int b = input.read();
            if (b == -1) throw new EOFException("Missing sandbox response");
            if (b == '\n') return data.toString(StandardCharsets.UTF_8);
            data.write(b);
        }
        throw new IOException("Invalid sandbox frame");
    }

    Result execute(Language language, byte[] source, String input, Consumer<Result> progress) throws Exception {
        byte[] payload = source;
        long cpu = 0, peak = 0;
        for (Phase phase : stages(language)) {
            Slot slot = warm.get(phase).poll(8, SECONDS);
            if (slot == null) throw new IOException("No warm sandbox");
            try {
                Packet packet = new Packet(payload, phase.build ? "" : input);
                Future<Result> task = io.submit(() -> exchange(slot, packet, progress));
                Result result = task.get(phase.wallMs + 3000L, TimeUnit.MILLISECONDS);
                cpu += result.cpu();
                peak = Math.max(peak, result.peak());
                if (phase.build && result.status() == Signal.BUILT) {
                    if (result.data().length > 2097152) throw new IOException("Oversized artifact");
                    payload = result.data();
                } else {
                    return new Result(result.status(), result.data(), result.diagnostic(), cpu, peak);
                }
            } finally {
                destroy(slot);
            }
        }
        throw new IOException("No runtime result");
    }

    private Result exchange(Slot slot, Packet packet, Consumer<Result> progress) throws Exception {
        try (var stream = slot.process.getOutputStream()) {
            stream.write(JSON.writeValueAsBytes(packet));
            stream.write('\n');
        }
        while (true) {
            var result = JSON.readValue(line(slot.output), Result.class);
            if (result.status() == Signal.PROGRESS) {
                progress.accept(result);
                continue;
            }
            if (!slot.process.waitFor(2, SECONDS) || slot.process.exitValue() != 0)
                throw new IOException("Sandbox did not exit cleanly");
            return result;
        }
    }

    private void destroy(Slot slot) {
        if (!active.remove(slot)) return;
        try {
            if (slot.process.isAlive() || slot.process.exitValue() != 0) {
                var cleanup = new ProcessBuilder("docker","rm","-f",slot.name)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                if (!cleanup.waitFor(5, SECONDS)) cleanup.destroyForcibly();
            }
            slot.output.close();
        } catch (IOException | InterruptedException failure) {
            System.err.println("Check disposal of " + slot.name);
        } finally {
            if (slot.process.isAlive()) slot.process.destroyForcibly();
        }
    }

    @Override public void close() {
        closing = true;
        io.shutdownNow();
        active.forEach(this::destroy);
    }
}
