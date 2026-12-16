package com.basketry.conversation.web;

import com.basketry.conversation.auth.TokenCapabilities;
import com.basketry.conversation.auth.TokenCapabilities.InvalidTokenSubjectException;
import com.basketry.conversation.order.OrderLookupException;
import com.basketry.conversation.thread.ConversationRefusal;
import com.basketry.conversation.thread.MessageService;
import com.basketry.conversation.thread.MessageService.Sent;
import com.basketry.conversation.thread.SenderType;
import com.basketry.conversation.web.WebExceptions.BodyTooLarge;
import com.basketry.conversation.web.WebExceptions.Forbidden;
import com.basketry.conversation.web.WebExceptions.UnexpectedFailure;
import com.basketry.conversation.web.WebExceptions.UnsupportedMediaType;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.util.OptionalLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

/**
 * POST /orders/{reference}/threads/{merchantId}/messages (FR-B14, FR-M13,
 * FR-M14; DESIGN.md Section 3, conversation-service). The answers come in this
 * order: 401 or 503 for the token (the chain; a sub that is not an account is
 * a 401 here); 403 from the token alone; 415 for the content type; 413 for
 * the size; one 400 for the path and the body; then 404, 409 and 503 from
 * MessageService.
 *
 * <p>The body is read here, as bytes, and only after the 403s: there is no
 * {@code @RequestBody} and no {@code consumes}, either of which would make
 * Spring read the body or answer 415 before the token is looked at. So the
 * body of a caller who cannot use the endpoint is never read.
 *
 * <p>The caller is the merchant when its token has MERCHANT and a merchantId
 * claim equal to the path's, compared with the path as sent (so a malformed
 * one never matches); otherwise the buyer, which needs BUYER.
 */
@RestController
public class MessageController {

    static final int MAX_BODY_BYTES = 32 * 1024;

    private static final Logger log = LoggerFactory.getLogger(MessageController.class);

    private final MessageService messages;
    private final ObjectReader strict;

    public MessageController(MessageService messages, JsonMapper json) {
        this.messages = messages;
        // FAIL_ON_TRAILING_TOKENS is Jackson 3's default; it is named so the rule does not rest on a default.
        this.strict = json.reader()
                .with(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @PostMapping("/orders/{reference}/threads/{merchantId}/messages")
    public ResponseEntity<SentMessage> send(@PathVariable String reference, @PathVariable String merchantId,
                                            @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        try {
            long accountId = TokenCapabilities.accountId(jwt);
            boolean asMerchant = isTheMerchant(jwt, merchantId);
            if (TokenCapabilities.isAdmin(jwt)) {
                throw new Forbidden("An Admin token cannot send messages.");
            }
            if (!asMerchant && !TokenCapabilities.isBuyer(jwt)) {
                throw new Forbidden("Sending a message needs a buyer account or the thread's merchant.");
            }
            requireJson(request.getContentType());
            MessageRequest message = MessageRequest.read(reference, merchantId, body(request), strict);
            Sent sent = messages.send(message.reference(), message.merchantId(),
                    asMerchant ? SenderType.MERCHANT : SenderType.BUYER, accountId, message.body(),
                    request.getHeader(HttpHeaders.AUTHORIZATION));
            return ResponseEntity
                    .created(URI.create("/orders/" + message.reference() + "/threads/" + message.merchantId()))
                    .body(SentMessage.of(sent, asMerchant));
        } catch (InvalidTokenSubjectException | Forbidden | UnsupportedMediaType | BodyTooLarge
                 | WebExceptions.InvalidRequest | ConversationRefusal | OrderLookupException known) {
            throw known;
        } catch (RuntimeException | IOException unexpected) {
            log.error("Unexpected error: {}", unexpected.getClass().getName());
            throw new UnexpectedFailure(unexpected);
        }
    }

    private static boolean isTheMerchant(Jwt jwt, String pathMerchantId) {
        OptionalLong claim = TokenCapabilities.merchantId(jwt);
        return claim.isPresent() && Long.toString(claim.getAsLong()).equals(pathMerchantId);
    }

    /** application/json or application/*+json, with no charset or UTF-8. */
    private static void requireJson(String contentType) {
        if (contentType == null) {
            throw new UnsupportedMediaType();
        }
        MediaType type;
        try {
            type = MediaType.parseMediaType(contentType);
        } catch (InvalidMediaTypeException malformed) {
            throw new UnsupportedMediaType();
        }
        boolean json = "application".equals(type.getType())
                && ("json".equals(type.getSubtype()) || type.getSubtype().endsWith("+json"));
        String charset = type.getParameter("charset");
        if (!json || (charset != null && !"utf-8".equalsIgnoreCase(charset.replace("\"", "")))) {
            throw new UnsupportedMediaType();
        }
    }

    /**
     * At most {@value #MAX_BODY_BYTES} bytes, counted as read (a chunked body
     * has no Content-Length, and a declared one can be wrong); a declared
     * length above it is refused unread.
     */
    private static byte[] body(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > MAX_BODY_BYTES) {
            throw new BodyTooLarge();
        }
        byte[] bytes = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (bytes.length > MAX_BODY_BYTES) {
            throw new BodyTooLarge();
        }
        return bytes;
    }
}
