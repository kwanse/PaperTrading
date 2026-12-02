CREATE TABLE candle_archive_state (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    first_day bigint NOT NULL,
    local_from bigint NOT NULL CHECK (local_from >= first_day),
    cleanup_from bigint NOT NULL CHECK (cleanup_from BETWEEN first_day AND local_from)
);

-- One durable upload receipt per symbol and day. New input invalidates the previous receipt.
CREATE TABLE candle_archive_object (
    day_start bigint NOT NULL,
    symbol text NOT NULL,
    revision bigint NOT NULL DEFAULT 1,
    uploaded_revision bigint,
    PRIMARY KEY (day_start, symbol)
);
