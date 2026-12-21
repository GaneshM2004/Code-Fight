package dev.codefight;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

final class MockJudge {
    enum Language { c, cpp20, java21, python3, pypy3 }
    enum Scenario { WA, AC, TLE, CE }
    record Request(@NotNull UUID requestId, @NotNull Language language, @NotNull Scenario scenario) {}
    record Progress(int passed, String status) {}

    private MockJudge() {}

    // Simulate a candidate output against the real oracle without receiving or executing source.
    static int evaluate(Scenario scenario, ProblemBank.Manifest manifest) {
        int passed = 0;
        for (var test : manifest.cases()) {
            if (scenario == Scenario.CE || scenario == Scenario.TLE && passed == 3) break;
            long actual = scenario == Scenario.WA && passed >= 6 ? test.answer() + 1 : test.answer();
            if (actual == test.answer()) passed++;
        }
        return passed;
    }

    static Progress advance(Language language, Scenario scenario, int target, long elapsedMillis) {
        // Deliberately different completion times exercise out-of-order settlement.
        long step = elapsedMillis / (language == Language.java21 ? 400 : 220);
        int steps = switch (scenario) {
            case CE -> 2;
            case TLE -> 9;
            default -> 5;
        };
        if (step >= steps) return new Progress(target, scenario.name());
        return new Progress(Math.min(target, (int) step * 2), "RUNNING");
    }
}
