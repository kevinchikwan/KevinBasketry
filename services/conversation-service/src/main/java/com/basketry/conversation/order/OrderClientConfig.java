package com.basketry.conversation.order;

import com.basketry.conversation.config.DownstreamServices;
import java.net.URI;
import java.net.http.HttpClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * The RestClient for order-service, on the JDK HttpClient with its connect
 * and read timeouts, as order-service's clients. The caller's bearer token is
 * sent with it, so the base URL comes from configuration only (never from a
 * request) and is checked at startup, and redirects are never followed: a
 * redirect is an answer like any other, and the token goes nowhere else.
 */
@Configuration(proxyBeanMethods = false)
class OrderClientConfig {

    @Bean
    RestClient orderRestClient(DownstreamServices services) {
        return restClient(services.order());
    }

    static RestClient restClient(DownstreamServices.Endpoint endpoint) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(endpoint.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(endpoint.readTimeout());
        return RestClient.builder()
                .baseUrl(checkedBaseUrl(endpoint.baseUrl()))
                .requestFactory(requestFactory)
                .build();
    }

    /**
     * An absolute http or https URL with a host and nothing a request could be
     * steered by: no user info, query or fragment.
     *
     * @throws IllegalStateException otherwise, at startup
     */
    static String checkedBaseUrl(String baseUrl) {
        URI uri;
        try {
            uri = URI.create(baseUrl == null ? "" : baseUrl);
        } catch (IllegalArgumentException malformed) {
            throw new IllegalStateException("basketry.order.base-url is not a URL");
        }
        boolean web = "http".equals(uri.getScheme()) || "https".equals(uri.getScheme());
        if (!web || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new IllegalStateException(
                    "basketry.order.base-url must be an http or https URL with a host and no query");
        }
        return baseUrl;
    }
}
