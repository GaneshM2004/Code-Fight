package dev.codefight;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

final class Judge {
    enum Language { c, cpp20, java21, python3, pypy3 }
    enum Signal { BUILT, PROGRESS, OUTPUT, CE, RE, TLE, MLE, OLE, ERROR }
    record Request(@NotNull UUID requestId, @NotNull Language language,
                   @NotBlank @Size(max=65536) String source, Integer replaySeq) {
        Request(UUID requestId, Language language, String source) {
            this(requestId, language, source, null);
        }
    }
    record Task(UUID id, UUID lease, String entry, Language language, byte[] source, String input) {}
    record Result(Signal status, byte[] data, String diagnostic, long cpu, long peak) {}
    record Report(UUID id, UUID lease, String entry, String image, Result result) {}
    record Score(int passed, String status) {}

    static String stdin(ProblemBank.Manifest cases) {
        StringBuilder text = new StringBuilder().append(cases.cases().size()).append('\n');
        for (var c : cases.cases()) {
            var input = cases.input();
            text.append(c.values().length);
            if (input.parameter()) text.append(' ').append(c.k());
            text.append('\n');
            if (input.text()) {
                for (int letter : c.values()) text.append((char)('a'+letter));
            } else {
                for (int i = 0; i < c.values().length; i++) {
                    if (i > 0) text.append(' ');
                    text.append(c.values()[i]);
                }
            }
            text.append('\n');
        }
        return text.toString();
    }

    static Score compare(ProblemBank.Manifest manifest, Result result) {
        if (result.status != Signal.OUTPUT && result.status != Signal.PROGRESS)
            return new Score(0, result.status.name());
        List<ProblemBank.Case> tests = manifest.cases();
        var lines = new String(result.data, StandardCharsets.US_ASCII).lines().limit(tests.size()+1L).toList();
        int correct = 0;
        for (int i = 0; i < Math.min(tests.size(), lines.size()); i++) {
            String line = lines.get(i).strip();
            if (line.length() > 21) continue;
            try {
                if (Long.parseLong(line) == tests.get(i).answer()) correct++;
            } catch (NumberFormatException ignored) { /* invalid record */ }
        }
        if (result.status == Signal.PROGRESS) return new Score(correct, "RUNNING");
        return new Score(correct, correct == tests.size() && lines.size() == tests.size() ? "AC" : "WA");
    }

    private Judge() {}
}
