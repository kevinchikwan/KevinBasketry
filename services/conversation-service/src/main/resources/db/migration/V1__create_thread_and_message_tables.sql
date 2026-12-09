-- conversation-service schema (DESIGN.md Section 2, conversation-service).
--
-- The CHECKs hold what the application always guarantees, so a bug that broke a
-- rule fails loudly instead of storing a thread that lies. ThreadTableTests and
-- MessageTableTests try each one with plain SQL, on H2 and on PostgreSQL. The
-- message body's own rules (code points, NUL, surrogates, control characters)
-- are the application's: the two databases count lengths differently.

CREATE SEQUENCE thread_id_seq START WITH 1 INCREMENT BY 1;
CREATE SEQUENCE message_id_seq START WITH 1 INCREMENT BY 1;

-- One buyer-merchant conversation on one order. Never deleted. The references
-- (order, merchant, buyer) never change; status, the count, the times and the
-- version do.
CREATE TABLE thread (
    id               BIGINT                   PRIMARY KEY,
    order_reference  VARCHAR(24)              NOT NULL,   -- order-service's ORD-..., reference only
    merchant_id      BIGINT                   NOT NULL,   -- a merchant in that order, reference only
    buyer_account_id BIGINT                   NOT NULL,   -- the order's buyer, as order-service confirmed
    status           VARCHAR(10)              NOT NULL,
    message_count    INTEGER                  NOT NULL,   -- 409 THREAD_FULL at 500
    created_at       TIMESTAMP WITH TIME ZONE NOT NULL,
    last_message_at  TIMESTAMP WITH TIME ZONE NOT NULL,
    resolved_at      TIMESTAMP WITH TIME ZONE,            -- set by a resolve, cleared by a reopen
    version          BIGINT                   NOT NULL,   -- optimistic lock
    CONSTRAINT uq_thread_order_merchant UNIQUE (order_reference, merchant_id),
    -- ORD- and 20 base32 characters. No anchored pattern: H2's $ also matches
    -- before a final newline, PostgreSQL's does not.
    CONSTRAINT ck_thread_order_reference CHECK (CHAR_LENGTH(order_reference) = 24
        AND SUBSTRING(order_reference FROM 1 FOR 4) = 'ORD-'
        AND NOT REGEXP_LIKE(SUBSTRING(order_reference FROM 5), '[^A-Z2-7]')),
    CONSTRAINT ck_thread_merchant_id CHECK (merchant_id > 0),
    CONSTRAINT ck_thread_buyer_account_id CHECK (buyer_account_id > 0),
    CONSTRAINT ck_thread_status CHECK (status IN ('OPEN', 'RESOLVED')),
    CONSTRAINT ck_thread_resolved_at CHECK ((status = 'RESOLVED') = (resolved_at IS NOT NULL)),
    -- A thread opens with its first message.
    CONSTRAINT ck_thread_message_count CHECK (message_count BETWEEN 1 AND 500)
);

-- The open count (FR-M15) and the merchant's list by status.
CREATE INDEX ix_thread_merchant_status ON thread (merchant_id, status);
-- The lists, newest activity first.
CREATE INDEX ix_thread_merchant_last_message ON thread (merchant_id, last_message_at);
CREATE INDEX ix_thread_buyer_last_message ON thread (buyer_account_id, last_message_at);

CREATE TABLE message (
    id          BIGINT                   PRIMARY KEY,   -- ascending in sending order
    thread_id   BIGINT                   NOT NULL,
    sender_type VARCHAR(10)              NOT NULL,
    -- 2,000 code points after stripping, the application's rule. 4,000 is UTF-16
    -- units on H2 and characters on PostgreSQL, so 2,000 code points fit on both.
    body        VARCHAR(4000)            NOT NULL,
    sent_at     TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT fk_message_thread FOREIGN KEY (thread_id) REFERENCES thread (id),
    CONSTRAINT ck_message_sender_type CHECK (sender_type IN ('BUYER', 'MERCHANT')),
    CONSTRAINT ck_message_body CHECK (CHAR_LENGTH(body) >= 1)
);

-- A thread's messages, oldest first; also serves the foreign key.
CREATE INDEX ix_message_thread_id ON message (thread_id, id);
