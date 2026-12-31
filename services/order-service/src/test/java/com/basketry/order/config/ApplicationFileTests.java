package com.basketry.order.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

/**
 * Settings read from application.yml itself: a test that turns a logger up
 * with a setting for its exact name would override the file, so the holds are
 * pinned here; PendingCardNumberLoggingTests and RefusedRowAtRootTraceTests
 * show they hold when only their packages are turned up.
 */
class ApplicationFileTests {

    private static Properties application() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        return yaml.getObject();
    }

    /**
     * The waits a refused row's 5 attempts use (1, 2, 4 and 8 s: 15 s, well
     * inside the saga's 2 minute deadline); the Kafka tests set shorter ones.
     * Mutation: retry-initial at 10s.
     */
    @Test
    void theRetryWaitsStartAtOneSecond() {
        Properties application = application();

        assertThat(application.getProperty("basketry.order-results.retry-initial")).isEqualTo("1s");
        assertThat(application.getProperty("basketry.order-results.retry-max")).isEqualTo("60s");
    }

    /**
     * A charge request's outbox row holds the card number while it is PENDING
     * (DESIGN.md Section 2, order-service, the card number), and these print
     * it: Hibernate's entity printer at DEBUG, its parameter logging (the whole
     * org.hibernate.orm.jdbc package) and statement registry at TRACE, the
     * PostgreSQL driver at TRACE. No line names bind or extract: one would
     * override the package. Mutations, each also failing
     * PendingCardNumberLoggingTests: the org.hibernate.orm.core line removed
     * (the entity printer, on H2 and PostgreSQL); the org.hibernate.orm.jdbc
     * line removed (bind and extract print the payload at TRACE); the
     * org.hibernate.orm.resource line removed (a statement's toString, on H2
     * and PostgreSQL); the org.postgresql line removed (the driver's Bind
     * line, on PostgreSQL only). Mutation for this test alone: a bind line at
     * TRACE.
     */
    @Test
    void loggersThatPrintTheCardNumberAreHeld() {
        Properties application = application();

        assertThat(application.getProperty("logging.level.org.hibernate.orm.core")).isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.hibernate.orm.jdbc")).isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.hibernate.orm.jdbc.bind")).isNull();
        assertThat(application.getProperty("logging.level.org.hibernate.orm.jdbc.extract")).isNull();
        assertThat(application.getProperty("logging.level.org.hibernate.orm.resource")).isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.postgresql")).isEqualTo("INFO");
    }

    /**
     * On PostgreSQL the database's error text quotes the failing row, the
     * coupon code included (DESIGN.md Section 3, order-service, Unexpected
     * errors), and these print it: Hibernate 7 at WARN, Spring's transaction
     * support and DataSourceUtils with a rolled-back exception,
     * JpaTransactionManager with one the commit itself raised (its whole
     * package, org.springframework.orm.jpa, is held), and Spring MVC
     * with the exception it hands to the catch-all handler (HandlerMethod's
     * arguments at TRACE, ExceptionHandlerExceptionResolver's "Resolved" at
     * DEBUG). Mutations, each also failing RefusedRowAtRootTraceTests (the
     * coupon code) unless noted: the org.hibernate.orm.jdbc.error line removed
     * (RefusedRowAtDefaultLevelsTests too), or at WARN; the
     * org.springframework.transaction line removed; the
     * org.springframework.orm.jpa line removed (RefusedTimerUpdateAtRootTraceTests
     * instead: a checkout's refusal comes before the commit); the HandlerMethod line
     * removed; the ExceptionHandlerExceptionResolver line removed; the
     * DataSourceUtils line removed (this test alone).
     */
    @Test
    void loggersThatPrintTheDatabasesErrorTextAreHeld() {
        Properties application = application();

        assertThat(application.getProperty("logging.level.org.hibernate.orm.jdbc.error")).isEqualTo("OFF");
        assertThat(application.getProperty("logging.level.org.springframework.transaction")).isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.springframework.orm.jpa")).isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.springframework.jdbc.datasource.DataSourceUtils"))
                .isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.springframework.web.method.HandlerMethod"))
                .isEqualTo("INFO");
        assertThat(application.getProperty(
                "logging.level.org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver"))
                .isEqualTo("INFO");
        // The name Hibernate 7 no longer logs under: a pin on it would hold nothing.
        assertThat(application.getProperty("logging.level.org.hibernate.engine.jdbc.spi.SqlExceptionHelper")).isNull();
    }

    /**
     * Spring Messaging prints every listener call's arguments, the whole record,
     * at TRACE. Mutation, also failing ResultAtRootTraceTests: the line removed.
     */
    @Test
    void theLoggerThatPrintsAListenersRecordIsHeld() {
        assertThat(application().getProperty("logging.level.org.springframework.messaging.handler.HandlerMethod"))
                .isEqualTo("INFO");
    }
}
