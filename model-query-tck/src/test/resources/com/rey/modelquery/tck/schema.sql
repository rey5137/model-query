-- Fixture schema (spec delivery/60 §2). Portable DDL; @COLLATE@ becomes a binary collation per vendor so string
-- ordering is identical everywhere, and @CI_TEXT@ a VARCHAR(150) with a case-insensitive one.
CREATE TABLE customers (
    id         BIGINT NOT NULL PRIMARY KEY,
    name       VARCHAR(100) @COLLATE@ NOT NULL,
    email      VARCHAR(150) @COLLATE@ NOT NULL,
    country    VARCHAR(2) @COLLATE@ NOT NULL,
    vip        BOOLEAN NOT NULL,
    created_at TIMESTAMP NOT NULL
);
CREATE TABLE orders (
    id          BIGINT NOT NULL PRIMARY KEY,
    customer_id BIGINT NOT NULL,
    status      VARCHAR(20) @COLLATE@ NOT NULL,
    total       DECIMAL(12,2) NOT NULL,
    placed_at   TIMESTAMP NOT NULL,
    referrer_id BIGINT NULL,
    version     INT DEFAULT 0 NOT NULL,
    CONSTRAINT fk_orders_customer FOREIGN KEY (customer_id) REFERENCES customers (id),
    CONSTRAINT fk_orders_referrer FOREIGN KEY (referrer_id) REFERENCES customers (id)
);
CREATE TABLE order_items (
    id           BIGINT NOT NULL PRIMARY KEY,
    order_id     BIGINT NOT NULL,
    product_code VARCHAR(20) @COLLATE@ NOT NULL,
    quantity     INT NOT NULL,
    unit_price   DECIMAL(12,2) NOT NULL,
    CONSTRAINT fk_order_items_order FOREIGN KEY (order_id) REFERENCES orders (id)
);
CREATE TABLE composite_key_items (
    tenant_id INT NOT NULL,
    item_no   INT NOT NULL,
    label     VARCHAR(50) @COLLATE@ NOT NULL,
    amount    DECIMAL(12,2) NOT NULL,
    PRIMARY KEY (tenant_id, item_no)
);
CREATE TABLE nullable_key_rows (
    id     BIGINT NOT NULL PRIMARY KEY,
    k      INT NULL,
    bucket INT NOT NULL
);
CREATE TABLE nullable_sort_rows (
    id        BIGINT NOT NULL PRIMARY KEY,
    sort_int  INT NULL,
    sort_text VARCHAR(20) @COLLATE@ NULL,
    sort_ts   TIMESTAMP NULL
);
CREATE TABLE labels (
    id   BIGINT NOT NULL PRIMARY KEY,
    name VARCHAR(20) @COLLATE@ NOT NULL
);
CREATE TABLE order_labels (
    label_id BIGINT NOT NULL,
    order_id BIGINT NOT NULL,
    PRIMARY KEY (label_id, order_id),
    CONSTRAINT fk_order_labels_label FOREIGN KEY (label_id) REFERENCES labels (id),
    CONSTRAINT fk_order_labels_order FOREIGN KEY (order_id) REFERENCES orders (id)
);
CREATE TABLE customer_notes (
    id             BIGINT NOT NULL PRIMARY KEY,
    customer_email @CI_TEXT@ NOT NULL,
    body           VARCHAR(50) @COLLATE@ NOT NULL
);
-- One row per keyset cursor type (TCK AC-PAG-18): amount keeps a scale, stamp microseconds, token a UUID,
-- payload a byte[] and shape a converted value class no cursor codec carries.
CREATE TABLE keyset_types (
    id      BIGINT NOT NULL PRIMARY KEY,
    tie     INT NOT NULL,
    amount  DECIMAL(12,4) NOT NULL,
    stamp   @MICRO_TS@ NOT NULL,
    token   VARCHAR(36) @COLLATE@ NOT NULL,
    payload @BINARY@ NOT NULL,
    shape   VARCHAR(20) @COLLATE@ NOT NULL
);
-- A String primary key whose codes sort differently from their insertion order (TCK AC-PAG-24).
CREATE TABLE string_key_products (
    code     VARCHAR(12) @COLLATE@ NOT NULL PRIMARY KEY,
    name     VARCHAR(40) @COLLATE@ NOT NULL,
    category VARCHAR(12) @COLLATE@ NOT NULL,
    price    DECIMAL(12,2) NOT NULL
);
-- An @EmbeddedId of a region code and a sequence number (TCK AC-PAG-25).
CREATE TABLE embedded_key_items (
    region_code VARCHAR(10) @COLLATE@ NOT NULL,
    seq_no      INT NOT NULL,
    label       VARCHAR(30) @COLLATE@ NOT NULL,
    amount      DECIMAL(12,2) NOT NULL,
    PRIMARY KEY (region_code, seq_no)
);
-- A product with a surrogate key and a unique non-key sku, and lines that reference it by that sku (TCK AC-COL-15).
CREATE TABLE sku_products (
    id    BIGINT NOT NULL PRIMARY KEY,
    sku   VARCHAR(20) @COLLATE@ NOT NULL UNIQUE,
    name  VARCHAR(40) @COLLATE@ NOT NULL,
    price DECIMAL(12,2) NOT NULL
);
CREATE TABLE sku_order_lines (
    id          BIGINT NOT NULL PRIMARY KEY,
    product_sku VARCHAR(20) @COLLATE@ NOT NULL,
    quantity    INT NOT NULL,
    CONSTRAINT fk_sku_order_lines_product FOREIGN KEY (product_sku) REFERENCES sku_products (sku)
);
-- A product joined through a Hibernate @JoinFormula on upper(product_code) (TCK AC-COL-16).
CREATE TABLE formula_products (
    code  VARCHAR(12) @COLLATE@ NOT NULL PRIMARY KEY,
    name  VARCHAR(40) @COLLATE@ NOT NULL,
    price DECIMAL(12,2) NOT NULL
);
CREATE TABLE formula_lines (
    id           BIGINT NOT NULL PRIMARY KEY,
    product_code VARCHAR(20) @COLLATE@ NOT NULL,
    quantity     INT NOT NULL
);
-- Deliveries with four parties, each a (party_type, party_id) pair; the approver pair is NULL when absent
-- (TCK AC-FCH-14, D-114 item 8).
CREATE TABLE deliveries (
    id                   BIGINT NOT NULL PRIMARY KEY,
    sender_party_type    INT NOT NULL,
    sender_party_id      BIGINT NOT NULL,
    recipient_party_type INT NOT NULL,
    recipient_party_id   BIGINT NOT NULL,
    courier_party_type   INT NOT NULL,
    courier_party_id     BIGINT NOT NULL,
    approver_party_type  INT NULL,
    approver_party_id    BIGINT NULL
);
-- The target of the insert-select tests (TCK AC-WRT-21): an assigned id, columns copied from orders, their
-- customers and items, a to-one written by id, a constant and a version; empty in the seed.
CREATE TABLE order_archive (
    id            BIGINT NOT NULL PRIMARY KEY,
    order_id      BIGINT NOT NULL,
    customer_id   BIGINT NULL,
    status        VARCHAR(20) @COLLATE@ NOT NULL,
    customer_name VARCHAR(100) @COLLATE@ NULL,
    product_code  VARCHAR(20) @COLLATE@ NULL,
    archived_by   VARCHAR(20) @COLLATE@ NULL,
    version       INT NOT NULL,
    CONSTRAINT fk_order_archive_customer FOREIGN KEY (customer_id) REFERENCES customers (id)
);
-- The target of a chunked insert-select over composite_key_items' two-column id (TCK AC-WRT-21, AC-WRT-26); empty in
-- the seed.
CREATE TABLE composite_key_copies (
    tenant_id INT NOT NULL,
    item_no   INT NOT NULL,
    label     VARCHAR(50) @COLLATE@ NOT NULL,
    PRIMARY KEY (tenant_id, item_no)
);
-- java.util.Date attributes stored as DATE, TIME and TIMESTAMP, which Hibernate reports as the java.sql types
-- (TCK AC-COL-28, D-122).
CREATE TABLE dated_rows (
    id    BIGINT NOT NULL PRIMARY KEY,
    born_on   DATE NOT NULL,
    rings_at  TIME NOT NULL,
    logged_at @MICRO_TS@ NOT NULL
);
-- A read-only view over orders: an @Immutable entity over it is an ordinary root (TCK AC-COL-29). Plain
-- CREATE VIEW, which every Tier-1 vendor accepts.
CREATE VIEW order_view AS SELECT id, customer_id, status, total FROM orders;
-- One row per mapping a column-typed constant renders through, every attribute nullable (TCK AC-FLT-20, AC-COL-32):
-- a STRING enum, an ORDINAL enum (Hibernate maps one to TINYINT, which every Tier-1 vendor stores in an INT column)
-- and a Boolean over a Y/N text column.
-- The ordinal's column is rank_no: RANK is a reserved word on MySQL 8.
-- `tags` is a jsonb array on PostgreSQL, so `jsonb_exists(tags, ?)` filters it (TCK AC-COL-31), and a text column
-- nothing queries elsewhere.
CREATE TABLE constant_rows (
    id      BIGINT NOT NULL PRIMARY KEY,
    status  VARCHAR(20) @COLLATE@ NULL,
    rank_no INT NULL,
    active  VARCHAR(1) @COLLATE@ NULL,
    label   VARCHAR(50) @COLLATE@ NULL,
    tags    @JSONB@ NULL,
    state   VARCHAR(1) @COLLATE@ NULL
);
-- Four rows an exact average and a round read (TCK AC-AGG-23 to AC-AGG-25): the integer widths hold 1, 2, 2, 1, and
-- dec_value the half-way values 2.345, -2.345, 2.5 and -2.5.
CREATE TABLE sample_values (
    id          BIGINT NOT NULL PRIMARY KEY,
    small_value SMALLINT NOT NULL,
    int_value   INT NOT NULL,
    big_value   BIGINT NOT NULL,
    dec_value   DECIMAL(12,3) NOT NULL
);
-- Rows a first-by picks from (TCK AC-AGG-18): per grp the order key k holds ties and NULLs, v is the value read, and
-- state the same value stored as a letter a converter maps.
CREATE TABLE first_by_rows (
    id    BIGINT NOT NULL PRIMARY KEY,
    grp   INT NOT NULL,
    k     INT NULL,
    v     VARCHAR(10) @COLLATE@ NULL,
    state VARCHAR(1) @COLLATE@ NULL
);
-- The counter a conflict setExpression increments (TCK AC-WRT-44): next_value is the value of the row the insert
-- added, then the stored value plus one on each further insert of the same key; empty in the seed.
CREATE TABLE counter_rows (
    id         BIGINT NOT NULL PRIMARY KEY,
    next_value BIGINT NOT NULL
);
-- Card holders and their optional cards: a holder reads its card through the inverse @OneToOne, and a card its
-- issuer through a @NotFound @ManyToOne whose issuer_id is NULL or names no customer on some rows (TCK AC-COL-34).
CREATE TABLE card_holders (
    id   BIGINT NOT NULL PRIMARY KEY,
    name VARCHAR(40) @COLLATE@ NOT NULL
);
CREATE TABLE cards (
    id        BIGINT NOT NULL PRIMARY KEY,
    holder_id BIGINT NULL UNIQUE,
    issuer_id BIGINT NULL,
    CONSTRAINT fk_cards_holder FOREIGN KEY (holder_id) REFERENCES card_holders (id)
);
-- A secondary table of cards holding a holder's foreign key off the entity's own table; the seed leaves it empty
-- (TCK AC-COL-34).
CREATE TABLE card_extras (
    card_id   BIGINT NOT NULL PRIMARY KEY,
    holder_id BIGINT NULL,
    CONSTRAINT fk_card_extras_card FOREIGN KEY (card_id) REFERENCES cards (id),
    CONSTRAINT fk_card_extras_holder FOREIGN KEY (holder_id) REFERENCES card_holders (id)
);
-- Folders a recursive source walks one level per step (TCK AC-SRC-12 to AC-SRC-14): a tree, a chain deeper than a
-- small maxDepth, a two-row cycle and a 999-row chain for MySQL's ceiling. No foreign key: the cycle's two rows
-- point at each other, and the level a query reads is the one the CTE assigns, not a column (R-PROC-37).
CREATE TABLE folder_nodes (
    id        BIGINT NOT NULL PRIMARY KEY,
    parent_id BIGINT NULL,
    name      VARCHAR(40) @COLLATE@ NOT NULL
);
CREATE INDEX ix_folder_nodes_parent ON folder_nodes (parent_id);
-- The diamond 200 -> {201, 202} -> 203 reaches node 203 twice without a cycle (AC-SRC-18).
CREATE TABLE folder_links (
    parent_id BIGINT NOT NULL,
    child_id BIGINT NOT NULL,
    PRIMARY KEY (parent_id, child_id)
);
-- A tree whose node key is two columns, (tenant_id, id), so a recursive source over it carries a composite key: H2
-- refuses Hibernate's emulation of the multi-column cycle clause, PostgreSQL and MySQL render it (TCK AC-SRC-21,
-- RFC 0014 §7). No foreign key, as with folder_nodes.
CREATE TABLE composite_nodes (
    tenant_id INTEGER NOT NULL,
    id        BIGINT NOT NULL,
    parent_id BIGINT NULL,
    name      VARCHAR(40) @COLLATE@ NOT NULL,
    PRIMARY KEY (tenant_id, id)
);
-- Cards whose tags, states and scores are element collections a value child reads (TCK AC-FCH-30 to AC-FCH-32):
-- repeated and NULL elements, a converted element stored as one letter, and scores in their own pos order, seeded
-- out of it. No key on the element tables, which hold bags.
CREATE TABLE tagged_cards (
    id        BIGINT NOT NULL PRIMARY KEY,
    name      VARCHAR(40) @COLLATE@ NOT NULL,
    holder_id BIGINT NULL,
    CONSTRAINT fk_tagged_cards_holder FOREIGN KEY (holder_id) REFERENCES tagged_cards (id)
);
CREATE TABLE tagged_card_tags (
    card_id BIGINT NOT NULL,
    tag     VARCHAR(40) @COLLATE@ NULL,
    CONSTRAINT fk_tagged_card_tags_card FOREIGN KEY (card_id) REFERENCES tagged_cards (id)
);
CREATE TABLE tagged_card_states (
    card_id BIGINT NOT NULL,
    state   VARCHAR(1) @COLLATE@ NULL,
    CONSTRAINT fk_tagged_card_states_card FOREIGN KEY (card_id) REFERENCES tagged_cards (id)
);
CREATE TABLE tagged_card_scores (
    card_id BIGINT NOT NULL,
    pos     INTEGER NOT NULL,
    score   INTEGER NULL,
    PRIMARY KEY (card_id, pos),
    CONSTRAINT fk_tagged_card_scores_card FOREIGN KEY (card_id) REFERENCES tagged_cards (id)
);
CREATE TABLE tagged_card_spots (
    card_id BIGINT NOT NULL,
    city VARCHAR(40) @COLLATE@ NULL,
    lat DECIMAL(10,2) NULL,
    state VARCHAR(1) @COLLATE@ NULL,
    CONSTRAINT fk_tagged_card_spots_card FOREIGN KEY (card_id) REFERENCES tagged_cards (id)
);
CREATE TABLE tagged_card_ordered_spots (
    card_id BIGINT NOT NULL,
    pos INTEGER NOT NULL,
    city VARCHAR(40) @COLLATE@ NULL,
    lat DECIMAL(10,2) NULL,
    state VARCHAR(1) @COLLATE@ NULL,
    PRIMARY KEY (card_id, pos),
    CONSTRAINT fk_tagged_card_ordered_spots_card FOREIGN KEY (card_id) REFERENCES tagged_cards (id)
);
CREATE TABLE tagged_card_labels (
    card_id   BIGINT NOT NULL,
    label_key VARCHAR(40) @COLLATE@ NOT NULL,
    label_val VARCHAR(40) @COLLATE@ NULL,
    CONSTRAINT fk_tagged_card_labels_card FOREIGN KEY (card_id) REFERENCES tagged_cards (id)
);
CREATE TABLE tagged_card_counts (
    card_id    BIGINT NOT NULL,
    status_key VARCHAR(40) @COLLATE@ NOT NULL,
    count_val  INTEGER NULL,
    CONSTRAINT fk_tagged_card_counts_card FOREIGN KEY (card_id) REFERENCES tagged_cards (id)
);
CREATE TABLE tagged_card_spots_map (
    card_id  BIGINT NOT NULL,
    spot_key VARCHAR(40) @COLLATE@ NOT NULL,
    city     VARCHAR(40) @COLLATE@ NULL,
    lat      DECIMAL(10,2) NULL,
    state    VARCHAR(1) @COLLATE@ NULL,
    CONSTRAINT fk_tagged_card_spots_map_card FOREIGN KEY (card_id) REFERENCES tagged_cards (id)
);
CREATE TABLE tagged_card_case_labels (
    card_id   BIGINT NOT NULL,
    label_key VARCHAR(40) @COLLATE@ NOT NULL,
    label_val VARCHAR(40) @COLLATE@ NULL,
    CONSTRAINT fk_tagged_card_case_labels_card FOREIGN KEY (card_id) REFERENCES tagged_cards (id)
);
CREATE TABLE tagged_card_held_map (
    holder_id BIGINT NOT NULL,
    card_id   BIGINT NOT NULL,
    role_key  VARCHAR(40) @COLLATE@ NOT NULL,
    PRIMARY KEY (holder_id, role_key),
    CONSTRAINT fk_held_map_holder FOREIGN KEY (holder_id) REFERENCES tagged_cards (id),
    CONSTRAINT fk_held_map_card FOREIGN KEY (card_id) REFERENCES tagged_cards (id)
);
