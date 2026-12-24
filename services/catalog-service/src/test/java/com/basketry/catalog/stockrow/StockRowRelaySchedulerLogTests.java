package com.basketry.catalog.stockrow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;

/** A relay pass that fails outside a call is logged by the exception's class only (as merchant-service's outbox relay). */
@ExtendWith(OutputCaptureExtension.class)
class StockRowRelaySchedulerLogTests {

    /** Mutation: StockRowRelayScheduler logs the exception's text (its message holds the sentinel). */
    @Test
    void aFailedPassIsLoggedByClassOnly(CapturedOutput output) {
        StockRowRelay relay = mock(StockRowRelay.class);
        when(relay.createPending()).thenThrow(new DataIntegrityViolationException("Failing row contains (rowsentinel7q)"));
        StockRowProperties properties = new StockRowProperties(new StockRowProperties.Relay(true,
                Duration.ofSeconds(1), 100, Duration.ofSeconds(1), Duration.ofSeconds(60)));

        new StockRowRelayScheduler(relay, properties).tick();

        assertThat(output.getAll())
                .contains("Stock-row relay pass failed: org.springframework.dao.DataIntegrityViolationException")
                .doesNotContain("rowsentinel7q");
    }
}