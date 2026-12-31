package com.basketry.conversation.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.conversation.support.WebTestBase;
import com.basketry.conversation.thread.MessageService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonAssert;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * An exception MessageController does not catch, its message holding
 * {@link #SENTINEL} (DESIGN.md Section 3, conversation-service, Logging):
 * ConversationExceptionHandler's catch-all answers the bare 500 and logs only
 * the class. The controller hands on an unexpected RuntimeException as an
 * UnexpectedFailure without its message, so the other tests never bring a
 * message to the catch-all. Two ways that do:
 * <ul>
 *   <li>an exception thrown before the controller runs (an interceptor added
 *       for the test);</li>
 *   <li>an Error from MessageService, which the controller's catch does not
 *       name; Spring wraps it in a ServletException that quotes its text.</li>
 * </ul>
 * The subclasses differ only in their log levels, each in its own context
 * (basketry.test.context).
 */
@Import(UncaughtExceptionTestBase.ThrowsBeforeTheController.class)
abstract class UncaughtExceptionTestBase extends WebTestBase {

    static final String SENTINEL = "UNCAUGHTSENTINEL";

    /** The catch-all's line, for each way: the exception's class, nothing else. */
    static final String BEFORE_THE_CONTROLLER = "LOG ERROR com.basketry.conversation.web.ConversationExceptionHandler"
            + " : Unexpected error: java.lang.IllegalStateException";
    static final String AN_ERROR = "LOG ERROR com.basketry.conversation.web.ConversationExceptionHandler"
            + " : Unexpected error: jakarta.servlet.ServletException";

    private static final String THROW = "X-Test-Throw";

    @MockitoBean
    private MessageService failing;

    void anExceptionBeforeTheController() throws Exception {
        answersTheBare500(request().header(THROW, "yes"));
    }

    void anErrorFromTheService() throws Exception {
        when(failing.send(any(), anyLong(), any(), anyLong(), any(), any())).thenThrow(new LinkageError(SENTINEL));
        answersTheBare500(request());
    }

    private static MockHttpServletRequestBuilder request() {
        return messages(REFERENCE, "3").header(HttpHeaders.AUTHORIZATION, "Bearer " + BUYER_JWT)
                .contentType("application/json").content(body("Hello"));
    }

    private void answersTheBare500(MockHttpServletRequestBuilder request) throws Exception {
        String answer = mvc.perform(request).andExpect(status().isInternalServerError())
                .andExpect(content().contentType("application/problem+json")).andReturn()
                .getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonAssert.comparator(JsonCompareMode.STRICT).assertIsMatch("{\"title\":\"Internal Server Error\","
                + "\"status\":500,\"instance\":\"/orders/ORD-ABCDEFGHIJKLMNOPQRST/threads/3/messages\"}", answer);
    }

    /** The canary first, whole line, so neither an empty capture nor a longer line can pass. */
    static void assertLoggedByClassOnly(String logged, String expected) {
        assertThat(logged.lines()).contains(expected);
        assertThat(logged.lines().filter(line -> line.contains(SENTINEL)).toList())
                .as("log lines that hold the exception's message").isEmpty();
    }

    @TestConfiguration
    static class ThrowsBeforeTheController implements WebMvcConfigurer {

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(new HandlerInterceptor() {
                @Override
                public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                    if (request.getHeader(THROW) != null) {
                        throw new IllegalStateException(SENTINEL);
                    }
                    return true;
                }
            });
        }
    }
}
