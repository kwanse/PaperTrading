CREATE INDEX candle_usdt_second_time ON candle USING brin (open_time)
    WHERE currency = 'USDT' AND interval = '1s';
