package com.basketry.conversation.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.conversation.support.WebTestBase;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Stream;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpHeaders;

/**
 * The message body (DESIGN.md Section 3, conversation-service, the message
 * body): what is refused, named at once and never quoted, and what is stored,
 * exactly. JSON escapes are built with {@link #u}, so the test sends the
 * escape itself and Jackson decodes it, as for a real client.
 */
class MessageBodyRulesTests extends WebTestBase {

    private static final String NUL = "body must not contain a NUL character.";
    private static final String SURROGATE = "body must not contain an unpaired surrogate.";
    private static final String CONTROL =
            "body must not contain a control character other than tab, line feed and carriage return.";
    private static final String LENGTH = "body must be 1 to 2000 characters once spaces and line breaks at either end"
            + " are removed.";
    private static final String NOT_A_STRING = "body must be a JSON string.";
    private static final String NOT_AN_OBJECT = "The body must be a JSON object.";
    private static final String NOT_STRICT = "The body is not strict JSON: one object, no repeated field, nothing "
            + "after it.";
    private static final String NOT_UTF8 = "The body is not valid UTF-8.";

    /** U+1F600, outside the BMP: two UTF-16 units, one code point. */
    private static final String EMOJI = Character.toString(0x1F600);

    @BeforeEach
    void theOrder() {
        givenTheOrder();
    }

    private String stored() {
        return jdbc.queryForObject("SELECT body FROM message", String.class);
    }

    private static String quoted(String jsonStringContent) {
        return "{\"body\":\"" + jsonStringContent + "\"}";
    }

    static Stream<Arguments> refused() {
        return Stream.of(
                Arguments.of("NUL", quoted("a" + u(0) + "b"), List.of(NUL)),
                Arguments.of("a lone high surrogate", quoted("a" + u(0xD800) + "b"), List.of(SURROGATE)),
                Arguments.of("a lone low surrogate", quoted(u(0xDC00) + "b"), List.of(SURROGATE)),
                Arguments.of("a pair the wrong way round", quoted(u(0xDE00) + u(0xD83D)), List.of(SURROGATE)),
                Arguments.of("a high surrogate at the end", quoted("ab" + u(0xD83D)), List.of(SURROGATE)),
                Arguments.of("BEL", quoted("a" + u(0x07) + "b"), List.of(CONTROL)),
                Arguments.of("ESC", quoted("a" + u(0x1B) + "[31mb"), List.of(CONTROL)),
                Arguments.of("DEL", quoted("a" + u(0x7F)), List.of(CONTROL)),
                Arguments.of("NEL, a C1 control", quoted("a" + u(0x85) + "b"), List.of(CONTROL)),
                Arguments.of("U+009F", quoted("a" + u(0x9F) + "b"), List.of(CONTROL)),
                Arguments.of("a control character at the end, stripped or not", quoted("a" + u(0x1C)),
                        List.of(CONTROL)),
                Arguments.of("three rules at once", quoted(u(0) + u(0x07) + u(0xD800)), List.of(NUL, SURROGATE, CONTROL)),
                Arguments.of("empty", quoted(""), List.of(LENGTH)),
                Arguments.of("only spaces and line breaks", quoted("  " + u(0x0A) + u(0x09) + u(0x3000) + " "),
                        List.of(LENGTH)),
                Arguments.of("2001 characters", quoted("a".repeat(2001)), List.of(LENGTH)),
                Arguments.of("2001 code points outside the BMP", quoted(EMOJI.repeat(2001)), List.of(LENGTH)),
                Arguments.of("null", "{\"body\":null}", List.of(NOT_A_STRING)),
                Arguments.of("a number", "{\"body\":5}", List.of(NOT_A_STRING)),
                Arguments.of("true", "{\"body\":true}", List.of(NOT_A_STRING)),
                Arguments.of("an object", "{\"body\":{\"text\":\"a\"}}", List.of(NOT_A_STRING)),
                Arguments.of("an array", "{\"body\":[\"a\"]}", List.of(NOT_A_STRING)),
                Arguments.of("no body field", "{}", List.of("body is required.")),
                Arguments.of("an array body", "[\"a\"]", List.of(NOT_AN_OBJECT)),
                Arguments.of("a string body", "\"a\"", List.of(NOT_AN_OBJECT)),
                Arguments.of("the JSON null", "null", List.of(NOT_AN_OBJECT)),
                Arguments.of("an empty request body", "", List.of(NOT_AN_OBJECT)),
                Arguments.of("a blank request body", "  \n ", List.of(NOT_AN_OBJECT)),
                Arguments.of("a repeated field", "{\"body\":\"a\",\"body\":\"b\"}", List.of(NOT_STRICT)),
                Arguments.of("a second object", "{\"body\":\"a\"} {}", List.of(NOT_STRICT)),
                Arguments.of("something after the object", "{\"body\":\"a\"}x", List.of(NOT_STRICT)),
                Arguments.of("an unescaped control character", "{\"body\":\"a" + (char) 7 + "b\"}", List.of(NOT_STRICT)),
                Arguments.of("unknown fields", "{\"body\":\"a\",\"secretName\":1,\"other\":\"x\"}",
                        List.of("2 unknown field(s), with a name that is not shown.")));
    }

