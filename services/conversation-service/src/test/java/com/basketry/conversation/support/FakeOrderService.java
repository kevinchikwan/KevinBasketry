package com.basketry.conversation.support;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * One real HTTP server standing in for identity-service's JWKS and
 * order-service's GET /orders/{reference}?view=buyer, so conversation-service's
 * token check and OrderClient run their real HTTP path (timeouts, headers,
 * status codes, bodies).
 *
 * <p>The order answer copies order-service's rule (OrderReadController): 200
 * with the buyer view for a token with BUYER whose sub is the order's buyer,
 * 404 for anyone else and for an order it does not have. The token's claims
 * are read without checking the signature: conversation-service has already
 * verified it. A test can make the order path answer a fixed status and body
 * (with headers), answer late, or run a hook while answering. Each call is
 * kept with its URI and Authorization header.
 */
public final class FakeOrderService implements AutoCloseable {

    public static final String JWKS = "/.well-known/jwks.json";

    private static FakeOrderService shared;

    private final HttpServer server;
    private final Map<String, Order> orders = new ConcurrentHashMap<>();
    private final List<Call> calls = new ArrayList<>();
    private volatile Fixed fixed;
    private volatile Duration delay;
    private volatile Consumer<String> whileAnswering;

    private FakeOrderService() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "fake-order-service");
            thread.setDaemon(true);
            return thread;
        }));
        server.createContext("/", this::handle);
        server.start();
    }

    /** One server for the whole test run, with the JWKS of {@link TestTokens#KEY}. */
    public static synchronized FakeOrderService shared() {
        if (shared == null) {
            shared = new FakeOrderService();
        }
        return shared;
    }

    /** A server of its own, for a test that needs a second host; close it after. */
    public static FakeOrderService start() {
        return new FakeOrderService();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** Back to no orders, answering normally, with no calls kept. */
    public synchronized void reset() {
        orders.clear();
        calls.clear();
        fixed = null;
        delay = null;
        whileAnswering = null;
    }

    /** order-service has this order, placed by {@code buyerAccountId}, with these merchants. */
    public void givenOrder(String reference, long buyerAccountId, long... merchantIds) {
        orders.put(reference, new Order(buyerAccountId, Arrays.stream(merchantIds).boxed().toList()));
    }

    /** Every order request answers {@code status} with {@code body}, until reset. */
    public void answer(int status, String body) {
        answer(status, body.getBytes(StandardCharsets.UTF_8), Map.of());
    }

    /** Every order request answers {@code status} with these bytes and headers, until reset. */
    public void answer(int status, byte[] body, Map<String, String> headers) {
        fixed = new Fixed(status, body.clone(), Map.copyOf(headers));
    }

    /** Every order answer waits this long first. */
    public void answerAfter(Duration wait) {
        this.delay = wait;
    }

    /** {@code hook} runs on the server's thread while each order request is being answered, until reset. */
    public void whileAnswering(Consumer<String> hook) {
        this.whileAnswering = hook;
    }

    /** The order requests (the JWKS fetches are not kept). */
    public synchronized List<Call> calls() {
        return List.copyOf(calls);
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (JWKS.equals(path)) {
            respond(exchange, 200, new JWKSet(TestTokens.KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8),
                    Map.of());
            return;
        }
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        try (var in = exchange.getRequestBody()) {
            in.readAllBytes();
        }
        synchronized (this) {
            calls.add(new Call(exchange.getRequestMethod(), exchange.getRequestURI().toString(), authorization));
        }
        Consumer<String> hook = whileAnswering;
        if (hook != null) {
            hook.accept(path);
        }
        Duration wait = delay;
        if (wait != null) {
            try {
                Thread.sleep(wait);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        }
        Fixed answer = fixed;
        if (answer != null) {
            respond(exchange, answer.status(), answer.body(), answer.headers());
            return;
        }
        order(exchange, path, authorization);
    }

    /** order-service's rule for view=buyer (OrderReadController). */
    private void order(HttpExchange exchange, String path, String authorization) throws IOException {
        String reference = path.startsWith("/orders/") ? path.substring("/orders/".length()) : "";
        Order order = orders.get(reference);
        JWTClaimsSet claims = claims(authorization);
        boolean buyer = claims != null && order != null && capabilities(claims).contains("BUYER")
                && Long.toString(order.buyerAccountId()).equals(claims.getSubject());
        if (!"view=buyer".equals(exchange.getRequestURI().getRawQuery()) || !buyer) {
            respond(exchange, 404, "{\"title\":\"Not Found\",\"status\":404}".getBytes(StandardCharsets.UTF_8),
                    Map.of());
            return;
        }
        String merchants = order.merchantIds().stream()
                .map(id -> "{\"merchantId\":" + id + ",\"subtotal\":2.50,\"discount\":0.00,\"amount\":2.50,"
                        + "\"status\":\"CHARGED\",\"reasonCode\":null}")
                .collect(Collectors.joining(","));
        respond(exchange, 200, ("{\"reference\":\"" + reference + "\",\"status\":\"SUCCEEDED\",\"totalAmount\":2.50,"
                + "\"couponCode\":null,\"createdAt\":\"2027-03-01T09:00:00Z\",\"merchants\":[" + merchants
                + "],\"lines\":[]}").getBytes(StandardCharsets.UTF_8), Map.of());
    }

    private static JWTClaimsSet claims(String authorization) {
        if (authorization == null || authorization.length() < 7
                || !authorization.substring(0, 7).equalsIgnoreCase("Bearer ")) {
            return null;
        }
        try {
            return SignedJWT.parse(authorization.substring(7)).getJWTClaimsSet();
        } catch (ParseException notAToken) {
            return null;
        }
    }

    private static List<String> capabilities(JWTClaimsSet claims) {
        try {
            List<String> capabilities = claims.getStringListClaim("capabilities");
            return capabilities == null ? List.of() : capabilities;
        } catch (ParseException notAList) {
            return List.of();
        }
    }

    private static void respond(HttpExchange exchange, int status, byte[] bytes, Map<String, String> headers)
            throws IOException {
        exchange.getResponseHeaders().set("Content-Type",
                status >= 400 ? "application/problem+json" : "application/json");
        headers.forEach((name, value) -> exchange.getResponseHeaders().set(name, value));
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
        exchange.close();
    }

    /** One order request as it arrived: method, full URI (path and query) and the Authorization header. */
    public record Call(String method, String uri, String authorization) {
    }

    private record Order(long buyerAccountId, List<Long> merchantIds) {
    }

    private record Fixed(int status, byte[] body, Map<String, String> headers) {
    }
}
