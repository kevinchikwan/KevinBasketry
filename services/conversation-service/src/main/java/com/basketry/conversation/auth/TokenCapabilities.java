package com.basketry.conversation.auth;

import java.util.List;
import java.util.OptionalLong;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * The one place that reads the JWT's {@code sub}, {@code capabilities} and
 * {@code merchantId} claims (DESIGN.md Section 2, Tokens), order-service's
 * rules. Every decision about the caller comes from the token, never from the
 * body.
 */
public final class TokenCapabilities {

    private static final String CAPABILITIES = "capabilities";
    private static final String MERCHANT_ID = "merchantId";

    private TokenCapabilities() {
    }

    public static boolean isAdmin(Jwt jwt) {
        return has(jwt, "ADMIN");
    }

    public static boolean isBuyer(Jwt jwt) {
        return has(jwt, "BUYER");
    }

    /**
     * The account the token speaks for: its {@code sub}, which identity-service
     * always issues as a positive number.
     *
     * @throws InvalidTokenSubjectException otherwise
     */
    public static long accountId(Jwt jwt) {
        String subject = jwt.getSubject();
        try {
            long id = Long.parseLong(subject == null ? "" : subject);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException notANumber) {
            // Below.
        }
        throw new InvalidTokenSubjectException();
    }

    /**
     * The merchant the token speaks for: present only with the MERCHANT
     * capability and a whole-number claim above 0 (a fraction or a string is
     * no merchant id).
     */
    public static OptionalLong merchantId(Jwt jwt) {
        if (!has(jwt, "MERCHANT")) {
            return OptionalLong.empty();
        }
        Object claim = jwt.getClaim(MERCHANT_ID);
        if ((claim instanceof Long || claim instanceof Integer) && ((Number) claim).longValue() > 0) {
            return OptionalLong.of(((Number) claim).longValue());
        }
        return OptionalLong.empty();
    }

    private static boolean has(Jwt jwt, String capability) {
        List<String> capabilities = jwt.getClaimAsStringList(CAPABILITIES);
        return capabilities != null && capabilities.contains(capability);
    }

    /** A token whose sub is not a positive number: identity-service never issues one, so it is treated as invalid. */
    public static class InvalidTokenSubjectException extends RuntimeException {

        InvalidTokenSubjectException() {
            super("The token's subject is not an account id.");
        }
    }
}
