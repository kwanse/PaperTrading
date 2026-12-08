ALTER TABLE paper_orders DROP CONSTRAINT paper_orders_check;
ALTER TABLE paper_orders ADD CHECK (quantity >= 0);
ALTER TABLE paper_entries DROP CONSTRAINT paper_entries_member_id_request_id_asset_key;
ALTER TABLE paper_entries ADD COLUMN order_version INTEGER NOT NULL DEFAULT 1;
CREATE UNIQUE INDEX paper_entry_per_fill ON paper_entries(member_id, request_id, order_version, asset);

ALTER TABLE paper_open_orders ADD COLUMN priority BIGINT GENERATED ALWAYS AS IDENTITY;
DROP INDEX paper_open_order_queue;
ALTER TABLE paper_open_orders DROP COLUMN last_checked_at;

CREATE TABLE paper_fills (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    member_id UUID NOT NULL,
    request_id UUID NOT NULL,
    order_version INTEGER NOT NULL,
    level_index INTEGER NOT NULL,
    executed_at TIMESTAMPTZ NOT NULL,
    price NUMERIC NOT NULL,
    quantity NUMERIC NOT NULL CHECK (quantity > 0),
    fee NUMERIC NOT NULL,
    fee_asset TEXT NOT NULL,
    usdt_krw NUMERIC NOT NULL,
    UNIQUE(member_id, request_id, order_version, level_index),
    FOREIGN KEY(member_id, request_id) REFERENCES paper_orders ON DELETE CASCADE
);

INSERT INTO paper_fills(member_id, request_id, order_version, level_index, executed_at, price,
    quantity, fee, fee_asset, usdt_krw)
SELECT member_id, request_id, 1, 0, settled_at, (receipt #>> '{quote,price}')::numeric,
    quantity, (receipt #>> '{quote,fee}')::numeric, receipt #>> '{quote,feeAsset}',
    (receipt #>> '{quote,usdtKrw}')::numeric FROM paper_orders WHERE filled;

UPDATE paper_orders o SET receipt = receipt || jsonb_build_object(
    'requestedQuantity', CASE WHEN receipt->>'amount' IS NULL THEN quantity::text END,
    'quantity', CASE WHEN filled THEN quantity::text ELSE '0' END,
    'remainingQuantity', CASE WHEN receipt->>'status' = 'OPEN' AND receipt->>'amount' IS NULL THEN quantity::text END,
    'remainingAmount', (SELECT quote_amount::text FROM paper_open_orders p
        WHERE (p.member_id,p.request_id) = (o.member_id,o.request_id)),
    'version', 1), quantity = CASE WHEN filled THEN quantity ELSE 0 END;

CREATE TABLE paper_order_events (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    member_id UUID NOT NULL,
    request_id UUID NOT NULL,
    order_version INTEGER NOT NULL,
    receipt JSONB NOT NULL,
    UNIQUE(member_id, request_id, order_version),
    FOREIGN KEY(member_id, request_id) REFERENCES paper_orders ON DELETE CASCADE
);
CREATE INDEX paper_event_replay ON paper_order_events(member_id, id);
INSERT INTO paper_order_events(member_id, request_id, order_version, receipt)
SELECT member_id, request_id, 1, receipt FROM paper_orders;

-- Per-account consumption prevents spending the same displayed depth across orders or restarts.
CREATE TABLE paper_used_depth (
    member_id UUID REFERENCES members ON DELETE CASCADE,
    pair TEXT NOT NULL, side TEXT NOT NULL, price NUMERIC NOT NULL,
    source_run UUID NOT NULL, generation BIGINT NOT NULL, cursor_quantity NUMERIC NOT NULL,
    used_quantity NUMERIC NOT NULL,
    PRIMARY KEY(member_id, pair, side, price)
);
