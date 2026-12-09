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
}
