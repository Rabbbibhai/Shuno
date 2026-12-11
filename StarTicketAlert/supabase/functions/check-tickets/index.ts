// Star Ticket Alert - the ONE website checker (single source of truth).
// Invoked once per minute by pg_cron (via pg_net). Auth: x-cron-secret header.
// Checks every movie in MOVIES SEQUENTIALLY (never two requests to the same page at once).
//
//   POST /functions/v1/check-tickets                         -> normal run (writes only when useful)
//   POST /functions/v1/check-tickets?dry_run=1[&movie=<id>]  -> fetch + detect, NO writes
import { createClient } from "npm:@supabase/supabase-js@2.45.4";
import { detect, type Detection } from "./detector.ts";

interface Movie {
  id: string;
  url: string;
  titleRe: RegExp;
}

const MOVIES: Movie[] = [
  { id: "avengers-doomsday", url: "https://starcineplex.com/movies/avengers-doomsday", titleRe: /doomsday/i },
  { id: "dune-part-three", url: "https://starcineplex.com/movies/dune-part-three", titleRe: /dune/i },
];

const UA = "StarTicketAlert/1.0 (personal availability monitor; 1 request/min per page)";
const HEARTBEAT_MINUTES = 5;
const MIN_GAP_MS = 45_000;
const FETCH_TIMEOUT_MS = 7_000;
const MAX_BODY_BYTES = 2_000_000;

const CRON_SECRET = Deno.env.get("CRON_SECRET") ?? "";
const bookRegexSrc = Deno.env.get("BOOK_BUTTON_REGEX");
const bookRegex = bookRegexSrc ? new RegExp(bookRegexSrc, "i") : undefined;

const sb = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, {
  auth: { persistSession: false, autoRefreshToken: false },
});

// In-memory per-movie cache: survives between invocations while the isolate is warm.
function newMem() {
  return {
    lastRunMs: 0,
    lastWriteMs: 0,
    backoffUntilMs: 0,
    backoffCount: 0,
    failCount: 0,
    count403: 0,
    needsRecovery: false,
    etag: null as string | null,
    lastModified: null as string | null,
    last: null as Detection | null, // last valid detection (HTML is never kept)
    lastSig: null as string | null,
  };
}
type Mem = ReturnType<typeof newMem>;
const mems = new Map<string, Mem>(MOVIES.map((m) => [m.id, newMem()]));
let running = false;
let loadedAll = false;

type Out = Record<string, unknown>;

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });

