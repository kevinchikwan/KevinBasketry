# Roadmap
Status as of 25 Nov 2026. One checkbox per small commit; each should fit in a day.

## Done
- [x] identity, catalog, merchant, inventory, payment and order services, with the checkout saga
- [x] End-to-end script across six real processes (scripts/e2e-order.ps1)
- [x] README as a portfolio page; CI runs the default build on every push

## A. promotion-service
- [x] A1 Design answered: DESIGN and REQUIREMENTS updated (docs only)
- [x] A2 Empty service: module, port 8086, database promotion, Compose and README tables, health check
- [x] A3 Coupon table (Flyway) and the code and amount rules; FlywayWiringTests then expects V1, and spring-boot-starter-data-jpa comes in
- [x] A4 Discount maths: percentage, fixed with cap, split between merchants, largest-remainder rounding, random-cart test
- [x] A5 Pricing service: expired, inactive and not-applicable coupons refused with a reason
- [x] A6 Internal pricing endpoint with the shared key (copy order-service's InternalApiKey: whitespace stripped, at least 32 characters, unset means a WARN and every call refused); the contract in docs/contracts/coupon-pricing.json
- [x] A7 Create, deactivate and list coupons (Merchant and Admin): POST /coupons, GET /coupons, GET /coupons/{id} and POST /coupons/{id}/deactivate behind a JWT chain of their own; the strict JSON settings of A6 and the body read by the controller; the 409 decided by the unique constraint (CouponCreateRaceTests on PostgreSQL); docs/contracts/coupon-admin.json; CouponHttpLeakTests (sentinels in refused bodies, no bearer token in a log line)
- [x] A8 order.succeeded consumer and the usage count: one group, promotion-service (listeners with idIsGroup = false, and the one-group test from order-service's ResultListenerKafkaTests); copy the corrected isDatabaseFailure comment and the fixed TransactionBoundaryTests (calls counted when they return); and pricing writes no coupon_usage row (the assertion A5's CouponPricingDatabaseTests could not make before the table existed). Done in two commits: the listener, coupon_usage and the counting (part 1); usageCount on every coupon answer, one grouped query per list page (part 2)
- [x] A9 order-service: PromotionClient and CouponValidator, including a fully comped order: the body rule becomes expectedTotal >= 0 (and the coupon code normalised before the fingerprint), Amounts throws on a negative net, and zero-leg tests for the saga, the endpoint, order.succeeded (every merchant in the cart) and e2e; the buyer order view gains subtotal and discount per merchant and lists comped merchants (amount 0.00, built from their lines); order-service's copy of the code rule is tested in its own test against docs/coupon-code-vectors.txt (the file found from the module's directory, as promotion-service's CouponCodeVectorTests does), and decide there whether coupon_code gets promotion-service's ck_coupon_code CHECK; order-service sends the merchants in merchantId order and does not need a cart order; PromotionClient's test reads docs/contracts/coupon-pricing.json, the file promotion-service's PricingContractTests reads (found from the module's directory), and a problem detail has no "type" member (Spring leaves out about:blank)
- [x] A10 e2e: merchant coupon, platform coupon split, comped order; the -Postgres run needs BASKETRY_PROMOTION_DB_PASSWORD = New-Secret, as the other databases have (scripts/e2e-coupons.ps1: also the four refusals, promotion-service stopped and started, the usage count with a failed order and a duplicate event, and a replay with a differently cased code)

## B. conversation-service
- [x] B1a Design answered: DESIGN updated (orderReference and merchantId as references, merchantId in the URL, the endpoints, body and logging rules); order-service's GET /orders/{reference}?view=buyer, the buyer view for the order's buyer only and a 404 for everyone else (OrderReadEndpointTests)
- [x] B1 Empty service, thread and message tables: module, port 8087, database conversation, Compose and README tables, health check, DB_CLOSE_DELAY=-1 (LocalDatabaseTests); Flyway V1 with the unique (order_reference, merchant_id), the CHECKs (ThreadTableTests, MessageTableTests) and the indexes (SchemaIndexTests, through JDBC metadata on both databases). No JPA or security yet: they come with B2's first endpoint
- [x] B2 Open a thread and send a message. Tests include: the answer order (401/503, then 403 from the token alone before the body is read, then 400, then 404/409/503), and an ADMIN-only token whose sub equals the order's buyer id is a 403 with no call to order-service. The JPA sequence generators for thread_id_seq and message_id_seq use allocationSize = 1 (V1 has INCREMENT BY 1), with a test that two messages get ascending ids 1 apart
- [ ] B3 Read a thread, resolve it
- [ ] B4 Security: nobody else's thread is visible
- [ ] B5 README, status row, short e2e check

## C. platform-service
- [ ] C1 Empty service, order summary table
- [ ] C2 Summary built from order.succeeded (idempotent)
- [ ] C3 GET /platform/stats (Admin)
- [ ] C4 README and a short e2e check

## D. Front end
- [ ] D1 Browse products
- [ ] D2 Cart in the browser
- [ ] D3 Checkout with a fresh Idempotency-Key and the total shown
- [ ] D4 Order page that polls until final
- [ ] D5 Order history
- [ ] D6 Merchant: my products and stock
- [ ] D7 Merchant: my orders
- [ ] D8 Admin: the repair queue

## E. Deployment
- [ ] E1 Topic compaction for merchant.status.changed
- [ ] E2 Secrets and the seeded admin password replaced by a setup step
- [ ] E3 A Dockerfile per service
- [ ] E4 Kubernetes manifests, run on kind
- [ ] E5 k3s on the EC2 instance
- [ ] E6 README with the live URL

## F. Small items (30 to 60 minutes each)
- [ ] order-service, before D8: a dead-lettered charged result must leave a trace the repair queue (D8) can show: set needsAttention, or request the refund; today the order ends FAILED with needsAttention false and no refund request (also true for a malformed charged result). Until then only an ERROR line and the dead letter show it, and it must be replayed by hand (DESIGN Section 5, order-service results)
- [ ] GET /products?category=%00 is public and gives 500 on PostgreSQL (H2 accepts NUL); same for a NUL in a product name. Should be 400, body never names the value; test must run on PostgreSQL
- [ ] identity login email with NUL: public, 500 on PostgreSQL, should be 400 (each needs a refusal-body decision; after F0, before the front ends; tests must run on PostgreSQL)
- [ ] merchant name and category with NUL: Admin only, 500, should be 400 (each needs a refusal-body decision; after F0, before the front ends; tests must run on PostgreSQL)
- [x] order results: a reasonCode with a NUL is refused by the parser and dead-lettered at once; a row the database refuses is tried 5 times (waits 1, 2, 4, 8 s) and then dead-lettered, so it no longer holds up its partition; a dead-lettered charged result gets an ERROR line of its own
- [x] payment: a row the database refuses is tried 5 times (waits 1, 2, 4, 8 s) and then dead-lettered, so it no longer holds up its partition; any other database error is still retried without limit (DESIGN Section 5, payment-service requests)
- [ ] inventory GET /stock?page=2147483647&size=100 gives 500 (offset overflows an int); any merchant can send it; should be 400 (each needs a refusal-body decision; after F0)
- [ ] inventory GET /internal/stock?productIds=1,,2 or productIds=%00 gives 500 (an empty id becomes null, NullPointerException); internal key only; should be 400 (each needs a refusal-body decision; after F0)
- [x] F0: the database's error text, which can quote a row (an email, a coupon code, a message body), kept out of all eight services' logs. The standard block: the logging block in application.yml (Hibernate's jdbc.error off; its jdbc, core and resource packages, org.postgresql, Spring's transaction, orm.jpa and DataSourceUtils, and Spring MVC's HandlerMethod and ExceptionHandlerExceptionResolver at INFO), a catch-all 500 in every service with controllers, class-only log lines and lastError, Spring Messaging's HandlerMethod held in every service with a listener, and KafkaRecordLogging where records carry secrets. Each service has refusal tests on PostgreSQL, at its own levels and at ROOT TRACE. Details in DESIGN.md, Sections 2, 3 and 5
- [x] identity-service: read the body in the controller (F2). The password was never quoted (a JSON number for a string field is taken as text, so Jackson never failed on it, and toString masked it); the email was, at TRACE in every request object and at DEBUG as an invalid email's @Valid rejected value, and so were wrong-typed buyerActive and merchantId values. RequestBodyReader reads, validates and answers the same 400s and 415s (IdentityBadRequestBodiesTests); HttpJacksonMessageLeakTests (27 cases)
- [x] merchant-service (F3): Spring still reads the body; QuietBodiesConfig replaces Boot's JSON converter with one (the application's own JsonMapper) whose failed read keeps no Jackson message, and validates @Valid bodies in a RequestBodyAdvice before Spring does, so no rejected value is logged; the request, answer and identity-call records mask the name and the email; unknown field names follow order-service's rule. MerchantBadRequestBodiesTests pins the answers; HttpJacksonMessageLeakTests (36 cases and the successful answers) is the alarm for a Spring or Boot upgrade
- [x] identity-service (F4): a successful login's access token is no longer in Spring's TRACE log; LoginResponse prints accessToken=*** (the answer still holds the token); the leak test's successful answers check that neither the buyer's nor the Admin's token is in any log line. order-, merchant- and payment-service hold no other unmasked token or secret in a record
- [x] Local runs keep their H2 database while idle (F5): every service's default in-memory H2 URL ends in DB_CLOSE_DELAY=-1, so H2 no longer drops the database when the pool's last connection closes (a long-idle identity-service answered 500 "Table not found"); LocalDatabaseTests in each service. A restart still empties it
- [ ] Optional: identity-service could use merchant-service's converter approach (QuietBodiesConfig, one file) instead of RequestBodyReader (three files that re-implement Spring's content-type, charset and 400/415 rules); IdentityBadRequestBodiesTests and the leak test would have to pass unchanged
- [ ] Strict strings for email and password in identity-service: a JSON number is a 400 (today it is accepted as text); this changes answers (register: the policy's 400 today; login: 401 today)
- Known limitation, accepted: catalog-service and inventory-service still let Spring read their bodies. No personal data is in them (product fields; ids and stock deltas), but a wrong-typed value can be quoted in Spring's DEBUG and TRACE log.
- [ ] GET /merchants/me in merchant-service
- [ ] Idempotency key for stock adjustments
- [ ] iss and aud checks in tokens
- [ ] A weak spot: one more test or mutation
- [ ] README or DESIGN wording fixes
- [ ] Port order-service's web hardening (69f513f) back to identity, catalog, merchant and inventory: log-request-details false, Tomcat's access log off, request objects that mask secrets in toString, strict strings, a fixed 400 detail with only the field path, a body limit before security, ResponseEntityExceptionHandler. Done in order-service itself (F1): CheckoutController reads the body, so Jackson's message (which quoted a card number sent as a string for expectedTotal, productId or quantity) never reaches Spring's DEBUG log (HttpJacksonMessageLeakTests)
- [ ] Refuse repeated fields and trailing tokens in HTTP bodies in every service (STRICT_DUPLICATE_DETECTION and FAIL_ON_TRAILING_TOKENS, as promotion-service's StrictJsonConfig); today only the Kafka parsers do
- [ ] conversation-service: message bodies may hold format characters (Unicode Cf: bidi overrides such as U+202E, zero-width joiners); they are allowed and stored as sent, so the Buyer app and Merchant portal must render a body as plain text in its own isolated direction (`dir="auto"` / `<bdi>`), never as HTML. A body made only of format characters (a zero-width space, for one) passes the not-blank rule today, because strip() does not remove them
- [ ] conversation-service: a lock wait that times out (5 s) answers a bare 500; a 503 would be more accurate
- [x] identity-service (F0): the merchant.status.changed dead letter's exception headers are only the class and a fixed message, as catalog-service's; Spring's defaults (the message and the stack trace) quoted a malformed record's bad field
- [ ] Low priority: payment-service's retry limit for a refused row (5 attempts, then the dead-letter topic) in the consumers of inventory, identity and catalog, which still retry every database error without limit; a refusal there needs a malformed internal event
- [ ] Low priority: GET /stock?page=abc and GET /internal/stock?productIds=abc in inventory answer 400, but the body quotes the value (Spring's type mismatch detail); the same for page=abc in every other list whose page Spring converts (not promotion-service)
- [ ] Low priority: an unpaired surrogate in a product name, a merchant name or a result's reasonCode is accepted and stored as "?" on PostgreSQL
- [ ] Low priority: KafkaRecordLogging in catalog, inventory, merchant, promotion (their records hold ids, statuses and byte arrays, no secrets)
- [x] every service with a Kafka listener holds org.springframework.messaging.handler.HandlerMethod (TRACE prints the whole record); most important promotion (coupon codes) and identity (a malformed record can hold an email); add a ROOT TRACE listener test to each when its item is done (payment, catalog, inventory, promotion, order and identity hold it, so every service with a listener today; catalog and inventory with a pin only, no secret in their records). merchant-service has no Kafka listener: the hold comes in the same commit as its first one
- [ ] Rule: an entity whose key is set by our code must not use a secret or personal value as its key: Hibernate prints it at TRACE (org.hibernate.orm.event)
- [ ] identity-service: register maps any database refusal (DataIntegrityViolationException) to a 409 "email exists", which is misleading for a refusal that is not the email's unique key
- [ ] Leak tests that set log levels: decide whether they should get their own test JVM. A level or log pattern a test context sets stays for the test classes after it in the same JVM. The levels are put back (LogLevelsRestored) in every such class but HttpJacksonMessageLeakTests in identity-service and merchant-service (still to do); a log pattern is not, so in conversation-service every class that reads log lines sets the pattern itself
- [ ] Each Spring test context gets its own H2 database name, so a context evicted from the cache (more than 32 contexts, or @DirtiesContext) cannot close the shared in-memory database under the others (error 90098, 'Check constraint invalid'); the F5 setting DB_CLOSE_DELAY=-1 makes this possible; all seven services; today nothing breaks. Low priority: the one 'database closed' error seen in order-service's verify of 5099a43 came after the laptop slept, not from an eviction
- Known cause, not a code fault: the test runs that stalled in A8, B1a and order-service's verify of 5099a43 were the laptop's Modern Standby (it was set to sleep after 5 minutes on AC, even with Gradle running). The H2 'database closed' error in that verify followed the gap. Before a long run, the sleep timeout has to be raised or the machine kept awake
