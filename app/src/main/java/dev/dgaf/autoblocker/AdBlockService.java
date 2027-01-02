package dev.dgaf.autoblocker;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.content.SharedPreferences;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * Ad Killer: drives YouTube's own BLOCK flow during video ads.
 *
 * Keith's manual flow, automated. Two entry routes into the block:
 *
 *   PRIMARY (v1.1, Keith's tablet build): ad playing -> tap the ad's corner
 *   "More options" (three dots) -> the surface that opens is My Ad Center
 *   itself -> tap the "Block" row.
 *
 *   FALLBACK (v1.0): ad playing -> tap the ad info / "Why this ad?" control
 *   -> My Ad Center panel opens -> tap "Block".
 *
 * After the Block tap there may be a confirmation dialog ("...stop seeing
 * this ad..." with CANCEL / CONTINUE) — CONTINUE is tapped, never Cancel.
 * Then: wait for "Ad blocked." -> tap the X (Close) -> video resumes.
 *
 * v1.2 fixes, from Keith's second test (v1.1 opened the panel, then stuck):
 *  - The panel may live in a DIFFERENT window, even a sibling package (GMS).
 *    All WAIT_* states now search across getWindows(), not just the active
 *    window, and never require the panel's window to be YouTube's.
 *  - Panel items are full-width ROWS: the "Block" text node itself is not
 *    clickable, its row is. Taps match text on ANY node, then click the
 *    nearest clickable ANCESTOR; failing that, gesture-tap the text node's
 *    bounds centre (well inside the wide row band). The method that landed
 *    is written to the log.
 *
 * v1.3 fixes, from Keith's first v1.2 log (00:56–00:58, ads re-served every
 * ~28 s): entry and the panel were perfect, the Block row's node click
 * landed — and then NOTHING. No Continue dialog, no "Ad blocked" banner,
 * ever; the app closed the panel on faith and logged the block as fact.
 * The panel is a web-style surface: a real finger highlights the row, but
 * the programmatic ACTION_CLICK is a silent no-op there. So:
 *  - Panel items (Block row, Continue button) are tapped GESTURE-FIRST —
 *    a real dispatched tap at the bounds centre, which is what a finger
 *    does — with the node/ancestor click chain as fallback only when the
 *    gesture cannot be dispatched.
 *  - Confirmation is HONEST now. A block counts as confirmed only when
 *    the Continue dialog was continued or the "Ad blocked" banner was
 *    seen. If neither appears within the wait, the Block tap is retried
 *    ONCE via the other method; if it is still unconfirmed, the log says
 *    UNCONFIRMED in plain words, the panel is closed, and the attempt
 *    counts as a failure for backoff. The panel window's labels are
 *    dumped once during the confirmation wait so the next log shows
 *    exactly what was on screen in those seconds.
 *
 * v1.4 (Keith's call, after the "Liver Health" card ad, 2026-12-31):
 * some ad formats never render the three dots or any ad-info entry —
 * the direct-response card species shows only its advertiser banner
 * and a Skip button, so the Block flow has no door. Keith: "if it
 * never sees the dots it'll just hit the skip button." So: while an
 * ad is showing and NO entry path exists, a grace clock runs; once
 * SKIP_FALLBACK_DELAY_MS has passed with still no entry, the Skip
 * control (exact labels "Skip" / "Skip ad" / "Skip ads" only, and
 * only when enabled) is tapped gesture-first. The log says SKIPPED
 * (fallback) in plain words — a skip is never written up as a block,
 * and it does not count as a failure: the ad ended, the machine
 * worked. Block stays the primary weapon wherever a door exists.
 *
 * v1.5 fixes, from Keith's full-day burn test of v1.4 (2026-12-31:
 * 38 confirmed blocks, 9 skip fallbacks, ZERO unconfirmed):
 *  - The skip fallback fired 6–10 s after detection — long enough that
 *    Keith caught himself tapping Skip by hand, forgetting the app
 *    would do it. SKIP_FALLBACK_DELAY_MS is now 3 s.
 *  - The panel-load race: the panel shell ("My Ad Center" title and
 *    Close, nothing else) renders before its rows do, and a scan that
 *    arrives during the shell counts a failure. At 11:29 three
 *    straight shell-only scans burned all three tries on one ad and
 *    forced the 60 s backoff. A shell-only panel now gets the long
 *    SHELL_PANEL_TIMEOUT_MS wait with rescans, and the panel labels
 *    kept for the log refresh every poll, so a failure report shows
 *    the panel's final state rather than its first empty shell.
 *  - The device-settings panel ("Google shows ads based on settings
 *    for this device") has NO Block row by design — Report only. v1.4
 *    retried it three times and backed off, treating a no-door ad as
 *    a failure. It is now recognized on sight: the panel is closed,
 *    the attempt ends as neither a block nor a failure, both entry
 *    paths are suppressed for that ad, and the skip fallback — its
 *    grace clock already served — owns the ad from there.
 *
 * v1.6 fixes, from Keith's first v1.5 test (2026-12-31 evening: 4
 * confirmed blocks, the shell fix landing twice — then the install-
 * card species broke it a different way):
 *  - The CinePush / CineShot card ads open My Ad Center as an overlay
 *    INSIDE the page window. As the card expands, the window list
 *    flickers, one poll sees neither a YouTube window nor the panel,
 *    and the old code abandoned the attempt on the spot ("Reset to
 *    idle: left YouTube") — leaving the card hanging open on Keith's
 *    screen. The gone-condition must now persist for GONE_GRACE_MS of
 *    polls before an attempt is abandoned.
 *  - When the tracked panel IS the whole page window, the v1.5 shell
 *    test (which reads the entire tree) is poisoned by furniture
 *    elsewhere on the page, so the long wait never engaged and the
 *    attempt failed at the ordinary deadline. The long row wait now
 *    applies to ANY title-bearing panel window still missing its
 *    Block row, shell or page.
 *  - A panel wait that truly times out now taps Close on the way out.
 *    A failed attempt no longer leaves a panel hanging open.
 *
 * v1.7 changes, both from Keith's 2027-01-01 field notes and logs
 * (authorized 2027-01-02):
 *  - Skip during the long panel wait. The banked player-dots case
 *    (2026-12-31, 21:07): entry through the PLAYER's own dots makes
 *    the tracked "panel" the player window itself, no Block row ever
 *    materializes in that tree, and the attempt rode the full 12 s
 *    wait out to a failure — while the ad turned skippable during
 *    the wait and the retry through the card dots killed it
 *    instantly. It recurred 2027-01-01 (11:33: a 59-second ad, "Skip
 *    ad" visible from 0:13, panel never grew a row, attempt failed
 *    without taking it). Now, during the LONG row wait only — never
 *    the ordinary wait — a Skip control appearing in any window is
 *    taken instead: logged as a fallback skip in its own words,
 *    never as a block, and the attempt ends cleanly (panel closed on
 *    the way out) rather than as a failure.
 *  - The two-row sheet. In fullscreen, an ad's dots open a small
 *    sheet first — exactly two rows, "My Ad Center" and "Dismiss"
 *    (a "Drag handle" label may ride along). Dismiss is a dead end:
 *    the ad just keeps playing. My Ad Center is the only working
 *    door: it drops the player out of fullscreen and the real panel
 *    opens. Through 2027-01-01 Keith tapped My Ad Center by hand
 *    every time (four times in the post-clear log alone); the
 *    23:56 drag-handle variant got through only incidentally, via a
 *    Block-row-position tap. The sheet is now recognized on sight —
 *    My Ad Center + Dismiss, no Block row, none of the full panel's
 *    furniture — and its My Ad Center row is tapped deliberately,
 *    then the normal panel wait continues. Dismiss is NEVER tapped.
 *    Re-enlarging the player after a block stays rejected (Keith's
 *    call, 2027-01-01): the app never recorded the prior state, and
 *    a tool that changes the screen to a state the user didn't
 *    choose has stopped working for the user.
 *
 * Safety rules baked in:
 *  - New attempts start ONLY inside com.google.android.youtube.
 *  - The three-dot "More options" tap happens ONLY while an ad is detected
 *    on screen.
 *  - In the menu, the ONLY items ever tapped are Block / Block ad /
 *    Stop seeing this ad / Why this ad / My Ad Center style items. Nothing
 *    else in a menu is ever tapped; if none of those are present the menu
 *    is dismissed with Back (when a menu was actually seen) and the items
 *    seen are written to the log.
 *  - In the panel, "Block" is clicked ONLY when My Ad Center panel markers
 *    are on screen. Like and Report are NEVER tapped — Block only.
 *  - In the confirmation dialog, only CONTINUE is tapped, and only when the
 *    dialog markers (Cancel and/or "stop seeing" wording) are present in
 *    the same window. Cancel is never tapped.
 *  - Never clicks Install / Download / Shop / Learn more style nodes.
 *  - Any step that can't find its target within a few seconds backs off to
 *    idle instead of thrashing, and the miss is written to the in-app log.
 */
public class AdBlockService extends AccessibilityService {

    static final String YOUTUBE_PKG = "com.google.android.youtube";
    static final String PREFS = "adkiller";
    static final String PREF_ENABLED = "enabled";

    private enum State { IDLE, WAIT_MENU, WAIT_PANEL, WAIT_CONFIRM, WAIT_CLOSE, COOLDOWN }

    private static final long POLL_MS = 700;
    private static final long MENU_TIMEOUT_MS = 4000;
    private static final long PANEL_TIMEOUT_MS = 4500;
    private static final long CONFIRM_TIMEOUT_MS = 4500;
    private static final long CLOSE_TIMEOUT_MS = 3500;
    private static final long PANEL_GONE_GRACE_MS = 1500;
    private static final long SUCCESS_COOLDOWN_MS = 20_000;
    private static final long SKIP_FALLBACK_DELAY_MS = 3_000;
    private static final long SHELL_PANEL_TIMEOUT_MS = 12_000;
    private static final long GONE_GRACE_MS = 3_000;
    private static final long NO_BLOCK_PATH_SUPPRESS_MS = 20_000;
    private static final long SKIP_COOLDOWN_MS = 8_000;
    private static final long FAIL_COOLDOWN_MS = 10_000;
    private static final long BACKOFF_MS = 60_000;
    private static final int MAX_CONSEC_FAILS = 3;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private State state = State.IDLE;
    private long stateDeadline = 0;
    private long stateEnteredAt = 0;
    private long cooldownUntil = 0;
    private int consecFails = 0;
    private long lastNoEntryLog = 0;
    private long noEntrySince = 0;
    private boolean menuItemsLogged = false;
    private boolean menuSeen = false;
    private String lastMenuItems = "";
    private boolean panelLogged = false;
    private boolean shellPanelSeen = false;
    private boolean rowWaitLogged = false;
    private boolean sheetTraversed = false;
    private long noBlockPathUntil = 0;
    private long goneSince = 0;
    private String lastPanelLabels = "";
    private String lastPanelWhere = "";
    private boolean blockTappedInPanel = false;
    private boolean dialogHandled = false;
    private int blockTapMethod = TAP_NONE;
    private boolean blockRetryDone = false;
    private boolean confirmLabelsDumped = false;
    private boolean closeConfirmed = false;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            try {
                step();
            } catch (Exception e) {
                LogStore.log(AdBlockService.this, "ERROR in state machine: " + e);
            }
            handler.postDelayed(this, POLL_MS);
        }
    };

    /** A window root plus where it came from. */
    private static class RootInfo {
        final AccessibilityNodeInfo root;
        final String pkg;
        final int windowId;
        RootInfo(AccessibilityNodeInfo root, String pkg, int windowId) {
            this.root = root;
            this.pkg = pkg;
            this.windowId = windowId;
        }
        String describe() {
            return "package '" + pkg + "' window " + windowId;
        }
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        // Belt and braces alongside the XML flag: getWindows() only returns
        // the full window list with FLAG_RETRIEVE_INTERACTIVE_WINDOWS.
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info != null) {
                info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
                setServiceInfo(info);
            }
        } catch (Exception e) {
            LogStore.log(this, "Could not set interactive-windows flag: " + e);
        }
        LogStore.log(this, "Accessibility service connected. Ad Killer armed.");
        handler.post(tick);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Events just wake the poller sooner; the state machine is poll-driven
        // so it behaves the same regardless of which package emits them (the
        // panel may be hosted outside the YouTube package).
        if (event != null) {
            handler.removeCallbacks(tick);
            handler.post(tick);
        }
    }

    @Override
    public void onInterrupt() {
        // no-op
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        handler.removeCallbacks(tick);
        LogStore.log(this, "Accessibility service disconnected.");
        return super.onUnbind(intent);
    }

    // ---------------------------------------------------------------- state machine

    private void enter(State s, long timeoutMs) {
        state = s;
        stateEnteredAt = SystemClock.uptimeMillis();
        stateDeadline = stateEnteredAt + timeoutMs;
    }

    private void beginAttempt() {
        menuItemsLogged = false;
        menuSeen = false;
        lastMenuItems = "";
        panelLogged = false;
        shellPanelSeen = false;
        rowWaitLogged = false;
        sheetTraversed = false;
        goneSince = 0;
        lastPanelLabels = "";
        lastPanelWhere = "";
        blockTappedInPanel = false;
        dialogHandled = false;
        blockTapMethod = TAP_NONE;
        blockRetryDone = false;
        confirmLabelsDumped = false;
        closeConfirmed = false;
    }

    private void step() {
        if (!masterEnabled()) {
            if (state != State.IDLE) resetToIdle("master switch off");
            return;
        }
        long now = SystemClock.uptimeMillis();

        if (state == State.COOLDOWN) {
            if (now >= cooldownUntil) state = State.IDLE;
            return;
        }

        if (state == State.IDLE) {
            // Starting an attempt stays strict: the ACTIVE window must be
            // the YouTube app itself.
            AccessibilityNodeInfo active = getRootInActiveWindow();
            if (active == null) return;
            if (!YOUTUBE_PKG.equals(pkgOf(active))) return;
            stepIdle(active, now);
            return;
        }

        // WAIT_* states: the panel (and its dialogs) may live in another
        // window or a sibling package, so search across ALL windows and
        // never require the panel's window to belong to YouTube.
        List<RootInfo> roots = windowRoots();
        RootInfo panel = findPanelRoot(roots);
        boolean youtubePresent = false;
        for (RootInfo ri : roots) {
            if (YOUTUBE_PKG.equals(ri.pkg)) { youtubePresent = true; break; }
        }
        if (!youtubePresent && panel == null) {
            // v1.6: the install-card overlays (CinePush, CineShot) make
            // the window list flicker as they expand — one poll can see
            // neither YouTube nor the panel while the attempt is very
            // much alive. The gone-condition has to PERSIST for
            // GONE_GRACE_MS before it may abandon an attempt.
            if (goneSince == 0) goneSince = now;
            if (now - goneSince >= GONE_GRACE_MS) {
                resetToIdle("left YouTube (no YouTube window and no panel "
                        + "in any window for 3s)");
            }
            return;
        }
        goneSince = 0;

        switch (state) {
            case WAIT_MENU:
                stepWaitMenu(roots, panel, now);
                break;
            case WAIT_PANEL:
                stepWaitPanel(roots, panel, now);
                break;
            case WAIT_CONFIRM:
                stepWaitConfirm(roots, panel, now);
                break;
            case WAIT_CLOSE:
                stepWaitClose(roots, panel, now);
                break;
            default:
                break;
        }
    }

    private void stepIdle(AccessibilityNodeInfo root, long now) {
        if (!adShowing(root)) {
            noEntrySince = 0;
            return;
        }

        // PRIMARY entry (v1.1): the ad's corner "More options" (three dots).
        // Only ever tapped while an ad is detected on screen.
        AccessibilityNodeInfo more = findMoreOptions(root);
        if (more != null && now >= noBlockPathUntil) {
            Rect r = new Rect();
            more.getBoundsInScreen(r);
            LogStore.log(this, "Ad detected. Entry path: MENU — tapping 'More options' at "
                    + r.centerX() + "," + r.centerY() + ".");
            noEntrySince = 0;
            beginAttempt();
            if (tapNode(more, "'More options'")) {
                enter(State.WAIT_MENU, MENU_TIMEOUT_MS);
                return;
            }
            LogStore.log(this, "'More options' found but tap failed; trying direct entry.");
        }

        // FALLBACK entry (v1.0): a direct "Why this ad?" / ad-info control.
        AccessibilityNodeInfo entry = findAdInfoEntry(root);
        if (entry != null && now >= noBlockPathUntil) {
            LogStore.log(this, "Ad detected. Entry path: DIRECT — opening My Ad Center via '"
                    + labelOf(entry) + "'.");
            noEntrySince = 0;
            beginAttempt();
            if (tapNode(entry, "ad info")) {
                enter(State.WAIT_PANEL, PANEL_TIMEOUT_MS);
            } else {
                fail("ad-info control found but tap failed");
            }
            return;
        }

        // No entry path on this ad. Run the v1.4 grace clock: the dots,
        // when an ad has them, show up early — give them time to appear
        // before settling for the consolation prize.
        if (more == null || now < noBlockPathUntil) {
            if (noEntrySince == 0) noEntrySince = now;
            if (now - noEntrySince >= SKIP_FALLBACK_DELAY_MS) {
                AccessibilityNodeInfo skip = findSkipButton(root);
                if (skip != null) {
                    int m = tapPanelItem(skip, "Skip (fallback)", true);
                    if (m != TAP_NONE) {
                        LogStore.log(this, "SKIPPED (fallback): no three dots and no "
                                + "ad-info entry on this ad — no Block path exists. "
                                + "Tapped '" + labelOf(skip) + "' (via "
                                + tapMethodName(m) + "). Not a block; the ad ended "
                                + "without filing one.");
                        consecFails = 0;
                        noEntrySince = 0;
                        state = State.COOLDOWN;
                        cooldownUntil = now + SKIP_COOLDOWN_MS;
                        return;
                    }
                    LogStore.log(this, "Skip (fallback): control found but the tap "
                            + "could not be dispatched; will retry after another "
                            + "grace period.");
                    noEntrySince = now;
                }
            }
        }

        if (more == null && now - lastNoEntryLog > 30_000) {
            lastNoEntryLog = now;
            LogStore.log(this, "Ad detected but no 'More options' control and no "
                    + "'Why this ad' / ad-info control found. "
                    + "Clickable nodes on screen: " + clickableSummary(root, 18));
        }
    }

    private void stepWaitMenu(List<RootInfo> roots, RootInfo panel, long now) {
        // Confirmation may appear without any further panel.
        if (anyTextOrDescContains(roots, "Ad blocked")) {
            LogStore.log(this, "Confirmed: 'Ad blocked.'");
            enterClose(true);
            return;
        }

        // On Keith's build the three dots open My Ad Center DIRECTLY — the
        // "menu" IS the panel. Don't wait for a separate menu layer: hand
        // off to the panel step, which taps its Block row.
        if (panel != null) {
            LogStore.log(this, "Menu opened straight into My Ad Center ("
                    + panel.describe() + "); continuing via panel.");
            enter(State.WAIT_PANEL, PANEL_TIMEOUT_MS);
            return;
        }

        // Classic in-window menu handling, on the YouTube window's root.
        AccessibilityNodeInfo menuRoot = youtubeRoot(roots);
        if (menuRoot == null) menuRoot = getRootInActiveWindow();
        if (menuRoot != null) {
            if (!menuItemsLogged) {
                String items = clickableSummary(menuRoot, 24);
                if (!items.equals("(none labelled)")) {
                    lastMenuItems = items;
                    menuItemsLogged = true;
                    LogStore.log(this, "Menu opened (entry path: menu). Clickable items: " + items);
                }
            }
            if (menuVocabularyPresent(menuRoot)) menuSeen = true;

            // Block directly in the menu beats routing through the panel.
            AccessibilityNodeInfo block = findMenuBlockItem(menuRoot);
            if (block != null) {
                if (tapNode(block, "menu Block")) {
                    LogStore.log(this, "Tapped '" + labelOf(block) + "' in the menu.");
                    enter(State.WAIT_CONFIRM, CONFIRM_TIMEOUT_MS);
                } else {
                    fail("menu Block item found but tap failed");
                }
                return;
            }

            // Otherwise route through My Ad Center.
            AccessibilityNodeInfo why = findMenuWhyItem(menuRoot);
            if (why != null) {
                if (tapNode(why, "menu Why this ad")) {
                    LogStore.log(this, "Tapped '" + labelOf(why)
                            + "' in the menu; waiting for panel.");
                    enter(State.WAIT_PANEL, PANEL_TIMEOUT_MS);
                } else {
                    fail("menu 'Why this ad' item found but tap failed");
                }
                return;
            }
        }

        if (now > stateDeadline) {
            if (menuSeen) {
                performGlobalAction(GLOBAL_ACTION_BACK);
                LogStore.log(this, "Dismissed menu with Back.");
            }
            fail("menu opened but no Block / Why this ad item found. Menu items seen: "
                    + (lastMenuItems.isEmpty()
                            ? (menuRoot == null ? "(no root)" : clickableSummary(menuRoot, 24))
                            : lastMenuItems));
        }
    }

    private void stepWaitPanel(List<RootInfo> roots, RootInfo panel, long now) {
        if (panel == null) {
            // Legacy acceptance: older panel shapes carry "Why you're seeing
            // this ad" / "About this advertiser" instead of the title. If
            // such a window also holds a Block row, treat it as the panel.
            for (RootInfo ri : roots) {
                if ((findTextOrDescContains(ri.root, "Why you're seeing this ad") != null
                        || findTextOrDescContains(ri.root, "About this advertiser") != null)
                        && findBlockInRoot(ri.root) != null) {
                    panel = ri;
                    LogStore.log(this, "Panel accepted via legacy markers in "
                            + ri.describe() + ".");
                    break;
                }
            }
        }

        if (panel != null) {
            String labels = labelsOf(panel.root);
            if (!panelLogged) {
                panelLogged = true;
                lastPanelWhere = panel.describe();
                lastPanelLabels = labels;
                LogStore.log(this, "Panel found in " + lastPanelWhere
                        + ". Panel labels: " + lastPanelLabels);
            } else {
                // Refresh every poll: a failure report should show the
                // panel's final state, not its first empty shell (v1.5).
                lastPanelWhere = panel.describe();
                lastPanelLabels = labels;
            }
            if (!sheetTraversed && isTwoRowSheet(panel.root)) {
                // v1.7: the fullscreen two-row sheet (My Ad Center /
                // Dismiss) is a doorway, not the panel. Tap the My Ad
                // Center ROW — gesture-first, it is the same web-style
                // surface as the Block row — and let the normal panel
                // wait continue from there. Dismiss is never tapped:
                // it just lets the ad run. One landed tap per attempt;
                // if the sheet is somehow still up afterwards, the
                // ordinary wait machinery owns what happens next.
                AccessibilityNodeInfo row =
                        findTextOrDescExact(panel.root, "My Ad Center");
                if (row != null) {
                    int m = tapPanelItem(row, "My Ad Center row (sheet)", true);
                    if (m != TAP_NONE) {
                        sheetTraversed = true;
                        LogStore.log(this, "Two-row sheet (My Ad Center / "
                                + "Dismiss): tapped the 'My Ad Center' row "
                                + "(via " + tapMethodName(m) + ") to open "
                                + "the panel — Dismiss is a dead end and "
                                + "is never tapped. Continuing to wait for "
                                + "the Block row.");
                    } else {
                        LogStore.log(this, "Two-row sheet (My Ad Center / "
                                + "Dismiss): the 'My Ad Center' row was "
                                + "found but no tap could be dispatched; "
                                + "will retry on the next poll.");
                    }
                    return;
                }
            }
            AccessibilityNodeInfo block = findBlockInRoot(panel.root);
            if (block == null && isDeviceSettingsPanel(panel.root)) {
                // v1.5: this panel has no Block row BY DESIGN (Report
                // only). Recognize it on sight instead of retrying it
                // into the backoff.
                handleNoBlockPathPanel(panel, now);
                return;
            }
            if (block == null && !shellPanelSeen && isShellOnlyPanel(panel.root)) {
                shellPanelSeen = true;
                LogStore.log(this, "Panel shell is up (title and Close only) "
                        + "— rows still loading. Waiting for the rows "
                        + "instead of failing the attempt.");
            }
            if (block != null) {
                // GESTURE-FIRST (v1.3): the panel is a web-style surface
                // where ACTION_CLICK on the row is a silent no-op — v1.2's
                // log proved the node click landed and nothing followed.
                // A dispatched gesture is what Keith's finger does.
                int m = tapPanelItem(block, "Block row", true);
                if (m != TAP_NONE) {
                    blockTappedInPanel = true;
                    blockTapMethod = m;
                    LogStore.log(this, "Tapped Block (via " + tapMethodName(m) + ").");
                    enter(State.WAIT_CONFIRM, CONFIRM_TIMEOUT_MS);
                } else {
                    fail("Block row found but all tap methods failed. Panel labels: "
                            + lastPanelLabels);
                }
                return;
            }
            // Panel is up but its Block row hasn't rendered yet; keep
            // waiting until the deadline.
        }

        if (now > stateDeadline) {
            // The long row wait. v1.5 applied it only to a true shell
            // (title + Close, nothing else in the tree) — but when the
            // panel is an overlay inside the PAGE window, the page's own
            // furniture poisons that test and the wait never engaged
            // (v1.5 log, 20:35:12). v1.6: ANY panel window that is still
            // up and still missing its Block row gets the long wait,
            // rescanning each poll, shell or page.
            boolean panelStillUp = panel != null
                    && (findTextOrDescContains(panel.root, "My Ad Center") != null
                        || findTextOrDescContains(panel.root,
                                "Why you're seeing this ad") != null);
            if (panelStillUp && findBlockInRoot(panel.root) == null
                    && now < stateEnteredAt + SHELL_PANEL_TIMEOUT_MS) {
                if (!rowWaitLogged) {
                    rowWaitLogged = true;
                    LogStore.log(this, "No Block row yet at the ordinary "
                            + "deadline — holding the long wait for the "
                            + "rows to land.");
                }
                // v1.7: during the LONG wait only, an ad that turns
                // skippable is skipped rather than ridden out to a
                // failure (the player-dots case: the tracked "panel"
                // is the player window and no row is ever coming).
                // Counted as a fallback skip, never as a block, and
                // not as a failure — the ad ended, the machine worked.
                AccessibilityNodeInfo skip = findSkipInRoots(roots);
                if (skip != null) {
                    int m = tapPanelItem(skip, "Skip (long wait)", true);
                    if (m != TAP_NONE) {
                        LogStore.log(this, "SKIPPED (fallback, taken "
                                + "during the long panel wait): no Block "
                                + "row landed, but '" + labelOf(skip)
                                + "' appeared — took the skip (via "
                                + tapMethodName(m) + ") instead of riding "
                                + "the wait out to a failure. Not a block; "
                                + "the ad ended without filing one.");
                        AccessibilityNodeInfo close =
                                findCloseButton(panel.root);
                        if (close != null && tapNode(close, "Close")) {
                            LogStore.log(this, "Closed the panel on the "
                                    + "way out.");
                        }
                        consecFails = 0;
                        state = State.COOLDOWN;
                        cooldownUntil = now + SKIP_COOLDOWN_MS;
                    } else {
                        LogStore.log(this, "Skip (long wait): control "
                                + "found but the tap could not be "
                                + "dispatched; the long wait continues.");
                    }
                }
                return;
            }
            if (panelLogged) {
                // v1.6: never leave a panel hanging open on a failed
                // attempt — close it on the way out.
                if (panel != null) {
                    AccessibilityNodeInfo close = findCloseButton(panel.root);
                    if (close != null && tapNode(close, "Close")) {
                        LogStore.log(this, "Closed the panel on the way out.");
                    }
                }
                fail("panel opened but no Block row found. Panel (" + lastPanelWhere
                        + ") labels: " + lastPanelLabels);
            } else {
                fail("panel never opened (no My Ad Center found in any window)");
            }
        }
    }

    /** The two-row sheet (v1.7): in fullscreen, an ad's entry opens a
     *  small sheet first — the rows "My Ad Center" and "Dismiss", with
     *  an optional "Drag handle" — instead of the panel itself. Pinned
     *  by what it LACKS as much as what it holds: no Block row and none
     *  of the full panel's furniture (Report, About this advertiser,
     *  Customize), so a full panel or a bare shell can never be
     *  mistaken for it. Dismiss is evidence, never a tap target. */
    private boolean isTwoRowSheet(AccessibilityNodeInfo root) {
        if (findTextOrDescContains(root, "My Ad Center") == null) return false;
        if (findTextOrDescExact(root, "Dismiss") == null) return false;
        if (findBlockInRoot(root) != null) return false;
        if (findTextOrDescExact(root, "Report") != null) return false;
        if (findTextOrDescContains(root, "About this advertiser") != null) return false;
        if (findTextOrDescContains(root, "Customize") != null) return false;
        return true;
    }

    /** The panel SHELL: the "My Ad Center" title and Close are up but
     *  nothing else has rendered — no Block row, and none of the panel's
     *  other furniture (Report, About this advertiser, Customize) either.
     *  Rows that are merely slow land here; a panel that HAS rendered
     *  without a Block row does not. */
    private boolean isShellOnlyPanel(AccessibilityNodeInfo root) {
        if (findTextOrDescContains(root, "My Ad Center") == null) return false;
        if (findBlockInRoot(root) != null) return false;
        if (findTextOrDescExact(root, "Report") != null) return false;
        if (findTextOrDescContains(root, "About this advertiser") != null) return false;
        if (findTextOrDescContains(root, "Customize") != null) return false;
        return true;
    }

    /** The device-settings panel: "Google shows ads based on settings
     *  for this device." Its panel carries Report and no Block row, by
     *  design — there is no door to knock on. */
    private boolean isDeviceSettingsPanel(AccessibilityNodeInfo root) {
        return findTextOrDescContains(root, "based on settings for this device") != null;
    }

    /** A no-Block-path panel is neither a block nor a failure. Close it,
     *  suppress both entry paths for this ad (so the same door is not
     *  re-opened on the next poll), and hand the ad to the skip fallback
     *  with its grace clock already served. The failure counter is left
     *  exactly as it stood. */
    private void handleNoBlockPathPanel(RootInfo panel, long now) {
        LogStore.log(this, "No-Block-path panel: 'Google shows ads based on "
                + "settings for this device' — this ad's panel has no Block "
                + "row by design (Report only). Not a failure and not a "
                + "block. Closing the panel; the skip fallback owns this ad.");
        AccessibilityNodeInfo close = findCloseButton(panel.root);
        if (close != null) tapNode(close, "Close");
        noBlockPathUntil = now + NO_BLOCK_PATH_SUPPRESS_MS;
        noEntrySince = now - SKIP_FALLBACK_DELAY_MS;
        state = State.COOLDOWN;
        cooldownUntil = now + 1500;
    }

    private void stepWaitConfirm(List<RootInfo> roots, RootInfo panel, long now) {
        // Once during the confirmation wait, dump exactly what the panel
        // window holds — so the next log shows what was on screen in these
        // seconds, not just that nothing matched.
        if (!confirmLabelsDumped && panel != null) {
            confirmLabelsDumped = true;
            LogStore.log(this, "Confirm wait: panel (" + panel.describe()
                    + ") labels: " + labelsOf(panel.root));
        }

        // (a) The post-Block confirmation dialog comes FIRST: "...stop
        // seeing this ad..." with CANCEL / CONTINUE. Tap CONTINUE — never
        // Cancel — and only when the dialog markers share its window.
        // Gesture-first, like the Block row: same web-style surface.
        AccessibilityNodeInfo cont = findContinueDialog(roots);
        if (cont != null && !dialogHandled) {
            int m = tapPanelItem(cont, "Continue", true);
            if (m != TAP_NONE) {
                dialogHandled = true;
                LogStore.log(this, "Block → Continue dialog → tapped Continue (via "
                        + tapMethodName(m) + ").");
                enter(State.WAIT_CONFIRM, CONFIRM_TIMEOUT_MS);
            } else {
                fail("Continue button found but all tap methods failed");
            }
            return;
        }

        // (b) The banner is proof the block took effect.
        if (anyTextOrDescContains(roots, "Ad blocked")) {
            LogStore.log(this, dialogHandled
                    ? "Block → Continue dialog → confirmed: 'Ad blocked.'"
                    : "Ad blocked — confirmed (banner seen).");
            enterClose(true);
            return;
        }

        // The Block tap (e.g. from the classic menu) opened My Ad Center
        // instead of confirming outright. Hand off to the panel step —
        // unless we already tapped Block inside the panel itself.
        if (!blockTappedInPanel && !dialogHandled
                && panel != null && findBlockInRoot(panel.root) != null) {
            LogStore.log(this, "Block led to My Ad Center panel; continuing via panel.");
            enter(State.WAIT_PANEL, PANEL_TIMEOUT_MS);
            return;
        }

        // The Continue dialog was continued: per the honest-confirmation
        // rule that IS a confirmation. If the panel has since closed there
        // is nothing left to do; if the wait expires with the panel still
        // up, close it as a confirmed block.
        if (dialogHandled) {
            if (panel == null && now - stateEnteredAt > PANEL_GONE_GRACE_MS) {
                LogStore.log(this, "Ad blocked — confirmed (Continue dialog; panel closed).");
                succeed(now);
            } else if (now > stateDeadline) {
                LogStore.log(this, "Ad blocked — confirmed (Continue dialog).");
                enterClose(true);
            }
            return;
        }

        // The panel vanished with neither the dialog nor the banner:
        // nothing left to retry against. Say so plainly — UNCONFIRMED —
        // and count the attempt as a failure.
        if (panel == null && now - stateEnteredAt > PANEL_GONE_GRACE_MS) {
            LogStore.log(this, "UNCONFIRMED: panel closed after the Block tap with no "
                    + "Continue dialog and no 'Ad blocked' banner.");
            fail("block unconfirmed — panel closed without confirmation");
            return;
        }

        if (now > stateDeadline) {
            // (c) Neither the dialog nor the banner appeared within the
            // wait: retry the Block tap ONCE, via the OTHER method.
            if (blockTappedInPanel && !blockRetryDone && panel != null) {
                AccessibilityNodeInfo block = findBlockInRoot(panel.root);
                if (block != null) {
                    blockRetryDone = true;
                    boolean gestureFirst = blockTapMethod != TAP_GESTURE;
                    LogStore.log(this, "No Continue dialog and no 'Ad blocked' banner "
                            + "after the first Block tap (via "
                            + tapMethodName(blockTapMethod)
                            + "); retrying Block via the other method.");
                    int m = tapPanelItem(block, "Block row (retry)", gestureFirst);
                    if (m != TAP_NONE) {
                        blockTapMethod = m;
                        LogStore.log(this, "Tapped Block (retry, via "
                                + tapMethodName(m) + ").");
                        enter(State.WAIT_CONFIRM, CONFIRM_TIMEOUT_MS);
                        return;
                    }
                    LogStore.log(this, "Block retry tap could not be dispatched either.");
                }
            }
            // Still nothing. Honest outcome: UNCONFIRMED — never written
            // up as a block. Close the panel if it is still up, and count
            // the attempt as a failure for backoff.
            LogStore.log(this, "UNCONFIRMED: no Continue dialog and no 'Ad blocked' "
                    + "banner after the Block tap" + (blockRetryDone ? " and its retry" : "")
                    + ".");
            if (panel != null) {
                enterClose(false);
            } else {
                fail("block unconfirmed — no dialog, no banner");
            }
        }
    }

    /** Enter WAIT_CLOSE carrying the attempt's honest outcome: confirmed
     *  (dialog continued or banner seen) or unconfirmed. */
    private void enterClose(boolean confirmed) {
        closeConfirmed = confirmed;
        enter(State.WAIT_CLOSE, CLOSE_TIMEOUT_MS);
    }

    private void stepWaitClose(List<RootInfo> roots, RootInfo panel, long now) {
        AccessibilityNodeInfo close = null;
        if (panel != null) close = findCloseButton(panel.root);
        if (close == null) {
            for (RootInfo ri : roots) {
                close = findCloseButton(ri.root);
                if (close != null) break;
            }
        }
        if (close != null) {
            if (tapNode(close, "Close")) {
                finishClose(now, "Close tapped");
            } else if (now > stateDeadline) {
                finishClose(now, "Close tap failed; assuming panel dismissed");
            }
        } else if (panel == null) {
            finishClose(now, "panel already gone");
        } else if (now > stateDeadline) {
            finishClose(now, "no Close button found; assuming panel dismissed");
        }
    }

    /** The close step never upgrades the outcome: a confirmed block closes
     *  as a success; an unconfirmed one closes as a failure, in plain
     *  words — "Ad blocked" is only ever written when it was confirmed. */
    private void finishClose(long now, String how) {
        if (closeConfirmed) {
            LogStore.log(this, "Closed panel (" + how + "). Ad blocked — confirmed; "
                    + "video should resume.");
            succeed(now);
        } else {
            LogStore.log(this, "Closed panel (" + how + "). Block UNCONFIRMED — "
                    + "not counted as a block.");
            fail("block unconfirmed — closed panel without Continue dialog "
                    + "or 'Ad blocked' banner");
        }
    }

    private void succeed(long now) {
        consecFails = 0;
        state = State.COOLDOWN;
        cooldownUntil = now + SUCCESS_COOLDOWN_MS;
    }

    private void fail(String why) {
        consecFails++;
        LogStore.log(this, "FAILED: " + why + " (consecutive fails: " + consecFails + ")");
        long now = SystemClock.uptimeMillis();
        state = State.COOLDOWN;
        cooldownUntil = now + (consecFails >= MAX_CONSEC_FAILS ? BACKOFF_MS : FAIL_COOLDOWN_MS);
        if (consecFails >= MAX_CONSEC_FAILS) {
            LogStore.log(this, "Backing off for 60s after repeated failures.");
            consecFails = 0;
        }
    }

    private void resetToIdle(String why) {
        LogStore.log(this, "Reset to idle: " + why);
        goneSince = 0;
        state = State.IDLE;
    }

    private boolean masterEnabled() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        return p.getBoolean(PREF_ENABLED, true);
    }

    // ---------------------------------------------------------------- windows

    private static String pkgOf(AccessibilityNodeInfo n) {
        CharSequence p = n == null ? null : n.getPackageName();
        return p == null ? "" : p.toString();
    }

    /** Roots of ALL accessibility windows (the panel may be hosted outside
     *  the YouTube window/package). Falls back to the active window's root
     *  if the window list is unavailable. */
    private List<RootInfo> windowRoots() {
        List<RootInfo> out = new ArrayList<>();
        try {
            List<AccessibilityWindowInfo> wins = getWindows();
            if (wins != null) {
                for (AccessibilityWindowInfo w : wins) {
                    AccessibilityNodeInfo r = null;
                    try {
                        r = w.getRoot();
                    } catch (Exception ignored) {
                        // window vanished mid-scan; skip it
                    }
                    if (r != null) out.add(new RootInfo(r, pkgOf(r), w.getId()));
                }
            }
        } catch (Exception e) {
            LogStore.log(this, "getWindows() failed: " + e);
        }
        if (out.isEmpty()) {
            AccessibilityNodeInfo active = getRootInActiveWindow();
            if (active != null) out.add(new RootInfo(active, pkgOf(active), -1));
        }
        return out;
    }

    private AccessibilityNodeInfo youtubeRoot(List<RootInfo> roots) {
        for (RootInfo ri : roots) {
            if (YOUTUBE_PKG.equals(ri.pkg)) return ri.root;
        }
        return null;
    }

    /** The My Ad Center panel window, wherever it is hosted. Panel-present =
     *  the "My Ad Center" title, or the panel vocabulary (Like / Block /
     *  Report) together in one window. */
    private RootInfo findPanelRoot(List<RootInfo> roots) {
        for (RootInfo ri : roots) {
            if (panelPresentIn(ri.root)) return ri;
        }
        return null;
    }

    private boolean panelPresentIn(AccessibilityNodeInfo root) {
        if (findTextOrDescContains(root, "My Ad Center") != null) return true;
        return findTextOrDescExact(root, "Like") != null
                && findTextOrDescExact(root, "Block") != null
                && findTextOrDescExact(root, "Report") != null;
    }

    private boolean anyTextOrDescContains(List<RootInfo> roots, String needle) {
        for (RootInfo ri : roots) {
            if (findTextOrDescContains(ri.root, needle) != null) return true;
        }
        return false;
    }

    /** The post-Block confirmation dialog's Continue button. Only returned
     *  when the SAME window also shows Cancel and/or "stop seeing" wording —
     *  so a stray "Continue" elsewhere is never tapped. Cancel itself is
     *  never a tap target. */
    private AccessibilityNodeInfo findContinueDialog(List<RootInfo> roots) {
        for (RootInfo ri : roots) {
            AccessibilityNodeInfo cont = findTextOrDescExact(ri.root, "Continue");
            if (cont == null || looksDangerous(cont)) continue;
            boolean hasCancel = findTextOrDescExact(ri.root, "Cancel") != null;
            boolean hasStopSeeing = findTextOrDescContains(ri.root, "stop seeing") != null;
            if (hasCancel || hasStopSeeing) return cont;
        }
        return null;
    }

    // ---------------------------------------------------------------- detection

    private boolean adShowing(AccessibilityNodeInfo root) {
        if (findTextOrDescContains(root, "Skip ad") != null) return true;
        if (findDescContains(root, "Why this ad") != null) return true;
        if (findTextOrDescContains(root, "Visit advertiser") != null) return true;
        if (findTextOrDescContains(root, "Sponsored") != null) return true;
        // In-feed / player ad badge plus a countdown like "0:12" is too fuzzy to
        // trust on its own; the signals above cover instream video ads,
        // which is what this app targets.
        return false;
    }

    /**
     * The ad's corner "More options" (three dots) control. Matched on
     * contentDescription / text "More options"; when several exist, the
     * topmost (then rightmost) wins — the ad's controls sit in the player's
     * top corner per Keith's screen. Only called while an ad is detected.
     */
    private AccessibilityNodeInfo findMoreOptions(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo best = null;
        Rect bestRect = null;
        for (AccessibilityNodeInfo n : allNodes(root)) {
            if (!n.isVisibleToUser()) continue;
            String d = descOf(n).toLowerCase(Locale.US);
            String t = textOf(n).toLowerCase(Locale.US);
            if (!d.contains("more options") && !t.contains("more options")) continue;
            if (looksDangerous(n)) continue;
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.isEmpty()) continue;
            if (best == null
                    || r.top < bestRect.top
                    || (r.top == bestRect.top && r.right > bestRect.right)) {
                best = n;
                bestRect = r;
            }
        }
        return best;
    }

    /** The Skip control for the v1.4 fallback. Exact labels only —
     *  "Skip", "Skip ad", "Skip ads" — so countdown text ("Skip in 5…",
     *  "You can skip ad in…") and unrelated "Skip intro"-style labels
     *  never match, and the node must be visible AND enabled (the
     *  countdown state renders disabled where it renders at all).
     *  Commerce guard applies as everywhere else. */
    private AccessibilityNodeInfo findSkipButton(AccessibilityNodeInfo root) {
        String[] labels = {"Skip", "Skip ad", "Skip ads"};
        for (String label : labels) {
            for (AccessibilityNodeInfo n : allNodes(root)) {
                if (!n.isVisibleToUser() || !n.isEnabled()) continue;
                if (!label.equalsIgnoreCase(textOf(n))
                        && !label.equalsIgnoreCase(descOf(n))) continue;
                if (looksDangerous(n)) continue;
                return n;
            }
        }
        return null;
    }

    /** The Skip control, searched across ALL windows (v1.7's
     *  long-wait skip): the player window holding the Skip control is
     *  not necessarily the window tracked as the panel — in the
     *  player-dots case the two are the same window, in the card case
     *  they are not. Same exact-label, visible-and-enabled test as the
     *  idle fallback. */
    private AccessibilityNodeInfo findSkipInRoots(List<RootInfo> roots) {
        for (RootInfo ri : roots) {
            AccessibilityNodeInfo skip = findSkipButton(ri.root);
            if (skip != null) return skip;
        }
        return null;
    }

    private AccessibilityNodeInfo findAdInfoEntry(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo n;
        n = findDescContains(root, "Why this ad");
        if (n != null) return n;
        n = findTextOrDescContains(root, "Why this ad?");
        if (n != null) return n;
        n = findDescContains(root, "About this ad");
        if (n != null) return n;
        n = findDescContains(root, "Ad info");
        if (n != null) return n;
        return null;
    }

    /** Block-style items allowed inside the three-dot menu. Exact labels only,
     *  and the commerce guard still applies. */
    private AccessibilityNodeInfo findMenuBlockItem(AccessibilityNodeInfo root) {
        String[] labels = {"Block", "Block ad", "Stop seeing this ad"};
        for (String label : labels) {
            AccessibilityNodeInfo n = findTextExact(root, label);
            if (n != null && !looksDangerous(n)) return n;
        }
        for (String label : labels) {
            AccessibilityNodeInfo n = findDescExact(root, label);
            if (n != null && !looksDangerous(n)) return n;
        }
        return null;
    }

    /** "Why this ad" / My Ad Center routing items allowed inside the menu. */
    private AccessibilityNodeInfo findMenuWhyItem(AccessibilityNodeInfo root) {
        String[] needles = {"Why this ad", "Why am I seeing this ad",
                "My Ad Center", "About this ad"};
        for (String needle : needles) {
            AccessibilityNodeInfo n = findTextOrDescContains(root, needle);
            if (n != null && !looksDangerous(n)) return n;
        }
        return null;
    }

    /** Evidence that a menu (as opposed to the bare player) is on screen.
     *  Used only to decide whether a Back press is safe for dismissal —
     *  these labels are NEVER tapped from here. */
    private boolean menuVocabularyPresent(AccessibilityNodeInfo root) {
        String[] vocab = {"Report", "Share", "Save", "Not interested",
                "Copy link", "Download", "Settings", "Block", "Why this ad"};
        for (String v : vocab) {
            if (findTextOrDescContains(root, v) != null) return true;
        }
        return false;
    }

    /** The Block row inside the panel window. Matches the label on ANY node;
     *  tapPanelItem() handles the row being the real touch target. Only ever
     *  called on a window already accepted as the My Ad Center panel. */
    private AccessibilityNodeInfo findBlockInRoot(AccessibilityNodeInfo root) {
        String[] labels = {"Block", "Block ad", "Stop seeing this ad"};
        for (String label : labels) {
            AccessibilityNodeInfo n = findTextExact(root, label);
            if (n != null && !looksDangerous(n)) return n;
        }
        for (String label : labels) {
            AccessibilityNodeInfo n = findDescExact(root, label);
            if (n != null && !looksDangerous(n)) return n;
        }
        return null;
    }

    private AccessibilityNodeInfo findCloseButton(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo n = findDescExact(root, "Close");
        if (n != null) return n;
        return findTextExact(root, "Close");
    }

    /** Hard guard: never click commerce actions on the ad itself. */
    private boolean looksDangerous(AccessibilityNodeInfo n) {
        String s = (labelOf(n)).toLowerCase(Locale.US);
        return s.contains("install") || s.contains("download") || s.contains("shop")
                || s.contains("learn more") || s.contains("buy") || s.contains("sign up")
                || s.contains("subscribe now") || s.contains("get it");
    }

    // ---------------------------------------------------------------- node search

    private List<AccessibilityNodeInfo> allNodes(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> out = new ArrayList<>();
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        while (!q.isEmpty()) {
            AccessibilityNodeInfo n = q.poll();
            out.add(n);
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        return out;
    }

    private static String textOf(AccessibilityNodeInfo n) {
        CharSequence t = n.getText();
        return t == null ? "" : t.toString().trim();
    }

    private static String descOf(AccessibilityNodeInfo n) {
        CharSequence d = n.getContentDescription();
        return d == null ? "" : d.toString().trim();
    }

    private static String labelOf(AccessibilityNodeInfo n) {
        String t = textOf(n);
        return !t.isEmpty() ? t : descOf(n);
    }

    private AccessibilityNodeInfo findTextExact(AccessibilityNodeInfo root, String label) {
        for (AccessibilityNodeInfo n : allNodes(root)) {
            if (label.equalsIgnoreCase(textOf(n))) return n;
        }
        return null;
    }

    private AccessibilityNodeInfo findDescExact(AccessibilityNodeInfo root, String label) {
        for (AccessibilityNodeInfo n : allNodes(root)) {
            if (label.equalsIgnoreCase(descOf(n))) return n;
        }
        return null;
    }

    private AccessibilityNodeInfo findTextOrDescExact(AccessibilityNodeInfo root, String label) {
        for (AccessibilityNodeInfo n : allNodes(root)) {
            if (label.equalsIgnoreCase(textOf(n)) || label.equalsIgnoreCase(descOf(n))) {
                return n;
            }
        }
        return null;
    }

    private AccessibilityNodeInfo findTextOrDescContains(AccessibilityNodeInfo root, String needle) {
        String low = needle.toLowerCase(Locale.US);
        for (AccessibilityNodeInfo n : allNodes(root)) {
            if (textOf(n).toLowerCase(Locale.US).contains(low)
                    || descOf(n).toLowerCase(Locale.US).contains(low)) return n;
        }
        return null;
    }

    private AccessibilityNodeInfo findDescContains(AccessibilityNodeInfo root, String needle) {
        String low = needle.toLowerCase(Locale.US);
        for (AccessibilityNodeInfo n : allNodes(root)) {
            if (descOf(n).toLowerCase(Locale.US).contains(low)) return n;
        }
        return null;
    }

    private String clickableSummary(AccessibilityNodeInfo root, int cap) {
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (AccessibilityNodeInfo n : allNodes(root)) {
            if (n.isClickable()) {
                String label = labelOf(n);
                if (!label.isEmpty()) {
                    if (count > 0) sb.append(" | ");
                    sb.append(label);
                    if (++count >= cap) break;
                }
            }
        }
        return count == 0 ? "(none labelled)" : sb.toString();
    }

    /** Every distinct text label in a window (clickable or not) — the full
     *  contents of the panel window, for the test log. */
    private String labelsOf(AccessibilityNodeInfo root) {
        LinkedHashSet<String> labels = new LinkedHashSet<>();
        for (AccessibilityNodeInfo n : allNodes(root)) {
            String label = labelOf(n);
            if (!label.isEmpty()) {
                labels.add(label);
                if (labels.size() >= 48) break;
            }
        }
        return labels.isEmpty() ? "(no labels)" : String.join(" | ", labels);
    }

    // ---------------------------------------------------------------- tapping

    private static final int TAP_NONE = 0;
    private static final int TAP_GESTURE = 1;
    private static final int TAP_CLICK = 2;

    private static String tapMethodName(int m) {
        switch (m) {
            case TAP_GESTURE: return "gesture";
            case TAP_CLICK: return "node/ancestor click";
            default: return "none";
        }
    }

    private static String boundsOf(Rect r) {
        return r.isEmpty() ? "(empty bounds)"
                : r.left + "," + r.top + "-" + r.right + "," + r.bottom;
    }

    /** A real dispatched tap at the centre of r — what a finger does. The
     *  panel's web-style rows respond to this; they demonstrably do NOT
     *  respond to ACTION_CLICK (v1.2 log). Returns dispatchGesture's
     *  result: false means the gesture could not be dispatched at all. */
    private boolean gestureTap(Rect r, String what) {
        if (r.isEmpty()) {
            LogStore.log(this, what + ": gesture tap impossible — empty bounds.");
            return false;
        }
        Path path = new Path();
        path.moveTo(r.centerX(), r.centerY());
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 60))
                .build();
        boolean ok = dispatchGesture(gesture, null, null);
        LogStore.log(this, what + ": gesture tap at " + r.centerX() + "," + r.centerY()
                + " (bounds " + boundsOf(r) + ") -> " + ok);
        return ok;
    }

    /** The ACTION_CLICK chain: the node itself if clickable, then its
     *  nearest clickable ANCESTOR (panel rows are the touch target, the
     *  label node rides on them). True if a click action was performed. */
    private boolean clickChain(AccessibilityNodeInfo node, String what, String bounds) {
        if (node.isClickable()
                && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            LogStore.log(this, what + ": tapped via node click (bounds " + bounds + ").");
            return true;
        }
        AccessibilityNodeInfo ancestor = node.getParent();
        for (int depth = 1; ancestor != null && depth <= 8; depth++) {
            if (ancestor.isClickable()
                    && ancestor.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                LogStore.log(this, what + ": tapped via ancestor click at depth " + depth
                        + " (label bounds " + bounds + ").");
                return true;
            }
            ancestor = ancestor.getParent();
        }
        return false;
    }

    /**
     * Tap a target whose LABEL node may not be the touch target (entry
     * controls, menu items, the Close X). Order: node click -> nearest
     * clickable ancestor -> gesture tap at the label's bounds centre.
     * The method that landed, and the bounds used, are written to the log.
     */
    private boolean tapNode(AccessibilityNodeInfo node, String what) {
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (clickChain(node, what, boundsOf(r))) return true;
        if (gestureTap(r, what)) return true;
        LogStore.log(this, what + ": tap failed — click chain and gesture both failed.");
        return false;
    }

    /**
     * Tap a PANEL item (the Block row, the Continue button). These live on
     * a web-style surface: Keith's finger highlights the row, but the
     * programmatic ACTION_CLICK is a silent no-op there — v1.2's log shows
     * the node click landing and no dialog or banner ever following. So
     * when gestureFirst is set, a real GESTURE tap at the bounds centre
     * goes first, and the click chain is only the fallback for a gesture
     * that cannot be dispatched; with gestureFirst clear the order flips
     * (that is how the confirmation retry goes "via the other method").
     * Returns TAP_GESTURE / TAP_CLICK / TAP_NONE, each logged.
     */
    private int tapPanelItem(AccessibilityNodeInfo node, String what, boolean gestureFirst) {
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (gestureFirst) {
            if (gestureTap(r, what)) return TAP_GESTURE;
            LogStore.log(this, what + ": gesture could not be dispatched; "
                    + "falling back to the click chain.");
            if (clickChain(node, what, boundsOf(r))) return TAP_CLICK;
        } else {
            if (clickChain(node, what, boundsOf(r))) return TAP_CLICK;
            LogStore.log(this, what + ": click chain landed nothing; "
                    + "falling back to gesture.");
            if (gestureTap(r, what)) return TAP_GESTURE;
        }
        LogStore.log(this, what + ": all tap methods failed.");
        return TAP_NONE;
    }
}
