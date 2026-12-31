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
     * The loggers that print a message body at some level are held, whatever
     * level a debugging session gives their packages: SQL parameter values and
     * read values (the whole of org.hibernate.orm.jdbc, so bind, extract and
     * whatever Hibernate adds there) and whole entities (org.hibernate.orm.core,
     * Hibernate 7's entity printer) at INFO; the database's error text, which
     * can quote the failing row (Hibernate 7's org.hibernate.orm.jdbc.error),
     * off; Spring's rollback lines, which print the exception's message, at
     * INFO. No line names bind or extract: one would override the package.
     * The leak tests (ConversationHttpLeakTests, UnexpectedErrorTests,
     * RefusedRowAtRootTraceTests) show they hold. Mutations: the
     * org.hibernate.orm.jdbc line removed (RefusedRowAtRootTraceTests then
     * fails on bind's TRACE line); a bind line at TRACE; the
     * org.hibernate.orm.core line removed; org.hibernate.orm.jdbc.error at
     * WARN; the org.springframework.transaction line removed; DataSourceUtils
     * at DEBUG.
     */
    @Test
    void loggersThatPrintValuesAreHeld() {
        Properties application = application();

        assertThat(application.getProperty("logging.level.org.hibernate.orm.jdbc")).isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.hibernate.orm.jdbc.bind")).isNull();
        assertThat(application.getProperty("logging.level.org.hibernate.orm.jdbc.extract")).isNull();
        assertThat(application.getProperty("logging.level.org.hibernate.orm.core")).isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.springframework.jdbc.core.StatementCreatorUtils"))
                .isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.hibernate.orm.jdbc.error")).isEqualTo("OFF");
        assertThat(application.getProperty("logging.level.org.springframework.transaction")).isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.springframework.jdbc.datasource.DataSourceUtils"))
                .isEqualTo("INFO");
        // Names that Hibernate 7 no longer logs under: a pin on them would hold nothing.
        assertThat(application.getProperty("logging.level.org.hibernate.engine.jdbc.spi.SqlExceptionHelper")).isNull();
        assertThat(application.getProperty("logging.level.org.hibernate.internal.util.EntityPrinter")).isNull();
    }

    /**
     * Found with the ROOT logger at TRACE on PostgreSQL
     * (RefusedRowAtRootTraceTests), each held as a whole package: the
     * PostgreSQL driver prints every bound value and the database's error text
     * with the failing row at TRACE; Hibernate's org.hibernate.orm.resource
     * (its statement registry) prints a statement's toString at TRACE, and
     * the driver's holds the bound values. Mutations, each also failing
     * RefusedRowAtRootTraceTests on a body: the org.postgresql line removed;
     * the org.hibernate.orm.resource line removed.
     */
    @Test
    void theDriverAndHibernatesStatementRegistryAreHeld() {
        Properties application = application();

        assertThat(application.getProperty("logging.level.org.postgresql")).isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.hibernate.orm.resource")).isEqualTo("INFO");
    }

    /**
     * An exception's message, which can be the database's error text with a
     * body, is also printed by JpaTransactionManager at DEBUG when the commit
     * itself raised it (RefusedRowAtRootTraceTests; the whole package is held),
     * and by Spring MVC when it hands an exception the controller did not catch
     * to the catch-all: HandlerMethod at TRACE and
     * ExceptionHandlerExceptionResolver at DEBUG
     * (UncaughtExceptionAtRootTraceTests). Mutations, each also failing the
     * test named: the org.springframework.orm.jpa line removed; the
     * HandlerMethod line removed; the ExceptionHandlerExceptionResolver line
     * removed.
     */
    @Test
    void loggersThatPrintAnExceptionsMessageAreHeld() {
        Properties application = application();

        assertThat(application.getProperty("logging.level.org.springframework.orm.jpa")).isEqualTo("INFO");
        assertThat(application.getProperty("logging.level.org.springframework.web.method.HandlerMethod"))
                .isEqualTo("INFO");
        assertThat(application.getProperty(
                "logging.level.org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver"))
                .isEqualTo("INFO");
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
