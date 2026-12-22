package com.basketry.merchant.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;

/** A relay pass that fails outside a send is logged by the exception's class only (as order-service's). */
@ExtendWith(OutputCaptureExtension.class)
class OutboxRelaySchedulerLogTests {

    /** Mutation: OutboxRelayScheduler logs the exception's text (its message holds the sentinel). */
    @Test
    void aFailedPassIsLoggedByClassOnly(CapturedOutput output) {
        OutboxRelay relay = mock(OutboxRelay.class);
        when(relay.publishPending())
                .thenThrow(new DataIntegrityViolationException("Failing row contains (shop-rowsentinel7q@example.com)"));
        OutboxProperties properties = new OutboxProperties("merchant.status.changed", 3, (short) 1,
                Duration.ofSeconds(5), new OutboxProperties.Relay(true, Duration.ofSeconds(1), 100,
                        Duration.ofSeconds(1), Duration.ofSeconds(60)));

        new OutboxRelayScheduler(relay, properties).tick();

        assertThat(output.getAll())
                .contains("Outbox relay pass failed: org.springframework.dao.DataIntegrityViolationException")
                .doesNotContain("rowsentinel7q");
    }
}