package dev.codefight;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ProblemBankTest {
    @Test
    void manifestsStayStableAndAgreeWithIndependentBruteForceOracles() {
        var bank = new ProblemBank("a private test key for property checking");
        for (var generator : ProblemBank.Generator.values()) {
            for (int round = 0; round < 100; round++) {
                var id = new UUID(42, round);
                var manifest = bank.generate(id, "test", generator);
                assertThat(manifest.digest()).isEqualTo(bank.generate(id, "test", generator).digest());
                assertThat(manifest.digest()).isNotEqualTo(bank.generate(new UUID(43, round), "test", generator).digest());
                assertThat(manifest.cases()).hasSize(10);
                for (var sample : manifest.cases()) {
                    int[] a = sample.values();
                    assertThat(a.length).isBetween(1, 100000);
                    int k = sample.k();
                    for (int value : a) {
                        if (Math.abs((long)value) > 1_000_000_000) throw new AssertionError("out of bounds");
                    }
                    long expected = 0;
                    if (generator == ProblemBank.Generator.WINDOW) {
                        assertThat(k).isBetween(1, a.length);
                        expected = Long.MIN_VALUE;
                        for (int i = 0; i <= a.length - k; i++) {
                            long sum = 0;
                            for (int j = 0; j < k; j++) sum += a[i + j];
                            expected = Math.max(sum, expected);
                        }
                    } else {
                        for (int i = 0; i < a.length; i++)
                            for (int j = i + 1; j < a.length; j++)
                                if ((long)a[i] + a[j] == k) expected++;
                    }
                    assertThat(sample.answer()).isEqualTo(expected);
                }
            }
        }
    }
}
