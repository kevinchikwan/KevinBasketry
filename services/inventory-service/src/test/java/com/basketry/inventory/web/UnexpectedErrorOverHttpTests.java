package com.basketry.inventory.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.basketry.inventory.stock.StockLevelRepository;
import com.basketry.inventory.support.InventoryServiceTestBase;
import com.basketry.inventory.support.TestTokens;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.domain.Pageable;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonAssert;
import org.springframework.test.json.JsonCompareMode;

/**
 * An error nothing maps is the catch-all's bare 500 problem detail whatever
 * the Accept header, over a real port, because Spring Boot's own error page
 * (what answered before F0, DESIGN.md Section 3, inventory-service) needs the
 * servlet container. Mutations: the catch-all handler removed (Boot's error
 * JSON, its HTML page or an empty body; the container logs the exception
 * whole); the handler logs the exception besides its class.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(OutputCaptureExtension.class)
class UnexpectedErrorOverHttpTests extends InventoryServiceTestBase {

    private static final String SENTINEL = "bugsentinel7q";

    @LocalServerPort
    private int port;

    @MockitoBean
    private StockLevelRepository failingStockLevels;

    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void theStockReadFails() {
        when(failingStockLevels.findAll(any(Pageable.class))).thenThrow(new IllegalStateException(SENTINEL));
    }

    @ParameterizedTest
    @ValueSource(strings = {"*/*", "text/html", "image/png"})
    void anUnexpectedErrorIsABareProblemDetailWhateverIsAccepted(String accept, CapturedOutput output) throws Exception {
        int from = output.getAll().length();

        HttpResponse<String> response = send("GET", accept);

        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
        JsonAssert.comparator(JsonCompareMode.STRICT).assertIsMatch(
                "{\"title\":\"Internal Server Error\",\"status\":500,\"instance\":\"/stock\"}", response.body());
        assertLoggedByClassOnly(output, from);
    }

    @Test
    void anUnexpectedErrorOfAHeadHasNoBody(CapturedOutput output) throws Exception {
        int from = output.getAll().length();

        HttpResponse<String> response = send("HEAD", "*/*");

        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
        assertThat(response.body()).isEmpty();
        assertLoggedByClassOnly(output, from);
    }

    private HttpResponse<String> send(String method, String accept) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/stock"))
                .method(method, HttpRequest.BodyPublishers.noBody()).header("Accept", accept)
                .header("Authorization", "Bearer " + TestTokens.admin()).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static void assertLoggedByClassOnly(CapturedOutput output, int from) {
        assertThat(output.getAll().substring(from))
                .contains("Unexpected error: java.lang.IllegalStateException").doesNotContain(SENTINEL);
    }
}