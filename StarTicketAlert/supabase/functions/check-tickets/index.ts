// Star Ticket Alert - the ONE website checker (single source of truth).
// Invoked once per minute by pg_cron (via pg_net). Auth: x-cron-secret header.
//
//   POST /functions/v1/check-tickets            -> normal run (writes only when useful)
//   POST /functions/v1/check-tickets?dry_run=1  -> fetch + detect, return diagnostics, NO writes
import { createClient } from "npm:@supabase/supabase-js@2.45.4";
import { detect, type Detection } from "./detector.ts";

const MOVIE_ID = "avengers-doomsday";
const MOVIE_URL = "https://starcineplex.com/movies/avengers-doomsday";
const UA = "StarTicketAlert/1.0 (personal availability monitor; 1 request/min)";
const HEARTBEAT_MINUTES = 5; // unchanged checks refresh last_checked_at at most this often
const MIN_GAP_MS = 45_000; // never hit the site more often than this
const FETCH_TIMEOUT_MS = 7_000;
const MAX_BODY_BYTES = 2_000_000;

const CRON_SECRET = Deno.env.get("CRON_SECRET") ?? "";
const bookRegexSrc = Deno.env.get("BOOK_BUTTON_REGEX");
const bookRegex = bookRegexSrc ? new RegExp(bookRegexSrc, "i") : undefined;

const sb = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, {
  auth: { persistSession: false, autoRefreshToken: false },
});

// In-memory cache: survives between invocations while the isolate is warm.
const mem = {
  running: false,
  loaded: false,
  lastRunMs: 0,
  lastWriteMs: 0,
  backoffUntilMs: 0,
  backoffCount: 0,
  failCount: 0,
  count403: 0,
  needsRecovery: false,
  etag: null as string | null,
  lastModified: null as string | null,
  last: null as Detection | null, // last valid detection (we never keep the HTML)
  lastSig: null as string | null,
};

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
  const dryRun = new URL(req.url).searchParams.get("dry_run") === "1";
  if (mem.running) return json({ skipped: "in_progress" }, 202); // never parallel
  if (!dryRun && Date.now() - mem.lastRunMs < MIN_GAP_MS) return json({ skipped: "too_soon" }, 202);

  mem.running = true;
  try {
    return dryRun ? await dryRunCheck() : await run();
  } catch (e) {
    console.error("check failed:", String(e));
    return json({ ok: false }, 500);
  } finally {
    mem.running = false;
  }
});

