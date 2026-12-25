package dev.codefight;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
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

    // Called exactly once while holding the match lock. Consider both players, including
    // abandoned rounds after reveal. Revisions of a task share the same history.
    String choose(UUID id, JdbcTemplate db) {
        var options = db.queryForList("""
                WITH history AS (
                  SELECT old.task_key, past.starts_at,
                         row_number() OVER (PARTITION BY s.guest_id ORDER BY past.starts_at DESC) AS recency
                  FROM seat current_seat JOIN seat s ON s.guest_id=current_seat.guest_id
                  JOIN arena_match past ON past.id=s.match_id
                  JOIN problem_revision old ON old.id=past.problem_id
                  WHERE current_seat.match_id=? AND past.starts_at IS NOT NULL
                ), ranked AS (
                  SELECT p.id, dense_rank() OVER (ORDER BY
                      coalesce(bool_or(h.recency=1),false),max(h.starts_at) NULLS FIRST) AS priority
                  FROM arena_match m JOIN problem_revision p ON p.published
                    AND (m.difficulty='ANY' OR m.difficulty=p.difficulty)
                  LEFT JOIN history h ON h.task_key=p.task_key
                  WHERE m.id=? GROUP BY p.id
                )
                SELECT id FROM ranked WHERE priority=1 ORDER BY id
                """,String.class,id,id);
        if (options.isEmpty()) throw new LobbyFailure(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                "No problems available at this difficulty");
        return options.get(Math.floorMod(seed(id,"problem"),options.size()));
    }

    enum Generator {
        WINDOW, ABOVE, STREAK, TOP, REPEAT, GAP, DISTINCT, PARITY, BALANCE, PEAKS,
        PAIRS, TARGET, LIMITED, PARTITION, NEXT, INVERSIONS, LIS, DISTANCE, GROUP, TWINS,
        SHORTEST, EXACT, MAXIMA, SPACING, MEDIAN, MINIMA, KTH, SEGMENTS, INCREASING, MERGE;

        long answer(int[] a, int k) {
            return Solutions.solve(this,a,k);
        }
    }

    record Case(int[] values, int k, long answer) {}
    enum Input {
        ARRAY_K, ARRAY, STRING_K, STRING;

        boolean text() { return this == STRING || this == STRING_K; }
        boolean parameter() { return this == ARRAY_K || this == STRING_K; }
    }
    record Manifest(List<Case> cases, byte[] digest, Input input) {}

    Manifest generate(UUID id, String revision, Generator generator) {
        return generate(id,revision,generator,Input.ARRAY_K);
    }

    Manifest generate(UUID id, String revision, Generator generator, Input input) {
        Random random = new Random(seed(id, "cases/" + revision));
        List<Case> cases = new ArrayList<>(TOTAL);
        StringBuilder canonical = new StringBuilder(revision);
        for (int i = 0; i < TOTAL; i++) {
            Case sample;
            if (input.text()) sample = word(random,generator,i);
            else if (revision.equals("peak-v1") || revision.equals("pairs-v1")) sample = legacy(random,generator,i);
            else sample = sample(random,generator,i);
            cases.add(sample);
            canonical.append('|').append(sample.k()).append(Arrays.toString(sample.values()))
                    .append('=').append(sample.answer());
        }
        return new Manifest(List.copyOf(cases), Tokens.digest(canonical.toString()),input);
    }

    // Encode lowercase letters as 0..25 for the frequency and sliding window solvers.
    private Case word(Random random, Generator generator, int i) {
        int n = switch (i) {
            case 0 -> 1;
            case 1 -> 26;
            case 2 -> 50;
            case 9 -> 6000;
            default -> random.nextInt(5,201);
        };
        int alphabet = switch (i) {
            case 2 -> 1;
            case 3 -> 2;
            case 9 -> 26;
            default -> random.nextInt(3,27);
        };
        int[] a = random.ints(n,0,alphabet).toArray();
        if (i==1) Arrays.setAll(a,j->j);
        if (i==4) Arrays.setAll(a,j->j%3);
        int k = switch (generator) {
            case LIMITED, EXACT -> switch (i) {
                case 0, 2 -> 1;
                case 1 -> 26;
                case 3 -> 3;
                case 4 -> 2;
                default -> random.nextInt(1,alphabet+1);
            };
            case REPEAT, DISTINCT -> 0;
            default -> throw new IllegalArgumentException("Unsupported string problem");
        };
        return new Case(a,k,generator.answer(a,k));
    }

    // V1 rounds already in progress must retain their original manifests.
    private Case legacy(Random random, Generator generator, int i) {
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
        return new Case(values,k,generator.answer(values,k));
    }

    private Case sample(Random random, Generator g, int i) {
        int min = switch (g) {
            case KTH, TWINS, SPACING -> 2;
            default -> 1;
        };
        int max = switch (g) {
            case MERGE -> 80;
            case SEGMENTS, INCREASING -> 1000;
            default -> 6000;
        };
        int n = switch (i) {
            case 0 -> min;
            case 1 -> 12;
            case 2 -> 32;
            case 9 -> max;
            default -> random.nextInt(5,Math.min(201,max+1));
        };
        int[] a = random.ints(n,-50,51).toArray();
        if (i == 1) Arrays.fill(a,1_000_000_000);
        if (i == 2) Arrays.fill(a,0);
        if (i == 3) Arrays.setAll(a,j -> -1-random.nextInt(1000));
        if (i == 4) Arrays.sort(a);
        if (i == 5) Arrays.setAll(a,j -> n-j);
        if (i == 6) Arrays.setAll(a,j -> j%2==0 ? -1_000_000_000 : 1_000_000_000);
        if (i == 7) Arrays.setAll(a,j -> random.nextInt(-2,3));
        if (i == 9) Arrays.setAll(a,j -> random.nextInt(-10000,10001));
        if (g == Generator.PARTITION || g == Generator.MERGE)
            for (int j=0;j<n;j++) a[j]=Math.abs(a[j]);
        int k = switch (g) {
            case WINDOW, TOP, LIMITED, PARTITION, EXACT, MAXIMA -> i==1 ? n : random.nextInt(1,n+1);
            case SEGMENTS, INCREASING -> random.nextInt(1,Math.min(n,12)+1);
            case TWINS -> random.nextInt(1,n/2+1);
            case SPACING -> random.nextInt(2,n+1);
            case KTH -> random.nextInt(1,n*(n-1)/2+1);
            case DISTANCE -> i==2 ? 0 : random.nextInt(0,31);
            case STREAK -> i%2==0 ? a[random.nextInt(n)] : random.nextInt(-3,4);
            case ABOVE, PAIRS, TARGET, GROUP, SHORTEST, MEDIAN -> i==2 ? 0 : random.nextInt(-20,21);
            default -> 0;
        };
        // Exercise cases that uniform random data rarely produces.
        if (i == 8) {
            switch (g) {
                case BALANCE -> {
                    int side=random.nextInt(1,n/2+1);
                    a=new int[2*side+1];
                    for (int j=0;j<side;j++) a[j]=a[2*side-j]=random.nextInt(1,501);
                }
                case STREAK -> Arrays.fill(a,n/2,n,k);
                case TARGET, PAIRS -> k=a[0]+a[1];
                case GROUP -> {
                    k=random.nextInt(-10,11);
                    for (int j=0;j<n;j++) a[j]=k+(j%2);
                }
                case EXACT, LIMITED -> k=random.nextInt(1,4);
                case DISTANCE -> k=Math.abs(a[0]-a[1]);
                case SHORTEST -> {
                    k=random.nextInt(4,200);
                    a=new int[]{-k,k-1,-1,2,-k};
                }
                case MEDIAN -> a=new int[]{k-1,k,k+1,k-1};
                case PARTITION -> k=1;
                default -> { /* Keep an unstructured random case for other tasks. */ }
            }
        }
        return new Case(a,k,g.answer(a,k));
    }
}
