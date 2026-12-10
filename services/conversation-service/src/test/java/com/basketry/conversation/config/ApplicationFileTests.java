package com.basketry.conversation.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

/**
 * Settings read from application.yml itself: Spring tests run on a mock or
 * random port, so nothing else would notice a port copied from another
 * service. 8087 is conversation-service's in the fixed map of
 * services/README.md.
 */
class ApplicationFileTests {

    private static Properties application() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        return yaml.getObject();
    }

    /** Mutation: 8086, promotion-service's port, left from a copy. */
    @Test
    void thePortIs8087() {
        assertThat(application().getProperty("server.port")).isEqualTo("8087");
    }

    /**
     * Messages are personal data and B2 forwards the caller's bearer token: the
     * web layer never logs request details (headers, parameters), and Tomcat's
     * access log stays off (its patterns can log headers). Set now, before the
     * first endpoint. Mutations: {@code log-request-details: true};
     * {@code accesslog.enabled: true}.
     */
    @Test
    void requestDetailsAndTheAccessLogAreOff() {
        Properties application = application();

        assertThat(application.getProperty("spring.mvc.log-request-details")).isEqualTo("false");
        assertThat(application.getProperty("server.tomcat.accesslog.enabled")).isEqualTo("false");
    }

    /**
     * show-sql prints to standard out, past every logging level; format_sql
     * and highlight_sql only dress it for a console. All three are stated, so
     * no default decides. Mutations: {@code show-sql: true};
     * {@code format_sql: true}; {@code highlight_sql: true}.
     */
    @Test
    void sqlIsNeverPrintedToStandardOut() {
        Properties application = application();

        assertThat(application.getProperty("spring.jpa.show-sql")).isEqualTo("false");
        assertThat(application.getProperty("spring.jpa.properties.hibernate.format_sql")).isEqualTo("false");
        assertThat(application.getProperty("spring.jpa.properties.hibernate.highlight_sql")).isEqualTo("false");
    }

    /** Flyway owns the schema. Mutations: {@code ddl-auto: update}; {@code open-in-view: true}. */
    @Test
    void hibernateOnlyValidatesTheSchema() {
        Properties application = application();

        assertThat(application.getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("validate");
        assertThat(application.getProperty("spring.jpa.open-in-view")).isEqualTo("false");
    }

    /**
     * The loggers that print a parameter value, a read value or a whole entity
     * (a message body) at DEBUG or TRACE are held at INFO, and Hibernate's SQL
     * error logger, which prints the database's error text (PostgreSQL's
     * "Failing row contains (...)"), is off. Mutations: the bind logger at
     * TRACE; EntityPrinter's line removed; SqlExceptionHelper at ERROR.
     */
    @Test
    void loggersThatPrintValuesAreHeld() {
        Properties application = application();

        assertThat(application.getProperty("logging.level.org.hibernate.orm.jdbc.bind")).isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.hibernate.orm.jdbc.extract")).isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.hibernate.internal.util.EntityPrinter"))
                .isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.springframework.jdbc.core.StatementCreatorUtils"))
                .isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.hibernate.engine.jdbc.spi.SqlExceptionHelper"))
                .isEqualTo("OFF");
    }

    /**
     * The caller's bearer token goes to order-service: its URL, and
     * identity-service's, come from configuration only. Mutation: a fixed
     * order-service URL with no variable.
     */
    @Test
    void theServicesComeFromConfiguration() {
        Properties application = application();

        assertThat(application.getProperty("basketry.order.base-url"))
                .isEqualTo("${BASKETRY_ORDER_URL:http://localhost:8085}");
        assertThat(application.getProperty("basketry.identity.base-url"))
                .isEqualTo("${BASKETRY_IDENTITY_URL:http://localhost:8080}");
    }
}
