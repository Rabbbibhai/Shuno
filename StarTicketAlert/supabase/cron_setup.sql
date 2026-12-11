-- ============================================================================
-- Star Ticket Alert - cron setup (run ONCE in the Supabase SQL editor)
-- Run AFTER: schema migrations applied, `check-tickets` function deployed,
--            and CRON_SECRET set as an Edge Function secret.
--
-- 1) Store the two values in Vault (replace the placeholders, run once):
--
--      select vault.create_secret('https://YOUR_PROJECT_REF.supabase.co', 'project_url');
--      select vault.create_secret('THE_SAME_VALUE_AS_CRON_SECRET',        'cron_secret');
--
-- 2) Then run everything below.
-- ============================================================================

-- ONE scheduler, ONE function, every minute. The function checks both movie pages
-- one after the other, so the HTTP timeout allows for two sequential fetches.
select cron.schedule(
  'check-tickets-every-minute',
  '* * * * *',
  $$
  select net.http_post(
    url     := (select decrypted_secret from vault.decrypted_secrets where name = 'project_url')
               || '/functions/v1/check-tickets',
    headers := jsonb_build_object(
                 'Content-Type',  'application/json',
                 'x-cron-secret', (select decrypted_secret from vault.decrypted_secrets where name = 'cron_secret')
               ),
    body    := '{}'::jsonb,
    timeout_milliseconds := 25000
  );
  $$
);

-- Daily cleanup at 03:17 UTC (events > 7 days, cron run log > 1 day).
select cron.schedule(
  'cleanup-old-data',
  '17 3 * * *',
  $$ select public.cleanup_old_data(); $$
);

-- To pause everything:
--   select cron.unschedule('check-tickets-every-minute');
-- To resume: re-run the first cron.schedule(...) statement above.
