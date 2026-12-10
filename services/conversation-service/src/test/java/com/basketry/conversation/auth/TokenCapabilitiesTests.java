package com.basketry.conversation.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.basketry.conversation.auth.TokenCapabilities.InvalidTokenSubjectException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * The token's claims as conversation-service reads them: sub a whole number
 * above 0, merchantId only with MERCHANT and only as a whole number above 0.
 */
class TokenCapabilitiesTests {

    private static Jwt jwt(String subject, List<String> capabilities, Object merchantId) {
        Jwt.Builder builder = Jwt.withTokenValue("t").header("alg", "RS256").issuedAt(Instant.EPOCH)
                .expiresAt(Instant.EPOCH.plusSeconds(60)).claim("capabilities", capabilities);
        if (subject != null) {
            builder.subject(subject);
        }
        if (merchantId != null) {
            builder.claim("merchantId", merchantId);
        }
        return builder.build();
    }

    /** Mutation: {@code id > 0} removed (0 and -1 accepted). */
    @Test
    void theSubjectIsAWholeNumberAboveZero() {
        assertThat(TokenCapabilities.accountId(jwt("12", List.of("BUYER"), null))).isEqualTo(12);
        for (String subject : Arrays.asList(null, "", "abc", "0", "-1", "1.5", " 12", "99999999999999999999")) {
            assertThatThrownBy(() -> TokenCapabilities.accountId(jwt(subject, List.of("BUYER"), null)))
                    .as(String.valueOf(subject)).isInstanceOf(InvalidTokenSubjectException.class);
        }
    }

    /**
     * Only with MERCHANT, and only a whole number above 0. Mutation: the
     * above-0 check removed.
     */
    @Test
    void theMerchantIdIsAWholeNumberAboveZeroWithMerchant() {
        assertThat(TokenCapabilities.merchantId(jwt("12", List.of("BUYER", "MERCHANT"), 3L))).hasValue(3);
        assertThat(TokenCapabilities.merchantId(jwt("12", List.of("BUYER", "MERCHANT"), 3))).hasValue(3);
        for (Object claim : Arrays.asList(0L, -3L, 3.0, 3.5, "3", null)) {
            assertThat(TokenCapabilities.merchantId(jwt("12", List.of("BUYER", "MERCHANT"), claim)))
                    .as(String.valueOf(claim)).isEqualTo(OptionalLong.empty());
        }
        assertThat(TokenCapabilities.merchantId(jwt("12", List.of("BUYER"), 3L))).isEmpty();
    }

    @Test
    void capabilitiesAreReadFromTheList() {
        Jwt admin = jwt("1", List.of("ADMIN"), null);
        Jwt buyer = jwt("12", List.of("BUYER"), null);

        assertThat(TokenCapabilities.isAdmin(admin)).isTrue();
        assertThat(TokenCapabilities.isBuyer(admin)).isFalse();
        assertThat(TokenCapabilities.isAdmin(buyer)).isFalse();
        assertThat(TokenCapabilities.isBuyer(buyer)).isTrue();
        assertThat(TokenCapabilities.isBuyer(jwt("12", List.of(), null))).isFalse();
    }
}
