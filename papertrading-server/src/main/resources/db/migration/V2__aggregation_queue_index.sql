CREATE INDEX dirty_bucket_priority ON dirty_bucket (
    open_time DESC,
    (CASE interval WHEN '1s' THEN 0 WHEN '15m' THEN 1 WHEN '1H' THEN 2
        WHEN '4H' THEN 3 WHEN '1D' THEN 4 ELSE 5 END)
);
