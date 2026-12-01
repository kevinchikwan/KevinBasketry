package com.basketry.order.support;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeoutException;

/**
 * The real promotion-service, started in this test JVM on a random port: its
 * own application class, run by its own Spring Boot, in a class loader of its
 * own whose parent is the platform class loader. So it reads its own
 * application.yml, its own db/migration and its own dependencies, exactly as
 * when it runs alone, and nothing of it reaches order-service's classpath
 * (or the other way round). Gradle passes its runtime classpath (its jar and
 * dependencies) as the system property {@value #CLASSPATH}.
 *
 * <p>Only what a test must set is given as arguments: the port (0), the
 * internal key, identity-service's URL (the fake's JWKS, for the admin
 * token), the database on PostgreSQL, and the order.succeeded listener off (no
 * broker is needed for pricing).
 */
public final class PromotionServiceInJvm implements AutoCloseable {

    public static final String CLASSPATH = "basketry.test.promotion-classpath";
    /** Startup is given this long at most, then the test fails saying so. */
    static final Duration START_LIMIT = Duration.ofSeconds(90);

    private final URLClassLoader loader;
    private final AutoCloseable context;
    private final int port;

    private PromotionServiceInJvm(URLClassLoader loader, AutoCloseable context, int port) {
        this.loader = loader;
        this.context = context;
        this.port = port;
    }

    /**
     * @param properties Spring properties, passed as {@code --name=value} arguments
     */
    public static PromotionServiceInJvm start(Map<String, String> properties) {
        String classpath = System.getProperty(CLASSPATH);
        if (classpath == null || classpath.isBlank()) {
            throw new IllegalStateException(CLASSPATH + " is not set: run this test through Gradle");
        }
        URLClassLoader loader = new URLClassLoader("promotion-service", urls(classpath),
                ClassLoader.getPlatformClassLoader());
        List<String> arguments = new ArrayList<>();
        properties.forEach((name, value) -> arguments.add("--" + name + "=" + value));
        ExecutorService starter = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "promotion-service-start");
            thread.setContextClassLoader(loader);
            thread.setDaemon(true);
            return thread;
        });
        try {
            Future<PromotionServiceInJvm> started = starter.submit(() -> run(loader, arguments));
            try {
                return started.get(START_LIMIT.toSeconds(), java.util.concurrent.TimeUnit.SECONDS);
            } catch (TimeoutException late) {
                started.cancel(true);
                throw new IllegalStateException("promotion-service did not start within " + START_LIMIT
                        + " (wait ended: time limit)", late);
            } catch (ExecutionException failed) {
                throw new IllegalStateException("promotion-service failed to start (wait ended: startup error)",
                        failed.getCause());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while promotion-service started", interrupted);
            }
        } finally {
            starter.shutdownNow();
        }
    }

    private static PromotionServiceInJvm run(URLClassLoader loader, List<String> arguments) throws Exception {
        // Tomcat sets the JVM's one URLStreamHandlerFactory on its first start. From this class loader
        // that would leave order-service's own Tomcat (a RANDOM_PORT test after this one) failing with
        // "factory already defined"; promotion-service needs no war: URLs, so its Tomcat sets none.
        loader.loadClass("org.apache.catalina.webresources.TomcatURLStreamHandlerFactory")
                .getMethod("disable").invoke(null);
        Class<?> application = loader.loadClass("com.basketry.promotion.PromotionServiceApplication");
        Class<?> springApplication = loader.loadClass("org.springframework.boot.SpringApplication");
        Object context;
        try {
            context = springApplication.getMethod("run", Class.class, String[].class)
                    .invoke(null, application, arguments.toArray(String[]::new));
        } catch (InvocationTargetException failed) {
            throw failed.getCause() instanceof Exception cause ? cause : failed;
        }
        Class<?> environmentCapable = loader.loadClass("org.springframework.core.env.EnvironmentCapable");
        Class<?> propertyResolver = loader.loadClass("org.springframework.core.env.PropertyResolver");
        Object environment = environmentCapable.getMethod("getEnvironment").invoke(context);
        String port = (String) propertyResolver.getMethod("getProperty", String.class)
                .invoke(environment, "local.server.port");
        // ConfigurableApplicationContext extends java.io.Closeable, which both class loaders share.
        return new PromotionServiceInJvm(loader, (AutoCloseable) context, Integer.parseInt(port));
    }

    private static URL[] urls(String classpath) {
        List<URL> urls = new ArrayList<>();
        for (String entry : classpath.split(File.pathSeparator)) {
            try {
                urls.add(Path.of(entry).toUri().toURL());
            } catch (MalformedURLException bad) {
                throw new IllegalStateException("Not a classpath entry: " + entry, bad);
            }
        }
        return urls.toArray(URL[]::new);
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + port;
    }

    /** Stops its Spring context (the web server, the pool, the database), then closes its class loader. */
    @Override
    public void close() throws Exception {
        try {
            context.close();
        } finally {
            loader.close();
        }
    }
}
