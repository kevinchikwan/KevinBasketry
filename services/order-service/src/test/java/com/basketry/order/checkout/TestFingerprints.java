package com.basketry.order.checkout;

import com.basketry.order.config.FingerprintKey;

/** The request fingerprint checkout stores for a command, for tests outside this package. */
public final class TestFingerprints {

    private TestFingerprints() {
    }

    public static String of(FingerprintKey key, CheckoutCommand command) {
        return key.hmac(RequestFingerprint.canonical(command)).orElseThrow();
    }
}
