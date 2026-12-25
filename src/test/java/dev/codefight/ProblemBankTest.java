package dev.codefight;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.*;
import static dev.codefight.ProblemBank.Generator.*;
import static org.assertj.core.api.Assertions.assertThat;

class ProblemBankTest {
    private final ProblemBank bank=new ProblemBank("a private test key for property checking");

    @ParameterizedTest
    @EnumSource(ProblemBank.Generator.class)
    void agreesWithIndependentOracle(ProblemBank.Generator g) {
        Random random=new Random(112233);
        for (int test=0;test<1000;test++) {
            int n=random.nextInt(switch(g) { case SPACING, TWINS, KTH -> 2; default -> 1; },8);
            int[] a=random.ints(n,g==PARTITION || g==MERGE ? 0 : -4,5).toArray();
            int k=switch (g) {
                case WINDOW, TOP, LIMITED, PARTITION, EXACT, MAXIMA, SEGMENTS, INCREASING -> random.nextInt(1,n+1);
                case SPACING -> random.nextInt(2,n+1);
                case TWINS -> random.nextInt(1,n/2+1);
                case KTH -> random.nextInt(1,n*(n-1)/2+1);
                case DISTANCE -> random.nextInt(0,9);
                case STREAK, ABOVE, PAIRS, TARGET, GROUP, SHORTEST, MEDIAN -> random.nextInt(-6,7);
                default -> 0;
            };
            int[] copy=a.clone();
            assertThat(g.answer(a,k)).as("%s %s k=%d",g,Arrays.toString(a),k)
                    .isEqualTo(SmallOracle.solve(g,copy,k));
            assertThat(a).containsExactly(copy);
        }
    }

    @ParameterizedTest
    @EnumSource(ProblemBank.Generator.class)
    void manifestsStayStableAndRejectConstantAnswers(ProblemBank.Generator g) {
        for (int round=0;round<5;round++) {
            var id=new UUID(42,round);
            var batch=bank.generate(id,"test",g);
            assertThat(batch.digest()).isEqualTo(bank.generate(id,"test",g).digest());
            assertThat(batch.digest()).isNotEqualTo(bank.generate(new UUID(43,round),"test",g).digest());
            assertThat(batch.cases()).hasSize(10);
            assertThat(batch.cases()).anyMatch(c->c.answer()!=0);
            for (var c:batch.cases()) {
                int n=c.values().length;
                assertThat(n).isBetween(1,g==MERGE ? 80 : g==INCREASING || g==SEGMENTS ? 1000 : 6000);
                int minimum=g==MERGE || g==PARTITION ? 0 : -1_000_000_000;
                assertThat(Arrays.stream(c.values()).allMatch(x->x>=minimum && x<=1_000_000_000)).isTrue();
                switch (g) {
                    case WINDOW, TOP, LIMITED, PARTITION, EXACT, MAXIMA -> assertThat(c.k()).isBetween(1,n);
                    case SEGMENTS, INCREASING -> assertThat(c.k()).isBetween(1,Math.min(n,12));
                    case TWINS -> assertThat(c.k()).isBetween(1,n/2);
                    case SPACING -> assertThat(c.k()).isBetween(2,n);
                    case KTH -> assertThat(c.k()).isBetween(1,n*(n-1)/2);
                    case DISTANCE -> assertThat(c.k()).isBetween(0,1_000_000_000);
                    case STREAK, ABOVE, PAIRS, TARGET, GROUP, SHORTEST, MEDIAN ->
                            assertThat(c.k()).isBetween(-1_000_000_000,1_000_000_000);
                    default -> assertThat(c.k()).isZero();
                }
            }
        }
    }

    @Test
    void largeAnswersUseLongAndOnlyRisingPathsUsesModulo() {
        var a=new int[6000];
        Arrays.fill(a,1_000_000_000);
        assertThat(MINIMA.answer(a,0)).isEqualTo(18_003_000_000_000_000L);
        Arrays.setAll(a,i->i);
        // Choose 12 increasing indices out of 1000.
        var combinations=java.math.BigInteger.ONE;
        for (int i=1;i<=12;i++) combinations=combinations.multiply(java.math.BigInteger.valueOf(1001-i))
                .divide(java.math.BigInteger.valueOf(i));
        assertThat(INCREASING.answer(Arrays.copyOf(a,1000),12))
                .isEqualTo(combinations.mod(java.math.BigInteger.valueOf(1_000_000_007)).longValue());
    }
}
