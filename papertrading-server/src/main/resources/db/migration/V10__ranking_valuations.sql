CREATE TABLE paper_month_end_books (
    month_start DATE NOT NULL,
    asset TEXT NOT NULL,
    observed_at BIGINT NOT NULL,
    bids JSONB NOT NULL,
    PRIMARY KEY (month_start, asset)
);

CREATE TABLE paper_rankings (
    scope TEXT NOT NULL,
    period TEXT NOT NULL,
    valued_at TIMESTAMPTZ NOT NULL,
    scores JSONB NOT NULL,
    PRIMARY KEY (scope, period)
);
