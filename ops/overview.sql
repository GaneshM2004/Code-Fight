-- Read-only operational dashboard. Excludes player identifiers, source and diagnostics.
BEGIN READ ONLY;
SET LOCAL statement_timeout = '5s';

SELECT count(*) AS queued_or_running,
       coalesce(round(max(extract(epoch FROM now()-received_at))::numeric,2),0) AS oldest_seconds,
       count(*) FILTER (WHERE lease_until > now()) AS leased,
       count(*) FILTER (WHERE lease_until <= now()) AS expired_leases
FROM submission WHERE status='RUNNING';

SELECT language, count(*) AS finished,
       round(percentile_disc(0.95) WITHIN GROUP
          (ORDER BY extract(epoch FROM finished_at-received_at)*1000),1) AS p95_verdict_ms,
       count(*) FILTER (WHERE status='ERROR') AS errors,
       count(*) FILTER (WHERE attempt>1) AS retries
FROM submission WHERE finished_at>=now()-interval '24 hours'
GROUP BY language ORDER BY language;

WITH games AS (
    SELECT id,winner,reason FROM arena_match WHERE ended_at>=now()-interval '24 hours'
), totals AS (
    SELECT g.id,g.reason,g.winner,
           (array_agg(a.seat_no ORDER BY a.ordinal) FILTER (WHERE a.status='AC'))[1] AS earliest_ac,
           sum(a.cpu_us) AS cpu_us, max(a.peak_bytes) AS peak_bytes
    FROM games g LEFT JOIN submission a ON a.match_id=g.id GROUP BY g.id,g.reason,g.winner
)
SELECT count(*) AS ended, count(*) FILTER (WHERE reason='SOLVED') AS solved,
       count(*) FILTER (WHERE reason='SOLVED' AND winner IS DISTINCT FROM earliest_ac) AS ordering_errors,
       count(cpu_us) AS games_with_metrics, round(avg(cpu_us)/1000,2) AS reported_cpu_ms_per_game,
       round(avg(peak_bytes)/1048576,2) AS mean_peak_mib
FROM totals;

SELECT count(*) AS chunks, coalesce(sum(raw_bytes),0) AS raw_bytes,
       coalesce(sum(octet_length(payload)),0) AS sealed_bytes,
       count(*) FILTER (WHERE created_at<now()-interval '2 hours') AS overdue_chunks
FROM replay_chunk;
COMMIT;