async function fetchPage(conditional: boolean): Promise<{ res: Response; text: string | null }> {
  const headers: Record<string, string> = { "User-Agent": UA, Accept: "text/html,application/xhtml+xml" };
  if (conditional && mem.last) {
    if (mem.etag) headers["If-None-Match"] = mem.etag;
    if (mem.lastModified) headers["If-Modified-Since"] = mem.lastModified;
  }
  const ctl = new AbortController();
  const timer = setTimeout(() => ctl.abort(), FETCH_TIMEOUT_MS);
  try {
    const res = await fetch(MOVIE_URL, { headers, signal: ctl.signal, redirect: "follow" });
    const host = new URL(res.url || MOVIE_URL).hostname;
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

async function dryRunCheck(): Promise<Response> {
  try {
    const { res, text } = await fetchPage(false);
    const d = text ? detect(text, MOVIE_URL, { bookRegex }) : null;
    return json({
      dry_run: true,
      http_status: res.status,
      bytes: text?.length ?? 0,
      detection: d,
      note: "No database writes were made.",
    });
  } catch (e) {
    return json({ dry_run: true, error: String(e) }, 502);
  }
}

async function run(): Promise<Response> {
  if (!mem.loaded) await loadState();
  const now = Date.now();
  if (now < mem.backoffUntilMs) {
    return json({ skipped: "backoff", until: new Date(mem.backoffUntilMs).toISOString() });
  }
  mem.lastRunMs = now;

  let res: Response;
  let text: string | null;
  try {
    ({ res, text } = await fetchPage(true));
  } catch (e) {
    return await softFailure(`network:${String(e).slice(0, 60)}`);
  }

  if (res.status === 304 && mem.last) return await success(mem.last, "not_modified");
  if (res.status === 429) return await rateLimited(res);
  if (res.status === 403) return await forbidden();
  if (res.status !== 200 || text === null) return await softFailure(`http_${res.status}`);

  const d = detect(text, MOVIE_URL, { bookRegex });
  if (d.blocked) return await forbidden(); // captcha / challenge: stop, never bypass
  if (d.status === "unknown") return await softFailure("layout_unrecognised");

  mem.etag = res.headers.get("etag");
  mem.lastModified = res.headers.get("last-modified");
  return await success(d, "fetched");
}

async function loadState(): Promise<void> {
  const { data, error } = await sb
    .from("movie_state")
    .select("status,showtimes,booking_url,backoff_until,backoff_count,monitoring_status")
    .eq("id", MOVIE_ID)
    .maybeSingle();
  if (error) {
    console.error("loadState:", error.message);
    return;
  }
  mem.loaded = true;
  if (data) {
    mem.backoffUntilMs = data.backoff_until ? Date.parse(data.backoff_until) : 0;
    mem.backoffCount = data.backoff_count ?? 0;
    mem.needsRecovery = data.monitoring_status !== "ok";
    mem.lastSig = JSON.stringify([data.status, data.showtimes, data.booking_url]);
  }
}

async function success(d: Detection, kind: string): Promise<Response> {
  mem.failCount = 0;
  mem.count403 = 0;
  mem.backoffCount = 0;
  mem.backoffUntilMs = 0;
  mem.last = d;

  const sig = JSON.stringify([d.status, d.showtimes, d.bookingUrl]);
  const now = Date.now();
  const due = sig !== mem.lastSig || mem.needsRecovery || now - mem.lastWriteMs >= HEARTBEAT_MINUTES * 60_000;
  if (!due) return json({ ok: true, status: d.status, kind, wrote: "none" }); // zero DB traffic

  const { data, error } = await sb.rpc("apply_check", {
    p_id: MOVIE_ID,
    p_status: d.status,
    p_showtimes: d.showtimes,
    p_booking_url: d.bookingUrl,
    p_heartbeat_minutes: HEARTBEAT_MINUTES,
  });
  if (error) {
    console.error("apply_check:", error.message);
    return json({ ok: false }, 502);
  }
  mem.lastSig = sig;
  mem.lastWriteMs = now;
  mem.needsRecovery = false;
  if (data?.written === "changed") console.log("availability changed ->", d.status, "event", data.event_id);
  return json({ ok: true, status: d.status, kind, wrote: data?.written ?? "none" });
}

async function persistFailure(status: "degraded" | "rate_limited" | "blocked", seconds: number, count: number) {
  mem.backoffUntilMs = Date.now() + seconds * 1000;
  mem.backoffCount = count;
  mem.needsRecovery = true;
  const { error } = await sb.rpc("record_failure", {
    p_id: MOVIE_ID,
    p_monitoring_status: status,
    p_backoff_until: new Date(mem.backoffUntilMs).toISOString(),
    p_backoff_count: count,
  });
  if (error) console.error("record_failure:", error.message);
  console.warn(`monitoring ${status}; backing off ${seconds}s`);
}

// Errors never change availability: the last valid state stays untouched in the database.
async function softFailure(reason: string): Promise<Response> {
  mem.failCount++;
  if (mem.failCount >= 3) {
    const n = mem.failCount - 2; // 1,2,3,... -> 120s, 240s, 480s, capped at 600s
    await persistFailure("degraded", Math.min(60 * 2 ** n, 600), mem.failCount);
  }
  return json({ ok: false, reason, failures: mem.failCount });
}

async function rateLimited(res: Response): Promise<Response> {
  await res.body?.cancel();
  const n = ++mem.backoffCount;
  const ra = res.headers.get("retry-after");
  let seconds = Math.min(60 * 2 ** (n - 1), 3600); // exponential: 60s, 2m, 4m ... max 1h
  if (ra) {
    const asNum = Number(ra);
    const asDate = Date.parse(ra);
    if (Number.isFinite(asNum)) seconds = Math.max(seconds, Math.min(asNum, 3600));
    else if (Number.isFinite(asDate)) seconds = Math.max(seconds, Math.min((asDate - Date.now()) / 1000, 3600));
  }
  await persistFailure("rate_limited", Math.ceil(seconds), n);
  return json({ ok: false, reason: "http_429", backoff_seconds: Math.ceil(seconds) });
}

async function forbidden(): Promise<Response> {
  mem.count403++;
  if (mem.count403 >= 3) {
    await persistFailure("blocked", 3600, mem.count403); // pause automated requests for 1 hour
    return json({ ok: false, reason: "blocked_paused_1h" });
  }
  return json({ ok: false, reason: "http_403", count: mem.count403 });
}
