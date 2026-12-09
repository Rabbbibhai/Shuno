-- ============================================================================
-- Star Ticket Alert - database schema (idempotent, safe to re-run)
-- Run via `supabase db push` or paste into the Supabase SQL editor.
-- ============================================================================

create extension if not exists pg_cron with schema pg_catalog;
create extension if not exists pg_net  with schema extensions;

-- ---------------------------------------------------------------------------
-- 1. The ONE persistent movie row (never one row per check)
-- ---------------------------------------------------------------------------
create table if not exists public.movie_state (
  id                text primary key,
  title             text        not null,
  url               text        not null,
  status            text        not null default 'unknown'
                    check (status in ('unknown', 'coming_soon', 'available')),
  showtimes         jsonb       not null default '[]'::jsonb,
  booking_url       text,
  last_checked_at   timestamptz,            -- last SUCCESSFUL check (heartbeat-throttled)
  last_changed_at   timestamptz,            -- last time availability/showtimes changed
  monitoring_status text        not null default 'ok'
                    check (monitoring_status in ('ok', 'degraded', 'rate_limited', 'blocked')),
  event_id          bigint,                 -- id of the latest availability event
  backoff_until     timestamptz,            -- server-side only (not readable by clients)
  backoff_count     int         not null default 0,
  constraint single_movie check (id = 'avengers-doomsday')
);

-- ---------------------------------------------------------------------------
-- 2. Meaningful transitions only (available <-> not available). 7-day retention.
-- ---------------------------------------------------------------------------
create table if not exists public.availability_events (
  id         bigint generated always as identity primary key,
  movie_id   text        not null references public.movie_state (id) on delete cascade,
  event_type text        not null check (event_type in ('available', 'unavailable')),
  created_at timestamptz not null default now()
);
create index if not exists availability_events_created_at_idx
  on public.availability_events (created_at);

insert into public.movie_state (id, title, url)
values ('avengers-doomsday', 'Avengers: Doomsday', 'https://starcineplex.com/movies/avengers-doomsday')
on conflict (id) do nothing;

-- ---------------------------------------------------------------------------
-- 3. Row Level Security: the app (anon key) may only READ a few columns
-- ---------------------------------------------------------------------------
alter table public.movie_state         enable row level security;
alter table public.availability_events enable row level security;

revoke all on public.movie_state         from anon, authenticated;
revoke all on public.availability_events from anon, authenticated;

grant select (id, title, url, status, showtimes, booking_url,
              last_checked_at, last_changed_at, monitoring_status, event_id)
  on public.movie_state to anon;

drop policy if exists "anon can read movie state" on public.movie_state;
create policy "anon can read movie state"
  on public.movie_state for select to anon using (true);
-- availability_events: RLS on + no policy + no grants = invisible to clients.

-- ---------------------------------------------------------------------------
-- 4. apply_check(): one atomic call that writes ONLY when something useful changed
--    - status / showtimes / booking_url changed  -> update (+ event on transitions)
--    - nothing changed                           -> no write, except a heartbeat
--                                                   every p_heartbeat_minutes
-- ---------------------------------------------------------------------------
create or replace function public.apply_check(
  p_id                text,
  p_status            text,
  p_showtimes         jsonb,
  p_booking_url       text,
  p_heartbeat_minutes int default 5
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  r         public.movie_state%rowtype;
  v_now     timestamptz := now();
  v_event   bigint;
  v_changed boolean;
begin
  if p_status not in ('available', 'coming_soon') then
    return jsonb_build_object('written', 'none', 'reason', 'invalid_status');
  end if;

  select * into r from public.movie_state where id = p_id for update;
  if not found then
    return jsonb_build_object('written', 'none', 'reason', 'not_found');
  end if;

  v_changed := r.status      is distinct from p_status
            or r.showtimes   is distinct from p_showtimes
            or r.booking_url is distinct from p_booking_url;

  if v_changed then
    v_event := r.event_id;
    if p_status = 'available' and r.status is distinct from 'available' then
      insert into public.availability_events (movie_id, event_type)
      values (p_id, 'available') returning id into v_event;
    elsif p_status <> 'available' and r.status = 'available' then
      insert into public.availability_events (movie_id, event_type)
      values (p_id, 'unavailable') returning id into v_event;
    end if;

    update public.movie_state
       set status = p_status, showtimes = p_showtimes, booking_url = p_booking_url,
           last_checked_at = v_now, last_changed_at = v_now,
           monitoring_status = 'ok', backoff_until = null, backoff_count = 0,
           event_id = v_event
     where id = p_id;
    return jsonb_build_object('written', 'changed', 'event_id', v_event);
  end if;

  -- Unchanged: only write a heartbeat when due, or to recover from an error state.
  if r.monitoring_status <> 'ok'
     or r.backoff_count > 0
     or r.last_checked_at is null
     or r.last_checked_at < v_now - make_interval(mins => p_heartbeat_minutes) then
    update public.movie_state
       set last_checked_at = v_now, monitoring_status = 'ok',
           backoff_until = null, backoff_count = 0
     where id = p_id;
    return jsonb_build_object('written', 'heartbeat');
  end if;

  return jsonb_build_object('written', 'none');
end;
$$;

-- ---------------------------------------------------------------------------
-- 5. record_failure(): persists backoff / error state (never touches availability)
-- ---------------------------------------------------------------------------
create or replace function public.record_failure(
  p_id                text,
  p_monitoring_status text,
  p_backoff_until     timestamptz,
  p_backoff_count     int
) returns void
language sql
security definer
set search_path = public
as $$
  update public.movie_state
     set monitoring_status = p_monitoring_status,
         backoff_until     = p_backoff_until,
         backoff_count     = p_backoff_count
   where id = p_id
     and (monitoring_status is distinct from p_monitoring_status
          or backoff_until  is distinct from p_backoff_until
          or backoff_count  is distinct from p_backoff_count);
$$;

-- ---------------------------------------------------------------------------
-- 6. Cleanup: events older than 7 days + cron's own run log older than 1 day
--    (cron.job_run_details would otherwise grow by ~1440 rows/day)
-- ---------------------------------------------------------------------------
create or replace function public.cleanup_old_data() returns void
language plpgsql
security definer
set search_path = public
as $$
begin
  delete from public.availability_events where created_at < now() - interval '7 days';
  delete from cron.job_run_details       where end_time   < now() - interval '1 day';
end;
$$;

-- Only the backend (service role) may call the privileged functions.
revoke execute on function public.apply_check(text, text, jsonb, text, int) from public, anon, authenticated;
revoke execute on function public.record_failure(text, text, timestamptz, int) from public, anon, authenticated;
revoke execute on function public.cleanup_old_data() from public, anon, authenticated;
grant  execute on function public.apply_check(text, text, jsonb, text, int) to service_role;
grant  execute on function public.record_failure(text, text, timestamptz, int) to service_role;
