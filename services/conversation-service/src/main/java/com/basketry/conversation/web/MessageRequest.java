package com.basketry.conversation.web;

import com.basketry.conversation.web.WebExceptions.InvalidRequest;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;

/**
 * The path and the body of POST /orders/{reference}/threads/{merchantId}/messages,
 * checked together (DESIGN.md Section 3, conversation-service, the message
 * body): every broken rule is named at once in one 400, and no rule ever
 * quotes a value sent, a field name included.
 *
 * <ul>
 *   <li>{@code reference}: ORD- and 20 characters of A-Z and 2-7.</li>
 *   <li>{@code merchantId}: a whole number above 0, written plainly (no sign,
 *       no leading zero), that fits a long.</li>
 *   <li>The body: UTF-8 (strictly: an encoded surrogate is not UTF-8), one
 *       JSON object, no repeated field, nothing after it; {@code body} a JSON
 *       string; any other field counted, never named.</li>
 *   <li>{@code body}: no NUL, no unpaired surrogate, no control character
 *       (Unicode Cc) but tab, line feed and carriage return; then stripped
 *       (String.strip) and 1 to {@value #MAX_CODE_POINTS} code points. Format
 *       characters (Cf, the bidi overrides among them) are allowed: the front
 *       ends render a body as plain text.</li>
 * </ul>
 */
record MessageRequest(String reference, long merchantId, String body) {

    static final int MAX_CODE_POINTS = 2000;

    private static final Pattern REFERENCE = Pattern.compile("ORD-[A-Z2-7]{20}");
    private static final Pattern MERCHANT_ID = Pattern.compile("[1-9][0-9]{0,18}");

    /** The body is personal data: never shown. */
    @Override
    public String toString() {
        return "MessageRequest[reference=" + reference + ", merchantId=" + merchantId + ", body=***]";
    }

    /**
     * @param strict the application's JsonMapper with duplicate detection and no trailing tokens
     * @throws InvalidRequest naming every broken rule
     */
    static MessageRequest read(String reference, String merchantId, byte[] bytes, ObjectReader strict) {
        List<String> violations = new ArrayList<>();
        if (!REFERENCE.matcher(reference).matches()) {
            violations.add("reference must be ORD- and 20 characters of A-Z and 2-7.");
        }
        long merchant = merchantId(merchantId);
        if (merchant <= 0) {
            violations.add("merchantId must be a whole number above 0.");
        }
        String body = body(bytes, strict, violations);
        if (!violations.isEmpty()) {
            throw new InvalidRequest(violations);
        }
        return new MessageRequest(reference, merchant, body);
    }

    /** The id, or 0 when it is not a plain whole number above 0 that fits a long. */
    private static long merchantId(String text) {
        if (!MERCHANT_ID.matcher(text).matches()) {
            return 0;
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException tooLarge) {
            return 0;
        }
    }

    private static String body(byte[] bytes, ObjectReader strict, List<String> violations) {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException notUtf8) {
            violations.add("The body is not valid UTF-8.");
            return null;
        }
        JsonNode tree;
        try {
            tree = text.isBlank() ? null : strict.readTree(text);
        } catch (JacksonException notJson) {
            // Never Jackson's message: it quotes the input.
            violations.add("The body is not strict JSON: one object, no repeated field, nothing after it.");
            return null;
        }
        if (tree == null || !tree.isObject()) {
            violations.add("The body must be a JSON object.");
            return null;
        }
        int unknown = 0;
        for (Iterator<String> names = tree.propertyNames().iterator(); names.hasNext(); ) {
            if (!"body".equals(names.next())) {
                unknown++;
            }
        }
        if (unknown > 0) {
            violations.add(unknown + " unknown field(s), with a name that is not shown.");
        }
        JsonNode value = tree.get("body");
        if (value == null) {
            violations.add("body is required.");
            return null;
        }
        if (!value.isString()) {
            violations.add("body must be a JSON string.");
            return null;
        }
        return text(value.stringValue(), violations);
    }

    /** The characters first, on the body as sent; then the length, stripped. */
    private static String text(String raw, List<String> violations) {
        boolean nul = false;
        boolean unpaired = false;
        boolean control = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < raw.length() && Character.isLowSurrogate(raw.charAt(i + 1))) {
                i++;
            } else if (Character.isSurrogate(c)) {
                unpaired = true;
            } else if (c == 0) {
                nul = true;
            } else if (Character.getType(c) == Character.CONTROL && c != '\t' && c != '\n' && c != '\r') {
                control = true;
            }
        }
        if (nul) {
            violations.add("body must not contain a NUL character.");
        }
        if (unpaired) {
            violations.add("body must not contain an unpaired surrogate.");
        }
        if (control) {
            violations.add("body must not contain a control character other than tab, line feed and carriage return.");
        }
        String stripped = raw.strip();
        int length = stripped.codePointCount(0, stripped.length());
        if (length < 1 || length > MAX_CODE_POINTS) {
            violations.add("body must be 1 to " + MAX_CODE_POINTS
                    + " characters once spaces and line breaks at either end are removed.");
        }
        return stripped;
    }
}
