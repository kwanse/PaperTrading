CREATE TABLE paper_open_orders (
    member_id UUID NOT NULL,
    request_id UUID NOT NULL,
    limit_price NUMERIC NOT NULL CHECK (limit_price > 0),
    quote_amount NUMERIC CHECK (quote_amount > 0),
    reserved_asset TEXT NOT NULL,
    reserved_quantity NUMERIC NOT NULL CHECK (reserved_quantity > 0),
    last_checked_at TIMESTAMPTZ,
    PRIMARY KEY (member_id, request_id),
    FOREIGN KEY (member_id, request_id) REFERENCES paper_orders ON DELETE CASCADE
);

CREATE INDEX paper_open_order_queue ON paper_open_orders(last_checked_at NULLS FIRST, request_id);
