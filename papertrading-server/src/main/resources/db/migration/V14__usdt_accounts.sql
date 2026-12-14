-- The USDT competition starts with a clean ledger for every existing member.
TRUNCATE paper_order_events, paper_fills, paper_used_depth, paper_open_orders,
         paper_entries, paper_orders, paper_rankings, paper_month_end_books, paper_balances;

-- Cash stores contributed capital even when the entire balance is invested.
ALTER TABLE paper_balances DROP CONSTRAINT paper_balances_check;
ALTER TABLE paper_balances RENAME COLUMN cost_krw TO cost_usdt;
ALTER TABLE paper_balances RENAME COLUMN realized_krw TO realized_usdt;
ALTER TABLE paper_balances ADD COLUMN sold_cost_usdt NUMERIC NOT NULL DEFAULT 0 CHECK (sold_cost_usdt >= 0);
ALTER TABLE paper_balances ADD COLUMN fees_usdt NUMERIC NOT NULL DEFAULT 0 CHECK (fees_usdt >= 0);
ALTER TABLE paper_balances ADD COLUMN fund_units NUMERIC NOT NULL DEFAULT 0 CHECK (fund_units >= 0);
ALTER TABLE paper_balances ADD CHECK (asset = 'USDT' OR quantity > 0 OR cost_usdt = 0);
ALTER TABLE paper_entries RENAME COLUMN cost_krw TO cost_usdt;
ALTER TABLE paper_entries RENAME COLUMN realized_krw TO realized_usdt;
ALTER TABLE paper_fills DROP COLUMN usdt_krw;

CREATE OR REPLACE FUNCTION fund_paper_account() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO paper_balances(member_id, asset, quantity, cost_usdt, fund_units)
    VALUES (NEW.member_id, 'USDT', 10000, 10000, 10000);
    RETURN NEW;
END;
$$;

INSERT INTO paper_balances(member_id, asset, quantity, cost_usdt, fund_units)
SELECT member_id, 'USDT', 10000, 10000, 10000 FROM members;

-- A payout issues units at the pre-payout NAV so it cannot move the account return.
CREATE TABLE paper_grants (
    member_id UUID NOT NULL REFERENCES members ON DELETE CASCADE,
    grant_id UUID NOT NULL,
    amount_usdt NUMERIC NOT NULL CHECK (amount_usdt > 0),
    equity_before_usdt NUMERIC NOT NULL CHECK (equity_before_usdt > 0),
    PRIMARY KEY (member_id, grant_id)
);
CREATE FUNCTION apply_paper_grant() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE paper_balances SET quantity = quantity + NEW.amount_usdt,
        cost_usdt = cost_usdt + NEW.amount_usdt,
        fund_units = fund_units + fund_units * NEW.amount_usdt / NEW.equity_before_usdt
    WHERE member_id = NEW.member_id AND asset = 'USDT';
    PERFORM pg_notify('paper_order_commits', NEW.member_id::text);
    RETURN NEW;
END;
$$;
CREATE TRIGGER credit_paper_grant AFTER INSERT ON paper_grants
    FOR EACH ROW EXECUTE FUNCTION apply_paper_grant();
