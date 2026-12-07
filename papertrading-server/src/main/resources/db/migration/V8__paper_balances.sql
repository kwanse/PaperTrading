CREATE TABLE paper_balances (
    member_id UUID NOT NULL REFERENCES members ON DELETE CASCADE,
    asset TEXT NOT NULL,
    quantity NUMERIC NOT NULL CHECK (quantity >= 0),
    cost_krw NUMERIC NOT NULL CHECK (cost_krw >= 0),
    realized_krw NUMERIC NOT NULL DEFAULT 0,
    PRIMARY KEY (member_id, asset),
    CHECK (quantity > 0 OR cost_krw = 0)
);

CREATE FUNCTION fund_paper_account() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO paper_balances (member_id, asset, quantity, cost_krw)
    VALUES (NEW.member_id, 'KRW', 10000000, 10000000);
    RETURN NEW;
END;
$$;

CREATE TRIGGER fund_new_member AFTER INSERT ON members
    FOR EACH ROW EXECUTE FUNCTION fund_paper_account();

INSERT INTO paper_balances (member_id, asset, quantity, cost_krw)
SELECT member_id, 'KRW', 10000000, 10000000 FROM members;
