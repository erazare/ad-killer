# Ad Killer

A YouTube ad **auto-blocker** for Android. Keith's design: auto-skip apps wait
for the Skip button; Ad Killer instead drives YouTube's own **Block** flow,
which is faster than the skip timer and puts a real block on the account for
every ad.

**Deliverable:** `ad-killer.apk` — a debug-signed, sideloadable APK, released
through the **Releases section of this GitHub repository** (not on any website,
not on the Play Store). Package `dev.dgaf.autoblocker`, min Android 8.0
(API 26), target API 35. **Version 1.7** (v1.0's entry step never fired on
Keith's YouTube build; v1.1 found the three dots and opened the panel but
never tapped Block; v1.2 tapped Block with a node click that the panel
silently ignored, then claimed success on faith; v1.4 added the Skip
fallback for ads with no Block path at all; v1.5 is tuned on v1.4's
full-day burn test; v1.6 answers the install-card overlays that broke
v1.5's first evening; v1.7 takes the Skip during the long panel wait and
walks through the fullscreen two-row sheet itself — see the flow below
for what changed).

## What it does

When an ad plays in the YouTube app, Ad Killer's accessibility service runs
this sequence — the same one Keith does by hand. There are two entry routes,
because YouTube builds differ:

**Primary route — the three-dot menu** (Keith's build, since v1.1):

1. **Detect the ad** — the player shows an ad affordance ("Skip ad", a
   "Why this ad?" control, "Visit advertiser", or "Sponsored").
2. **Tap "More options"** — the ad's corner three-dot control.
3. **What opens decides the next step.** On Keith's build the three dots
   open **My Ad Center directly** — there is no separate menu layer — and
   the panel step below takes over. On builds with a classic menu: if
   **Block** / **Block ad** is there, tap it directly; otherwise tap
   **Why this ad** / **My Ad Center** and continue with the panel route.

**Fallback route — direct entry** (v1.0 behaviour, kept):

1. **Detect the ad** (same as above).
2. **Open My Ad Center** — tap the ad-info / "Why this ad?" control, when one
   is visible without opening the menu.

**The panel step (v1.2, tap fixed in v1.3):**

3. **Tap the Block row** — in the My Ad Center panel, tap **Block** (also
   accepts "Block ad" / "Stop seeing this ad"). Three things earlier
   builds got wrong:
   - The panel may be hosted in a **different window, even a sibling
     package** (e.g. GMS), not the YouTube video window. Every step after
     entry searches **all accessibility windows**, and the panel counts as
     present when its title "My Ad Center" shows, or its vocabulary —
     **Like / Block / Report** — appears together in one window. The log
     records which package and window the panel was found in. (On Keith's
     tablet the panel turned out to live in the YouTube package after
     all — the log's "Panel found in ..." line is what settled it.)
   - Panel items are **full-width rows**: the "Block" *text* is not the
     touch target, the row behind it is.
   - **The panel is a web-style surface and ignores programmatic clicks.**
     v1.2 matched the label and clicked the row with `ACTION_CLICK`; the
     log shows that click landing at 00:57:21 — and no dialog, no banner,
     ever. Keith's real finger *highlights* the row; the synthetic click
     did nothing at all. Since v1.3, panel items (the Block row, the
     Continue button) are tapped **gesture-first**: a real dispatched tap
     at the label's bounds centre — well inside the wide row band — which
     is what a finger does. The node/ancestor click chain remains as the
     fallback, used only when a gesture cannot be dispatched. The log
     records which method was used for every tap.

**Both routes then:**

4. **The Continue dialog** — after the Block tap, a confirmation dialog may
   appear first ("…stop seeing this ad…" with **CANCEL** / **CONTINUE**).
   Ad Killer taps **CONTINUE** — only when Cancel and/or the "stop seeing"
   wording share the dialog's window — and never taps Cancel.
5. **Confirm — honestly (v1.3)** — a block counts as confirmed **only**
   when the Continue dialog was continued or the **"Ad blocked."** banner
   was seen. If neither appears within the wait, the Block tap is
   **retried once via the other method** (gesture ↔ click) and the wait
   runs again. If it is *still* unconfirmed, the log says **UNCONFIRMED**
   in plain words — the app never writes "Ad blocked" as fact on faith —
   the panel is closed, and the attempt counts as a **failure** for
   backoff purposes. (If a Block tap opens My Ad Center instead of
   confirming, the panel route takes over automatically.) During the
   confirmation wait the panel window's full label list is dumped to the
   log once, so a miss shows exactly what was on screen.
6. **Close** — tap the panel's X (Close). The video resumes.

Each step waits a few seconds for its target; between steps there are short
built-in delays from the poll cycle (~0.7 s). After a successful block the
service cools down for 20 s so it can't chase the same ad twice. If a step
can't find its target, the service backs off to idle and writes the miss to
the log instead of thrashing. After three failures in a row it waits a full
minute before trying again.

Safety rails:

- New attempts start **only** inside `com.google.android.youtube`. Once an
  attempt is under way, the panel and its dialogs are followed into
  **whatever window or package hosts them** (the panel may live outside
  the YouTube window) — but the only things ever tapped there are the
  Block row, the dialog's Continue, and the panel's Close X.
- The **three-dot tap happens only while an ad is detected** on screen, and
  the candidate chosen is the topmost "More options" control (the ad's
  corner), with its position written to the log.
- **In the menu, the only items ever tapped are Block / Block ad /
  Stop seeing this ad / Why this ad / My Ad Center** style items. Nothing
  else — not Share, Save, Report, or anything else a menu may hold. If none
  of the allowed items appear, the menu is dismissed with Back (only when a
  menu was actually seen on screen) and the items it held are logged.
- In the panel, **Block is tapped only when My Ad Center is actually on
  screen** — its title, or the Like / Block / Report vocabulary together
  (older shapes with "Why you're seeing this ad" / "About this advertiser"
  plus a Block row are also accepted). **Like and Report are never
  tapped** — Block only.
- In the confirmation dialog, **Continue is tapped only when Cancel and/or
  the "stop seeing" wording appear in the same window**. Cancel is never
  tapped.
- It **never** taps Install, Download, Shop, Learn more, Buy, or Sign up —
  the commerce buttons on the ad itself are explicitly refused.
- Tap order depends on the target. **Panel items** (Block row, Continue):
  gesture tap at the label's bounds centre first, click chain (node, then
  nearest clickable ancestor) only if the gesture cannot be dispatched —
  the confirmation retry deliberately goes via the other method.
  **Everything else** (entry controls, menu items, the Close X): node
  click, then nearest clickable ancestor, then gesture. Every tap logs
  which method was used and the bounds.
- A block is only ever logged as **confirmed** when the Continue dialog
  was continued or the "Ad blocked" banner was seen. Anything else is
  logged **UNCONFIRMED** and counted as a failure — the log never claims
  a block on faith.
- **Skip fallback (v1.4, Keith's call):** some ad formats — the
  direct-response card species with a "Shop now" banner — never render
  the three dots or any ad-info entry, so no Block path exists. If an
  ad has shown **no entry path for 3 seconds** (6 in v1.4 — the
  burn-test log showed the fallback landing 6–10 s after detection,
  long enough for a finger to beat it to the button), the app taps the
  Skip control (exact labels "Skip" / "Skip ad" / "Skip ads" only,
  visible and enabled, gesture-first). The log writes it as **SKIPPED
  (fallback)** — never as a block, and not as a failure either: the ad
  ended, no block was filed. Block remains the primary weapon wherever
  a door exists.
- **Panel shell wait (v1.5, widened in v1.6):** the My Ad Center panel
  renders its shell — title and Close — before its rows. A scan that
  arrives during the shell used to count a failure; at one point in
  the burn test three straight shell-only scans burned all three
  tries on a single ad and forced the 60 s backoff. A panel still
  missing its Block row now gets a longer wait with rescans until the
  rows land, and the panel labels kept for the log refresh every
  poll, so a failure report shows the panel's final state rather
  than its first empty shell. Since v1.6 the long wait covers **any**
  panel window still missing its row — a panel that opens as an
  overlay inside the page window carries the whole page in its tree,
  which defeated the strict shell test.
- **Overlay flicker grace (v1.6):** the install-card ads (CinePush,
  CineShot) open the panel as an overlay inside the page window, and
  the window list flickers while the card expands — one poll can see
  neither YouTube nor the panel mid-attempt. That flicker used to
  abandon the attempt on the spot and leave the card hanging open.
  The "left YouTube" reset now has to persist for 3 seconds of polls
  before it can end an attempt, and a panel wait that truly times out
  taps Close on the way out, so a failed attempt leaves nothing
  hanging on screen.
- **No-Block-path panels (v1.5):** one panel species — "Google shows
  ads based on settings for this device" — carries **no Block row by
  design** (Report only). It is recognized on sight: the panel is
  closed, the attempt ends as neither a block nor a failure, the entry
  paths stay suppressed for that ad, and the Skip fallback (its grace
  clock already served) owns the ad from there.
- **Skip during the long wait (v1.7):** entry through the player's own
  dots makes the tracked "panel" the player window itself, and no
  Block row ever materializes in that tree — the attempt used to ride
  the full 12 s wait out to a failure while the ad sat there
  skippable. During the long row wait only (never the ordinary wait),
  a Skip control appearing in any window is now taken instead: the
  log writes it as a fallback skip in its own words, the panel is
  closed on the way out, and the attempt ends cleanly — not as a
  block, and not as a failure.
- **The two-row sheet (v1.7):** in fullscreen, an ad's entry opens a
  small sheet first — just the rows **My Ad Center** and **Dismiss**
  (a "Drag handle" may ride along). Dismiss is a dead end that lets
  the ad run; My Ad Center is the only working door. The sheet is
  recognized on sight — both labels, no Block row, none of the full
  panel's furniture — and its My Ad Center row is tapped, then the
  normal panel wait continues. Dismiss is never tapped, and the
  player is never re-enlarged after a block: the app stays on the ad
  side and out of the player's chrome.

## Install on the tablet

1. On the tablet, open this repository's **Releases** section on GitHub and
   download `ad-killer.apk` from the latest release.
2. Open it from the file manager. If Android asks, allow **"Install unknown
   apps"** for the file manager/browser you opened it from, then install.
   It's debug-signed, so Play Protect may show a standard warning — that's
   expected for a sideloaded debug build.
3. Open **Ad Killer** from the app drawer.
4. Tap **Open Accessibility Settings**, find **Ad Killer** in the list
   (usually under "Installed apps"), and turn it on. Android will show the
   standard accessibility warning and may make you wait ~10 seconds before
   the Allow button wakes up — that's Android, not the app.
5. Back in Ad Killer, the status line should read **"Armed."** Make sure the
   **master switch** is on.
6. Open YouTube, play any video, and wait for an ad.

## The log is the test report

The app keeps a timestamped log on its main screen — every ad detected, every
tap, every failure, and why. When something doesn't work, that log is what to
report. **Share log** fires the full log into any app via the Android share
sheet (subject "Ad Killer log"); **Copy log** puts it on the clipboard —
no more photographing the screen line by line. Especially useful lines:

- `Ad detected. Entry path: MENU — tapping 'More options' at x,y` /
  `Entry path: DIRECT — ...` — which entry route the app took for this ad.
- `Menu opened (entry path: menu). Clickable items: ...` — everything the
  menu held, recorded the moment it opened.
- `FAILED: menu opened but no Block / Why this ad item found. Menu items
  seen: ...` — the menu opened but held nothing the app is allowed to tap;
  the item list shows what it *did* hold, which is what the next build gets
  aimed with.
- `Ad detected but no 'More options' control and no 'Why this ad' / ad-info
  control found. Clickable nodes on screen: ...` — the ad played but neither
  entry point was found; the line lists what *was* on screen.
- `Panel found in package '...' window N. Panel labels: ...` — where My Ad
  Center actually lives on this build, and everything in it. Logged once
  per attempt, on success and on failure alike.
- `Block row: gesture tap at x,y (bounds ...) -> true` then `Tapped Block
  (via gesture).` — the Block row was tapped with a real gesture (v1.3's
  fix: the panel ignores programmatic clicks). `(via node/ancestor click)`
  means the gesture could not be dispatched and the click chain was used.
- `Confirm wait: panel (...) labels: ...` — everything the panel window
  held during the confirmation wait, dumped once per attempt.
- `Block → Continue dialog → tapped Continue (via gesture).` then
  `Block → Continue dialog → confirmed: 'Ad blocked.'` — the dialog path.
  Without a dialog the confirmation reads `Ad blocked — confirmed (banner
  seen).`
- `No Continue dialog and no 'Ad blocked' banner after the first Block tap
  (via ...); retrying Block via the other method.` — the first tap method
  produced nothing, so the Block tap was retried once the other way.
- `UNCONFIRMED: no Continue dialog and no 'Ad blocked' banner after the
  Block tap and its retry.` followed by `FAILED: block unconfirmed — ...`
  — the block was never proven. The panel was closed and the attempt
  counted as a failure; the `Confirm wait` label dump above it shows what
  was actually on screen.
- `UNCONFIRMED: panel closed after the Block tap with no Continue dialog
  and no 'Ad blocked' banner.` — same honest outcome when the panel
  dismisses itself before the wait expires.
- `FAILED: panel never opened (no My Ad Center found in any window)` — the
  entry tap landed but no window anywhere holds the panel.
- `FAILED: panel opened but no Block row found. Panel (...) labels: ...` —
  the panel was found but holds no Block row; the label list shows what it
  *does* hold.
- `Panel shell is up (title and Close only) — rows still loading. Waiting
  for the rows instead of failing the attempt.` — the panel-load race,
  caught and waited out (v1.5).
- `No-Block-path panel: 'Google shows ads based on settings for this
  device' — ...` — the device-settings panel, recognized on sight: no
  Block row exists on it by design, so the panel is closed without a
  failure and the Skip fallback takes the ad (v1.5).

Report **which step failed plus the log lines around it**, and the next build
can be aimed at the real screen instead of a guess.

## Known fragilities

- **YouTube changes its UI constantly.** Labels are matched by text and
  content-description first (resource IDs only as a last resort, and currently
  not at all), which survives most reshuffles — but a renamed control is a
  miss until the log shows what it's called now.
- **The entry point varies.** Some in-player ads expose a "Why this ad?" /
  ad-info control directly; on Keith's build (and many current ones) there
  is no direct control at all — and the three-dot "More options" menu opens
  My Ad Center **directly**, with no menu layer in between. Since v1.1 the
  menu is the **primary** route and the direct control is the fallback;
  since v1.2 a menu that opens straight into the panel is handed to the
  panel step immediately. Menu shapes vary just like panel shapes: if a
  build renames the menu items, the log's "Menu items seen" line shows
  their current names.
- **Panel hosting varies.** My Ad Center may render in the YouTube window
  or in a separate window from a sibling package. Since v1.2 all post-entry
  steps search every accessibility window; the log's "Panel found in ..."
  line names the package and window it was found in.
- **Panel shapes vary** by account, region, and app version. The confirmation
  wording ("Ad blocked. You shouldn't see it when you're signed in.") is
  matched on "Ad blocked"; if Google rewords it, the confirm step retries
  the Block tap once via the other method, then logs the attempt
  UNCONFIRMED and counts it as a failure — and the confirm-wait label dump
  shows the wording the panel actually used. The
  post-Block dialog ("Stop seeing this ad?" — Cancel / Continue) is matched
  on its Continue button plus Cancel / "stop seeing" in the same window.
- **The panel surface ignores synthetic clicks.** It is a web-style view:
  `ACTION_CLICK` on its rows is a silent no-op (proven by v1.2's log),
  while a dispatched gesture tap lands like a finger. If a future YouTube
  build changes the surface again, the confirm-wait dump plus the
  per-tap method lines are what the next fix gets aimed with.
- **Not every ad is blockable.** Some ads (e.g. certain reservation/CTV-style
  ads) don't offer Block in My Ad Center at all. The app will fail that one
  gracefully and log it.
- The service polls roughly every 0.7 s while YouTube is in front. Battery
  impact should be small, but it is a polling design, chosen so behaviour is
  identical no matter which accessibility events a given YouTube build emits.

## Building

Standard Gradle project (Gradle 8.10.2, AGP 8.7.3, Java 17, no third-party
dependencies — framework widgets only):

```
gradle wrapper --gradle-version 8.10.2   # once, on a machine with network
./gradlew assembleDebug                  # -> app/build/outputs/apk/debug/
```

The APK in this folder was produced on the Muse VM with `build-manual.sh`,
which runs the same toolchain steps directly (aapt2 → javac → d8 → zipalign →
apksigner with the standard Android debug key). Reason: the VM's network
permission layer blocks all direct TCP from Java processes, so Gradle cannot
reach Maven from here. The output is a normal debug APK either way.

## Files

- `app/src/main/java/dev/dgaf/autoblocker/AdBlockService.java` — the state machine
- `app/src/main/java/dev/dgaf/autoblocker/MainActivity.java` — status, toggle, log view, Share/Copy log
- `app/src/main/java/dev/dgaf/autoblocker/LogStore.java` — the in-app log
- `app/src/main/res/xml/accessibility_service_config.xml` — service declaration
  (`canRetrieveWindowContent`, `canPerformGestures`; no package filter in XML —
  the service filters in code so a panel hosted in a sibling package isn't missed)
