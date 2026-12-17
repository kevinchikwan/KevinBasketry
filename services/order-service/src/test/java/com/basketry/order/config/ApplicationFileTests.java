package com.basketry.order.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

/**
 * Settings read from application.yml itself: a test that turns a logger up
 * with a setting for its exact name would override the file, so the holds are
 * pinned here and PendingCardNumberLoggingTests shows they hold when only
 * their packages are turned up.
 */
class ApplicationFileTests {

    private static Properties application() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        return yaml.getObject();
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
}
