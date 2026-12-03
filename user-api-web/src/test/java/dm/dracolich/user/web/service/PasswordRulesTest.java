package dm.dracolich.user.web.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PasswordRulesTest {

    @Test
    void theLengthRunsFrom8CharactersTo72Bytes() {
        assertThat(PasswordRules.problem(null)).contains("at least 8");
        assertThat(PasswordRules.problem("k3yb0rd")).contains("at least 8");
        assertThat(PasswordRules.problem("k3yb0rds")).isNull();
        assertThat(PasswordRules.problem("x".repeat(72))).isNull();
        assertThat(PasswordRules.problem("x".repeat(73))).contains("at most 72 bytes");
        // Bytes, not characters: 37 two-byte letters are 74 bytes.
        assertThat(PasswordRules.problem("é".repeat(36))).isNull();
        assertThat(PasswordRules.problem("é".repeat(37))).contains("at most 72 bytes");
    }

    @Test
    void theMostCommonPasswordsAreRefusedInAnyCase() {
        assertThat(PasswordRules.problem("password123")).contains("too common");
        assertThat(PasswordRules.problem("PassWord123")).contains("too common");
    }
}
