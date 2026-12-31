package com.basketry.conversation.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.conversation.support.LogCanaries;
import com.basketry.conversation.support.LogLevelsRestored;
import com.basketry.conversation.thread.Message;
import com.basketry.conversation.thread.MessageRepository;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.TestPropertySource;

/**
 * An error nobody expected, with a message body in flight (DESIGN.md Section 3,
 * conversation-service, Logging): a 500 with no detail, and the body in no log
 * line and not in the answer, with our packages, Spring and Hibernate turned
 * up. Two ways in: the database refuses the row (a CHECK; on PostgreSQL its
 * error text quotes the row, on H2 it does not), and the repository throws an
 * exception whose message holds the body, as PostgreSQL's does, so the H2 run
 * proves it too. On H2 and in postgresTest. The held loggers (application.yml)
 * stay held: the levels here are set on their parent packages, as a debugging
 * session would, and put back afterwards (LogLevelsRestored). Its own context
 * (basketry.test.context).
 */
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {
        "logging.level.org.springframework=DEBUG",
        "logging.level.org.springframework.web=TRACE",
        "logging.level.org.springframework.security=TRACE",
        "logging.level.com.basketry=TRACE",
        "logging.level.org.hibernate=DEBUG",
        "logging.pattern.console=" + LogCanaries.PATTERN,
        "basketry.test.context=unexpected-error"})
class UnexpectedErrorTests extends DatabaseRefusalTestBase {

    @RegisterExtension
    static final LogLevelsRestored LEVELS = new LogLevelsRestored("org.springframework", "org.springframework.web",
            "org.springframework.security", "com.basketry", "org.hibernate");

    private static final String STUB_SENTINEL = "STUBSENTINEL";

    /**
     * Mutations: application.yml's org.hibernate.orm.jdbc.error line removed
     * (dies in postgresTest: H2's error text holds no row); its
     * org.springframework.transaction line removed; the controller logs the
     * exception's message (PostgreSQL here; the next test on both).
     */
    @Test
    void aRowTheDatabaseRefusesIsA500ThatQuotesNothing(CapturedOutput output) throws Exception {
        bothRefusedByTheDatabase();

        // Without these the check below would pass on an empty capture.
        assertThat(output.getAll()).contains(UNEXPECTED_LINE);
        LogCanaries.assertEachLogged(output.getAll(), "org.springframework.web", "org.springframework.security",
                "com.basketry", "org.hibernate", "org.springframework.jdbc");
        assertNoLineHolds(output.getAll(), SENTINEL);
    }

    /**
     * The repository's exception holds the body in its message, on both
     * databases. Mutations: the controller logs the exception's message;
     * application.yml's org.springframework.transaction line removed
     * (TransactionTemplate's rollback line prints it).
     */
    @Test
    void anExceptionWhoseMessageHoldsTheBodyIsA500ThatQuotesNothing(CapturedOutput output) throws Exception {
        givenTheOrder();
        refused("Hello " + STUB_SENTINEL);
        assertThat(threads()).isZero();
        send(BUYER_JWT, body("Hello")).andExpect(status().isCreated());
        refused("Again " + STUB_SENTINEL);
        assertThat(messages()).isEqualTo(1);

        assertThat(output.getAll()).contains(UNEXPECTED_LINE);
        LogCanaries.assertEachLogged(output.getAll(), "org.springframework.web", "com.basketry",
                "org.hibernate");
        assertNoLineHolds(output.getAll(), STUB_SENTINEL);
    }

    /** Wraps the message repository: a message whose body holds STUBSENTINEL is refused, quoting the row. */
    @TestConfiguration
    static class RefusingRepository {

        @Bean
        static BeanPostProcessor refuseMarkedBodies() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    if (!(bean instanceof MessageRepository repository)) {
                        return bean;
                    }
                    return Proxy.newProxyInstance(MessageRepository.class.getClassLoader(),
                            new Class<?>[] {MessageRepository.class}, (proxy, method, args) -> {
                                if (method.getName().startsWith("save") && args != null && args.length == 1
                                        && args[0] instanceof Message message
                                        && message.getBody().contains(STUB_SENTINEL)) {
                                    throw new DataIntegrityViolationException("could not execute statement [ERROR: "
                                            + "new row violates check constraint\n  Detail: Failing row contains "
                                            + "(1, 1, BUYER, " + message.getBody() + ", 2027-03-01)]");
                                }
                                try {
                                    return method.invoke(repository, args);
                                } catch (InvocationTargetException thrown) {
                                    throw thrown.getCause();
                                }
                            });
                }
            };
        }
    }
}
