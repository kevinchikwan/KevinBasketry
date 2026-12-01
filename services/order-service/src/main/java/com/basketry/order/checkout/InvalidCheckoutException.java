package com.basketry.order.checkout;

import java.util.List;

/** 400: the checkout breaks a body rule; {@link #violations()} names every one, never quoting a value. */
public class InvalidCheckoutException extends RuntimeException {

    private final List<String> violations;

    public InvalidCheckoutException(List<String> violations) {
        super("The checkout breaks " + violations.size() + " rule(s): " + String.join(" ", violations));
        this.violations = List.copyOf(violations);
    }

    public List<String> violations() {
        return violations;
    }
}