    /**
     * Each body is refused with exactly these violations, nothing is stored,
     * and the answer never holds a field name or value sent. Mutations: each
     * character rule removed in turn (NUL, unpaired surrogates, Cc); tab or
     * line feed refused too; {@code length()} for code points; duplicate
     * detection off; an unknown field named.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("refused")
    void aBodyThatBreaksARuleIs400(String name, String json, List<String> violations) throws Exception {
        String answer = send(BUYER_JWT, json)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.violations").value(Matchers.contains(violations.toArray())))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertThat(answer).doesNotContain("secretName").doesNotContain("[31m");
        assertThat(orderService.calls()).isEmpty();
        assertThat(messages()).isZero();
    }

    /** Bytes that are not UTF-8, raw surrogate bytes (CESU-8) included. Mutation: a lenient decoder. */
    @Test
    void bytesThatAreNotUtf8Are400() throws Exception {
        byte[] prefix = "{\"body\":\"a".getBytes(StandardCharsets.UTF_8);
        for (byte[] bad : List.of(new byte[] {(byte) 0xC3, (byte) 0x28}, new byte[] {(byte) 0xED, (byte) 0xA0,
                (byte) 0x80}, new byte[] {(byte) 0xFF})) {
            byte[] body = new byte[prefix.length + bad.length + 2];
            System.arraycopy(prefix, 0, body, 0, prefix.length);
            System.arraycopy(bad, 0, body, prefix.length, bad.length);
            body[body.length - 2] = '"';
            body[body.length - 1] = '}';
            mvc.perform(messages(REFERENCE, "3").header(HttpHeaders.AUTHORIZATION, "Bearer " + BUYER_JWT)
                            .contentType("application/json").content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.violations").value(Matchers.contains(NOT_UTF8)));
        }
        assertThat(messages()).isZero();
    }

    static Stream<Arguments> accepted() {
        String tabsAndBreaks = "a" + (char) 9 + "b" + (char) 10 + "c" + (char) 13 + (char) 10 + "d";
        return Stream.of(
                Arguments.of("tab, line feed and carriage return inside",
                        quoted("a" + u(9) + "b" + u(10) + "c" + u(13) + u(10) + "d"), tabsAndBreaks),
                Arguments.of("spaces and line breaks at either end stripped",
                        quoted(u(10) + "  " + u(0x3000) + "Hello" + u(9) + u(10) + " "), "Hello"),
                Arguments.of("format characters, a bidi override among them",
                        quoted("a" + u(0x202E) + "b" + u(0x200D) + "c" + u(0xFEFF)),
                        "a" + (char) 0x202E + "b" + (char) 0x200D + "c" + (char) 0xFEFF),
                Arguments.of("a no-break space is not stripped", quoted(u(0xA0) + "a" + u(0xA0)),
                        (char) 0xA0 + "a" + (char) 0xA0),
                Arguments.of("2000 characters", quoted("a".repeat(2000)), "a".repeat(2000)),
                Arguments.of("2000 characters and spaces at either end", quoted("  " + "a".repeat(2000) + "  "),
                        "a".repeat(2000)),
                Arguments.of("2000 code points outside the BMP, as UTF-8", quoted(EMOJI.repeat(2000)),
                        EMOJI.repeat(2000)),
                Arguments.of("2000 code points outside the BMP, as escaped pairs",
                        quoted((u(0xD83D) + u(0xDE00)).repeat(2000)), EMOJI.repeat(2000)),
                Arguments.of("HTML is text", quoted("<script>alert(1)</script>"), "<script>alert(1)</script>"));
    }

    /**
     * Each body is stored exactly as accepted (stripped). 2,000 code points
     * outside the BMP are 4,000 UTF-16 units and fit both databases, and as
     * escaped pairs they are 24,000 bytes, under the 32 KB limit. Mutations:
     * the strip removed; {@code length()} for code points.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("accepted")
    void aBodyIsStoredExactlyAsAccepted(String name, String json, String expected) throws Exception {
        send(BUYER_JWT, json).andExpect(status().isCreated());

        assertThat(stored()).isEqualTo(expected);
    }
}
