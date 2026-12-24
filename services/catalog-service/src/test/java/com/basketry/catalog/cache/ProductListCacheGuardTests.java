package com.basketry.catalog.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.basketry.catalog.support.InMemoryProductListCache;
import com.basketry.catalog.support.LogLevelsRestored;
import com.basketry.catalog.support.MutableClock;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.data.redis.RedisConnectionFailureException;

/** Row 8 of the Day 12 review: Redis failures become "unavailable", and Redis is then skipped for a while. */
@ExtendWith(OutputCaptureExtension.class)
class ProductListCacheGuardTests {

    /** One test turns the guard's logger up to DEBUG; its level is put back. */
    @RegisterExtension
    static final LogLevelsRestored LEVELS = new LogLevelsRestored(ProductListCacheGuard.class.getName());

    private final MutableClock clock = new MutableClock();
    private final InMemoryProductListCache fake = new InMemoryProductListCache(clock);
    private final ProductListCacheGuard guard = new ProductListCacheGuard(fake,
            new CacheProperties(Duration.ofSeconds(60), Duration.ofSeconds(10)), clock);

    /** Mutation: no skip window (every listing would wait for a timeout while Redis is down). */
    @Test
    void afterAFailureRedisIsSkippedForTheWindowThenTriedAgain(CapturedOutput output) {
        fake.setUnavailable(true);
        assertThat(guard.version("all")).isEmpty();
        fake.setUnavailable(false);

        clock.advance(Duration.ofSeconds(9));
        assertThat(guard.version("all")).isEmpty();
        assertThat(guard.bump("all")).isFalse();
        assertThat(guard.put("k", "page")).isFalse();
        assertThat(guard.get("k")).isEmpty();
        assertThat(fake.bumps()).isZero();

        clock.advance(Duration.ofSeconds(1));
        assertThat(guard.version("all")).hasValue(0);
        assertThat(output).contains("WARN").contains("The listing cache (Redis) is unavailable")
                .contains("The listing cache (Redis) is reachable again");
    }

    /** Mutation: store pages without the configured TTL. */
    @Test
    void pagesAreStoredWithTheConfiguredTtl() {
        guard.put("k", "page");

        clock.advance(Duration.ofSeconds(59));
        assertThat(guard.get("k")).hasValue("page");
        clock.advance(Duration.ofSeconds(1));
        assertThat(guard.get("k")).isEmpty();
    }

    @Test
    void anOutageIsWarnedAboutOnceNotOnEveryCall(CapturedOutput output) {
        fake.setUnavailable(true);

        for (int i = 0; i < 3; i++) {
            guard.version("all");
            clock.advance(Duration.ofSeconds(11));
        }

        assertThat(output.toString().split("is unavailable", -1)).hasSize(2);
    }

    /**
     * Both lines name the failure's class, never its message (a host, a
     * library's text; F0): the WARN of the first failure and the DEBUG of each
     * later one. Mutations: the WARN given the message; the DEBUG given the
     * exception (its message and stack trace).
     */
    @Test
    void anOutageIsLoggedByClassOnly(CapturedOutput output) {
        LoggingSystem.get(getClass().getClassLoader()).setLogLevel(ProductListCacheGuard.class.getName(), LogLevel.DEBUG);
        ProductListCache failing = mock(ProductListCache.class);
        when(failing.version(anyString())).thenThrow(new RedisConnectionFailureException("redissentinel7q"));
        ProductListCacheGuard own = new ProductListCacheGuard(failing,
                new CacheProperties(Duration.ofSeconds(60), Duration.ofSeconds(10)), clock);

        own.version("all");
        clock.advance(Duration.ofSeconds(11));
        own.version("all");

        String failure = "org.springframework.data.redis.RedisConnectionFailureException";
        assertThat(output).contains("The listing cache (Redis) is unavailable (" + failure + "). Listings are read")
                .contains("The listing cache (Redis) is still unavailable: " + failure)
                .doesNotContain("redissentinel7q");
    }
}
