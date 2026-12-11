# Star Ticket Alert

Android app + Supabase backend that watches Star Cineplex movie pages and sends a native notification when tickets go on sale. Currently watching:

- **Avengers: Doomsday** - https://starcineplex.com/movies/avengers-doomsday
- **Dune: Part Three** - https://starcineplex.com/movies/dune-part-three

No Firebase, no VPS, no paid services.

```
pg_cron (1/min) -> Edge Function check-tickets -> page 1, then page 2 (sequential)
                          |  writes only on change (RPC apply_check)
                          v
                 movie_state (one row per movie) <-- Android polls every 60 s (one request, anon key, read-only)
```

## Read this first: honest limitations

- **Detection is unverified against the live site.** The site blocks the tooling used to write this project, so the HTML detector (`supabase/functions/check-tickets/detector.ts`) uses defensive heuristics (active "Book Now" buttons outside header/nav/footer, showtimes near schedule wording, `__NEXT_DATA__` showtime arrays). Before relying on it, run the **dry-run** (below) for both movies and tune `BOOK_BUTTON_REGEX` if needed. If a page is a client-rendered shell the detector reports `unknown` and the backend preserves the last state. It never alerts on errors.
- **No official posters are bundled** (copyright, and no network assets). The home screen shows drawn title cards.
- **Exact 60-second background polling is not guaranteed.** A foreground service (persistent notification) runs the loop; Doze, battery saver and OEM task killers can delay it. A 15-minute WorkManager job is the safety net when the service is not alive. Exempt the app from battery optimisation (Settings has a shortcut).
- **"Last successful check" is throttled.** When nothing changes the backend writes the timestamp at most every 5 minutes per movie.
- The first time the app sees tickets already on sale for a movie it notifies once (it can't know whether you were told before).
- Release signing is out of scope: CI builds a **debug-signed APK**, installable on any phone.

## Backend setup (Supabase free tier)

Prerequisites: Supabase account, [Supabase CLI](https://supabase.com/docs/guides/cli), a new project.

1. **Link and apply schema**
   ```bash
   cd StarTicketAlert
   supabase login
   supabase link --project-ref YOUR_PROJECT_REF
   supabase db push        # applies everything in supabase/migrations/
   ```
2. **Create a secret and deploy the function**
   ```bash
   supabase secrets set CRON_SECRET="$(openssl rand -hex 32)"   # note the value
   supabase functions deploy check-tickets --no-verify-jwt
   ```
   `SUPABASE_URL` and `SUPABASE_SERVICE_ROLE_KEY` are injected into Edge Functions automatically and never touch the APK.
3. **Dry-run (no DB writes)** - shows what the detector sees right now, for each movie:
   ```bash
   curl -X POST "https://YOUR_PROJECT_REF.supabase.co/functions/v1/check-tickets?dry_run=1" \
        -H "x-cron-secret: YOUR_CRON_SECRET"
   # one movie only: add &movie=dune-part-three
   ```
   Expect `http_status: 200` and `detection.status: "coming_soon"` (or `available` once on sale). `unknown` / `challenge_page` means the page can't be read reliably.
4. **Schedule it**: run the two `vault.create_secret(...)` lines at the top of `supabase/cron_setup.sql` (project URL and the same `CRON_SECRET`), then run the rest of the file.
5. **Check it works**: `select id, status, last_checked_at, monitoring_status from movie_state;` (expect two rows).

Pause: `select cron.unschedule('check-tickets-every-minute');`

### Adding another movie later
1. Add `{ id, url, titleRe }` to `MOVIES` in `supabase/functions/check-tickets/index.ts` and redeploy.
2. Insert a `movie_state` row and add its id to the `known_movies` check constraint (see `migrations/20261210000000_add_dune.sql`).
3. Add it to `Config.MOVIES` in `App.kt` and rebuild the APK.

## Free-tier design

| Concern | What it does |
|---|---|
| Rows | One `movie_state` row per movie. Events only on available/unavailable transitions. |
| Writes | `apply_check` RPC writes only when status/showtimes/booking URL change, plus a 5-minute heartbeat per movie. In-memory cache skips even the RPC on most runs (zero DB traffic). |
| HTTP | One request per page per minute (pages checked one after another, never in parallel), 7 s timeout, `If-None-Match`/`If-Modified-Since` when supported, no assets, HTML never stored. |
| Errors | 429: exponential backoff per page (honours `Retry-After`, max 1 h). 3x 403 or a captcha page: that page pauses 1 h (never bypassed). Failures never flip availability. |
| Cleanup | Daily cron: events > 7 days and `cron.job_run_details` > 1 day deleted. `pg_net` prunes its own response log. |
| Security | RLS on; app uses the anon key with read-only, column-restricted access; privileged RPCs are `service_role` only; function requires `x-cron-secret`. |
| App traffic | One tiny PostgREST GET/min covering all movies, with ETag (`304` when unchanged); does not invoke Edge Functions. |

## Android build

Needs your Supabase **Project URL** and **anon / publishable key** (Project Settings -> API). Never use the service-role key here.

**GitHub Actions (recommended)**
1. Repo -> Settings -> Secrets and variables -> Actions: add `SUPABASE_URL` and `SUPABASE_ANON_KEY`.
2. Actions -> **Build Star Ticket Alert APK** -> Run workflow (also runs on pushes touching `StarTicketAlert/`).
3. Download the `star-ticket-alert-debug-apk` artifact, unzip, install the APK (allow "install unknown apps").

**Local (Android Studio / CLI)**
1. Create `StarTicketAlert/local.properties`:
   ```
   SUPABASE_URL=https://YOUR_PROJECT_REF.supabase.co
   SUPABASE_ANON_KEY=your-anon-key
   ```
2. Open the `StarTicketAlert` folder in Android Studio (JDK 17), or run `gradle assembleDebug` with Gradle 8.9. The APK is at `app/build/outputs/apk/debug/`.
   The Gradle wrapper JAR isn't committed; run `gradle wrapper --gradle-version 8.9` once if you want `./gradlew`.

The anon key is embedded in the APK by design (it can only read the public status columns).

## Using the app

1. Open the app and allow notifications (Android 13+).
2. Tap **Start Monitoring**. A persistent "Watching 2 movies" notification appears.
3. Settings -> **Send test notification** to verify alerts and the tap-to-open booking page.
4. Each movie's ticket release has a unique backend event id; the app notifies once per movie per release, titled e.g. "Dune: Part Three Tickets Available!".

## Tuning

- `BOOK_BUTTON_REGEX` (function secret): override the "active booking button" text pattern, e.g. `supabase secrets set BOOK_BUTTON_REGEX="book\s*now|buy\s*ticket"`, then redeploy.
- Heartbeat/timeout constants: top of `supabase/functions/check-tickets/index.ts`.
