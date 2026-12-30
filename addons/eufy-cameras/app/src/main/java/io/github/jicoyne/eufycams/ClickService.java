package io.github.jicoyne.eufycams;

import android.accessibilityservice.AccessibilityService;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.util.SparseArray;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * After a camera tile brings up the eufy app: covers the screen, leaves another camera's live view, waits for the
 * camera list, selects the Security tab, scrolls until the camera's name shows, clicks the card around it and uncovers
 * the live view. Idle (no polling) the rest of the time.
 *
 * <p>On a motion alert ({@link #pip}) it opens that camera on a small overlay display in the corner, over whatever is
 * on screen, and closes eufy again after {@link #PIP_MS} or at the first remote key press.
 */
public class ClickService extends AccessibilityService {
    static final String TAG = "EufyCams";
    static volatile ClickService running;

    private static final long TIMEOUT_MS = 30_000, POLL_MS = 500;
    private static final int MAX_SCROLLS = 10;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private String target;
    private long deadline;
    private boolean tabSelected;
    private int scrolls;
    private boolean scrollBack;
    private String lastSeen = "";
    private final Runnable step = this::step;
    /** After a camera opens: until when to look for eufy's feature-tour tips, which dim the video. */
    private long tipUntil;
    private static final String TIP_ID = OpenCamera.EUFY + ":id/tv_description";
    private static final String LIVE_VIEW = "com.anker.pdp.video.activity.MediaLiveActivity";
    private static final String VIDEO_ID = OpenCamera.EUFY + ":id/zoom_layout";
    /** After a live view opens: until when to hide eufy's buttons (they come back when the stream starts). */
    private long hideUntil;
    private final Runnable hideControls = this::hideControls;
    /** Zoom steps for OK in a full-screen live view: Android's magnifier, as eufy's own zoom needs a double tap. */
    private static final float[] ZOOMS = {2f, 4f};
    private boolean okHeld;
    private final Runnable zoomWatch = this::zoomWatch;
    private Rect screen = new Rect(0, 0, 1920, 1080);
    /** How soon after an eufy event to look again, while finding a camera. */
    private static final long EVENT_STEP_MS = 150;
    private long nextStepAt = Long.MAX_VALUE;
    private View cover;
    private static final String MAIN = "com.oceanwing.battery.feature_main.mega_main.CamMainActivity";
    private static final String SPLASH = "com.oceanwing.battery.feature_main.mega_splash.SplashActivity";
    private static final String TITLE_ID = OpenCamera.EUFY + ":id/tv_title";
    /** The eufy activity last shown, to tell its camera list and live view from its other screens. */
    private String eufyActivity = "";
    private boolean restarted;
    private long backAt;

    private static final long PIP_MS = 60_000;
    /**
     * The corner window is an Android overlay display: a small system window over everything (HDMI inputs too) showing
     * a second screen, which eufy is started on. The system puts overlay #1 top-left and #2 bottom-right (and a TV can't
     * drag them: accessibility gestures need a touchscreen), so #1 is a minimum-size stub. The system draws them on a
     * solid black background at 80% opacity, so the stub can't be made see-through; it is covered by a live-camera dot.
     * {@link Backing} puts black under #2 so the video looks solid.
     */
    private static final String OVERLAY_SETTING = "overlay_display_devices";
    private static final String OVERLAY_SPEC = "100x100/240,own_content_only;1280x720/240,own_content_only";
    private static final String OVERLAY_NAME = "Overlay #2";
    /** Where the system draws the stub overlay #1 (100x100 at half scale). */
    private static final Rect STUB_AREA = new Rect(0, 0, 50, 50);
    private View stub;
    private static final int PIP_NONE = 0, PIP_LOADING = 1, PIP_SHOWING = 2, PIP_CLOSING = 3;
    private int pipPhase = PIP_NONE;
    // The Apple TV remote's Mute reaches the TV over CEC, not as a key: three mute changes in a row close the corner window.
    private static final String MUTE_CHANGED = "android.media.STREAM_MUTE_CHANGED_ACTION";
    private static final long MUTE_GAP_MS = 1000;
    private int mutes;
    private long lastMuteAt;
    private boolean mutedBefore;
    private final BroadcastReceiver muteReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) != AudioManager.STREAM_MUSIC) return;
            boolean muted = intent.getBooleanExtra("android.media.EXTRA_STREAM_VOLUME_MUTED", false);
            onMuteChanged(muted);
        }
    };
    private String pipCamera;
    /** The alert's own intent: eufy opens the camera from it directly. */
    private PendingIntent pipIntent;
    private boolean pipRelaunched;
    private long pipWaitUntil;
    private Display overlay;
    private final Runnable pipWatch = this::pipWatch;
    private final Runnable pipTimeout = this::endPip;
    private final DisplayManager.DisplayListener displays = new DisplayManager.DisplayListener() {
        @Override
        public void onDisplayAdded(int id) {
            if (pipPhase == PIP_LOADING && overlay == null) {
                overlay = findOverlay();
                if (overlay != null) launchPip();
            }
        }

        @Override
        public void onDisplayRemoved(int id) {
        }

        @Override
        public void onDisplayChanged(int id) {
        }
    };
    /** A tile pressed while the corner window was up: the eufy launch to make once it has gone. */
    private Intent pendingLaunch;
    private Runnable closeThen;
    private int closeTries;
    /** Overlay close checks in a row that found no eufy screen (between two of its screens there is briefly none). */
    private int goneChecks;
    private final Runnable closeStep = this::closeStep;
    /** Where the system draws overlay #2 on the main screen: 1280x720 at half scale, bottom-right; set from the screen size. */
    private Rect pipArea = new Rect(1280, 720, 1920, 1080);

    @Override
    protected void onServiceConnected() {
        running = this;
        screen = getSystemService(WindowManager.class).getMaximumWindowMetrics().getBounds();
        pipArea = new Rect(screen.right - 640, screen.bottom - 360, screen.right, screen.bottom);
        // A corner window left over from before a restart: nothing would close it.
        if (findOverlay() != null) setOverlay(false);
        registerReceiver(muteReceiver, new IntentFilter(MUTE_CHANGED));
    }

    private void onMuteChanged(boolean muted) {
        if (pipPhase != PIP_LOADING && pipPhase != PIP_SHOWING) {
            mutes = 0;
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (mutes == 0 || now - lastMuteAt > MUTE_GAP_MS) {
            mutes = 0;
            mutedBefore = !muted;
        }
        mutes++;
        lastMuteAt = now;
        Log.d(TAG, "mute " + muted + " count " + mutes);
        if (mutes < 3) return;
        mutes = 0;
        Log.i(TAG, "triple mute closes corner window");
        AudioManager audio = getSystemService(AudioManager.class);
        if (audio.isStreamMute(AudioManager.STREAM_MUSIC) != mutedBefore) {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                    mutedBefore ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
        }
        endPip();
    }

    @Override
    public void onDestroy() {
        running = null;
        try {
            unregisterReceiver(muteReceiver);
        } catch (IllegalArgumentException ignored) {
        }
        handler.removeCallbacksAndMessages(null);
        unzoom();
        hideCover();
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        String cls = String.valueOf(event.getClassName());
        if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && cls.endsWith("Activity")) {
            eufyActivity = cls;
            Log.d(TAG, "eufy shows " + cls);
            unzoom();
            refocus();
            if (LIVE_VIEW.equals(cls)) {
                hideUntil = SystemClock.uptimeMillis() + 15_000;
                handler.removeCallbacks(hideControls);
                handler.postDelayed(hideControls, 1000);
            }
        }
        if (cover == null || pipPhase == PIP_CLOSING) return;
        if (target == null && event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && LIVE_VIEW.contentEquals(String.valueOf(event.getClassName()))) {
            // Give the live view a moment to draw before uncovering it.
            handler.postDelayed(pipPhase == PIP_LOADING ? this::pipLive : this::hideCover, 400);
        } else if (target != null && nextStepAt - SystemClock.uptimeMillis() > EVENT_STEP_MS) {
            again(EVENT_STEP_MS);
        }
    }

    @Override
    public void onInterrupt() {
    }

    /** While the corner window is up it has the remote's focus: the first key press closes it instead of reaching eufy. */
    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        Log.d(TAG, "key " + e.getKeyCode() + " phase " + pipPhase);
        if (pipPhase == PIP_NONE) {
            int k = e.getKeyCode();
            if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_HOME) unzoom();
            return liveViewKey(e);
        }
        if (pipPhase != PIP_LOADING && pipPhase != PIP_SHOWING) return false;
        // Our own Back presses (leaving another camera's live view) go on to eufy.
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK && SystemClock.uptimeMillis() - backAt < 600) return false;
        if (e.getAction() == KeyEvent.ACTION_UP) {
            Log.i(TAG, "key closes corner window");
            endPip();
        }
        return true;
    }

    /**
     * In a full-screen live view, OK steps the zoom through {@link #ZOOMS} and back to 1x, the arrows move across the
     * zoomed picture, and a long OK shows or hides eufy's buttons (a click on the video toggles them).
     */
    private boolean liveViewKey(KeyEvent e) {
        int k = e.getKeyCode();
        boolean ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER;
        int dx = k == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : k == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
        int dy = k == KeyEvent.KEYCODE_DPAD_UP ? -1 : k == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : 0;
        if (!ok && dx == 0 && dy == 0) return false;
        AccessibilityNodeInfo video = focusedVideo();
        if (video == null) return false;
        MagnificationController m = getMagnificationController();
        float scale = m.getScale();
        if (!ok) {
            if (scale <= 1f) return false;
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                // A quarter of what is on screen per press; the system keeps the view inside the screen.
                m.setCenter(m.getCenterX() + dx * screen.width() / scale / 4,
                        m.getCenterY() + dy * screen.height() / scale / 4, true);
            }
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (e.getRepeatCount() == 1) {
                okHeld = true;
                hideUntil = 0;
                handler.removeCallbacks(hideControls);
                Log.i(TAG, "long OK toggles eufy's buttons");
                video.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
            return true;
        }
        if (okHeld) {
            okHeld = false;
            return true;
        }
        int i = 0;
        while (i < ZOOMS.length && ZOOMS[i] <= scale) i++;
        if (i == ZOOMS.length) {
            Log.i(TAG, "zoom 1x");
            unzoom();
            return true;
        }
        Log.i(TAG, "zoom " + ZOOMS[i] + "x");
        boolean centred = scale <= 1f;
        float x = centred ? screen.exactCenterX() : m.getCenterX(), y = centred ? screen.exactCenterY() : m.getCenterY();
        m.setScale(ZOOMS[i], true);
        m.setCenter(x, y, true);
        handler.removeCallbacks(zoomWatch);
        handler.postDelayed(zoomWatch, 500);
        return true;
    }

    /** The magnifier covers the whole TV screen: it goes as soon as eufy's live view is not the focused window. */
    private void zoomWatch() {
        if (getMagnificationController().getScale() <= 1f) return;
        if (pipPhase != PIP_NONE || focusedVideo() == null) unzoom();
        else handler.postDelayed(zoomWatch, 500);
    }

    private void unzoom() {
        handler.removeCallbacks(zoomWatch);
        MagnificationController m = getMagnificationController();
        if (m.getScale() > 1f) {
            Log.i(TAG, "zoom off");
            m.reset(true);
        }
    }

    /** Eufy's live-view video when that is the focused window on the TV screen, else null (so OK works elsewhere). */
    private AccessibilityNodeInfo focusedVideo() {
        if (!LIVE_VIEW.equals(eufyActivity)) return null;
        for (AccessibilityWindowInfo w : getWindows()) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || !w.isFocused()) continue;
            AccessibilityNodeInfo root = w.getRoot();
            if (root == null || !OpenCamera.EUFY.contentEquals(String.valueOf(root.getPackageName()))) return null;
            List<AccessibilityNodeInfo> video = root.findAccessibilityNodeInfosByViewId(VIDEO_ID);
            return video.isEmpty() ? null : video.get(0);
        }
        return null;
    }

    /**
     * Hides eufy's buttons over a newly opened full-screen live view, once no tour tip is up. Eufy in the corner window
     * keeps them: its window there is not one this service can search.
     */
    private void hideControls() {
        if (SystemClock.uptimeMillis() > hideUntil || pipPhase != PIP_NONE) return;
        AccessibilityNodeInfo video = focusedVideo();
        AccessibilityWindowInfo w = video == null ? null : video.getWindow();
        AccessibilityNodeInfo root = w == null ? null : w.getRoot();
        if (root != null && root.findAccessibilityNodeInfosByViewId(TIP_ID).isEmpty()) {
            AccessibilityNodeInfo record = find(root, "Record");
            if (record != null && record.isVisibleToUser()) {
                Log.i(TAG, "hiding eufy's buttons");
                video.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
        }
        handler.postDelayed(hideControls, 1000);
    }

    /** Called on the main thread by a camera tile with the intent that brings up eufy. */
    void open(String camera, int icon, Intent launch) {
        if (pipPhase != PIP_NONE) {
            // The corner window's task would take the launch, in the corner: close it first.
            endPip();
            pendingLaunch = launch;
        }
        navigate(camera);
        if (pendingLaunch == null) {
            showCover(camera, icon, null);
            startActivity(launch);
        }
    }

    private void navigate(String camera) {
        target = camera;
        tipUntil = 0;
        deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        tabSelected = false;
        scrolls = 0;
        scrollBack = false;
        lastSeen = "";
        restarted = false;
        again(POLL_MS);
    }

    private void again(long ms) {
        handler.removeCallbacks(step);
        nextStepAt = SystemClock.uptimeMillis() + ms;
        handler.postDelayed(step, ms);
    }

    private void step() {
        nextStepAt = Long.MAX_VALUE;
        if (target == null) {
            if (cover != null && SystemClock.uptimeMillis() > deadline) hideCover();
            dismissTip();
            return;
        }
        if (SystemClock.uptimeMillis() > deadline) {
            giveUp("gave up on ");
            return;
        }
        AccessibilityWindowInfo window = pipPhase == PIP_CLOSING ? null : eufyWindow();
        AccessibilityNodeInfo root = window == null ? null : window.getRoot();
        if (root == null) {
            again(POLL_MS);
            return;
        }
        if (LIVE_VIEW.equals(eufyActivity)) {
            // The tile brought back a running eufy on a live view: this camera's, or another's to leave.
            List<AccessibilityNodeInfo> titles = root.findAccessibilityNodeInfosByViewId(TITLE_ID);
            if (!titles.isEmpty() && target.contentEquals(String.valueOf(titles.get(0).getText()))) {
                Log.i(TAG, "already on " + target);
                opened();
                handler.postDelayed(pipPhase == PIP_LOADING ? this::pipLive : this::hideCover, 400);
            } else if (SystemClock.uptimeMillis() - backAt > 1500) {
                // Eufy reports the camera list late; one Back per 1.5 s keeps a second Back from closing eufy.
                Log.d(TAG, "leaving live view");
                back();
                again(800);
            } else {
                again(POLL_MS);
            }
            return;
        }
        if (!tabSelected) {
            AccessibilityNodeInfo tab = find(root, "Security");
            if (tab == null) {
                if (pipPhase == PIP_NONE && !restarted && !eufyActivity.isEmpty() && !MAIN.equals(eufyActivity) && !SPLASH.equals(eufyActivity)) {
                    // Some other eufy screen (settings, events...): start over from the camera list.
                    Log.d(TAG, "restarting eufy from " + eufyActivity);
                    restarted = true;
                    Intent launch = getPackageManager().getLaunchIntentForPackage(OpenCamera.EUFY);
                    if (launch != null) startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
                }
                again(POLL_MS);
                return;
            }
            Log.d(TAG, "security tab");
            click(root, tab, false);
            tabSelected = true;
            again(600);
            return;
        }
        AccessibilityNodeInfo name = find(root, target);
        if (name != null) {
            Log.i(TAG, "opening " + target);
            click(root, name, true);
            opened();
            return;
        }
        String seen = visibleText(root);
        boolean stuck = seen.equals(lastSeen);
        lastSeen = seen;
        if (stuck && !scrollBack) {
            // The list didn't move: it is at the end, so search upwards instead.
            scrollBack = true;
            scrolls = 0;
        }
        if (scrolls++ < MAX_SCROLLS && !(stuck && scrolls > 1)) {
            Log.d(TAG, "scroll " + scrolls + (scrollBack ? " back" : "") + " seen=" + seen);
            scroll(root);
            again(700);
        } else {
            giveUp("no camera named ");
        }
    }

    private void opened() {
        target = null;
        tipUntil = SystemClock.uptimeMillis() + 15_000;
        // The cover comes off when the live view appears, or at the latest after this.
        deadline = SystemClock.uptimeMillis() + 8_000;
        again(1500);
    }

    private void giveUp(String why) {
        String camera = target;
        Log.w(TAG, why + camera);
        target = null;
        if (pipPhase != PIP_NONE) {
            endPip();
            return;
        }
        Toast.makeText(this, getString(R.string.not_found, camera), Toast.LENGTH_LONG).show();
        hideCover();
    }

    private void back() {
        backAt = SystemClock.uptimeMillis();
        performGlobalAction(GLOBAL_ACTION_BACK);
    }

    /** Eufy's window on any display (the focused one first), or null. */
    private AccessibilityWindowInfo eufyWindow() {
        AccessibilityWindowInfo found = null;
        SparseArray<List<AccessibilityWindowInfo>> all = getWindowsOnAllDisplays();
        for (int i = 0; i < all.size(); i++) {
            for (AccessibilityWindowInfo w : all.valueAt(i)) {
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null || !OpenCamera.EUFY.contentEquals(String.valueOf(r.getPackageName()))) continue;
                if (w.isFocused()) return w;
                if (found == null) found = w;
            }
        }
        return found;
    }

    private Display findOverlay() {
        for (Display d : getSystemService(DisplayManager.class).getDisplays()) {
            if (String.valueOf(d.getName()).startsWith(OVERLAY_NAME)) return d;
        }
        return null;
    }

    private void setOverlay(boolean on) {
        try {
            Settings.Global.putString(getContentResolver(), OVERLAY_SETTING, on ? OVERLAY_SPEC : null);
        } catch (SecurityException e) {
            Log.w(TAG, "overlay display: " + e);
        }
        if (stub != null) {
            try {
                getSystemService(WindowManager.class).removeView(stub);
            } catch (RuntimeException ignored) {
            }
            stub = null;
        }
        if (on) {
            stub = addOverlay(liveDot(), STUB_AREA);
        } else {
            Backing.close();
        }

    }

    /** A motion alert: show that camera's live view in the corner for {@link #PIP_MS}. Main thread. */
    void pip(String camera, PendingIntent intent) {
        Log.i(TAG, "alert from " + camera + " (phase " + pipPhase + ")");
        if (pipPhase == PIP_LOADING || pipPhase == PIP_SHOWING) {
            if (pipPhase == PIP_SHOWING && !camera.equals(pipCamera) && intent != null) {
                pipCamera = camera;
                pipIntent = intent;
                pipPhase = PIP_LOADING;
                launchPip();
            } else if (pipPhase == PIP_SHOWING) {
                handler.removeCallbacks(pipTimeout);
                handler.postDelayed(pipTimeout, PIP_MS);
            }
            return;
        }
        if (pipPhase != PIP_NONE || target != null) return;
        AccessibilityWindowInfo w = eufyWindow();
        if (w != null && w.isFocused()) {
            Log.i(TAG, "eufy is already on screen");
            return;
        }
        unzoom();
        pipPhase = PIP_LOADING;
        pipCamera = camera;
        pipIntent = intent;
        pipRelaunched = false;
        pipWaitUntil = SystemClock.uptimeMillis() + 25_000;
        overlay = findOverlay();
        if (overlay != null) {
                launchPip();
            return;
        }
        getSystemService(DisplayManager.class).registerDisplayListener(displays, handler);
        setOverlay(true);
        handler.postDelayed(pipWatch, 3000);
    }

    private void launchPip() {
        Intent launch = OpenCamera.eufyIntent(this);
        if (launch == null || overlay == null || pipPhase != PIP_LOADING) {
            endPip();
            return;
        }
        showCover(pipCamera, 0, pipArea);
        if (!Backing.isUp()) {
            startActivity(new Intent(this, Backing.class).putExtra(Backing.AREA, pipArea)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION),
                    ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle());
        }
        // Launched "behind" so the remote keeps working the main screen (keys sent to the overlay display bypass the key filter).
        ActivityOptions options = ActivityOptions.makeTaskLaunchBehind().setLaunchDisplayId(overlay.getDisplayId());
        boolean sent = false;
        if (pipIntent != null) {
            try {
                pipIntent.send(this, 0, null, null, null, null, options.toBundle());
                sent = true;
            } catch (PendingIntent.CanceledException e) {
                Log.w(TAG, "alert intent gone: " + e);
            }
        }
        if (!sent) startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options.toBundle());
        handler.removeCallbacks(pipWatch);
        handler.postDelayed(pipWatch, 300);
        handler.removeCallbacks(pipLiveLate);
        handler.postDelayed(pipLiveLate, 8000);
        refocus();
        handler.removeCallbacks(focusGuard);
        handler.postDelayed(focusGuard, 250);
    }

    /** Accessibility doesn't see the overlay display's windows, so after a while assume the live view is up. */
    private final Runnable pipLiveLate = this::pipLive;

    /** Eufy shows up on the main screen if the launch went into an old eufy task there: close that and retry. */
    private void pipWatch() {
        if (pipPhase != PIP_LOADING) return;
        AccessibilityWindowInfo w = eufyWindow();
        if (w == null) {
            if (SystemClock.uptimeMillis() < pipWaitUntil) handler.postDelayed(pipWatch, 300);
            return;
        }
        handler.removeCallbacks(pipLiveLate);
        if (pipRelaunched) {
            endPip();
            return;
        }
        Log.d(TAG, "eufy came up on the main screen; closing it");
        pipRelaunched = true;
        showCover(pipCamera, 0, null);
        closeEufy(this::launchPip);
    }

    private void pipLive() {
        if (pipPhase != PIP_LOADING) return;
        Log.i(TAG, "corner window live: " + pipCamera);
        pipPhase = PIP_SHOWING;
        handler.removeCallbacks(pipLiveLate);
        showLabel();
        handler.removeCallbacks(pipTimeout);
        handler.postDelayed(pipTimeout, PIP_MS);
    }

    /**
     * Closes the corner window; the eufy process stays, so its next start is quick. Eufy must leave the overlay display
     * first (removing the display moves eufy to the main screen, whatever its remove-content mode): focus that display
     * and Back out of eufy there. Eufy shows its "Tap again to exit" toast on the way out.
     */
    private void endPip() {
        if (pipPhase == PIP_NONE || pipPhase == PIP_CLOSING) return;
        Log.i(TAG, "closing corner window");
        pipPhase = PIP_CLOSING;
        target = null;
        handler.removeCallbacks(pipTimeout);
        handler.removeCallbacks(pipWatch);
        handler.removeCallbacks(pipLiveLate);
        handler.removeCallbacks(step);
        showCover("", 0, pipArea);
        if (overlay == null || eufyWindow() != null) {
            removeOverlay();
            return;
        }
        takeFocus(overlay.getDisplayId());
        closeTries = 0;
        goneChecks = 0;
        handler.postDelayed(overlayBack, 400);
    }

    /**
     * Each of eufy's screen changes takes the focus to its display, and the remote would then work eufy (past the key
     * filter): while the corner window is up, keep bringing the focus back to the main screen.
     */
    private final Runnable focusGuard = new Runnable() {
        @Override
        public void run() {
            if (pipPhase != PIP_LOADING && pipPhase != PIP_SHOWING) return;
            if (!mainFocused()) {
                Log.d(TAG, "focus back to the main screen");
                takeFocus(Display.DEFAULT_DISPLAY);
            }
            handler.postDelayed(this, 250);
        }
    };

    /** Eufy just took the focus with a launch or screen change (the accessibility window list lags): take it straight back. */
    private void refocus() {
        if (pipPhase != PIP_LOADING && pipPhase != PIP_SHOWING) return;
        handler.removeCallbacks(refocusNow);
        handler.postDelayed(refocusNow, 200);
    }

    private final Runnable refocusNow = () -> {
        if (pipPhase == PIP_LOADING || pipPhase == PIP_SHOWING) takeFocus(Display.DEFAULT_DISPLAY);
    };

    private void takeFocus(int displayId) {
        try {
            startActivity(new Intent(this, TakeFocus.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle());
        } catch (RuntimeException e) {
            Log.w(TAG, "focus: " + e);
        }
    }

    /** Backs out of eufy on the overlay display until it has no activity showing; never while the main screen has the focus. */
    private final Runnable overlayBack = () -> {
        boolean shown = eufyResumed();
        Log.d(TAG, "overlay close " + closeTries + (shown ? ": eufy showing" : ": eufy gone"));
        goneChecks = shown ? 0 : goneChecks + 1;
        if (goneChecks == 1) {
            handler.postDelayed(this.overlayBack, 450);
            return;
        }
        if (!shown || closeTries++ >= 12) {
            removeOverlay();
            return;
        }
        if (overlay != null && mainFocused()) {
            Log.d(TAG, "focus to the corner window");
            // A Back now would reach Apple TV / the main screen: take the focus back to the corner window first.
            takeFocus(overlay.getDisplayId());
            handler.postDelayed(this.overlayBack, 400);
            return;
        }
        back();
        handler.postDelayed(this.overlayBack, 450);
    };

    /** Whether one of eufy's activities is resumed, from the activity events the system records. */
    private boolean eufyResumed() {
        UsageStatsManager usage = getSystemService(UsageStatsManager.class);
        long now = System.currentTimeMillis();
        UsageEvents events = usage.queryEvents(now - 30 * 60_000, now + 1000);
        Map<String, Integer> last = new HashMap<>();
        UsageEvents.Event e = new UsageEvents.Event();
        while (events.hasNextEvent()) {
            events.getNextEvent(e);
            if (!OpenCamera.EUFY.equals(e.getPackageName()) || e.getClassName() == null) continue;
            int type = e.getEventType();
            if (type == UsageEvents.Event.ACTIVITY_RESUMED || type == UsageEvents.Event.ACTIVITY_PAUSED
                    || type == UsageEvents.Event.ACTIVITY_STOPPED || type == ACTIVITY_DESTROYED) {
                last.put(e.getClassName(), type);
            }
        }
        return last.containsValue(UsageEvents.Event.ACTIVITY_RESUMED);
    }

    /** UsageEvents.Event.ACTIVITY_DESTROYED (hidden). */
    private static final int ACTIVITY_DESTROYED = 24;

    private boolean mainFocused() {
        for (AccessibilityWindowInfo w : getWindows()) {
            if (w.isFocused()) return true;
        }
        return false;
    }

    private void removeOverlay() {
        getSystemService(DisplayManager.class).unregisterDisplayListener(displays);
        setOverlay(false);
        overlay = null;
        hideCover();
        closeTries = 0;
        handler.postDelayed(leftOver, 500);
    }

    /** If eufy was still on the overlay display, removing it moved eufy to the main screen: close it there. */
    private final Runnable leftOver = () -> {
        if (eufyWindow() != null) {
            showCover("", 0, null);
            closeEufy(this::finishPip);
        } else if (closeTries++ < 6) {
            handler.postDelayed(this.leftOver, 500);
        } else {
            finishPip();
        }
    };

    private void finishPip() {
        hideCover();
        pipPhase = PIP_NONE;
        Intent launch = pendingLaunch;
        pendingLaunch = null;
        if (launch != null) {
            showCover("", 0, null);
            startActivity(launch);
        }
    }

    /**
     * Backs out of eufy until its window has gone: one Back leaves a live view, two in quick succession close the app.
     */
    private void closeEufy(Runnable then) {
        closeThen = then;
        closeTries = 0;
        handler.removeCallbacks(closeStep);
        handler.post(closeStep);
    }

    private void closeStep() {
        AccessibilityWindowInfo w = eufyWindow();
        Log.d(TAG, "close " + closeTries + ": " + (w == null ? "gone" : eufyActivity));
        if (w == null || closeTries++ >= 8) {
            eufyActivity = "";
            Runnable then = closeThen;
            closeThen = null;
            if (then != null) then.run();
            return;
        }
        back();
        if (LIVE_VIEW.equals(eufyActivity)) {
            handler.postDelayed(closeStep, 1200);
        } else {
            handler.postDelayed(this::back, 350);
            handler.postDelayed(closeStep, 1600);
        }
    }

    /** A card with the camera's tile icon over eufy while it starts and finds the camera: full screen, or over the corner window. */
    private void showCover(String camera, int icon, Rect area) {
        hideCover();
        float dp = getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(0xFF0B0B10);
        if (icon != 0) {
            ImageView image = new ImageView(this);
            image.setImageResource(icon);
            box.addView(image, new LinearLayout.LayoutParams((int) (320 * dp), (int) (180 * dp)));
        }
        TextView text = new TextView(this);
        text.setText(camera.isEmpty() ? "" : getString(area == null ? R.string.opening : R.string.motion, camera));
        text.setTextColor(0xFFFFFFFF);
        text.setTextSize(TypedValue.COMPLEX_UNIT_DIP, area == null ? 28 : 16);
        text.setGravity(Gravity.CENTER);
        text.setPadding(0, (int) (24 * dp), 0, (int) (16 * dp));
        box.addView(text);
        if (!camera.isEmpty()) box.addView(new ProgressBar(this));
        cover = addOverlay(box, area);
    }

    /**
     * The whole video shows, with eufy's own title row and buttons on it; only the system's caption at the top
     * ("Overlay #2: 1280x720, 240 dpi") is covered, by a label with the camera's name.
     */
    private void showLabel() {
        hideCover();
        TextView caption = new TextView(this);
        caption.setText((overlay == null ? OVERLAY_NAME : overlay.getName()) + ": 1280x720, 240 dpi");
        caption.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        int w = caption.getMeasuredWidth() + 40, h = caption.getMeasuredHeight() + 6;
        TextView label = new TextView(this);
        label.setText(pipCamera);
        label.setTextColor(0xFFFFFFFF);
        label.setBackgroundColor(0xFF000000);
        label.setGravity(Gravity.CENTER);
        cover = addOverlay(label, new Rect(pipArea.centerX() - w / 2, pipArea.top, pipArea.centerX() + w / 2, pipArea.top + h));
    }

    /** The stub's cover: black, with a pulsing red dot so the square reads as a live-camera light. */
    private View liveDot() {
        FrameLayout box = new FrameLayout(this);
        box.setBackgroundColor(0xFF000000);
        View dot = new View(this);
        GradientDrawable red = new GradientDrawable();
        red.setShape(GradientDrawable.OVAL);
        red.setColor(0xFFE53935);
        dot.setBackground(red);
        int size = STUB_AREA.width() * 2 / 5;
        box.addView(dot, new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
        AlphaAnimation pulse = new AlphaAnimation(1f, 0.25f);
        pulse.setDuration(900);
        pulse.setRepeatMode(Animation.REVERSE);
        pulse.setRepeatCount(Animation.INFINITE);
        dot.startAnimation(pulse);
        return box;
    }

    private View addOverlay(View view, Rect area) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                area == null ? WindowManager.LayoutParams.MATCH_PARENT : area.width(),
                area == null ? WindowManager.LayoutParams.MATCH_PARENT : area.height(),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_FULLSCREEN,
                PixelFormat.TRANSLUCENT);
        if (area != null) {
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = area.left;
            lp.y = area.top;
        }
        try {
            getSystemService(WindowManager.class).addView(view, lp);
            return view;
        } catch (RuntimeException e) {
            Log.w(TAG, "cover: " + e);
            return null;
        }
    }

    private void hideCover() {
        if (cover == null) return;
        try {
            getSystemService(WindowManager.class).removeView(cover);
        } catch (RuntimeException ignored) {
        }
        cover = null;
    }

    /** Each tour tip sits over the live view; clicking its full-screen backdrop moves to the next one or closes the tour. */
    private void dismissTip() {
        if (SystemClock.uptimeMillis() > tipUntil) return;
        for (AccessibilityWindowInfo w : getWindows()) {
            AccessibilityNodeInfo root = w.getRoot();
            List<AccessibilityNodeInfo> tips = root == null ? null : root.findAccessibilityNodeInfosByViewId(TIP_ID);
            AccessibilityNodeInfo tip = tips == null || tips.isEmpty() ? null : tips.get(0);
            for (AccessibilityNodeInfo n = tip; n != null; n = n.getParent()) {
                if (n.isClickable()) {
                    n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    break;
                }
            }
            if (tip != null) break;
        }
        // The tour has several tips and they reappear once the stream starts, so keep watching for the whole period.
        again(1000);
    }

    private static void collect(AccessibilityNodeInfo node, List<AccessibilityNodeInfo> out) {
        if (node == null) return;
        out.add(node);
        for (int i = 0; i < node.getChildCount(); i++) collect(node.getChild(i), out);
    }

    /** The node whose whole text or description is the name. Views answer a search inside eufy in one call; Compose screens don't, so walk those. */
    private static AccessibilityNodeInfo find(AccessibilityNodeInfo root, String name) {
        AccessibilityNodeInfo n = exact(root.findAccessibilityNodeInfosByText(name), name);
        if (n != null) return n;
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        collect(root, nodes);
        return exact(nodes, name);
    }

    private static AccessibilityNodeInfo exact(List<AccessibilityNodeInfo> nodes, String name) {
        for (AccessibilityNodeInfo n : nodes) {
            if (name.contentEquals(String.valueOf(n.getText())) || name.contentEquals(String.valueOf(n.getContentDescription()))) {
                return n;
            }
        }
        return null;
    }

    /**
     * Clicks the clickable node around the text: its nearest clickable ancestor (a camera card holds its name), or the
     * smallest clickable node anywhere that covers it (eufy keeps the tab labels beside their clickable views).
     */
    private void click(AccessibilityNodeInfo root, AccessibilityNodeInfo text, boolean ancestor) {
        Rect t = new Rect();
        text.getBoundsInScreen(t);
        Rect b = new Rect();
        for (AccessibilityNodeInfo n = ancestor ? text : null; n != null; n = n.getParent()) {
            if (n.isClickable()) {
                n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                return;
            }
        }
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        collect(root, nodes);
        AccessibilityNodeInfo best = null;
        long bestArea = Long.MAX_VALUE;
        for (AccessibilityNodeInfo n : nodes) {
            if (!n.isClickable()) continue;
            n.getBoundsInScreen(b);
            if (!b.contains(t.centerX(), t.centerY())) continue;
            long area = (long) b.width() * b.height();
            if (area < bestArea) {
                bestArea = area;
                best = n;
            }
        }
        if (best != null) best.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    private String visibleText(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        collect(root, nodes);
        StringBuilder sb = new StringBuilder();
        for (AccessibilityNodeInfo n : nodes) {
            if (n.getText() != null) sb.append(n.getText()).append('|');
        }
        return sb.toString();
    }

    private void scroll(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        collect(root, nodes);
        int action = scrollBack ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
        for (AccessibilityNodeInfo n : nodes) {
            if (n.isScrollable() && n.performAction(action)) return;
        }
    }
}
