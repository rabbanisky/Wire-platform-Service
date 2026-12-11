-- Examples against the deduplicated view
-- Settled volume per day
SELECT DATE(processed_at) AS day, COUNT(*) AS wires, SUM(amount) AS total
FROM `wireplatformservice.wire_analytics.clearance_ledger_dedup`
WHERE status = 'SETTLED' GROUP BY day ORDER BY day DESC;

-- Rejections by cause
SELECT rejection_code, COUNT(*) AS n
FROM `wireplatformservice.wire_analytics.clearance_ledger_dedup`
WHERE status = 'REJECTED' GROUP BY rejection_code ORDER BY n DESC;

-- End-to-end pipeline delay (ledger write -> row published)
SELECT region, APPROX_QUANTILES(TIMESTAMP_DIFF(published_at, processed_at, SECOND), 100)[OFFSET(95)] AS p95_seconds
FROM `wireplatformservice.wire_analytics.clearance_ledger_dedup` GROUP BY region;
