-- A stored coupon code is always normalised (ROADMAP A9; DESIGN.md Section 2,
-- order-service, Coupons): 4 to 32 characters of A-Z, 0-9, _ and -, the
-- expression of promotion-service's ck_coupon_code. order.succeeded carries
-- the code, and promotion-service's parser refuses one that is not normalised,
-- so a bug that stored the raw code fails the checkout here instead of
-- dead-lettering the event. A null (no coupon) passes a CHECK on both
-- databases. Every row before this migration has a null code.
--
-- V1's comment on coupon_code ("always null until promotion-service exists")
-- is out of date and stays: editing an applied migration changes its checksum.
ALTER TABLE customer_order ADD CONSTRAINT ck_customer_order_coupon_code
    CHECK (CHAR_LENGTH(coupon_code) BETWEEN 4 AND 32 AND NOT REGEXP_LIKE(coupon_code, '[^A-Z0-9_-]'));
