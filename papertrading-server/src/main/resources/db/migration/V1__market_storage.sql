CREATE TABLE candle (
    symbol text NOT NULL,
    currency text NOT NULL CHECK (currency IN ('USDT', 'KRW')),
    interval text NOT NULL,
    open_time bigint NOT NULL,
    open numeric NOT NULL,
    high numeric NOT NULL,
    low numeric NOT NULL,
    close numeric NOT NULL,
    volume numeric NOT NULL,
    quote_volume numeric NOT NULL,
    samples bigint NOT NULL DEFAULT 1,
    complete boolean NOT NULL DEFAULT true,
    source_rank integer NOT NULL DEFAULT 0,
    revision bigint NOT NULL DEFAULT 0,
    PRIMARY KEY (symbol, currency, interval, open_time)
) PARTITION BY RANGE (open_time);

CREATE TABLE fx_rate (
    open_time bigint PRIMARY KEY,
    close numeric NOT NULL CHECK (close > 0),
    source_rank integer NOT NULL,
    revision bigint NOT NULL
);

CREATE TABLE ingest_checkpoint (
    producer uuid PRIMARY KEY,
    sequence bigint NOT NULL
);

CREATE TABLE recovery_cursor (
    key text PRIMARY KEY,
    position bigint NOT NULL
);

CREATE TABLE fx_coverage (
    start_time bigint NOT NULL,
    end_time bigint NOT NULL,
    PRIMARY KEY (start_time, end_time)
);
CREATE INDEX fx_coverage_end ON fx_coverage(end_time);

CREATE TABLE dirty_bucket (
    symbol text NOT NULL,
    currency text NOT NULL,
    interval text NOT NULL,
    open_time bigint NOT NULL,
    PRIMARY KEY (symbol, currency, interval, open_time)
);

-- One process owns the journal and materialization work. PostgreSQL fencing also
-- prevents an accidental second server from writing to a separate journal.
CREATE TABLE market_metadata (key text PRIMARY KEY, value text NOT NULL);
