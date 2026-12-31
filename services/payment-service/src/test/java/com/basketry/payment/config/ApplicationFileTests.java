package com.basketry.payment.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

/** application.yml read from the file itself: the levels a test context sets would hide a missing line. */
class ApplicationFileTests {
    /**
     * The loggers that print the database's error text or a row's values at
     * some level are held, whatever level a debugging session gives their
     * packages: Hibernate 7's org.hibernate.orm.jdbc.error (the error text,
     * at WARN) off; SQL parameter and read values (the whole of
     * org.hibernate.orm.jdbc), whole entities (org.hibernate.orm.core), a
     * statement's toString (org.hibernate.orm.resource), the driver
     * (org.postgresql), Spring's rollback lines, an exception the commit raised
     * (the whole of org.springframework.orm.jpa), and Spring MVC's two lines
     * that print an exception handed to an exception handler (HandlerMethod's
     * arguments at TRACE, ExceptionHandlerExceptionResolver's "Resolved" at
     * DEBUG) at INFO. No line names bind or extract: one would override the
     * package. RefusedRowAtDefaultLevelsTests and RefusedRowAtRootTraceTests
     * show the database's lines hold. This service has no controller, so only
     * this pin holds DataSourceUtils and the two Spring MVC lines. Spring
     * Messaging's HandlerMethod prints every listener call's arguments, the
     * whole record with the card number, at TRACE; it is held at INFO too.
     * Mutations: org.hibernate.orm.jdbc.error at WARN; the
     * org.hibernate.orm.jdbc line removed; a bind line at TRACE; the
     * org.hibernate.orm.core line removed; the org.hibernate.orm.resource line
     * removed; the org.postgresql line removed; the
     * org.springframework.transaction line removed; the
     * org.springframework.orm.jpa line removed; DataSourceUtils at DEBUG;
     * HandlerMethod at TRACE; ExceptionHandlerExceptionResolver at DEBUG; the
     * Spring Messaging HandlerMethod line removed.
     */
    @Test
    void loggersThatPrintValuesAreHeld() {
        Properties application = applicationYml();

        assertThat(application.getProperty("logging.level.org.hibernate.orm.jdbc.error")).isEqualTo("OFF");
        assertThat(application.getProperty("logging.level.org.hibernate.orm.jdbc")).isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.hibernate.orm.jdbc.bind")).isNull();
        assertThat(application.getProperty("logging.level.org.hibernate.orm.jdbc.extract")).isNull();
        assertThat(application.getProperty("logging.level.org.hibernate.orm.core")).isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.hibernate.orm.resource")).isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.postgresql")).isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.springframework.transaction")).isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.springframework.orm.jpa")).isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.springframework.jdbc.datasource.DataSourceUtils"))
                .isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.springframework.web.method.HandlerMethod"))
                .isEqualTo("INFO");
        assertThat(application.getProperty(
                "logging.level.org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver"))
                .isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.springframework.messaging.handler.HandlerMethod"))
                .isEqualTo("INFO");
        // Names that Hibernate 7 no longer logs under: a pin on them would hold nothing.
        assertThat(application.getProperty("logging.level.org.hibernate.engine.jdbc.spi.SqlExceptionHelper")).isNull();
        assertThat(application.getProperty("logging.level.org.hibernate.internal.util.EntityPrinter")).isNull();
    }

    /**
     * The waits a refused row's 5 attempts use (1, 2, 4 and 8 s: 15 s, well
     * inside order-service's 2 minute deadline); the Kafka tests set shorter
     * ones. Mutation: retry-initial at 10s.
     */
    @Test
    void theRetryWaitsStartAtOneSecond() {
        Properties application = applicationYml();

        assertThat(application.getProperty("basketry.payment-requests.retry-initial")).isEqualTo("1s");
        assertThat(application.getProperty("basketry.payment-requests.retry-max")).isEqualTo("60s");
    }

    private static Properties applicationYml() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        return yaml.getObject();
    }
}
