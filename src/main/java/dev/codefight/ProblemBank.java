package dev.codefight;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.UUID;

@Component
class ProblemBank {
    static final int TOTAL = 10;
    private final SecretKeySpec key;

    ProblemBank(@Value("${arena.case-key}") String secret) {
        if (secret.length() < 32) throw new IllegalArgumentException("Use at least 32 characters for arena.case-key");
        key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    private long seed(UUID id, String purpose) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return ByteBuffer.wrap(mac.doFinal((purpose + "/" + id).getBytes(StandardCharsets.UTF_8))).getLong();
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    String choose(UUID id) {
        return (seed(id, "problem") & 1) == 0 ? "peak-v1" : "pairs-v1";
    }

    enum Generator {
        WINDOW {
            @Override long answer(int[] a, int k) {
                long best = Long.MIN_VALUE, sum = 0;
                for (int i = 0; i < a.length; i++) {
                    sum += a[i];
                    if (i >= k) sum -= a[i - k];
                    if (i >= k - 1) best = Math.max(best, sum);
                }
                return best;
            }
        },
        PAIRS {
            @Override long answer(int[] a, int k) {
                var counts = new HashMap<Integer, Integer>();
                long result = 0;
                for (int value : a) {
                    result += counts.getOrDefault(k - value, 0);
                    counts.merge(value, 1, Integer::sum);
                }
                return result;
            }
        };
        abstract long answer(int[] a, int k);
    }

    record Case(int[] values, int k, long answer) {}
    record Manifest(List<Case> cases, byte[] digest) {}

    Manifest generate(UUID id, String revision, Generator generator) {
        Random random = new Random(seed(id, "cases/" + revision));
        List<Case> cases = new ArrayList<>(TOTAL);
        StringBuilder canonical = new StringBuilder(revision);
        for (int i = 0; i < TOTAL; i++) {
            int n = switch (i) {
                case 0 -> 1;
                case 1 -> 12;
                case 2 -> 32;
                default -> random.nextInt(5, 201);
            };
            int[] values = random.ints(n, -50, 51).toArray();
            if (i == 1) Arrays.fill(values, 1_000_000_000);
            if (i == 2) Arrays.fill(values, 0);
            if (i == 3) Arrays.setAll(values, j -> -1 - random.nextInt(1000));
            int k = generator == Generator.WINDOW
                    ? (i == 1 ? n : random.nextInt(1, n + 1))
                    : (i == 2 ? 0 : random.nextInt(-20, 21));
            long answer = generator.answer(values, k);
            cases.add(new Case(values, k, answer));
            canonical.append('|').append(k).append(Arrays.toString(values)).append('=').append(answer);
        }
        return new Manifest(List.copyOf(cases), Tokens.digest(canonical.toString()));
    }
}
