package dev.codefight;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TokensTest {
    @Test
    void tokensAreDistinctUrlSafeAndStoredByDigest() {
        String first = Tokens.issue();
        String second = Tokens.issue();
        assertThat(first).matches("[a-zA-Z0-9_-]{43}").isNotEqualTo(second);
        assertThat(Tokens.digest(first)).hasSize(32).containsExactly(Tokens.digest(first))
                .isNotEqualTo(Tokens.digest(second));
    }
}