function safeEq(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

Deno.serve(async (req) => {
  if (!CRON_SECRET || !safeEq(req.headers.get("x-cron-secret") ?? "", CRON_SECRET)) {
    return json({ error: "unauthorized" }, 401);
  }
  const url = new URL(req.url);
  const dryRun = url.searchParams.get("dry_run") === "1";
  const only = url.searchParams.get("movie");
  if (running) return json({ skipped: "in_progress" }, 202); // never parallel

  running = true;
  try {
    if (!dryRun) await loadAll();
    const results: Record<string, Out> = {};
    for (const movie of MOVIES) {
      if (only && movie.id !== only) continue;
      try {
        results[movie.id] = dryRun ? await dryRunCheck(movie) : await run(movie, mems.get(movie.id)!);
      } catch (e) {
        console.error(`check failed (${movie.id}):`, String(e));
        results[movie.id] = { ok: false };
      }
    }
    return json(results);
  } finally {
    running = false;
  }
});

async function fetchPage(movie: Movie, s: Mem | null): Promise<{ res: Response; text: string | null }> {
  const headers: Record<string, string> = { "User-Agent": UA, Accept: "text/html,application/xhtml+xml" };
  if (s && s.last) {
    if (s.etag) headers["If-None-Match"] = s.etag;
    if (s.lastModified) headers["If-Modified-Since"] = s.lastModified;
  }
  const ctl = new AbortController();
  const timer = setTimeout(() => ctl.abort(), FETCH_TIMEOUT_MS);
  try {
    const res = await fetch(movie.url, { headers, signal: ctl.signal, redirect: "follow" });
    const host = new URL(res.url || movie.url).hostname;
    if (!/(^|\.)starcineplex\.com$/i.test(host)) throw new Error("redirected off-site");
    const len = Number(res.headers.get("content-length") ?? 0);
    if (res.status === 200 && len > MAX_BODY_BYTES) throw new Error("body too large");
    const text = res.status === 200 || res.status === 403 || res.status === 503 ? await res.text() : null;
    if (text === null) await res.body?.cancel();
    return { res, text };
  } finally {
    clearTimeout(timer);
  }
}

async function dryRunCheck(movie: Movie): Promise<Out> {
  try {
    const { res, text } = await fetchPage(movie, null);
    const d = text ? detect(text, movie.url, { bookRegex, titleRegex: movie.titleRe }) : null;
    return { dry_run: true, http_status: res.status, bytes: text?.length ?? 0, detection: d, note: "No database writes were made." };
  } catch (e) {
    return { dry_run: true, error: String(e) };
  }
}

async function loadAll(): Promise<void> {
  if (loadedAll) return;
  const { data, error } = await sb
    .from("movie_state")
    .select("id,status,showtimes,booking_url,backoff_until,backoff_count,monitoring_status")
    .in("id", MOVIES.map((m) => m.id));
  if (error) {
    console.error("loadAll:", error.message);
    return;
  }
  loadedAll = true;
  for (const row of data ?? []) {
    const s = mems.get(row.id);
    if (!s) continue;
    s.backoffUntilMs = row.backoff_until ? Date.parse(row.backoff_until) : 0;
    // backoff_count is shared: 429 attempts when rate_limited, consecutive 403s when blocked.
    s.backoffCount = row.monitoring_status === "rate_limited" ? (row.backoff_count ?? 0) : 0;
    s.count403 = row.monitoring_status === "blocked" ? (row.backoff_count ?? 0) : 0;
    s.needsRecovery = row.monitoring_status !== "ok";
    s.lastSig = JSON.stringify([row.status, row.showtimes, row.booking_url]);
  }
}

async function run(movie: Movie, s: Mem): Promise<Out> {
  const now = Date.now();
  if (now < s.backoffUntilMs) return { skipped: "backoff", until: new Date(s.backoffUntilMs).toISOString() };
  if (now - s.lastRunMs < MIN_GAP_MS) return { skipped: "too_soon" };
  s.lastRunMs = now;

  let res: Response;
  let text: string | null;
  try {
    ({ res, text } = await fetchPage(movie, s));
  } catch (e) {
    return await softFailure(movie, s, `network:${String(e).slice(0, 60)}`);
  }

  if (res.status === 304 && s.last) return await success(movie, s, s.last, "not_modified");
  if (res.status === 429) return await rateLimited(movie, s, res);
  if (res.status === 403) return await forbidden(movie, s);
  if (res.status !== 200 || text === null) return await softFailure(movie, s, `http_${res.status}`);

  const d = detect(text, movie.url, { bookRegex, titleRegex: movie.titleRe });
  if (d.blocked) return await forbidden(movie, s); // captcha / challenge: stop, never bypass
  if (d.status === "unknown") return await softFailure(movie, s, "layout_unrecognised");

  s.etag = res.headers.get("etag");
  s.lastModified = res.headers.get("last-modified");
  return await success(movie, s, d, "fetched");
}

async function success(movie: Movie, s: Mem, d: Detection, kind: string): Promise<Out> {
  s.failCount = 0;
  s.count403 = 0;
  s.backoffCount = 0;
  s.backoffUntilMs = 0;
  s.last = d;

  const sig = JSON.stringify([d.status, d.showtimes, d.bookingUrl]);
  const now = Date.now();
  const due = sig !== s.lastSig || s.needsRecovery || now - s.lastWriteMs >= HEARTBEAT_MINUTES * 60_000;
  if (!due) return { ok: true, status: d.status, kind, wrote: "none" }; // zero DB traffic

  const { data, error } = await sb.rpc("apply_check", {
    p_id: movie.id,
    p_status: d.status,
    p_showtimes: d.showtimes,
    p_booking_url: d.bookingUrl,
    p_heartbeat_minutes: HEARTBEAT_MINUTES,
  });
  if (error) {
    console.error("apply_check:", movie.id, error.message);
    return { ok: false };
  }
  s.lastSig = sig;
  s.lastWriteMs = now;
  s.needsRecovery = false;
  if (data?.written === "changed") console.log(movie.id, "availability changed ->", d.status, "event", data.event_id);
  return { ok: true, status: d.status, kind, wrote: data?.written ?? "none" };
}

async function persistFailure(movie: Movie, s: Mem, status: "degraded" | "rate_limited" | "blocked", seconds: number, count: number) {
  s.backoffUntilMs = Date.now() + seconds * 1000;
  s.backoffCount = count;
  s.needsRecovery = true;
  const { error } = await sb.rpc("record_failure", {
    p_id: movie.id,
    p_monitoring_status: status,
    p_backoff_until: new Date(s.backoffUntilMs).toISOString(),
    p_backoff_count: count,
  });
  if (error) console.error("record_failure:", movie.id, error.message);
  if (seconds > 0) console.warn(`${movie.id}: monitoring ${status}; backing off ${seconds}s`);
}

// Errors never change availability: the last valid state stays untouched in the database.
async function softFailure(movie: Movie, s: Mem, reason: string): Promise<Out> {
  s.failCount++;
  if (s.failCount >= 3) {
    const n = s.failCount - 2; // 120s, 240s, 480s, capped at 600s
    await persistFailure(movie, s, "degraded", Math.min(60 * 2 ** n, 600), s.failCount);
  }
  return { ok: false, reason, failures: s.failCount };
}

async function rateLimited(movie: Movie, s: Mem, res: Response): Promise<Out> {
  await res.body?.cancel();
  const n = ++s.backoffCount;
  const ra = res.headers.get("retry-after");
  let seconds = Math.min(60 * 2 ** (n - 1), 3600); // exponential, max 1h
  if (ra) {
    const asNum = Number(ra);
    const asDate = Date.parse(ra);
    if (Number.isFinite(asNum)) seconds = Math.max(seconds, Math.min(asNum, 3600));
    else if (Number.isFinite(asDate)) seconds = Math.max(seconds, Math.min((asDate - Date.now()) / 1000, 3600));
  }
  await persistFailure(movie, s, "rate_limited", Math.ceil(seconds), n);
  return { ok: false, reason: "http_429", backoff_seconds: Math.ceil(seconds) };
}

// The consecutive-403 count is persisted (in backoff_count) so it survives isolate restarts.
// After 3 in a row this page is left alone for an hour. We never try to get around the block.
async function forbidden(movie: Movie, s: Mem): Promise<Out> {
  s.count403++;
  const pause = s.count403 >= 3;
  await persistFailure(movie, s, "blocked", pause ? 3600 : 0, s.count403);
  s.backoffCount = 0;
  return pause ? { ok: false, reason: "blocked_paused_1h" } : { ok: false, reason: "http_403", count: s.count403 };
}
