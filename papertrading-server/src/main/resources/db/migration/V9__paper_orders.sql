CREATE TABLE paper_orders (
    member_id UUID NOT NULL REFERENCES members ON DELETE CASCADE,
    request_id UUID NOT NULL,
    asset TEXT NOT NULL,
    side TEXT NOT NULL CHECK (side IN ('BUY', 'SELL')),
    quantity NUMERIC NOT NULL CHECK (quantity > 0),
    filled BOOLEAN NOT NULL,
    settled_at TIMESTAMPTZ NOT NULL,
    receipt JSONB NOT NULL,
    PRIMARY KEY (member_id, request_id)
);
CREATE INDEX paper_order_history ON paper_orders(member_id, settled_at DESC);

-- Post-settlement balances allow reconstruction of positions at the start of a ranking period.
CREATE TABLE paper_entries (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    member_id UUID NOT NULL,
    request_id UUID NOT NULL,
    asset TEXT NOT NULL,
    settled_at TIMESTAMPTZ NOT NULL,
    disposal BOOLEAN NOT NULL,
    quantity NUMERIC NOT NULL,
    cost_krw NUMERIC NOT NULL,
    realized_krw NUMERIC NOT NULL,
    realized_change NUMERIC NOT NULL,
    FOREIGN KEY (member_id, request_id) REFERENCES paper_orders ON DELETE CASCADE,
    UNIQUE (member_id, request_id, asset)
);
CREATE INDEX paper_entries_period ON paper_entries(member_id, asset, settled_at DESC, id DESC);
