// Pure HTML -> availability detector. No network, no imports: easy to test and tune.
//
// IMPORTANT: Star Cineplex blocks automated inspection from the tooling used to author this
// project, so these heuristics are written defensively and have NOT been verified against the
// live page. Verify with the dry-run endpoint (see README) and tune BOOK_BUTTON_REGEX if needed.

export type Availability = "available" | "coming_soon" | "unknown";

export interface Detection {
  status: Availability;
  showtimes: string[];
  bookingUrl: string | null;
  signals: string[];
  blocked: boolean; // a bot-challenge / captcha page was served (we never try to bypass it)
}

export interface DetectOptions {
  bookRegex?: RegExp;
  /** Text that must appear on the page for it to be recognised as the right movie. */
  titleRegex?: RegExp;
}

const ALLOWED_HOST = /(^|\.)starcineplex\.com$/i;
const DEFAULT_BOOK_TEXT =
  /\b(book\s*now|book\s*tickets?|buy\s*tickets?|get\s*tickets?|book\s*a\s*seat|select\s*seats?)\b/i;
const CHALLENGE =
  /(just a moment|attention required|cf-challenge|captcha|verify you are human|access denied)/i;
const SHOWTIME_CONTEXT =
  /(show\s*times?|showtimes?|schedule|sessions?|hall|theatre|theater|cinema|screen|format|imax|3d|2d)/i;
const TIME_RE = /\b(?:(?:0?[1-9]|1[0-2]):[0-5]\d\s?(?:AM|PM)|(?:[01]\d|2[0-3]):[0-5]\d)\b/gi;
const MAX_SHOWTIMES = 40;

function stripTags(s: string): string {
  return s
    .replace(/<script[\s\S]*?<\/script>/gi, " ")
    .replace(/<style[\s\S]*?<\/style>/gi, " ")
    .replace(/<noscript[\s\S]*?<\/noscript>/gi, " ")
    .replace(/<!--[\s\S]*?-->/g, " ")
    .replace(/<[^>]+>/g, " ")
    .replace(/&nbsp;/g, " ")
    .replace(/&amp;/g, "&")
    .replace(/\s+/g, " ")
    .trim();
}

function nextData(html: string): unknown {
  const m = /<script[^>]*id=["']__NEXT_DATA__["'][^>]*>([\s\S]*?)<\/script>/i.exec(html);
  if (!m) return null;
  try {
    return JSON.parse(m[1]);
  } catch {
    return null;
  }
}

function walk(node: unknown, cb: (key: string, value: unknown) => void): void {
  if (Array.isArray(node)) {
    for (const n of node) walk(n, cb);
  } else if (node && typeof node === "object") {
    for (const [k, v] of Object.entries(node as Record<string, unknown>)) {
      cb(k, v);
      walk(v, cb);
    }
  }
}

function collectStrings(node: unknown, out: string[]): void {
  if (typeof node === "string") out.push(node);
  else if (Array.isArray(node)) for (const n of node) collectStrings(n, out);
  else if (node && typeof node === "object") {
    for (const v of Object.values(node as Record<string, unknown>)) collectStrings(v, out);
  }
}

export function detect(html: string, baseUrl: string, opts: DetectOptions = {}): Detection {
  const signals: string[] = [];
  const bookRe = opts.bookRegex ?? DEFAULT_BOOK_TEXT;
  const titleOk = (opts.titleRegex ?? /doomsday/i).test(html);

  if (CHALLENGE.test(html) && !titleOk) {
    return { status: "unknown", showtimes: [], bookingUrl: null, signals: ["challenge_page"], blocked: true };
  }

  const showtimes = new Set<string>();
  let bookingUrl: string | null = null;
  let activeButtons = 0;

  // --- Signal 1: structured data (Next.js payload) -------------------------------------------
  let jsonShowtimeSignal = false;
  const data = nextData(html);
  if (data) {
    walk(data, (key, value) => {
      if (/show.?times?|screenings?/i.test(key) && Array.isArray(value) && value.length > 0) {
        jsonShowtimeSignal = true;
        const strings: string[] = [];
        collectStrings(value, strings);
        for (const s of strings) for (const t of s.match(TIME_RE) ?? []) showtimes.add(t.toUpperCase().trim());
      }
    });
    if (jsonShowtimeSignal) signals.push("json_showtimes");
  }

  // --- Visible markup, minus global chrome (header/nav/footer have generic "Book Tickets") ----
  const body = html
    .replace(/<script[\s\S]*?<\/script>/gi, " ")
    .replace(/<style[\s\S]*?<\/style>/gi, " ")
    .replace(/<!--[\s\S]*?-->/g, " ");
  const main = body.replace(/<(header|nav|footer)\b[\s\S]*?<\/\1>/gi, " ");
  const text = stripTags(main);

  // --- Signal 2: active Book Now buttons / links -----------------------------------------------
  for (const m of main.matchAll(/<(a|button)\b([^>]*)>([\s\S]*?)<\/\1>/gi)) {
    const attrs = m[2];
    const label = stripTags(m[3]);
    if (!label || !bookRe.test(label)) continue;
    if (/\bdisabled\b|aria-disabled\s*=\s*["']true|pointer-events-none|cursor-not-allowed/i.test(attrs)) continue;
    activeButtons++;
    const href = /href\s*=\s*["']([^"']+)["']/i.exec(attrs)?.[1];
    if (href && !bookingUrl) {
      try {
        const u = new URL(href.replace(/&amp;/g, "&"), baseUrl);
        if (u.protocol === "https:" && ALLOWED_HOST.test(u.hostname)) bookingUrl = u.toString();
      } catch { /* ignore malformed href */ }
    }
  }
  if (activeButtons > 0) signals.push(`active_book_buttons:${activeButtons}`);

  // --- Signal 3: published showtimes in visible text (only near showtime-ish wording) ----------
  for (const m of text.matchAll(TIME_RE)) {
    const idx = m.index ?? 0;
    if (SHOWTIME_CONTEXT.test(text.slice(Math.max(0, idx - 250), idx))) {
      showtimes.add(m[0].toUpperCase().trim());
    }
  }
  if (showtimes.size > 0) signals.push(`showtimes:${showtimes.size}`);

  const times = [...showtimes].slice(0, MAX_SHOWTIMES);
  const comingSoon = /coming\s*soon/i.test(text);

  // --- Decision --------------------------------------------------------------------------------
  if (activeButtons > 0 || times.length > 0 || jsonShowtimeSignal) {
    return { status: "available", showtimes: times, bookingUrl, signals, blocked: false };
  }
  if (comingSoon) {
    return { status: "coming_soon", showtimes: [], bookingUrl: null, signals: [...signals, "coming_soon_text"], blocked: false };
  }
  // Page loaded but we can't recognise it (client-rendered shell, layout change, wrong page).
  // Never guess: "unknown" is treated as a soft failure and preserves the last valid state.
  if (!titleOk || text.length < 200) {
    return { status: "unknown", showtimes: [], bookingUrl: null, signals: [...signals, "unrecognised_page"], blocked: false };
  }
  return { status: "coming_soon", showtimes: [], bookingUrl: null, signals: [...signals, "no_booking_signals"], blocked: false };
}
