package com.techgenius.tvoslauncher;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.ActivityOptions;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;
import android.service.notification.NotificationListenerService;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** tvOS-style home screen: blurred backdrop, top shelf title, rounded app tile grid. */
public class MainActivity extends Activity {

    static final int COLS = 6;
    static final String SETTINGS_KEY = "special:settings";
    static final String PRESENT_KEY = "special:present";
    static final String INPUTS_KEY = "special:inputs";
    static final String FOLDER_KEY = "special:folder";
    static final String PREF_ORDER = "order";
    static final String PREF_HIDDEN = "hidden";
    static final String PREF_OTHER = "other_apps";
    static final String TV_SETTINGS = "com.android.tv.settings";

    /** Packages placed first (in this order) until the user rearranges the grid. */
    static final List<String> DEFAULT_ORDER = Arrays.asList(
            "com.netflix.ninja",
            "com.amazon.amazonvideo.livingroom",
            "org.smarttube.stable",
            "in.startv.hotstar",
            "com.apple.atve.androidtv.appletv",
            "com.spotify.tv.android",
            "com.mitv.tvhome.mitvplus",
            "com.google.android.youtube.tv",
            "org.videolan.vlc",
            "io.github.jqssun.airplay");

    static final PathInterpolator EASE = new PathInterpolator(0.2f, 0f, 0f, 1f);
    /** tvOS focused icon is ~1.2x its resting size (303x183 vs 248x148 px in Apple's reference). */
    static final float FOCUS_SCALE = 1.2f;
    /** Focus lift with a slight spring, like tvOS. */
    static final android.view.animation.OvershootInterpolator LIFT =
            new android.view.animation.OvershootInterpolator(1.3f);

    static class AppEntry {
        String key, pkg, label, defaultLabel;
        Drawable banner, icon;
        Intent launch;
        int color;
        boolean system;
    }

    static SharedPreferences customNamePrefs(Context c) {
        return c.getSharedPreferences("app_custom_names", Context.MODE_PRIVATE);
    }

    public static String getCustomAppName(Context c, String key, String pkg, String fallback) {
        SharedPreferences sp = customNamePrefs(c);
        if (key != null && !key.isEmpty()) {
            String byKey = sp.getString("key:" + key, null);
            if (byKey != null && !byKey.trim().isEmpty()) return byKey.trim();
        }
        if (pkg != null && !pkg.isEmpty()) {
            String byPkg = sp.getString("pkg:" + pkg, null);
            if (byPkg != null && !byPkg.trim().isEmpty()) return byPkg.trim();
        }
        return fallback;
    }

    public static boolean hasCustomAppName(Context c, String key, String pkg) {
        SharedPreferences sp = customNamePrefs(c);
        if (key != null && !key.isEmpty() && sp.contains("key:" + key)) return true;
        return pkg != null && !pkg.isEmpty() && sp.contains("pkg:" + pkg);
    }

    public static void setCustomAppName(Context c, String key, String pkg, String customName) {
        SharedPreferences.Editor ed = customNamePrefs(c).edit();
        String trimmed = customName == null ? "" : customName.trim();
        if (trimmed.isEmpty()) {
            if (key != null && !key.isEmpty()) ed.remove("key:" + key);
            if (pkg != null && !pkg.isEmpty()) ed.remove("pkg:" + pkg);
        } else {
            if (key != null && !key.isEmpty()) ed.putString("key:" + key, trimmed);
            if (pkg != null && !pkg.isEmpty() && !pkg.equals(c.getPackageName())) {
                ed.putString("pkg:" + pkg, trimmed);
            }
        }
        ed.apply();
    }

    /** Scroll position is driven by focus changes, not by ScrollView's own key handling. */
    static class ShelfScrollView extends ScrollView {
        ShelfScrollView(Context c) { super(c); }
        @Override protected int computeScrollDeltaToGetChildRectOnScreen(Rect r) { return 0; }
        @Override public boolean executeKeyEvent(KeyEvent e) { return false; }
    }

    SharedPreferences prefs;
    final Map<String, AppEntry> all = new LinkedHashMap<>();
    /** Visible home apps, in user order. */
    final List<AppEntry> apps = new ArrayList<>();
    /** Apps moved to "Other Apps" (not on first dock row / main grid, reachable from Other Apps button). */
    final List<AppEntry> otherApps = new ArrayList<>();
    /** Other apps including any dock overflow when the dock is enlarged (> 100%). */
    final List<AppEntry> effectiveOtherApps = new ArrayList<>();
    int currentDockCols = COLS;
    boolean lastClassicCompactDock = false;
    /** Apps the user hid; reachable through Launcher Settings > Apps > Hidden apps. */
    final List<AppEntry> hiddenApps = new ArrayList<>();
    /** What the grid currently shows: home apps (+ folder tile) or the folder's contents. */
    final List<AppEntry> shown = new ArrayList<>();
    final List<View> tiles = new ArrayList<>();
    volatile boolean appsReady;
    final Handler handler = new Handler(Looper.getMainLooper());

    FrameLayout root;
    ImageView wallView;
    /** Top shelf carousel: two crossfading backdrops + info panel. */
    ImageView heroBack, heroFront;
    View heroScrim, shade;
    FrameLayout shelfView;
    LinearLayout heroInfo, heroDots;
    ImageView heroLogo;
    TextView heroTitle, heroMeta, heroOverview, heroRemove;
    GradientDrawable heroRemoveBg;
    boolean removeSelected;
    /** tvOS-style capsule button: glass when idle, solid white with dark text when focused. */
    LinearLayout heroButton;
    TextView heroBtnText;
    ImageView heroBtnIcon;
    ImageView heroProvider;
    GradientDrawable heroBtnBg;
    List<Suggestions.Item> heroItems = new ArrayList<>();
    int heroIndex;
    boolean heroShown;          // carousel currently forms the background
    int heroVersion = -1;       // Suggestions.version() the items were loaded for
    String wallStyle;
    /** What Liquid Glass samples: a blurred copy of the wallpaper or of the carousel artwork. */
    Bitmap wallBlur, heroBlur, glassBg;
    final LiquidGlass.Backdrop glassSource = () -> glassBg;
    View dockRow;
    boolean returningFromSettings;
    final java.util.concurrent.ExecutorService io = Ui.newIdlePool(1, 20L, "home-io");
    final Runnable heroAdvance = () -> {
        if (this.search != null) scheduleAdvance();  // nothing to see under search; keep the slot
        else heroStep(1, false);
    };
    ShelfScrollView scroll;
    LinearLayout content;
    LinearLayout clockBox;
    LinearLayout titleBox;
    View chevron;
    TextView shelfTitle, shelfHint;
    float unit = 2f;
    int screenW, screenH, tileW, tileH, gap, side, shelfH, labelH, radius, dockPadV, dockInset, dockOuter;
    int focusedIndex = 0;
    int moveIndex = -1;
    boolean folderMode;
    boolean bootLockActive;
    public boolean resumed;
    private boolean currentIntentTrusted;
    /** Package of the last app the launcher opened; read and cleared on the next resume. */
    String lastLaunchedPkg;
    ObjectAnimator wiggle;
    AppEntry shelfEntry;
    BroadcastReceiver pkgReceiver;

    /** Full-screen card that zooms out of a tile when an app is launched. */
    View launchOverlay;
    View launchTile;
    public static MainActivity activeInstance;
    SceneHome sceneHome;
    String activeLang;
    String activeLook;

    final Runnable shelfUpdate = () -> {
        if (focusedIndex >= 0 && focusedIndex < shown.size()) {
            updateShelf(shown.get(focusedIndex));
            if (!folderMode && prefs != null) {
                prefs.edit().putInt("last_classic_idx", focusedIndex).apply();
            }
        }
    };
    final Runnable reloadRun = () -> reload(currentKey());

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(I18n.wrap(base));
    }

    private static final long PLAUSIBLE_SYSTEM_TIME_MS = 1_735_689_600_000L;
    private static boolean clockWarningShown;
    static volatile Boolean sLowRam1Gb;

    static boolean isLowRam1Gb(Context c) {
        if (sLowRam1Gb != null) return sLowRam1Gb;
        boolean low = false;
        try {
            if (c != null) {
                android.app.ActivityManager am =
                        (android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                    am.getMemoryInfo(mi);
                    low = mi.totalMem > 0 && mi.totalMem <= 1_100_000_000L;
                }
            }
        } catch (Throwable ignored) {
        }
        sLowRam1Gb = low;
        return low;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        MainActivity prev = activeInstance;
        if (prev != null && prev != this && !prev.isFinishing()) {
            prev.finish();
        }
        activeInstance = this;
        boolean minimalMode = CrashGuard.isMinimalMode(this);
        LiquidGlass.lowRamMode = minimalMode || isLowRam1Gb(this);
        LiquidGlass.plainMode = minimalMode || CustomMedia.isWeakBox(this);
        // The wallpaper/artwork always covers the screen: skip the window's own full-screen fill
        // (this Mali-450 GPU is fill-rate bound, so every hidden full-screen layer costs frames).
        getWindow().setBackgroundDrawable(null);
        prefs = Profiles.homePrefs(this);
        boolean trustedLaunch = LaunchTrust.isInitialLaunchTrusted(this, getIntent());
        currentIntentTrusted = trustedLaunch;
        String initLang = trustedLaunch && getIntent() != null ? getIntent().getStringExtra("lang") : null;
        if (initLang != null && !initLang.isEmpty()) {
            I18n.setLang(this, initLang);
        }
        focusedIndex = Math.max(0, prefs.getInt("last_classic_idx", 0));
        activeLang = I18n.getLang(this);
        activeLook = Scenes.getLook(this);

        android.graphics.Point size = Ui.screen(this);
        screenW = size.x;
        screenH = size.y;
        unit = Ui.unit(this);
        // Apple tvOS style geometry: slightly larger app cards and rounder squircle-like corners
        // for both app icons (~16% of card width) and the frosted glass dock, with symmetrical
        // horizontal and vertical padding so focused edge cards never crowd the dock rim.
        dockOuter = dp(18);
        dockInset = dp(24);
        side = dockOuter + dockInset;
        recomputeClassicTileGeometry();
        dockPadV = dp(19);
        lastClassicCompactDock = Scenes.isClassicCompactDockEnabled(this);

        Clicks.init(this);
        appsReady = false;
        io.execute(() -> {
            AppsSnapshot snapshot;
            try {
                snapshot = collectApps();
            } catch (Throwable t) {
                snapshot = new AppsSnapshot();
            }
            final AppsSnapshot readySnapshot = snapshot;
            handler.post(() -> {
                if (isFinishing()) return;
                applyAppsSnapshot(readySnapshot);
                appsReady = true;
                applyLookMode();
                if (!Scenes.isScenesLook(this)) loadHero();
            });
        });
        if (!Scenes.isScenesLook(this)) {
            String wall = prefs.getString("wallpaper", "photo:tessellated-pavement.jpg");
            wallPrefetch = new java.util.concurrent.FutureTask<>(() -> makeWallpaper(wall));
            wallPrefetchStyle = wall;
            new Thread((Runnable) wallPrefetch, "tvos-wallpaper").start();
        }
        // After an update that changes what the top shelf holds, start from a fresh carousel.
        if (Suggestions.prefs(this).getInt("cache_format", 0) != 3) {
            Suggestions.changed(this);
            Suggestions.prefs(this).edit().putInt("cache_format", 3).apply();
        }
        buildChrome();
        boolean startupScenes = Scenes.isScenesLook(this);
        wallView.setVisibility(startupScenes ? View.GONE : View.VISIBLE);
        sceneHome.overlay.setVisibility(startupScenes ? View.VISIBLE : View.GONE);
        sceneHome.sceneView.setVisibility(startupScenes ? View.VISIBLE : View.GONE);
        scroll.setVisibility(startupScenes ? View.GONE : View.VISIBLE);
        clockBox.setVisibility(startupScenes ? View.GONE : View.VISIBLE);
        scenesSyncedOnCreate = startupScenes;
        registerPackageReceiver();
        // Presentation mode: run the admin server if enabled, and honour "Start on boot".
        com.techgenius.tvoslauncher.present.Presenter.ensureRunning(this);
        if (com.techgenius.tvoslauncher.present.Presenter.justBooted() && !PinLock.needsBootUnlock(this)) {
            handler.postDelayed(() -> com.techgenius.tvoslauncher.present.Presenter.openOnBootOnce(this), 1500);
        }
        wakeReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                AirPlayGuard.check(c, true);
                LocalAdb.scheduleKeepAliveRepair(c, 1500L);
                if (PinLock.needsBootUnlock(c)) return;
                if (!Profiles.askOnWake(c) || Profiles.list(c).size() < 2) return;
                if (resumed) {
                    showProfilePicker(true);
                } else {
                    startActivity(LaunchTrust.markInternal(new Intent(c, MainActivity.class).putExtra("pick_profile", true)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
                }
            }
        };
        registerReceiver(wakeReceiver, new IntentFilter(Intent.ACTION_SCREEN_ON));
        LocalAdb.ensureKeepAliveWatchdog(this);
        AppUpdater.cleanupUpdatesFolderOnStartup(this);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        boolean trustedIntent = LaunchTrust.isNewIntentTrusted(this, intent);
        if (trustedIntent && intent.hasExtra("dock_scale")) {
            Scenes.setDockScalePercent(this, intent.getIntExtra("dock_scale", 100));
        }
        String lang = trustedIntent ? intent.getStringExtra("lang") : null;
        if (lang != null && !lang.isEmpty()) {
            I18n.setLang(this, lang);
            activeLang = I18n.getLang(this);
            recreate();
            return;
        }
        if (PinLock.needsBootUnlock(this)) {
            if (!PinLock.isShowing() && !bootLockActive) {
                handler.post(this::enforceBootProfilePinIfNeeded);
            }
            return;
        }
        if (trustedIntent && intent.getBooleanExtra("pick_profile", false)) {
            closeMenu();
            if (launchOverlay != null) finishLaunchReturn();
            showProfilePicker(true);
            return;
        }
        // adb perf probe: --es perf weather|status|hero|dockglass|shadows hides one layer to measure its GPU cost.
        String perf = trustedIntent ? intent.getStringExtra("perf") : null;
        if (perf != null) {
            switch (perf) {
                case "weather": weatherCard.setVisibility(View.GONE); break;
                case "status": clockBox.setVisibility(View.GONE); break;
                case "hero": heroFront.setVisibility(View.GONE); heroBack.setVisibility(View.GONE); break;
                case "dockglass": if (dockRow != null) dockRow.setBackground(null); break;
                case "shadows": for (View t : tiles) t.setElevation(0); break;
                default: recreate(); break;
            }
            return;
        }
        // adb hook for screenshots: am start -n pt.oficinaos.tvlauncher/com.techgenius.tvoslauncher.MainActivity --es panel cc|inputs|weather|recents
        String panel = trustedIntent ? intent.getStringExtra("panel") : null;
        if (panel != null) {
            if (panel.equals("ambient")) {
                setIntent(intent);
                currentIntentTrusted = true;
                enterAmbientShowcase();
            } else if (panel.equals("lock")) {
                boolean ext = intent.getBooleanExtra("lock_from_external", false);
                setIntent(intent);
                currentIntentTrusted = true;
                enterLockScreen(ext);
            } else {
                openTrustedPanel(panel, intent.getStringExtra("q"));
            }
            return;
        }
        boolean wasAmbient = ambientShowcase;
        if (ambientShowcase) exitAmbientShowcase();
        if (idle) exitIdle();
        resetIdle();
        HomeDashboard.dismissActiveDialog();
        RecentAppsOverlay.dismiss();
        ControlPanelOverlay.dismiss();
        AllAppsOverlay.dismiss();
        PinLock.dismissActive();
        AdbWifi.dismissPairingOverlay();
        // Home always lands on the first app in the dock: close any overlay first
        // (Control Center, profiles, Inputs, weather forecast, menus, move mode, folder).
        if (pickerLayer != null) {
            detachNotificationsPanel();
            popoverReturn = null;
            FrameLayout l = pickerLayer;
            releaseSearch();
            pickerLayer = null;
            weatherOpen = false;
            controlCenterOpen = false;
            root.removeView(l);
            releaseOverlayTreeResources(l);
            weatherCard.setAlpha(weatherAlpha());
        }
        closeMenu();
        if (sceneHome != null && sceneHome.isSheetOpen()) sceneHome.closeSheet();
        // Home pressed while already on the home screen: jump back to the top of the home grid.
        if (moveIndex >= 0) endMove();
        if (folderMode) {
            folderMode = false;
            switcher.setAlpha(1f);
            weatherCard.setAlpha(weatherAlpha());
            launchTile = null;
            buildGrid();
            shelfEntry = null;
            scroll.scrollTo(0, 0);
            focusIndex(0);
        } else if (launchOverlay == null) {
            closeMenu();
            fromHomeNewIntent = !wasAmbient;
            goTop();
        }
    }

    /**
     * Opens one of the launcher panels. Only call this with a panel name taken from a trusted
     * intent (the app itself, the shell or root) — never with extras of unknown provenance.
     */
    private void openTrustedPanel(String panel, String query) {
        closeMenu();
        HomeDashboard.dismissActiveDialog();
        RecentAppsOverlay.dismiss();
        ControlPanelOverlay.dismiss();
        AllAppsOverlay.dismiss();
        PinLock.dismissActive();
        AdbWifi.dismissPairingOverlay();
        if (panel.equals("cc")) showControlCenter();
        else if (panel.equals("recents")) RecentAppsOverlay.showInActivity(this);
        else if (panel.equals("inputs")) ControlPanelOverlay.showInputsOverlay(this);
        else if (panel.equals("weather")) showWeather();
        else if (panel.equals("present")) com.techgenius.tvoslauncher.present.Presenter.open(this);
        else if (panel.equals("all_apps")) openAllAppsFromShortcut();
        else if (panel.equals("search")) showSearch(query);
    }

    /** A different display, resolution or density: rebuild so every size is recomputed. */
    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        android.graphics.Point size = Ui.screen(this);
        if (size.x != screenW || size.y != screenH || Ui.unit(this) != unit) recreate();
    }

    private boolean scenesSyncedOnCreate;
    private boolean wasStopped;
    private boolean fromHomeNewIntent;

    @Override
    protected void onResume() {
        super.onResume();
        if (!I18n.getLang(this).equals(activeLang) || !Scenes.getLook(this).equals(activeLook)) {
            recreate();
            return;
        }
        resumed = true;
        activeInstance = this;
        clearLaunchDim();
        boolean resumedFromBackground = wasStopped;
        wasStopped = false;
        boolean wasReturningFromSettings = returningFromSettings;
        boolean quickHomePress = !resumedFromBackground && !wasReturningFromSettings && fromHomeNewIntent;
        fromHomeNewIntent = false;
        if (quickHomePress) {
            scenesSyncedOnCreate = false;
            if (Scenes.isScenesLook(this) && sceneHome != null) {
                sceneHome.sceneView.start();
            }
            if (launchOverlay != null) finishLaunchReturn();
            resetIdle();
            handler.removeCallbacks(weatherTick);
            handler.postDelayed(weatherTick, 60_000L);
            return;
        }
        if (!Scenes.isScenesLook(this)) {
            String ws = Profiles.homePrefs(this).getString("wallpaper", "photo:tessellated-pavement.jpg");
            if (!ws.equals(wallStyle) || wallView.getDrawable() == null || wasReturningFromSettings) {
                wallStyle = ws;
                setWallpaper(ws);
            }
            syncClassicClockAndWeatherUi();
        }
        if (returningFromSettings && !folderMode && launchOverlay == null && moveIndex < 0) reload(currentKey());
        returningFromSettings = false;
        updateStatusClockFormat();
        if (avatarView != null) {
            avatarView.setImageBitmap(Profiles.avatar(this, Profiles.current(this), avatarSize));
            avatarView.setVisibility(Profiles.list(this).size() > 1 ? View.VISIBLE : View.GONE);
        }
        // Signed in to Nuvio/Stremio: refresh continue watching in the background. Signed out: no-op.
        ensureTvListingsPermission();
        MediaWatchService.ensureSessionTracking(this);
        // Back from an app the launcher opened: Nuvio/Stremio reload their row right away.
        String returnedFrom = lastLaunchedPkg;
        lastLaunchedPkg = null;
        if (sceneHome != null) sceneHome.onWatchPopupsResume(returnedFrom);
        if (Scenes.isScenesLook(this) && sceneHome != null) {
            boolean skipInitialSync = scenesSyncedOnCreate && !wasReturningFromSettings;
            scenesSyncedOnCreate = false;
            if (!skipInitialSync) {
                sceneHome.sceneView.setClassicClockOnlyMode(false);
                sceneHome.sceneView.syncSettings();
                sceneHome.sceneView.start();
                sceneHome.refreshWhoBar();
                sceneHome.refreshWeatherBtn();
                sceneHome.refreshSearchBtn();
                sceneHome.refreshMoonBtn();
                sceneHome.refreshKeepWatching();
                if (wasReturningFromSettings) {
                    sceneHome.refreshDashboard();
                } else {
                    sceneHome.refreshDashboardInPlace();
                }
                if ((wasReturningFromSettings || sceneHome.dockTiles.isEmpty()) && appsReady) {
                    sceneHome.rebuildDock();
                } else {
                    sceneHome.updateShelfAndDashboardTopMargin();
                }
                if (pickerLayer == null && menuLayer == null && !sceneHome.isSheetOpen()) {
                    sceneHome.focusDock(sceneHome.focusedDockIdx);
                }
            }
        } else {
            scenesSyncedOnCreate = false;
            loadHero();
            boolean compactNow = Scenes.isClassicCompactDockEnabled(this);
            if (wasReturningFromSettings && compactNow != lastClassicCompactDock) {
                lastClassicCompactDock = compactNow;
                buildGrid();
            }
            if (wasReturningFromSettings) refreshClassicDashboard();
            else {
                HomeDashboard.notifyMemoryCleaned();
                if (!classicDashboardCards.isEmpty()) {
                    HomeDashboard.refreshCardsInPlace(classicDashboardCards);
                }
            }
            if (pickerLayer == null && menuLayer == null && (sceneHome == null || !sceneHome.isSheetOpen())
                    && !statusFocused() && !shelfView.hasFocus()
                    && !classicDashboardCards.contains(getCurrentFocus())
                    && !classicCwCards.contains(getCurrentFocus())) {
                focusIndex(focusedIndex);
            }
        }
        if (launchOverlay != null) finishLaunchReturn();
        // Setup not finished (e.g. Home was pressed during it): pick it up again.
        if (!SetupActivity.done(this)) {
            startActivity(new Intent(this, SetupActivity.class));
            return;
        }
        handler.post(this::enforceBootProfilePinIfNeeded);
        // Screensaver & Caffeine Mode: keep screen on when Caffeine Mode is enabled or screensaver is disallowed.
        PowerService.syncCaffeine(this);
        if (PowerService.isCaffeineEnabled(this) || !getSharedPreferences("screensaver", MODE_PRIVATE).getBoolean("allow", true)) {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        updateWeather();
        refreshAvatar();
        applyTabs();
        resetIdle();
        // Opened from the app list while another launcher is the home screen: offer once to take over.
        if (SetupActivity.done(this) && !PinLock.needsBootUnlock(this) && !Perms.isDefaultHome(this) && !prefs.getBoolean("asked_default_home", false)) {
            prefs.edit().putBoolean("asked_default_home", true).apply();
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(I18n.resourceString(this, R.string.text_make_tvos_launcher_your_home_screen))
                    .setMessage(I18n.resourceString(this, R.string.text_the_home_button_on_the_remote_will_open))
                    .setPositiveButton(I18n.resourceString(this, R.string.text_make_home_screen), (d, w) -> Perms.requestDefaultHome(this))
                    .setNegativeButton(I18n.resourceString(this, R.string.text_not_now), null).show();
        }
        warnIfSystemClockLooksWrong();
        handler.removeCallbacks(weatherTick);
        handler.post(weatherTick);
        LocalAdb.ensureKeepAliveWatchdog(this);
        LocalAdb.scheduleKeepAliveRepair(this, 1000L);
        AppUpdater.checkAutoUpdateIfNeeded(this);
        if (ambientShowcase || (currentIntentTrusted && getIntent() != null && "ambient".equals(getIntent().getStringExtra("panel")))) {
            if (getIntent() != null) getIntent().removeExtra("panel");
            enterAmbientShowcase();
        } else if (currentIntentTrusted && getIntent() != null && "lock".equals(getIntent().getStringExtra("panel"))) {
            boolean ext = getIntent().getBooleanExtra("lock_from_external", false);
            getIntent().removeExtra("panel");
            getIntent().removeExtra("lock_from_external");
            enterLockScreen(ext);
        } else if (currentIntentTrusted && getIntent() != null && getIntent().getStringExtra("panel") != null) {
            // Trusted initial launch (own app, shell or root): adb screenshots and the Diag recipes
            // open panels with am start --es panel … on a fresh process, where onNewIntent never runs.
            String trustedPanel = getIntent().getStringExtra("panel");
            String trustedQuery = getIntent().getStringExtra("q");
            getIntent().removeExtra("panel");
            openTrustedPanel(trustedPanel, trustedQuery);
        }
    }

    private void ensureTvListingsPermission() {
        try {
            if (checkSelfPermission("android.permission.READ_TV_LISTINGS") == PackageManager.PERMISSION_GRANTED) {
                return;
            }
            if (LocalAdb.getAdbMode(this) == LocalAdb.ADB_MODE_PERSISTENT
                    || LocalAdb.getAdbMode(this) == LocalAdb.ADB_MODE_WIFI) {
                LocalAdb.grantVolumeLongPressPermissionIfNeeded(this, () -> {
                    if (sceneHome != null && Scenes.isScenesLook(this)) {
                        sceneHome.refreshKeepWatching();
                    } else {
                        loadHero();
                    }
                });
                return;
            }
            if (SetupActivity.done(this) && cwEnabled() && !prefs.getBoolean("asked_tv_listings_perm", false)) {
                prefs.edit().putBoolean("asked_tv_listings_perm", true).apply();
                requestPermissions(new String[]{"android.permission.READ_TV_LISTINGS"}, 901);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        if (ambientShowcase && (android.os.SystemClock.uptimeMillis() - ambientEnterTime > 1000L)) {
            exitAmbientShowcase();
        }
        if (sceneHome != null && !ambientShowcase) sceneHome.sceneView.stop();
        if (sceneHome != null) sceneHome.onWatchPopupsPause();
        handler.removeCallbacks(heroAdvance);
        handler.removeCallbacks(weatherTick);
        handler.removeCallbacks(idleRunnable);
        handler.removeCallbacks(lockIdleRunnable);
        if (idle) exitIdle();
    }

    @Override
    protected void onStop() {
        super.onStop();
        wasStopped = true;
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            if (Scenes.isScenesLook(this)) {
                if (wallView != null && wallView.getDrawable() instanceof BitmapDrawable) {
                    Bitmap wb = ((BitmapDrawable) wallView.getDrawable()).getBitmap();
                    wallView.setImageDrawable(null);
                    if (wb != null && !wb.isRecycled()) wb.recycle();
                }
            }
            if (sceneHome != null) {
                sceneHome.sceneView.releaseCache();
                sceneHome.clearTransientMemory();
            }
            HomeDashboard.clearImageCaches();
            RecentAppsOverlay.clearCaches();
            LiquidGlass.clearBakedCaches();
            SettingsActivity.clearPrewarmCache();
            CustomMedia.clearTransientCaches();
        }
        if (level >= TRIM_MEMORY_BACKGROUND && !resumed && sceneHome != null) {
            sceneHome.sceneView.releaseCache();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        detachNotificationsPanel();
        AllAppsOverlay.dismiss();
        PinLock.dismissActive();
        if (activeInstance == this) activeInstance = null;
        if (pkgReceiver != null) {
            try {
                unregisterReceiver(pkgReceiver);
            } catch (Throwable ignored) {
            }
        }
        if (netCallback != null) {
            try {
                getSystemService(android.net.ConnectivityManager.class).unregisterNetworkCallback(netCallback);
            } catch (Exception ignored) {
                // already unregistered
            }
        }
        if (wakeReceiver != null) {
            try {
                unregisterReceiver(wakeReceiver);
            } catch (Throwable ignored) {
            }
        }
        handler.removeCallbacksAndMessages(null);
        stopSway(null);
        io.shutdownNow();
        if (sceneHome != null) {
            sceneHome.sceneView.releaseCache();
            sceneHome.release();
        }
        if (wallView != null) {
            wallView.setImageDrawable(null);
        }
        if (root != null) {
            root.removeAllViews();
        }
        LiquidGlass.clearBakedCaches();
    }

    // ---------------------------------------------------------------- layout

    void buildChrome() {
        root = new FrameLayout(this);
        root.setBackground(null);

        // One ambient wallpaper for every app. It is drawn tiny and upscaled, so it is already
        // soft; a slow drift keeps it alive without a per-frame blur on this weak GPU.
        wallView = new ImageView(this);
        wallView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        wallStyle = Profiles.homePrefs(this).getString("wallpaper", "photo:tessellated-pavement.jpg");
        if (!Scenes.isScenesLook(this)) {
            setWallpaper(wallStyle);
        }
        root.addView(wallView, match());

        sceneHome = new SceneHome(this);
        root.addView(sceneHome.sceneView, match());

        heroBack = heroLayer();
        heroFront = heroLayer();
        root.addView(heroBack, match());
        root.addView(heroFront, match());

        shade = new View(this);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x14000000, 0x40000000, 0xB3000000}));
        root.addView(shade, match());
        shade.setVisibility(View.GONE);  // baked into wallpaper + artwork instead

        // Left-side scrim so the carousel's title and text stay legible over any artwork.
        heroScrim = new View(this);
        heroScrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xCC000000, 0x66000000, 0x00000000}));
        heroScrim.setAlpha(0f);
        heroScrim.setVisibility(View.GONE);
        root.addView(heroScrim, new FrameLayout.LayoutParams(screenW * 3 / 4, ViewGroup.LayoutParams.MATCH_PARENT));

        scroll = new ShelfScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipChildren(false);
        scroll.setFillViewport(true);
        scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> {
            if (y == oy) return;
            float ca = clockAlpha();
            if (launchOverlay == null && !statusFocused() && Math.abs(clockBox.getAlpha() - ca) > 0.005f) {
                clockBox.setAlpha(ca);
            }
            if (launchOverlay == null && !Scenes.isScenesLook(this) && Scenes.isClassicBigClockEnabled(this) && sceneHome != null) {
                sceneHome.sceneView.setAlpha(folderMode ? 0f : ca);
            }
            if (launchOverlay == null && !switcher.isFocused()) {
                float sa = folderMode ? 0f : ca;
                if (Math.abs(switcher.getAlpha() - sa) > 0.005f) switcher.setAlpha(sa);
            }
            if (launchOverlay == null && weatherCard != null && !weatherCard.isFocused()) {
                float wa = weatherAlpha();
                if (Math.abs(weatherCard.getAlpha() - wa) > 0.005f) weatherCard.setAlpha(wa);
            }
            int dockMaxY = shelfH + tileH + 2 * dockPadV;
            if (dockRow != null && (y < dockMaxY || oy < dockMaxY)) {
                dockRow.invalidate();
            }
        });

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        content.setPadding(0, 0, 0, dp(80));
        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, match());

        // Top shelf: header shown only inside the More Apps folder.
        FrameLayout shelf = new FrameLayout(this);
        shelf.setClipChildren(false);
        shelf.setClipToPadding(false);
        shelfView = shelf;
        buildHeroInfo(shelf);
        buildClassicShelfOverlays(shelf);
        titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.setPadding(side, 0, side, dp(26));
        shelfTitle = text(46, Ui.font(this, "display"), 1f);
        shelfTitle.setSingleLine(true);
        shelfTitle.setEllipsize(TextUtils.TruncateAt.END);
        shelfHint = text(15, Ui.font(this, "regular"), 0.6f);
        titleBox.addView(shelfTitle);
        titleBox.addView(shelfHint);
        shelf.addView(titleBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        // Wide, thin chevron above the dock, as on tvOS.
        int cw = dp(30), ch = dp(9);
        Bitmap cb = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888);
        Paint cp = new Paint(Paint.ANTI_ALIAS_FLAG);
        cp.setColor(0xCCFFFFFF);
        cp.setStyle(Paint.Style.STROKE);
        cp.setStrokeWidth(dp(2));
        cp.setStrokeCap(Paint.Cap.ROUND);
        cp.setStrokeJoin(Paint.Join.ROUND);
        android.graphics.Path cpath = new android.graphics.Path();
        float pad = dp(2);
        cpath.moveTo(pad, ch - pad);
        cpath.lineTo(cw / 2f, pad);
        cpath.lineTo(cw - pad, ch - pad);
        new Canvas(cb).drawPath(cpath, cp);
        ImageView chevronView = new ImageView(this);
        chevronView.setImageBitmap(cb);
        chevron = chevronView;
        FrameLayout.LayoutParams chp = new FrameLayout.LayoutParams(cw, ch,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        chp.bottomMargin = dp(14);
        shelf.addView(chevron, chp);
        content.addView(shelf, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, shelfH));

        // tvOS 26 status row (per Apple's Control Center reference): plain time, then a glass
        // Control Center button and the profile avatar; each turns white/lifts when focused.
        int btn = dp(34);
        clockBox = new LinearLayout(this);
        clockBox.setOrientation(LinearLayout.HORIZONTAL);
        clockBox.setGravity(Gravity.CENTER_VERTICAL);
        clockBox.setClipChildren(false);
        TextClock time = new TextClock(this);
        statusClock = time;
        Ui.textSize(time, 16);
        time.setTypeface(Ui.font(this, "medium"));
        time.setTextColor(Color.WHITE);
        time.setShadowLayer(dp(6), 0, dp(1), 0x66000000);
        updateStatusClockFormat();
        time.setAllCaps(true);
        // Internet status, left of the time: white when online, orange when there is no internet.
        netIcon = new ImageView(this);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(dp(24), dp(20));
        nlp.rightMargin = dp(8);
        // Liquid Glass capsule behind the network icon and time, matching the top-right glass buttons.
        LinearLayout timeChip = new LinearLayout(this);
        timeChip.setOrientation(LinearLayout.HORIZONTAL);
        timeChip.setGravity(Gravity.CENTER_VERTICAL);
        timeChip.setPadding(dp(12), 0, dp(14), 0);
        LiquidGlass chipGlass = new LiquidGlass(btn / 2f, 0x1F000000, glassSource, screenW, screenH, unit).adaptive();
        chipGlass.lens = dp(4);
        timeChip.setBackground(chipGlass);
        timeChipView = timeChip;
        time.setShadowLayer(dp(8), 0, dp(1), 0x99000000);
        timeChip.addView(netIcon, nlp);
        timeChip.addView(time);
        clockBox.addView(timeChip, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, btn));

        // Classic Big Clock Weather Shortcut button in top-right status row (when Big Clock is enabled on Classic look)
        classicWeatherButton = new ImageView(this);
        classicWeatherButton.setScaleType(ImageView.ScaleType.CENTER);
        classicWeatherButton.setImageBitmap(Glyphs.get("cloud", dp(19), Color.WHITE));
        LiquidGlass cwxGlass = new LiquidGlass(btn / 2f, 0x1F000000, glassSource, screenW, screenH, unit).adaptive();
        cwxGlass.lens = dp(4);
        classicWeatherButton.setBackground(cwxGlass);
        classicWeatherButton.setFocusable(true);
        classicWeatherButton.setClickable(true);
        LinearLayout.LayoutParams cwxlp = new LinearLayout.LayoutParams(btn, btn);
        cwxlp.leftMargin = dp(12);
        clockBox.addView(classicWeatherButton, cwxlp);
        GradientDrawable cwxLit = new GradientDrawable();
        cwxLit.setShape(GradientDrawable.OVAL);
        cwxLit.setColor(Color.WHITE);
        classicWeatherButton.setOnFocusChangeListener((v, has) -> {
            classicWeatherButton.setBackground(has ? cwxLit : cwxGlass);
            classicWeatherButton.setImageBitmap(Glyphs.get("cloud", dp(19), has ? 0xFF111114 : Color.WHITE));
            v.animate().scaleX(has ? 1.12f : 1f).scaleY(has ? 1.12f : 1f).setDuration(200).setInterpolator(LIFT).start();
            if (has) onClassicNonAppFocused();
        });
        classicWeatherButton.setOnClickListener(v -> showWeather());

        // Refresh: reloads every part of the carousel (recommendations, news, Continue Watching) and weather.
        refreshButton = new ImageView(this);
        refreshButton.setScaleType(ImageView.ScaleType.CENTER);
        refreshButton.setImageBitmap(Glyphs.get("refresh", dp(20), Color.WHITE));
        LiquidGlass rfGlass = new LiquidGlass(btn / 2f, 0x1F000000, glassSource, screenW, screenH, unit).adaptive();
        rfGlass.lens = dp(4);
        refreshButton.setBackground(rfGlass);
        refreshButton.setFocusable(true);
        refreshButton.setClickable(true);
        LinearLayout.LayoutParams rblp = new LinearLayout.LayoutParams(btn, btn);
        rblp.leftMargin = dp(12);
        clockBox.addView(refreshButton, rblp);
        GradientDrawable rfLit = new GradientDrawable();
        rfLit.setShape(GradientDrawable.OVAL);
        rfLit.setColor(Color.WHITE);
        refreshButton.setOnFocusChangeListener((v, has) -> {
            refreshButton.setBackground(has ? rfLit : rfGlass);
            refreshButton.setImageBitmap(Glyphs.get("refresh", dp(20), has ? 0xFF111114 : Color.WHITE));
            v.animate().scaleX(has ? 1.12f : 1f).scaleY(has ? 1.12f : 1f).setDuration(200).setInterpolator(LIFT).start();
            if (has) onClassicNonAppFocused();
        });
        refreshButton.setOnClickListener(v -> refreshAll());

        // Search, beside Control Center: apps, settings, and movies and shows on every service.
        searchButton = new ImageView(this);
        searchButton.setScaleType(ImageView.ScaleType.CENTER);
        searchButton.setImageBitmap(Glyphs.get("search", dp(20), Color.WHITE));
        LiquidGlass seGlass = new LiquidGlass(btn / 2f, 0x1F000000, glassSource, screenW, screenH, unit).adaptive();
        seGlass.lens = dp(4);
        searchButton.setBackground(seGlass);
        searchButton.setFocusable(true);
        searchButton.setClickable(true);
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(btn, btn);
        sblp.leftMargin = dp(12);
        clockBox.addView(searchButton, sblp);
        GradientDrawable seLit = new GradientDrawable();
        seLit.setShape(GradientDrawable.OVAL);
        seLit.setColor(Color.WHITE);
        searchButton.setOnFocusChangeListener((v, has) -> {
            searchButton.setBackground(has ? seLit : seGlass);
            searchButton.setImageBitmap(Glyphs.get("search", dp(20), has ? 0xFF111114 : Color.WHITE));
            v.animate().scaleX(has ? 1.12f : 1f).scaleY(has ? 1.12f : 1f).setDuration(200).setInterpolator(LIFT).start();
            if (has) onClassicNonAppFocused();
        });
        searchButton.setOnClickListener(v -> showSearch(null));
        searchButton.setVisibility(SceneHome.isSearchShortcutEnabled(this) ? View.VISIBLE : View.GONE);

        ccButton = new ImageView(this);
        ccButton.setScaleType(ImageView.ScaleType.CENTER);
        ccButton.setImageBitmap(Glyphs.get("controls", dp(20), Color.WHITE));
        LiquidGlass ccGlass = new LiquidGlass(btn / 2f, 0x1F000000, glassSource, screenW, screenH, unit).adaptive();
        ccGlass.lens = dp(4);
        ccButton.setBackground(ccGlass);
        ccButton.setFocusable(true);
        ccButton.setClickable(true);
        LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(btn, btn);
        cblp.leftMargin = dp(12);
        clockBox.addView(ccButton, cblp);
        GradientDrawable ccLit = new GradientDrawable();
        ccLit.setShape(GradientDrawable.OVAL);
        ccLit.setColor(Color.WHITE);
        ccButton.setOnFocusChangeListener((v, has) -> {
            ccButton.setBackground(has ? ccLit : ccGlass);
            ccButton.setImageBitmap(Glyphs.get("controls", dp(20), has ? 0xFF111114 : Color.WHITE));
            v.animate().scaleX(has ? 1.12f : 1f).scaleY(has ? 1.12f : 1f).setDuration(200).setInterpolator(LIFT).start();
            if (has) onClassicNonAppFocused();
        });
        ccButton.setOnClickListener(v -> showControlCenter());


        int av = btn;
        ImageView avatar = new ImageView(this);
        avatar.setImageBitmap(Profiles.avatar(this, Profiles.current(this), av));
        avatar.setFocusable(true);
        avatar.setClickable(true);
        avatar.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setOval(0, 0, v.getWidth(), v.getHeight());
            }
        });
        avatar.setClipToOutline(true);
        avatarView = avatar;
        avatarSize = av;
        avatar.setVisibility(Profiles.list(this).size() > 1 ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(av, av);
        alp.leftMargin = dp(12);
        clockBox.addView(avatar, alp);
        GradientDrawable avRing = new GradientDrawable();
        avRing.setShape(GradientDrawable.OVAL);
        avRing.setColor(Color.TRANSPARENT);
        avRing.setStroke(dp(2), Color.WHITE);
        avatar.setOnFocusChangeListener((v, has) -> {
            avatar.setForeground(has ? avRing : null);
            v.animate().withLayer().scaleX(has ? 1.14f : 1f).scaleY(has ? 1.14f : 1f)
                    .setDuration(180).setInterpolator(LIFT).start();
            if (has) onClassicNonAppFocused();
        });
        avatar.setOnClickListener(v -> showProfilePicker(false));

        // Room around the buttons for their focus growth (1.12x / 1.18x) so nothing is clipped;
        // the margins shrink by the same amount, so the row sits exactly where it did.
        int grow = dp(6);
        clockBox.setPadding(grow, grow, grow, grow);
        clockBox.setClipToPadding(false);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, btn + 2 * grow, Gravity.TOP | Gravity.END);
        clp.topMargin = dp(24) - grow;
        clp.rightMargin = dockOuter - grow;
        root.addView(clockBox, clp);
        watchNetwork();

        // Weather overview in the top-left corner, over the top shelf; OK opens the forecast.
        weatherCard = new WeatherView(this, false, unit);
        weatherGlass = new LiquidGlass(dp(WeatherView.COMPACT_H) / 2f, 0x2E000000, glassSource, screenW, screenH, unit).adaptive();
        weatherGlass.lens = dp(6);
        weatherCard.setBackground(weatherGlass);
        weatherCard.setFocusable(true);
        weatherCard.setClickable(true);
        weatherCard.setOnFocusChangeListener((v, has) -> {
            weatherGlass.setLit(has);
            if (has) {
                v.setAlpha(1f);
                onClassicNonAppFocused();
            }
            v.animate().scaleX(has ? 1.05f : 1f).scaleY(has ? 1.05f : 1f).translationZ(has ? dp(10) : 0)
                    .setDuration(200).setInterpolator(LIFT).start();
        });
        weatherCard.setPivotX(0);
        weatherCard.setPivotY(0);
        weatherCard.setOnClickListener(v -> showWeather());
        // Top left, level with the status row and inside the same 48 px edge margin.
        FrameLayout.LayoutParams wlp = new FrameLayout.LayoutParams(dp(WeatherView.COMPACT_W), dp(WeatherView.COMPACT_H),
                Gravity.TOP | Gravity.START);
        wlp.topMargin = dp(24);
        wlp.leftMargin = dockOuter;
        root.addView(weatherCard, wlp);
        root.addView(sceneHome.overlay, match());

        launchDimView = new View(this) {
            @Override public boolean hasOverlappingRendering() { return false; }
        };
        launchDimView.setBackgroundColor(0xFF000000);
        launchDimView.setAlpha(0f);
        launchDimView.setVisibility(View.GONE);
        root.addView(launchDimView, match());

        updateWeather();

        I18n.keepLtr(this, root);
        setContentView(root);
    }

    void syncClassicClockAndWeatherUi() {
        boolean scenes = Scenes.isScenesLook(this);
        if (scenes) {
            if (sceneHome != null) sceneHome.sceneView.setClassicClockOnlyMode(false);
            if (classicWeatherButton != null) classicWeatherButton.setVisibility(View.GONE);
            return;
        }
        boolean bigClock = Scenes.isClassicBigClockEnabled(this);
        if (timeChipView != null) {
            timeChipView.setVisibility(bigClock ? View.GONE : View.VISIBLE);
        }
        boolean showWxShortcut = bigClock && SceneHome.isWeatherShortcutEnabled(this) && Weather.enabled(this);
        if (classicWeatherButton != null) {
            classicWeatherButton.setVisibility(showWxShortcut ? View.VISIBLE : View.GONE);
        }
        if (searchButton != null) {
            searchButton.setVisibility(SceneHome.isSearchShortcutEnabled(this) ? View.VISIBLE : View.GONE);
        }
        if (weatherCard != null) {
            boolean showCard = !bigClock && SceneHome.isWeatherShortcutEnabled(this)
                    && Weather.enabled(this) && Weather.cached(this) != null;
            if (!showCard && weatherCard.isFocused()) focusTop();
            weatherCard.setVisibility(showCard ? View.VISIBLE : View.GONE);
        }
        if (sceneHome != null) {
            if (wallView != null && wallView.getDrawable() instanceof BitmapDrawable) {
                sceneHome.sceneView.setClassicWallpaperBitmap(((BitmapDrawable) wallView.getDrawable()).getBitmap());
            }
            sceneHome.sceneView.setClassicClockOnlyMode(bigClock);
            sceneHome.sceneView.setVisibility(bigClock ? View.VISIBLE : View.GONE);
            if (bigClock) {
                sceneHome.sceneView.syncSettings();
                sceneHome.sceneView.start();
                sceneHome.sceneView.setAlpha(folderMode ? 0f : clockAlpha());
            } else {
                sceneHome.sceneView.stop();
                sceneHome.sceneView.releaseCache();
            }
        }
    }

    void applyLookMode() {
        boolean scenes = Scenes.isScenesLook(this);
        if (sceneHome != null) {
            sceneHome.overlay.setVisibility(scenes ? View.VISIBLE : View.GONE);
            if (scenes) {
                sceneHome.sceneView.setClassicClockOnlyMode(false);
                sceneHome.sceneView.setVisibility(View.VISIBLE);
                sceneHome.sceneView.setAlpha(1f);
                sceneHome.sceneView.syncSettings();
                sceneHome.sceneView.start();
                sceneHome.refreshWhoBar();
                sceneHome.refreshMoonBtn();
                sceneHome.refreshKeepWatching();
                sceneHome.refreshDashboard();
                sceneHome.rebuildDock();
            }
        }
        if (scenes) {
            if (wallView.getDrawable() instanceof BitmapDrawable) {
                Bitmap wb = ((BitmapDrawable) wallView.getDrawable()).getBitmap();
                wallView.setImageDrawable(null);
                if (wb != null && !wb.isRecycled()) wb.recycle();
            }
            if (wallBlur != null && !wallBlur.isRecycled()) {
                wallBlur.recycle();
                wallBlur = null;
            }
            if (content != null) {
                while (content.getChildCount() > 1) {
                    View child = content.getChildAt(1);
                    content.removeViewAt(1);
                    releaseOverlayTreeResources(child);
                }
            }
            tiles.clear();
            dockRow = null;
            if (classicDashboardBox != null) {
                ViewGroup p = (ViewGroup) classicDashboardBox.getParent();
                if (p != null) p.removeView(classicDashboardBox);
                releaseOverlayTreeResources(classicDashboardBox);
                classicDashboardBox = null;
            }
            classicDashboardCards.clear();
        } else {
            if (sceneHome != null) sceneHome.clearTransientMemory();
            if (wallView.getDrawable() == null) {
                setWallpaper(wallStyle);
            }
            if (tiles.isEmpty()) {
                buildGrid();
            }
            if (classicDashboardBox == null) {
                refreshClassicDashboard();
            }
        }
        wallView.setVisibility(scenes ? View.GONE : View.VISIBLE);
        heroBack.setVisibility(View.GONE);
        heroFront.setVisibility(View.GONE);
        scroll.setVisibility(scenes ? View.GONE : View.VISIBLE);
        heroInfo.setVisibility(View.GONE);
        heroDots.setVisibility(View.GONE);
        if (switcher != null) switcher.setVisibility(View.GONE);
        clockBox.setVisibility(scenes ? View.GONE : View.VISIBLE);
        syncClassicClockAndWeatherUi();
        if (scenes && sceneHome != null) {
            sceneHome.focusDock(sceneHome.focusedDockIdx);
        } else {
            focusIndex(focusedIndex);
        }
    }

    void recomputeClassicTileGeometry() {
        boolean compact = Scenes.isClassicCompactDockEnabled(this);
        if (compact) {
            gap = dp(14);
            tileW = dp(64);
            tileH = dp(64);
            radius = dp(15);
            labelH = dp(26);
            currentDockCols = Math.min(10, Math.max(6, (screenW - 2 * side + gap) / (tileW + gap)));
            shelfH = (int) (screenH * 0.77f);
        } else {
            gap = dp(24);
            tileW = (screenW - 2 * side - (COLS - 1) * gap) / COLS;
            tileH = tileW * 3 / 5;
            labelH = dp(30);
            radius = Math.round(tileW * 0.118f);
            currentDockCols = COLS;
            shelfH = (int) (screenH * 0.72f);
        }
        View shelfChild = (content != null && content.getChildCount() > 0) ? content.getChildAt(0) : null;
        if (shelfChild != null && shelfChild.getLayoutParams() != null && shelfChild.getLayoutParams().height != shelfH) {
            shelfChild.getLayoutParams().height = shelfH;
            shelfChild.requestLayout();
        }
    }

    void buildGrid() {
        stopWiggle();
        recomputeClassicTileGeometry();
        shown.clear();
        effectiveOtherApps.clear();

        int cols = Math.max(1, currentDockCols);
        int focusGrowX = Math.round(tileW * (FOCUS_SCALE - 1f) / 2f);
        int focusGrowY = Math.round(tileH * (FOCUS_SCALE - 1f) / 2f);
        int focusedRimMargin = dp(12);
        int dockPadH = focusGrowX + focusedRimMargin;
        int dockPadVScaled = focusGrowY + focusedRimMargin;

        effectiveOtherApps.addAll(otherApps);
        if (folderMode && effectiveOtherApps.isEmpty()) {
            folderMode = false;
        }
        if (folderMode) {
            shown.addAll(effectiveOtherApps);
        } else {
            shown.addAll(apps);
            if (!effectiveOtherApps.isEmpty()) shown.add(folderEntry());
        }
        // Like tvOS, the home grid has no big title; only the folder gets a header.
        titleBox.setVisibility(folderMode ? View.VISIBLE : View.GONE);
        chevron.setVisibility(folderMode ? View.GONE : View.VISIBLE);
        shelfTitle.setText(I18n.resourceString(this, R.string.text_other_apps_bdcc9c));
        shelfHint.setText(I18n.resourceString(this, R.string.text_back_to_return_hold_ok_for_options));

        // Removing the focused card would make Android hand focus to the first card (and scroll
        // to the top); block that while rebuilding \u2014 callers focus the right card afterwards.
        content.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        while (content.getChildCount() > 1) content.removeViewAt(1);
        tiles.clear();
        LinearLayout row = null;
        int rowInnerW = cols * tileW + (cols - 1) * gap;
        for (int i = 0; i < shown.size(); i++) {
            boolean inDockRow = hasDock() && i < cols;
            boolean startNewRow = (i % cols == 0);
            if (startNewRow) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setClipChildren(false);
                row.setClipToPadding(false);
                if (i == 0 && hasDock()) {
                    // tvOS dock: the top row sits on one frosted glass panel, centered with symmetrical focus margins.
                    row.setPadding(dockPadH, dockPadVScaled, dockPadH, dockPadVScaled);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rlp.gravity = Gravity.CENTER_HORIZONTAL;
                    rlp.bottomMargin = dockGapBelow();
                    row.setBackground(dockBackground());
                    dockRow = row;
                    content.addView(row, rlp);
                } else {
                    row.setPadding(dockPadH, 0, dockPadH, 0);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            rowInnerW + 2 * dockPadH, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rlp.gravity = Gravity.CENTER_HORIZONTAL;
                    rlp.bottomMargin = gap / 2;
                    content.addView(row, rlp);
                }
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(tileW, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (!startNewRow) lp.leftMargin = gap;
            row.addView(makeCell(shown.get(i), i, inDockRow, tileW, tileH, radius, labelH), lp);
        }
        content.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
    }

    View makeCell(AppEntry a, int index, boolean inDock, int cardW, int cardH, float cardRadius, int cellLabelH) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setClipChildren(false);

        FrameLayout tile = new FrameLayout(this);
        tile.setFocusable(true);
        tile.setClickable(true);
        tile.setLongClickable(true);

        final boolean squareMode = cardW == cardH;
        final Drawable focusRing;
        final View topSheen;

        if (squareMode) {
            boolean hasCustom = CustomMedia.hasCustomAppIcon(this, a.key, a.pkg);
            boolean isSettingsTile = !hasCustom && (SETTINGS_KEY.equals(a.key) || TV_SETTINGS.equals(a.pkg));
            boolean isFolderTile = FOLDER_KEY.equals(a.key);
            boolean whiteCorners = isFolderTile;

            if (isSettingsTile || isFolderTile) {
                String assetPath = isSettingsTile ? "icons/System Settings.png" : "icons/Apps.png";
                Bitmap assetIcon = sceneHome != null
                        ? sceneHome.getSpecialDockIconBitmap(assetPath)
                        : Scenes.loadAssetBitmap(this, assetPath, 192, 192);
                if (assetIcon != null) {
                    whiteCorners = SceneHome.hasWhiteCorners(assetIcon);
                    tile.setBackground(SceneHome.createSmoothSquircleDrawable(
                            assetIcon, cardRadius, 1.0f, isSettingsTile ? 0xFF707075 : 0xFFF2F2F4));
                    tile.setClipToOutline(false);
                } else {
                    GradientDrawable bg = new GradientDrawable();
                    bg.setCornerRadius(cardRadius);
                    bg.setColor(0x1EFFFFFF);
                    bg.setStroke(Math.max(1, dp(0.8f)), 0x24FFFFFF);
                    tile.setBackground(bg);
                    tile.setOutlineProvider(roundedOutline(new float[]{cardRadius}));
                    tile.setClipToOutline(true);
                    ImageView iv = new ImageView(this);
                    iv.setScaleType(ImageView.ScaleType.CENTER);
                    iv.setImageBitmap(Glyphs.get(isSettingsTile ? "gear" : "more", dp(26), 0xEBF4F4F6));
                    tile.addView(iv, match());
                }
            } else {
                Bitmap sq = sceneHome != null
                        ? sceneHome.getSquareAppIcon(a)
                        : SceneHome.resolveSquareAppIcon(this, a);
                boolean hasAssetLogo = (sceneHome != null
                        ? sceneHome.getSquareAppLogo(a.pkg)
                        : SceneHome.loadSquareAppLogoAsset(this, a.pkg)) != null;
                int baseBg = (hasCustom || hasAssetLogo)
                        ? 0xFF141519
                        : (a.color != 0 ? a.color : 0xFF1A1C22);
                if (sq != null) {
                    whiteCorners = SceneHome.hasWhiteCorners(sq);
                    float zoom = hasCustom ? 1.0f : 1.05f;
                    tile.setBackground(SceneHome.createSmoothSquircleDrawable(sq, cardRadius, zoom, baseBg));
                    tile.setClipToOutline(false);
                } else {
                    GradientDrawable bg = new GradientDrawable();
                    bg.setCornerRadius(cardRadius);
                    bg.setColor(baseBg);
                    tile.setBackground(bg);
                    tile.setOutlineProvider(roundedOutline(new float[]{cardRadius}));
                    tile.setClipToOutline(true);
                    if (a.icon != null) {
                        ImageView iv = new ImageView(this);
                        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        iv.setImageDrawable(a.icon);
                        iv.setScaleX(1.05f);
                        iv.setScaleY(1.05f);
                        tile.addView(iv, match());
                    }
                }
            }
            tile.setElevation(0f);
            focusRing = SceneHome.createIconFocusRingDrawable(cardRadius, dp(2.2f), whiteCorners);
            topSheen = null;
        } else {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(cardRadius);
            bg.setColor(a.banner != null ? 0xFF1C1C1E : a.color);
            tile.setBackground(bg);
            tile.setOutlineProvider(roundedOutline(new float[]{cardRadius}));
            tile.setClipToOutline(true);

            ImageView iv = new ImageView(this);
            if (a.banner != null) {
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setImageDrawable(a.banner);
                tile.addView(iv, match());
            } else {
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iv.setImageDrawable(a.icon);
                int s = cardH * 55 / 100;
                tile.addView(iv, new FrameLayout.LayoutParams(s, s, Gravity.CENTER));
            }

            // tvOS focus has no outline ring: a soft top sheen on the hardware-cached tile.
            topSheen = new View(this);
            topSheen.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0x1AFFFFFF, 0x00FFFFFF}));
            topSheen.setAlpha(0f);
            tile.addView(topSheen, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, cardH / 2, Gravity.TOP));
            focusRing = null;
        }

        TextView label = text(15, Ui.font(this, "medium"), 0f);
        label.setText(a.label);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setGravity(Gravity.CENTER);

        cell.addView(tile, new LinearLayout.LayoutParams(cardW, cardH));
        if (!inDock) cell.addView(label, new LinearLayout.LayoutParams(cardW, cellLabelH));

        tile.setOnFocusChangeListener((v, has) -> {
            if (focusRing != null) {
                v.setForeground(has ? focusRing : null);
            }
            if (has) {
                cell.setTranslationZ(dp(10));
                if (moveIndex >= 0) {
                    // Rebuilt while moving: appear already lifted, or every step would "pop".
                    v.setScaleX(FOCUS_SCALE);
                    v.setScaleY(FOCUS_SCALE);
                    label.setAlpha(1f);
                    label.setTranslationY(cardH * (FOCUS_SCALE - 1f) / 2f);
                } else {
                    v.animate().scaleX(FOCUS_SCALE).scaleY(FOCUS_SCALE).setDuration(180)
                            .setInterpolator(LIFT).start();
                    label.animate().alpha(1f).translationY(cardH * (FOCUS_SCALE - 1f) / 2f).setDuration(160).start();
                }
                if (topSheen != null) topSheen.setAlpha(1f);
                onTileFocused(index);
            } else {
                cell.setTranslationZ(0);
                stopSway(v);
                v.animate().scaleX(1f).scaleY(1f).setDuration(140).setInterpolator(EASE).start();
                label.animate().alpha(0f).translationY(0).setDuration(120).start();
                if (topSheen != null) topSheen.setAlpha(0f);
            }
        });
        tile.setCameraDistance(9000 * unit);
        tile.setOnClickListener(v -> {
            if (moveIndex >= 0 || launchOverlay != null) return;
            stopSway(v);
            if (FOLDER_KEY.equals(a.key)) {
                enterFolder();
            } else if (SETTINGS_KEY.equals(a.key) || TV_SETTINGS.equals(a.pkg)) {
                if (sceneHome != null) sceneHome.showGearSheet(v);
                else launchAnimated(v, a);
            } else {
                launchAnimated(v, a);
            }
        });
        tile.setOnLongClickListener(v -> {
            if (moveIndex < 0 && !FOLDER_KEY.equals(a.key)) showOptions(index);
            return true;
        });
        tiles.add(tile);
        return cell;
    }

    /** tvOS-style ambient colour field: soft glows of indigo, teal, magenta and amber on navy. */
    java.util.concurrent.FutureTask<Bitmap> wallPrefetch;
    String wallPrefetchStyle;

    void setWallpaper(String style) {
        Bitmap wp = null;
        if (wallPrefetch != null && style.equals(wallPrefetchStyle)) {
            try {
                wp = wallPrefetch.get();
            } catch (Exception ignored) {
                // generate below
            }
        }
        wallPrefetch = null;
        if (wp == null) wp = makeWallpaper(style);
        Bitmap oldWp = wallView.getDrawable() instanceof BitmapDrawable
                ? ((BitmapDrawable) wallView.getDrawable()).getBitmap() : null;
        wallView.setImageBitmap(wp);
        if (sceneHome != null) {
            sceneHome.sceneView.setClassicWallpaperBitmap(wp);
        }
        if (oldWp != null && oldWp != wp && !oldWp.isRecycled()) oldWp.recycle();
        Bitmap oldBlur = wallBlur;
        wallBlur = Ui.glassBackdrop(wp, 192, 108);
        if (!Scenes.isScenesLook(this) && (!heroShown || heroBlur == null)) glassBg = wallBlur;
        if (oldBlur != null && oldBlur != wallBlur && !oldBlur.isRecycled()) oldBlur.recycle();
        invalidateGlass();
    }

    void invalidateGlass() {
        if (dockRow != null) dockRow.invalidate();
        if (clockBox != null) clockBox.invalidate();
        if (timeChipView != null) timeChipView.invalidate();
        if (classicWeatherButton != null) classicWeatherButton.invalidate();
        if (refreshButton != null) refreshButton.invalidate();
        if (searchButton != null) searchButton.invalidate();
        if (ccButton != null) ccButton.invalidate();
        if (weatherCard != null) weatherCard.invalidate();
        for (View c : classicCwCards) c.invalidate();
        for (View c : classicDashboardCards) c.invalidate();
        if (sceneHome != null) sceneHome.invalidateSceneGlass();
        if (menuLayer != null && menuLayer.getChildCount() > 0) menuLayer.getChildAt(0).invalidate();
    }

    static final String[] WALL_KEYS = {
        "photo:tessellated-pavement.jpg",
        "photo:grose-valley.jpg",
        "photo:albury-storm.jpg",
        "photo:aresquiers-beach.jpg",
        "photo:vang-vieng-sunset.jpg",
        "aurora", "midnight", "sunset", "ocean", "graphite"
    };
    static final int[] WALL_NAME_RESOURCES = {
        R.string.wallpaper_tessellated_pavement, R.string.wallpaper_grose_valley,
        R.string.wallpaper_albury_storm, R.string.wallpaper_aresquiers_beach,
        R.string.wallpaper_vang_vieng_sunset, R.string.wallpaper_aurora,
        R.string.wallpaper_midnight, R.string.wallpaper_sunset, R.string.wallpaper_ocean,
        R.string.wallpaper_graphite
    };

    static String wallName(Context c, int i) {
        if (i < 0 || i >= WALL_NAME_RESOURCES.length) return "";
        return I18n.resourceString(c, WALL_NAME_RESOURCES[i]);
    }

    static final String CUSTOM_WALL_KEY = "custom";
    static final String FOLDER_SHUFFLE_WALL_KEY = "folder_shuffle";

    Bitmap makeWallpaper(String style) {
        int[] wb = CustomMedia.getPreferredWallpaperBounds(this);
        int reqW = wb[0], reqH = wb[1];
        if (CustomMedia.isCustomWallpaperEnabled(this, CustomMedia.SCOPE_CLASSIC)) {
            int subMode = CustomMedia.getCustomWallpaperSubMode(this, CustomMedia.SCOPE_CLASSIC);
            if (subMode == CustomMedia.CUSTOM_MODE_REDDIT || Scenes.REDDIT_WALLPAPER_ID.equals(style)) {
                Bitmap rb = CustomMedia.getRedditWallpaperBitmap(this, CustomMedia.SCOPE_CLASSIC, reqW, reqH);
                if (rb != null && !rb.isRecycled()) {
                    Bitmap copy = rb.copy(Bitmap.Config.ARGB_8888, true);
                    if (copy != rb) rb.recycle();
                    return bakeShade(copy);
                } else {
                    CustomMedia.fetchNextRedditWallpaperAsync(this, CustomMedia.SCOPE_CLASSIC, () -> {
                        if (!Scenes.isScenesLook(this)) setWallpaper(wallStyle);
                    });
                }
            } else if (subMode == CustomMedia.CUSTOM_MODE_FOLDER_SHUFFLE || FOLDER_SHUFFLE_WALL_KEY.equals(style)) {
                Bitmap folderBmp = CustomMedia.getNextShuffledFolderBitmap(this, CustomMedia.SCOPE_CLASSIC, reqW, reqH, true);
                if (folderBmp != null && !folderBmp.isRecycled()) {
                    Bitmap copy = folderBmp.copy(Bitmap.Config.ARGB_8888, true);
                    if (copy != folderBmp) folderBmp.recycle();
                    return bakeShade(copy);
                }
            } else {
                Bitmap custom = CustomMedia.getCustomClassicWallpaper(this);
                if (custom != null && !custom.isRecycled()) {
                    Bitmap copy = custom.copy(Bitmap.Config.ARGB_8888, true);
                    return bakeShade(copy);
                }
            }
        }
        if (FOLDER_SHUFFLE_WALL_KEY.equals(style)) {
            Bitmap folderBmp = CustomMedia.getNextShuffledFolderBitmap(this, CustomMedia.SCOPE_CLASSIC, reqW, reqH, true);
            if (folderBmp != null && !folderBmp.isRecycled()) {
                Bitmap copy = folderBmp.copy(Bitmap.Config.ARGB_8888, true);
                if (copy != folderBmp) folderBmp.recycle();
                return bakeShade(copy);
            }
        }
        if (CUSTOM_WALL_KEY.equals(style)) {
            Bitmap custom = CustomMedia.getCustomClassicWallpaper(this);
            if (custom != null && !custom.isRecycled()) {
                Bitmap copy = custom.copy(Bitmap.Config.ARGB_8888, true);
                return bakeShade(copy);
            }
        }
        if (style != null && style.startsWith("photo:")) {
            int pW = CustomMedia.isMaxResolutionWallpaperEnabled(this) ? reqW : 1280;
            int pH = CustomMedia.isMaxResolutionWallpaperEnabled(this) ? reqH : 720;
            Bitmap ph = Scenes.loadAssetBitmap(this, "backgrounds/" + style.substring(6), pW, pH);
            if (ph != null) {
                Bitmap copy = ph.copy(Bitmap.Config.ARGB_8888, true);
                if (copy != ph) ph.recycle();
                return bakeShade(copy);
            }
        }
        return bakeShade(makeWallpaperBase(style != null ? style : "aurora"));
    }

    /** The bottom darkening that keeps the dock and labels legible, painted into the image. */
    static Bitmap bakeShade(Bitmap b) {
        Paint p = new Paint(Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, b.getHeight(), new int[]{0x14000000, 0x40000000, 0xB3000000},
                null, Shader.TileMode.CLAMP));
        new Canvas(b).drawRect(0, 0, b.getWidth(), b.getHeight(), p);
        return b;
    }

    static Bitmap makeWallpaperBase(String style) {
        int w = 192, h = 108;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        int base;
        int[] colors;
        switch (style) {
            case "midnight":
                base = 0xFF04060F;
                colors = new int[]{0xFF1B2A6B, 0xFF0F3D63, 0xFF2B1B5E, 0xFF14254F, 0xFF22306E};
                break;
            case "sunset":
                base = 0xFF140812;
                colors = new int[]{0xFFB0412E, 0xFF8E2C6E, 0xFFD08A2E, 0xFF6B2A8E, 0xFFC0563A};
                break;
            case "ocean":
                base = 0xFF031418;
                colors = new int[]{0xFF0C6E86, 0xFF0B8C76, 0xFF1A4FA0, 0xFF0E5E6E, 0xFF2A7FB0};
                break;
            case "graphite":
                base = 0xFF0C0C0E;
                colors = new int[]{0xFF3A3A42, 0xFF2A2C34, 0xFF4A4A52, 0xFF26262C, 0xFF34363E};
                break;
            default:
                base = 0xFF080C1E;
                colors = new int[]{0xFF4B2DB0, 0xFF0B7F8C, 0xFFB02F6E, 0xFFC27A2C, 0xFF2150C0};
        }
        c.drawColor(base);
        float[][] blobs = {      // centre x, centre y, radius (fractions of width)
                {0.14f, 0.18f, 0.62f},
                {0.88f, 0.22f, 0.50f},
                {0.72f, 0.92f, 0.55f},
                {0.20f, 0.95f, 0.42f},
                {0.50f, 0.45f, 0.38f}};
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        for (int i = 0; i < colors.length; i++) {
            int col = colors[i];
            p.setShader(new RadialGradient(blobs[i][0] * w, blobs[i][1] * h, blobs[i][2] * w,
                    new int[]{col & 0xD9FFFFFF, col & 0x59FFFFFF, col & 0x00FFFFFF},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
        }
        return b;
    }

    void startWallpaperDrift() {
        ObjectAnimator dx = ObjectAnimator.ofFloat(wallView, View.TRANSLATION_X, -dp(60), dp(60));
        dx.setDuration(38000);
        ObjectAnimator dy = ObjectAnimator.ofFloat(wallView, View.TRANSLATION_Y, dp(30), -dp(30));
        dy.setDuration(29000);
        for (ObjectAnimator an : new ObjectAnimator[]{dx, dy}) {
            an.setRepeatCount(ValueAnimator.INFINITE);
            an.setRepeatMode(ValueAnimator.REVERSE);
            an.setInterpolator(new PathInterpolator(0.45f, 0f, 0.55f, 1f));
            an.start();
        }
    }

    /** Round profile avatar: indigo-to-pink gradient with a person glyph. */
    Bitmap avatarBitmap(int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, size, 0xFFA8A8B0, 0xFF838389, Shader.TileMode.CLAMP));
        float r = size / 2f;
        c.drawCircle(r, r, r, p);
        p.setShader(null);
        p.setColor(0xF2FFFFFF);
        c.drawCircle(r, size * 0.40f, size * 0.17f, p);
        c.save();
        android.graphics.Path clip = new android.graphics.Path();
        clip.addCircle(r, r, r, android.graphics.Path.Direction.CW);
        c.clipPath(clip);
        c.drawOval(size * 0.20f, size * 0.64f, size * 0.80f, size * 1.10f, p);
        c.restore();
        return b;
    }

    /** System/utility apps that get a drawn tvOS-style card instead of their Android art. */
    static final Set<String> TVOS_CARD_PKGS = new HashSet<>(Arrays.asList(
            TV_SETTINGS, "com.android.vending", "com.mitv.dream",
            "com.spotify.tv.android", "com.spotify.music"));

    /**
     * tvOS-style card: soft vertical gradient with a top sheen and the app's glyph centred.
     * Settings gets the silver card with a drawn gear, like tvOS.
     */
    Bitmap tvosCard(AppEntry e) {
        int w = 360, h = 216;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        boolean settings = TV_SETTINGS.equals(e.pkg);
        boolean playStore = "com.android.vending".equals(e.pkg);
        boolean spotify = "com.spotify.tv.android".equals(e.pkg) || "com.spotify.music".equals(e.pkg);
        int top, bottom;
        if (settings) {                                  // tvOS Settings: silver
            top = 0xFFE9E9EE;
            bottom = 0xFFAFAFB8;
        } else if (playStore) {                          // Play Store: clean white background
            top = 0xFFFFFFFF;
            bottom = 0xFFF2F2F7;
        } else if (spotify) {                            // Spotify: inverted dark background + green logo
            top = 0xFF1E1E22;
            bottom = 0xFF121214;
        } else {                                         // vivid gradient in the app's own hue
            float[] hsv = new float[3];
            Color.colorToHSV(e.color, hsv);
            float sat = hsv[1] < 0.15f ? 0.12f : 0.7f;   // greys stay neutral
            top = Color.HSVToColor(new float[]{hsv[0], sat * 0.85f, 0.92f});
            bottom = Color.HSVToColor(new float[]{(hsv[0] + 8f) % 360f, Math.min(1f, sat * 1.15f), sat < 0.2f ? 0.42f : 0.68f});
        }
        p.setShader(new LinearGradient(0, 0, 0, h, top, bottom, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        if (settings) {
            drawGear(c, w / 2f, h / 2f, h * 0.27f, 0xFF4A4A52, 0xFFD2D2D9);
            return b;
        }
        if (playStore) {
            if (Build.VERSION.SDK_INT >= 26 && e.icon instanceof android.graphics.drawable.AdaptiveIconDrawable) {
                Drawable fg = ((android.graphics.drawable.AdaptiveIconDrawable) e.icon).getForeground();
                if (fg != null) {
                    int sz = (int) (h * 0.82f);
                    Rect old = fg.copyBounds();
                    fg.setBounds((w - sz) / 2, (h - sz) / 2, (w + sz) / 2, (h + sz) / 2);
                    fg.draw(c);
                    fg.setBounds(old);
                    return b;
                }
            }
            if (e.icon != null) {
                int sz = (int) (h * 0.50f);
                Rect old = e.icon.copyBounds();
                e.icon.setBounds((w - sz) / 2, (h - sz) / 2, (w + sz) / 2, (h + sz) / 2);
                e.icon.draw(c);
                e.icon.setBounds(old);
            }
            return b;
        }
        if (spotify) {
            Bitmap spLogo = Scenes.loadAssetBitmap(this, "app-logos/com.spotify.tv.android.png", 192, 192);
            if (spLogo != null) {
                int sz = (int) (h * 0.54f);
                float left = (w - sz) / 2f, topY = (h - sz) / 2f;
                c.save();
                android.graphics.Path oval = new android.graphics.Path();
                oval.addOval(left, topY, left + sz, topY + sz, android.graphics.Path.Direction.CW);
                c.clipPath(oval);
                c.drawBitmap(spLogo, null, new RectF(left, topY, left + sz, topY + sz),
                        new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG));
                c.restore();
                spLogo.recycle();
                return b;
            }
        }
        Bitmap glyph = whiteGlyph(e, (int) (h * 0.5f));
        if (glyph != null) {
            // Soft drop shadow under the glyph, like tvOS system icons.
            Paint sp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            sp.setColorFilter(new android.graphics.PorterDuffColorFilter(0x38000000, android.graphics.PorterDuff.Mode.SRC_IN));
            sp.setMaskFilter(new android.graphics.BlurMaskFilter(h * 0.025f, android.graphics.BlurMaskFilter.Blur.NORMAL));
            float x = (w - glyph.getWidth()) / 2f, y = (h - glyph.getHeight()) / 2f;
            c.drawBitmap(glyph.extractAlpha(), x, y + h * 0.015f, sp);
            c.drawBitmap(glyph, x, y, new Paint(Paint.FILTER_BITMAP_FLAG));
        } else if (e.icon != null) {
            int sz = (int) (h * 0.46f);
            Rect old = e.icon.copyBounds();
            e.icon.setBounds((w - sz) / 2, (h - sz) / 2, (w + sz) / 2, (h + sz) / 2);
            e.icon.draw(c);
            e.icon.setBounds(old);
        }
        return b;
    }

    /**
     * The app's glyph as a flat white shape (tvOS system-icon style): uses the adaptive icon's
     * foreground layer when there is one. Returns null for full-bleed artwork that can't be
     * reduced to a glyph, so it is shown as-is instead of becoming a white blob.
     */
    Bitmap whiteGlyph(AppEntry e, int size) {
        if (e.icon == null) return null;
        Drawable d = e.icon;
        float zoom = 1f;
        if (Build.VERSION.SDK_INT >= 26 && d instanceof android.graphics.drawable.AdaptiveIconDrawable) {
            Drawable fg = ((android.graphics.drawable.AdaptiveIconDrawable) d).getForeground();
            if (fg != null) {
                d = fg;
                zoom = 1.5f;  // adaptive foregrounds keep the glyph in the centre 2/3
            }
        }
        int big = Math.round(size * zoom);
        Bitmap full = Bitmap.createBitmap(big, big, Bitmap.Config.ARGB_8888);
        Rect old = d.copyBounds();
        d.setBounds(0, 0, big, big);
        d.draw(new Canvas(full));
        d.setBounds(old);
        Bitmap g = Bitmap.createBitmap(full, (big - size) / 2, (big - size) / 2, size, size);
        int[] px = new int[size * size];
        g.getPixels(px, 0, size, 0, 0, size, size);
        int solid = 0;
        for (int v : px) if (Color.alpha(v) > 128) solid++;
        if (solid > px.length * 0.6f || solid < px.length * 0.02f) return null;
        for (int i = 0; i < px.length; i++) px[i] = (Color.alpha(px[i]) << 24) | 0xFFFFFF;
        Bitmap out = Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888);
        if (g != full) g.recycle();
        full.recycle();
        return out;
    }

    /** tvOS Settings-style gear: toothed ring with a hollow centre. */
    static void drawGear(Canvas c, float cx, float cy, float r, int color, int holeColor) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        int teeth = 12;
        float tw = r * 0.30f, th = r * 0.30f;
        for (int i = 0; i < teeth; i++) {
            c.save();
            c.rotate(i * 360f / teeth, cx, cy);
            c.drawRoundRect(cx - tw / 2, cy - r - th * 0.55f, cx + tw / 2, cy - r + th, tw * 0.25f, tw * 0.25f, p);
            c.restore();
        }
        c.drawCircle(cx, cy, r, p);
        p.setColor(holeColor);
        c.drawCircle(cx, cy, r * 0.42f, p);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(r * 0.08f);
        c.drawCircle(cx, cy, r * 0.62f, p);
    }

    boolean hasDock() {
        return !folderMode;
    }

    int dockGapBelow() {
        return dp(20);
    }

    /** Frosted glass dock (tvOS): lush rounded corner radius, translucent fill, sheen and rim. */
    Drawable dockBackground() {
        boolean compact = Scenes.isClassicCompactDockEnabled(this);
        float dockRad = compact ? (radius + dp(12)) : Math.min(dp(30), radius + dp(14));
        LiquidGlass g = new LiquidGlass(dockRad, 0x16FFFFFF, glassSource, screenW, screenH, unit);
        g.clearDockGlass = true;
        g.lens = dp(15);
        g.rimStrength = 0.82f;
        return g;
    }

    Bitmap grainBitmap;

    /** Fine monochrome noise, tiled over glass to give it a frosted texture. */
    Bitmap grain() {
        if (grainBitmap != null) return grainBitmap;
        int n = 96;
        int[] px = new int[n * n];
        java.util.Random rnd = new java.util.Random(7);
        for (int i = 0; i < px.length; i++) {
            int a = rnd.nextInt(14);
            px[i] = rnd.nextBoolean() ? Color.argb(a, 255, 255, 255) : Color.argb(a, 0, 0, 0);
        }
        grainBitmap = Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888);
        return grainBitmap;
    }

    /**
     * Liquid Glass (iOS/tvOS 26), drawn from what is actually behind the surface: a blurred,
     * colour-boosted copy of the backdrop aligned to the surface's screen position; a band along
     * the edges that magnifies it (lensing, like thick glass); a light tint; and a specular rim
     * that is bright top-left and softer bottom-right. No grain.
     */
    static class LiquidGlass extends Drawable {
        static boolean lowRamMode;
        static boolean plainMode;

        interface Backdrop {
            Bitmap get();
        }

        final float r, density;
        final Backdrop backdrop;
        final int screenW, screenH;
        final int baseTint;
        float lens;
        float rimStrength = 1f;
        // Every layer is a single rounded-rect draw (shader-filled), which the GPU does cheaply;
        // there is no clipping and no off-screen/software rendering at draw time.
        final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        final Paint lens1 = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        final Paint lens2 = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint dockRimV = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint dockOuterShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint dockDepth = new Paint(Paint.ANTI_ALIAS_FLAG);
        final android.graphics.RectF box = new android.graphics.RectF(), tmp = new android.graphics.RectF();
        final android.graphics.Matrix m = new android.graphics.Matrix();
        final int[] loc = new int[2];
        Bitmap shaderFor;
        android.graphics.BitmapShader shader1, shader2, shader3;

        LiquidGlass(float r, int tint, Backdrop backdrop, int screenW, int screenH, float density) {
            this.r = r;
            this.baseTint = tint;
            this.backdrop = backdrop;
            this.screenW = screenW;
            this.screenH = screenH;
            this.density = density;
            fill.setColor(tint);
            lens1.setStyle(Paint.Style.STROKE);
            lens2.setStyle(Paint.Style.STROKE);
            lens1.setAlpha(150);
            lens2.setAlpha(150);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(1.1f * density);
            dockRimV.setStyle(Paint.Style.STROKE);
            dockRimV.setStrokeWidth(1.15f * density);
            dockOuterShadow.setStyle(Paint.Style.STROKE);
            dockOuterShadow.setStrokeWidth(0.85f * density);
            dockOuterShadow.setColor(0x34000000);
        }

        boolean lit, adaptive, clearDockGlass;
        int adaptiveTint, minBlack;
        Bitmap lumFor, matFor;
        int lumX = Integer.MIN_VALUE, lumY;
        int matLocX = Integer.MIN_VALUE, matLocY = Integer.MIN_VALUE;
        float matBoxW = -1f, matBoxH = -1f;

        private static final java.util.Set<LiquidGlass> BAKED_INSTANCES =
                java.util.Collections.newSetFromMap(new java.util.WeakHashMap<LiquidGlass, Boolean>());
        private static long lastBakeNs;
        private Bitmap bakedBmp;
        private Bitmap bakedFor;
        private int bakedLocX = Integer.MIN_VALUE, bakedLocY = Integer.MIN_VALUE;
        private float bakedW = -1f, bakedH = -1f;
        private boolean bakedLit;
        private int bakedTint;
        private int stableDraws;

        static void clearBakedCaches() {
            synchronized (BAKED_INSTANCES) {
                for (LiquidGlass lg : BAKED_INSTANCES) {
                    if (lg != null) lg.releaseBake();
                }
                BAKED_INSTANCES.clear();
            }
        }

        void releaseBake() {
            bakedBmp = null;
            bakedFor = null;
            bakedW = -1f;
            bakedH = -1f;
            stableDraws = 0;
        }

        /** Never lighter than this much black: for text-heavy tiles (Control Center). */
        LiquidGlass darker(int alpha) {
            minBlack = alpha;
            if (!lit && (backdrop == null || backdrop.get() == null)) {
                fill.setColor((alpha << 24) | 0x161822);
            }
            return this;
        }
        final int[] sample = new int[64];

        /**
         * Glass for small controls (Liquid Glass "regular"): the tint follows the
         * brightness behind it \u2014 darker over bright artwork so white text stays legible, a light
         * frost over dark artwork so the control stays visible.
         */
        LiquidGlass adaptive() {
            adaptive = true;
            return this;
        }

        void setLit(boolean lit) {
            this.lit = lit;
            fill.setColor(lit ? 0x52FFFFFF : adaptive && adaptiveTint != 0 ? adaptiveTint : baseTint);
            invalidateSelf();
        }

        /** Average luminance (0..1) of the backdrop under this surface, from 4x4 samples. */
        float luminanceBehind(Bitmap b) {
            float sx = b.getWidth() / (float) screenW, sy = b.getHeight() / (float) screenH;
            int x0 = Math.max(0, (int) ((loc[0] + box.left) * sx)), y0 = Math.max(0, (int) ((loc[1] + box.top) * sy));
            int x1 = Math.min(b.getWidth() - 1, (int) ((loc[0] + box.right) * sx)), y1 = Math.min(b.getHeight() - 1, (int) ((loc[1] + box.bottom) * sy));
            if (x1 < x0 || y1 < y0) return 0.3f;
            float sum = 0;
            for (int j = 0; j < 4; j++) {
                int py = y0 + (y1 - y0) * j / 3;
                for (int i = 0; i < 4; i++) {
                    int px = b.getPixel(x0 + (x1 - x0) * i / 3, py);
                    sum += (0.2126f * Color.red(px) + 0.7152f * Color.green(px) + 0.0722f * Color.blue(px)) / 255f;
                }
            }
            return sum / 16f;
        }

        static int tintFor(float lum) {
            if (lum >= 0.45f) {  // bright: darken, up to 36% black
                int a = Math.round(0x1F + (Math.min(lum, 0.85f) - 0.45f) / 0.4f * (0x5C - 0x1F));
                return a << 24;
            }
            int a = Math.round((0.45f - Math.max(lum, 0.05f)) / 0.4f * 0x24);  // dark: light frost
            return (a << 24) | 0xFFFFFF;
        }

        int rimA(int a) {
            return (Math.round(a * rimStrength) << 24) | 0xFFFFFF;
        }

        @Override protected void onBoundsChange(Rect b) {
            box.set(b);
            matBoxW = -1f;
            releaseBake();
            float h = box.height();
            if (clearDockGlass) {
                glow.setShader(new LinearGradient(0, box.top, 0, box.top + h * 0.45f,
                        new int[]{0x26FFFFFF, 0x08FFFFFF, 0x00FFFFFF},
                        new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                dockDepth.setShader(new LinearGradient(0, box.top + h * 0.50f, 0, box.bottom,
                        0x00000000, 0x1C000000, Shader.TileMode.CLAMP));
                rim.setShader(new LinearGradient(box.left, box.top, box.right, box.bottom,
                        new int[]{rimA(0xE8), rimA(0x52), rimA(0x1C), rimA(0x36), rimA(0xB8)},
                        new float[]{0f, 0.20f, 0.50f, 0.80f, 1f}, Shader.TileMode.CLAMP));
                dockRimV.setShader(new LinearGradient(0, box.top, 0, box.bottom,
                        new int[]{rimA(0x96), rimA(0x18), rimA(0x10), rimA(0x52)},
                        new float[]{0f, 0.22f, 0.78f, 1f}, Shader.TileMode.CLAMP));
                float l = Math.min(lens, Math.min(box.width(), box.height()) / 2.6f);
                lens1.setStrokeWidth(l);
                lens1.setAlpha(190);
            } else {
                glow.setShader(new LinearGradient(0, box.top, 0, box.top + h * 0.5f,
                        0x1FFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
                rim.setShader(new LinearGradient(box.left, box.top, box.right, box.bottom,
                        new int[]{rimA(0xD9), rimA(0x40), rimA(0x14), rimA(0x26), rimA(0x8C)},
                        new float[]{0f, 0.22f, 0.5f, 0.78f, 1f}, Shader.TileMode.CLAMP));
                float l = Math.min(lens, Math.min(box.width(), box.height()) / 3f);
                lens1.setStrokeWidth(l);
            }
        }

        /** Maps the full-screen backdrop onto this surface's on-screen spot, optionally magnified. */
        void place(android.graphics.BitmapShader sh, Bitmap b, float zoom) {
            m.reset();
            m.setScale(screenW / (float) b.getWidth(), screenH / (float) b.getHeight());
            m.postTranslate(box.left - loc[0], box.top - loc[1]);
            if (zoom != 1f) m.postScale(zoom, zoom, box.centerX(), box.centerY());
            sh.setLocalMatrix(m);
        }

        @Override public void draw(Canvas c) {
            if (plainMode) {
                if (bakedBmp != null) releaseBake();
                c.drawRoundRect(box, r, r, fill);
                float in = rim.getStrokeWidth() / 2f;
                c.drawRoundRect(box.left + in, box.top + in, box.right - in, box.bottom - in,
                        Math.max(0f, r - in), Math.max(0f, r - in), rim);
                return;
            }
            Bitmap b = backdrop != null ? backdrop.get() : null;
            Object cb = getCallback();
            boolean animatingView = false;
            if (cb instanceof View) {
                View vw = (View) cb;
                vw.getLocationOnScreen(loc);
                animatingView = (vw.getScaleX() != 1f || vw.getScaleY() != 1f
                        || vw.getTranslationX() != 0f || vw.getTranslationY() != 0f);
            }
            if (bakedBmp != null && !bakedBmp.isRecycled()
                    && b == bakedFor
                    && box.width() == bakedW && box.height() == bakedH
                    && lit == bakedLit && fill.getColor() == bakedTint
                    && Math.abs(loc[0] - bakedLocX) <= 32 && Math.abs(loc[1] - bakedLocY) <= 32) {
                c.drawBitmap(bakedBmp, box.left, box.top, null);
                return;
            }
            if (b != null && !b.isRecycled()) {
                if (b != shaderFor) {
                    shader1 = new android.graphics.BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                    if (!adaptive && !lowRamMode && lens > 0) {
                        shader2 = new android.graphics.BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                        lens1.setShader(shader2);
                    }
                    body.setShader(shader1);
                    shaderFor = b;
                    matFor = null;
                }
                if (adaptive && (b != lumFor || Math.abs(loc[0] - lumX) > 32 || Math.abs(loc[1] - lumY) > 32)) {
                    lumFor = b;
                    lumX = loc[0];
                    lumY = loc[1];
                    int t = tintFor(luminanceBehind(b));
                    if (minBlack > 0) {
                        boolean black = (t & 0xFFFFFF) == 0;
                        t = (black ? Math.max(t >>> 24, minBlack) : minBlack) << 24;
                    }
                    if (t != adaptiveTint) {
                        adaptiveTint = t;
                        if (!lit) fill.setColor(t);
                    }
                }
                if (b != matFor || loc[0] != matLocX || loc[1] != matLocY
                        || box.width() != matBoxW || box.height() != matBoxH) {
                    matFor = b;
                    matLocX = loc[0];
                    matLocY = loc[1];
                    matBoxW = box.width();
                    matBoxH = box.height();
                    place(shader1, b, 1f);
                    if (!adaptive && !lowRamMode && lens > 0 && shader2 != null) {
                        place(shader2, b, clearDockGlass ? 1.07f : 1.04f);
                    }
                }
            } else if (!lit && minBlack > 0) {
                fill.setColor((minBlack << 24) | 0x161822);
            }

            int curTint = fill.getColor();
            boolean sameState = (b == bakedFor
                    && loc[0] == bakedLocX && loc[1] == bakedLocY
                    && box.width() == bakedW && box.height() == bakedH
                    && lit == bakedLit && curTint == bakedTint);
            if (sameState) {
                if (bakedBmp != null && !bakedBmp.isRecycled()) {
                    c.drawBitmap(bakedBmp, box.left, box.top, null);
                    return;
                }
                if (!lowRamMode && !animatingView && stableDraws >= 1) {
                    long nowNs = System.nanoTime();
                    if (nowNs - lastBakeNs >= 14_000_000L) {
                        int bw = Math.round(box.width());
                        int bh = Math.round(box.height());
                        if (bw > 0 && bh > 0 && (long) bw * bh <= 600_000L) {
                            try {
                                Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                                Canvas bc = new Canvas(bmp);
                                if (box.left != 0f || box.top != 0f) bc.translate(-box.left, -box.top);
                                drawLayers(bc, b);
                                bakedBmp = bmp;
                                lastBakeNs = nowNs;
                                synchronized (BAKED_INSTANCES) {
                                    BAKED_INSTANCES.add(this);
                                }
                                c.drawBitmap(bakedBmp, box.left, box.top, null);
                                return;
                            } catch (Throwable ignored) {
                                bakedBmp = null;
                            }
                        }
                    }
                }
                stableDraws++;
            } else {
                bakedBmp = null;
                bakedFor = b;
                bakedLocX = loc[0];
                bakedLocY = loc[1];
                bakedW = box.width();
                bakedH = box.height();
                bakedLit = lit;
                bakedTint = curTint;
                stableDraws = animatingView ? 0 : 1;
            }
            drawLayers(c, b);
        }

        private void drawLayers(Canvas c, Bitmap b) {
            if (b != null && !b.isRecycled()) {
                body.setAlpha(clearDockGlass ? 155 : 255);
                c.drawRoundRect(box, r, r, body);
                if (!adaptive && !lowRamMode && lens > 0 && shader2 != null) {
                    float w1 = lens1.getStrokeWidth();
                    tmp.set(box.left + w1 / 2, box.top + w1 / 2, box.right - w1 / 2, box.bottom - w1 / 2);
                    c.drawRoundRect(tmp, Math.max(0f, r - w1 / 2), Math.max(0f, r - w1 / 2), lens1);
                }
            }
            c.drawRoundRect(box, r, r, fill);
            if (clearDockGlass) {
                c.drawRoundRect(box, r, r, dockDepth);
            }
            c.drawRoundRect(box, r, r, glow);
            if (clearDockGlass) {
                float oin = dockOuterShadow.getStrokeWidth() / 2f;
                c.drawRoundRect(box.left + oin, box.top + oin, box.right - oin, box.bottom - oin,
                        Math.max(0f, r - oin), Math.max(0f, r - oin), dockOuterShadow);
                float in = rim.getStrokeWidth() / 2f;
                c.drawRoundRect(box.left + in, box.top + in, box.right - in, box.bottom - in,
                        Math.max(0f, r - in), Math.max(0f, r - in), dockRimV);
                c.drawRoundRect(box.left + in, box.top + in, box.right - in, box.bottom - in,
                        Math.max(0f, r - in), Math.max(0f, r - in), rim);
            } else {
                float in = rim.getStrokeWidth() / 2f;
                c.drawRoundRect(box.left + in, box.top + in, box.right - in, box.bottom - in, r - in, r - in, rim);
            }
        }

        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /**
     * Frosted Liquid Glass surface: tinted luminosity lift, fine frost grain, a soft inner glow
     * at the top, gentle shade at the bottom, and a rim that catches light on the top edge and
     * fades down the sides (no uniform outline).
     */
    static class FrostedGlass extends Drawable {
        final float r, density;
        final int tint;
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint grainPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint shade = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        final android.graphics.RectF box = new android.graphics.RectF();
        final android.graphics.Path clip = new android.graphics.Path();
        /** 1 = full light-catching rim (dock); lower for small controls like the capsule. */
        float rimStrength = 1f;

        FrostedGlass(float r, int tint, Bitmap grain, float density) {
            this.r = r;
            this.tint = tint;
            this.density = density;
            fill.setColor(tint);
            grainPaint.setShader(new android.graphics.BitmapShader(grain, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(1.2f * density);
        }

        @Override protected void onBoundsChange(Rect b) {
            box.set(b);
            clip.reset();
            clip.addRoundRect(box, r, r, android.graphics.Path.Direction.CW);
            float h = box.height();
            glow.setShader(new LinearGradient(0, box.top, 0, box.top + h * 0.45f,
                    0x24FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
            shade.setShader(new LinearGradient(0, box.bottom - h * 0.4f, 0, box.bottom,
                    0x00000000, 0x1F000000, Shader.TileMode.CLAMP));
            rim.setShader(new LinearGradient(0, box.top, 0, box.bottom,
                    new int[]{rimA(0x8C), rimA(0x26), rimA(0x0D), rimA(0x1F)},
                    new float[]{0f, 0.25f, 0.75f, 1f}, Shader.TileMode.CLAMP));
        }

        int rimA(int a) {
            return (Math.round(a * rimStrength) << 24) | 0xFFFFFF;
        }

        @Override public void draw(Canvas c) {
            c.save();
            c.clipPath(clip);
            c.drawRect(box, fill);
            c.drawRect(box, grainPaint);
            c.drawRect(box, glow);
            c.drawRect(box, shade);
            c.restore();
            float inset = rim.getStrokeWidth() / 2f;
            c.drawRoundRect(box.left + inset, box.top + inset, box.right - inset, box.bottom - inset,
                    r - inset, r - inset, rim);
        }

        /** Focused: brighter glass (tvOS lifts and lightens focused glass controls). */
        void setLit(boolean lit) {
            fill.setColor(lit ? 0x59FFFFFF : tint);
            invalidateSelf();
        }

        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }

        @Override public boolean getPadding(Rect padding) {
            padding.set(0, 0, 0, 0);
            return false;
        }
    }

    /** Liquid-glass surface: translucent fill, top sheen and a bright hairline rim. */
    LayerDrawable glassBackground(GradientDrawable fill) {
        fill.setCornerRadius(radius);
        fill.setColor(0x26FFFFFF);
        GradientDrawable sheen = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x38FFFFFF, 0x08FFFFFF, 0x00FFFFFF});
        sheen.setCornerRadius(radius);
        GradientDrawable rim = new GradientDrawable();
        rim.setCornerRadius(radius);
        rim.setColor(Color.TRANSPARENT);
        rim.setStroke(Math.max(1, dp(1)), 0x66FFFFFF);
        return new LayerDrawable(new Drawable[]{fill, sheen, rim});
    }

    /** Outline whose corner radius can be changed while animating (radius[0]). */
    ViewOutlineProvider roundedOutline(float[] r) {
        return new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r[0]);
            }
        };
    }

    // ---------------------------------------------------------------- suggestions carousel

    ImageView heroLayer() {
        ImageView v = new ImageView(this);
        v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        v.setAlpha(0f);
        return v;
    }

    /** Title logo (or title), meta line, overview, "Open in \u2026" capsule and page dots, bottom-left of the shelf. */
    void buildHeroInfo(FrameLayout shelf) {
        heroInfo = new LinearLayout(this);
        heroInfo.setOrientation(LinearLayout.VERTICAL);
        heroInfo.setClipChildren(false);
        heroInfo.setClipToPadding(false);
        heroInfo.setAlpha(0f);
        heroProvider = new ImageView(this);
        heroProvider.setScaleType(ImageView.ScaleType.CENTER_CROP);
        heroProvider.setOutlineProvider(roundedOutline(new float[]{dp(7)}));
        heroProvider.setClipToOutline(true);
        heroProvider.setElevation(dp(2));
        LinearLayout.LayoutParams pvlp = new LinearLayout.LayoutParams(dp(30), dp(30));
        pvlp.bottomMargin = dp(12);
        heroInfo.addView(heroProvider, pvlp);
        heroLogo = new ImageView(this);
        heroLogo.setAdjustViewBounds(true);
        heroLogo.setScaleType(ImageView.ScaleType.FIT_START);
        heroLogo.setMaxWidth(dp(260));
        heroLogo.setMaxHeight(dp(90));
        heroInfo.addView(heroLogo, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        heroTitle = text(36, Ui.font(this, "display"), 1f);
        heroTitle.setLetterSpacing(-0.02f);
        heroTitle.setIncludeFontPadding(false);
        heroTitle.setMaxLines(2);
        heroTitle.setEllipsize(TextUtils.TruncateAt.END);
        heroInfo.addView(heroTitle, new LinearLayout.LayoutParams(dp(420), ViewGroup.LayoutParams.WRAP_CONTENT));
        heroMeta = text(12.5f, Ui.font(this, "medium"), 0.8f);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = dp(10);
        heroInfo.addView(heroMeta, mlp);
        heroOverview = text(12.5f, Ui.font(this, "regular"), 0.8f);
        heroOverview.setMaxLines(2);
        heroOverview.setEllipsize(TextUtils.TruncateAt.END);
        heroOverview.setLineSpacing(0, 1.15f);
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(dp(380), ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.topMargin = dp(6);
        heroInfo.addView(heroOverview, olp);
        heroButton = new LinearLayout(this);
        heroButton.setOrientation(LinearLayout.HORIZONTAL);
        heroButton.setGravity(Gravity.CENTER_VERTICAL);
        heroButton.setPadding(dp(18), 0, dp(20), 0);
        heroBtnBg = new GradientDrawable();
        heroBtnBg.setCornerRadius(dp(16));
        heroBtnBg.setColor(0x47FFFFFF);
        heroButton.setBackground(heroBtnBg);
        heroBtnText = text(13, Ui.font(this, "semibold"), 1f);
        heroBtnText.setShadowLayer(0, 0, 0, 0);
        heroButton.addView(heroBtnText);
        heroBtnIcon = new ImageView(this);
        heroBtnIcon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        heroBtnIcon.setOutlineProvider(roundedOutline(new float[]{dp(5)}));
        heroBtnIcon.setClipToOutline(true);
        LinearLayout.LayoutParams iclp = new LinearLayout.LayoutParams(dp(22), dp(22));
        iclp.leftMargin = dp(9);
        heroButton.addView(heroBtnIcon, iclp);
        // Resume / Open capsule, plus a Remove capsule on Continue Watching items (Right reaches it).
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setClipChildren(false);
        btnRow.addView(heroButton, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)));
        heroRemove = text(13, Ui.font(this, "semibold"), 1f);
        heroRemove.setShadowLayer(0, 0, 0, 0);
        heroRemove.setText("\u2715  " + I18n.resourceString(this, R.string.text_remove_8d75c6));
        heroRemove.setGravity(Gravity.CENTER);
        heroRemove.setPadding(dp(16), 0, dp(18), 0);
        heroRemoveBg = new GradientDrawable();
        heroRemoveBg.setCornerRadius(dp(16));
        heroRemoveBg.setColor(0x47FFFFFF);
        heroRemove.setBackground(heroRemoveBg);
        heroRemove.setVisibility(View.GONE);
        LinearLayout.LayoutParams rlp2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
        rlp2.leftMargin = dp(10);
        btnRow.addView(heroRemove, rlp2);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
        blp.topMargin = dp(14);
        heroInfo.addView(btnRow, blp);
        // Overview and button only show while the carousel itself is focused (tvOS).
        heroOverview.setAlpha(0f);
        heroButton.setAlpha(0f);
        heroOverview.setVisibility(View.GONE);
        heroButton.setVisibility(View.GONE);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        int room = dp(12);
        heroInfo.setPadding(room, room, room, room);
        ilp.leftMargin = side - room;
        ilp.bottomMargin = dp(40) - room;
        root.addView(heroInfo, ilp);
        heroInfo.setTranslationY(heroInfoRestY());

        heroDots = new LinearLayout(this);
        heroDots.setOrientation(LinearLayout.HORIZONTAL);
        heroDots.setAlpha(0f);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dlp.bottomMargin = dp(22);
        root.addView(heroDots, dlp);
        heroDots.setTranslationY(heroDotsRestY());

        // Up Next strip (Continue Watching): thumbnails with progress, shown while the shelf is focused.
        heroStrip = new LinearLayout(this);
        heroStrip.setOrientation(LinearLayout.HORIZONTAL);
        heroStrip.setClipChildren(false);
        heroStrip.setClipToPadding(false);
        heroStrip.setVisibility(View.GONE);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(64));
        slp.topMargin = dp(16);
        heroInfo.addView(heroStrip, slp);

        // Empty state for Continue Watching.
        shelfEmpty = text(15, Ui.font(this, "medium"), 0f);
        shelfEmpty.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        shelf.addView(shelfEmpty, elp);

        buildSwitcher();

        // The shelf itself is the carousel's focus target (UP from the dock).
        shelf.setFocusable(false);
        shelf.setOnFocusChangeListener((v, has) -> heroFocused(has));
    }

    /**
     * Darkening for legibility (left side for the text, bottom for the dock), painted into the
     * artwork once when it loads, so the GPU draws one full-screen image instead of three layers.
     */
    Bitmap bakeScrims(Bitmap src) {
        if (src == null) return null;
        Bitmap b = src.isMutable() ? src : src.copy(Bitmap.Config.ARGB_8888, true);
        if (b != src) src.recycle();
        int w = b.getWidth(), h = b.getHeight();
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(0, 0, w * 0.75f, 0, new int[]{0xCC000000, 0x66000000, 0x00000000},
                null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w * 0.75f, h, p);
        p.setShader(new LinearGradient(0, 0, 0, h, new int[]{0x14000000, 0x40000000, 0xB3000000},
                null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        topShade(c, w, h);
        return b;
    }

    /** A soft shade along the top so the time and status icons stay legible over bright artwork. */
    static void topShade(Canvas c, int w, int h) {
        Paint p = new Paint(Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, h * 0.2f, 0x66000000, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h * 0.2f, p);
    }

    /**
     * News layout (editorial, built for reading): a blurred, darkened copy of the photo fills the
     * screen, the photo itself sits sharp on the right ~60% and fades in from the left, and the left
     * side is a near-solid dark panel for the headline and summary. Baked once per story.
     */
    Bitmap bakeNews(Bitmap src) {
        if (src == null) return null;
        int tw = Math.min(1280, screenW), th = tw * screenH / screenW;
        Bitmap out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        // Background: the photo shrunk to a few dozen pixels and stretched back (a cheap blur), darkened.
        Bitmap tiny = Bitmap.createScaledBitmap(src, 32, Math.max(1, 32 * src.getHeight() / src.getWidth()), true);
        c.drawBitmap(tiny, null, new android.graphics.RectF(0, 0, tw, th), p);
        tiny.recycle();
        c.drawColor(0xB30B0B10);
        // The photo, centre-cropped into the right 60%, with a soft left edge.
        android.graphics.RectF dst = new android.graphics.RectF(tw * 0.4f, 0, tw, th);
        float scale = Math.max(dst.width() / src.getWidth(), dst.height() / src.getHeight());
        float sw = dst.width() / scale, sh = dst.height() / scale;
        Rect from = new Rect((int) ((src.getWidth() - sw) / 2), (int) ((src.getHeight() - sh) / 2),
                (int) ((src.getWidth() + sw) / 2), (int) ((src.getHeight() + sh) / 2));
        int layer = c.saveLayer(dst, null);
        c.drawBitmap(src, from, dst, p);
        Paint mask = new Paint();
        mask.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN));
        mask.setShader(new LinearGradient(dst.left, 0, dst.left + dst.width() * 0.35f, 0, 0x00000000, 0xFF000000, Shader.TileMode.CLAMP));
        c.drawRect(dst, mask);
        c.restoreToCount(layer);
        src.recycle();
        // Reading panel on the left, then the usual bottom shade for the dock.
        p.setShader(new LinearGradient(0, 0, tw * 0.62f, 0, new int[]{0xF20B0B10, 0xD90B0B10, 0x000B0B10},
                new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, tw * 0.62f, th, p);
        p.setShader(new LinearGradient(0, 0, 0, th, new int[]{0x00000000, 0x26000000, 0xB3000000},
                null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, tw, th, p);
        topShade(c, tw, th);
        return out;
    }

    /** Info block sits just above the dock while a dock app is focused... */
    float heroInfoRestY() {
        return -(screenH - shelfH) + dp(40) - dp(36);
    }

    /** ...and the page dots sit centred between the info and the dock. */
    float heroDotsRestY() {
        return -(screenH - shelfH) + dp(22) - dp(12);
    }

    /** tvOS-style top tab bar: a glass capsule, top centre, with two text tabs. */
    void buildSwitcher() {
        shelfMode = Profiles.homePrefs(this).getString("shelf_mode", "suggest");
        switcher = new LinearLayout(this);
        switcher.setOrientation(LinearLayout.HORIZONTAL);
        switcher.setGravity(Gravity.CENTER_VERTICAL);
        int h = dp(30);
        switcher.setPadding(dp(3), 0, dp(3), 0);
        LiquidGlass g = new LiquidGlass(h / 2f, 0x1F000000, glassSource, screenW, screenH, unit).adaptive();
        g.rimStrength = 0.6f;
        g.lens = dp(5);
        switcher.setBackground(g);
        switcher.setFocusable(true);
        tabSuggestBg = new GradientDrawable();
        tabContinueBg = new GradientDrawable();
        tabSuggest = tab(I18n.resourceString(this, R.string.text_suggestions), tabSuggestBg);
        tabContinue = tab(I18n.resourceString(this, R.string.text_continue_watching), tabContinueBg);
        switcher.addView(tabSuggest, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h - dp(6)));
        switcher.addView(tabContinue, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h - dp(6)));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = dp(26);
        root.addView(switcher, lp);
        switcher.setOnFocusChangeListener((v, has) -> {
            styleTabs();
            v.animate().scaleX(has ? 1.08f : 1f).scaleY(has ? 1.08f : 1f).setDuration(200).setInterpolator(LIFT).start();
            if (has) setHeroShown(!heroItems.isEmpty());
        });
        styleTabs();
    }

    TextView tab(String label, GradientDrawable bg) {
        TextView t = text(12.5f, Ui.font(this, "medium"), 1f);
        t.setText(label);
        t.setShadowLayer(0, 0, 0, 0);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(14), 0, dp(14), 0);
        bg.setCornerRadius(dp(12));
        t.setBackground(bg);
        return t;
    }

    /** Selected tab: soft glass pill; white with dark text while the tab bar has focus (tvOS). */
    void styleTabs() {
        boolean focused = switcher.isFocused();
        boolean sug = !"continue".equals(shelfMode);
        TextView on = sug ? tabSuggest : tabContinue, off = sug ? tabContinue : tabSuggest;
        GradientDrawable onBg = sug ? tabSuggestBg : tabContinueBg, offBg = sug ? tabContinueBg : tabSuggestBg;
        onBg.setColor(focused ? 0xFFFFFFFF : 0x33FFFFFF);
        on.setTextColor(focused ? 0xFF111114 : Color.WHITE);
        offBg.setColor(Color.TRANSPARENT);
        off.setTextColor(0xB3FFFFFF);
    }

    void setShelfMode(String mode) {
        if (mode.equals(shelfMode)) return;
        shelfMode = mode;
        Profiles.homePrefs(this).edit().putString("shelf_mode", mode).apply();
        styleTabs();
        heroItems = new ArrayList<>();
        heroIndex = 0;
        heroVersion = -1;
        heroFront.setImageDrawable(null);
        heroBack.setImageDrawable(null);
        setHeroShown(false);
        loadHero();
    }

    /** Continue Watching can be switched on per profile (Settings -> Continue Watching); off by default. */
    boolean cwEnabled() {
        return !CrashGuard.isMinimalMode(this) && Profiles.homePrefs(this).getBoolean("cw_enabled", false);
    }

    /** The tab bar only appears when there are two things to switch between. */
    boolean tabsShown() {
        return false;  // one carousel mixes everything; no Suggestions / Continue Watching tabs
    }

    /** Applies the profile's choices: hides the tab bar and picks the one remaining mode. */
    void applyTabs() {
        if (switcher == null) return;
        if (!"suggest".equals(shelfMode)) setShelfMode("suggest");
        boolean show = tabsShown();
        if (!show && switcher.isFocused()) ccButton.requestFocus();
        switcher.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    /** Down from the status row: the tab bar, or (when it's hidden) the dashboard/CW shelf or the dock. */
    void focusBelowStatus() {
        if (switcher != null && switcher.getVisibility() == View.VISIBLE) {
            switcher.requestFocus();
        } else if (!folderMode && classicDashboardBox != null && classicDashboardBox.getVisibility() == View.VISIBLE
                && !classicDashboardCards.isEmpty()) {
            focusRememberedClassicDashboardCard();
        } else if (!folderMode && classicCwBox != null && classicCwBox.getVisibility() == View.VISIBLE
                && !classicCwCards.isEmpty()) {
            classicCwCards.get(0).requestFocus();
        } else if (shelfView.isFocusable() && !folderMode) {
            heroRequested = true;
            shelfView.requestFocus();
        } else {
            focusIndex(Math.min(focusedIndex, Math.max(1, currentDockCols) - 1));
        }
    }

    /** Up from the shelf/dock: the tab bar, or the status row when the tab bar is hidden. */
    void focusTop() {
        if (switcher != null && switcher.getVisibility() == View.VISIBLE) {
            switcher.requestFocus();
        } else if (classicWeatherButton != null && classicWeatherButton.getVisibility() == View.VISIBLE) {
            classicWeatherButton.requestFocus();
        } else {
            ccButton.requestFocus();
        }
    }

    boolean continueMode() {
        return "continue".equals(shelfMode);
    }

    /** Loads cached suggestions at once and refreshes them in the background when stale or reconfigured. */
    String lastCwSig = "";

    /**
     * Classic Appearance top shelf now behaves like Night Scenes:
     * - When an app with Continue Watching content is focused, shows the Continue Watching card row.
     * - When an app without Continue Watching content is focused, shows the clean wallpaper (+ Big Clock).
     * - When Settings / Other Apps / Inputs / top bar / no app is focused, shows the 4-widget Home Dashboard.
     */
    void loadHero() {
        if (shelfEmpty != null) shelfEmpty.setAlpha(0f);
        heroItems = new ArrayList<>();
        if (shelfView != null) shelfView.setFocusable(false);
        setHeroShown(false);
        activeClassicCwPkg = null;
        if (!Scenes.isScenesLook(this)) {
            syncClassicTopShelfForIndex(focusedIndex);
        }
    }

    /** Resume first: up to six recent Continue Watching titles, then news and recommendations. */
    static List<Suggestions.Item> mixContinue(List<Suggestions.Item> base, List<Suggestions.Item> cw) {
        List<Suggestions.Item> out = new ArrayList<>(cw.subList(0, Math.min(6, cw.size())));
        if (base != null) out.addAll(base);
        return out;
    }

    void updateEmpty() {
        boolean show = continueMode() && heroItems.isEmpty() && !folderMode;
        if (show) {
            shelfEmpty.setText(MediaWatchService.granted(this)
                    ? I18n.resourceString(this, R.string.text_shows_and_movies_you_play_will_appear_he)
                    : !Perms.listenerSupported(this)
                    ? I18n.resourceString(this, R.string.text_continue_watching_isn_t_available_on_thi)
                    : I18n.resourceString(this, R.string.text_to_see_what_you_watch_here_allow_it_in_s));
        }
        shelfEmpty.animate().alpha(show ? 0.75f : 0f).setDuration(250).start();
    }

    void setHeroItems(List<Suggestions.Item> items) {
        // Keep the carousel where it was when the list is refreshed (same title -> same position).
        String curTitle = heroItems.isEmpty() ? null : heroItems.get(Math.min(heroIndex, heroItems.size() - 1)).title;
        boolean same = curTitle != null && heroFront.getDrawable() != null;
        if (items.size() > 24) items = new ArrayList<>(items.subList(0, 24));
        heroItems = items;
        int keep = 0;
        for (int i = 0; curTitle != null && i < items.size(); i++) if (items.get(i).title.equals(curTitle)) keep = i;
        heroIndex = keep;
        shelfView.setFocusable(!items.isEmpty());
        heroDots.removeAllViews();
        for (int i = 0; i < items.size() && items.size() > 1 && !continueMode(); i++) {
            View d = new View(this);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(Color.WHITE);
            d.setBackground(g);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(5), dp(5));
            lp.rightMargin = dp(5);
            heroDots.addView(d, lp);
        }
        buildStrip(items);
        if (items.isEmpty()) {
            setHeroShown(false);
            return;
        }
        View f = getCurrentFocus();
        int i = tiles.indexOf(f);
        boolean dock = f == shelfView || (hasDock() && i >= 0 && i < Math.max(1, currentDockCols));
        setHeroShown(dock);
        if (!(same && items.get(keep).title.equals(curTitle))) showHero(keep, 0);
        else for (int j = 0; j < heroDots.getChildCount(); j++) heroDots.getChildAt(j).setAlpha(j == keep ? 1f : 0.35f);
        List<Suggestions.Item> pre = items;
        io.execute(() -> {
            for (Suggestions.Item it : pre) {
                Suggestions.image(this, it.backdrop, "w1280", 64);  // downloads to disk; tiny decode
                Suggestions.logoFor(this, it);
            }
        });
    }

    /** Carousel vs launcher background: crossfade between them. */
    void setHeroShown(boolean show) {
        show = show && !heroItems.isEmpty() && !folderMode;
        if (show == heroShown) return;
        heroShown = show;
        if (!Scenes.isScenesLook(this)) {
            glassBg = show && heroBlur != null ? heroBlur : wallBlur;
            invalidateGlass();
        }
        float a = show ? 1f : 0f;
        if (show) {
            heroFront.setVisibility(View.VISIBLE);
        } else {
            wallView.setVisibility(View.VISIBLE);
        }
        int dur = show ? 360 : 220;
        heroFront.animate().alpha(a).setDuration(dur).withEndAction(() -> {
            if (heroShown && heroFront.getAlpha() >= 1f) {
                wallView.setVisibility(View.INVISIBLE);
            } else if (!heroShown && heroFront.getAlpha() <= 0f) {
                heroFront.setVisibility(View.GONE);
                heroBack.setVisibility(View.GONE);
            }
        }).start();
        heroScrim.setVisibility(View.GONE);

        heroInfo.animate().alpha(a).setDuration(dur).start();
        heroDots.animate().alpha(a).setDuration(dur).start();
        chevron.animate().alpha(1f - a).setDuration(dur).start();
        heroBack.animate().alpha(0f).setDuration(dur).start();
        handler.removeCallbacks(heroAdvance);
        if (show) scheduleAdvance();
    }

    void scheduleAdvance() {
        handler.removeCallbacks(heroAdvance);
        if (continueMode()) return;  // Up Next stays put
        int sec = Suggestions.advanceSeconds(this);
        if (sec > 0 && heroIsNews()) sec = Math.max(sec, 15);  // time to read a story
        if (sec > 0 && heroShown && resumed) handler.postDelayed(heroAdvance, sec * 1000L);
    }

    void heroStep(int dir, boolean user) {
        if (heroItems.size() < 2) return;
        showHero((heroIndex + dir + heroItems.size()) % heroItems.size(), dir);
        if (!user || !shelfView.hasFocus()) scheduleAdvance();
    }

    /** dir: +1 next, -1 previous, 0 first show (no slide). */
    void showHero(int index, int dir) {
        heroIndex = index;
        Suggestions.Item it = heroItems.get(index);
        for (int i = 0; i < heroDots.getChildCount(); i++) {
            heroDots.getChildAt(i).animate().alpha(i == index ? 1f : 0.35f).setDuration(250).start();
        }
        int want = index;
        io.execute(() -> {
            Bitmap raw = Suggestions.image(this, it.backdrop, "w1280", Math.min(1280, screenW));
            Bitmap bd = "news".equals(it.type) ? bakeNews(raw) : bakeScrims(raw);
            Bitmap bdBlur = Ui.glassBackdrop(bd, 160, 90);
            String logoPath = Suggestions.logoFor(this, it);
            Bitmap logo = logoPath.isEmpty() ? null : Suggestions.image(this, logoPath, "w500", 500);
            handler.post(() -> {
                if (heroIndex != want || heroItems.isEmpty()) return;
                applyHeroInfo(it, logo, dir);
                if (bd != null) crossfadeHero(bd, dir);
                if (bdBlur != null) {
                    heroBlur = bdBlur;
                    if (heroShown) {
                        glassBg = heroBlur;
                        invalidateGlass();
                    }
                }
            });
        });
    }

    /** Title/meta/overview for an item, applied in the same frame as its artwork. */
    void applyHeroInfo(Suggestions.Item it, Bitmap logo, int dir) {
        boolean news = "news".equals(it.type);
        if (removeSelected) selectRemove(false);
        heroRemove.setVisibility(!it.pkg.isEmpty() && shelfView.isFocused() ? View.VISIBLE : View.GONE);
        if (shelfView.isFocused()) {
            heroButton.setVisibility(news ? View.GONE : View.VISIBLE);
            if (!news) heroButton.setAlpha(1f);
        }
        Ui.textSize(heroTitle, news ? 26 : 36);  // headlines are long: smaller, up to four lines
        heroTitle.setMaxLines(news ? 4 : 2);
        if (!news) {
            heroOverview.setMaxLines(2);
            Ui.textSize(heroOverview, 12.5f);
            if (!shelfView.isFocused()) {  // titles keep tvOS behaviour: overview only when focused
                heroOverview.animate().cancel();
                heroOverview.setAlpha(0f);
                heroOverview.setVisibility(View.GONE);
            }
        }
        heroTitle.setText(it.title);
        heroTitle.setVisibility(View.VISIBLE);
        heroLogo.setImageDrawable(null);
        heroLogo.setVisibility(View.GONE);
        selectStrip(heroIndex);
        if (!it.pkg.isEmpty()) {  // Continue Watching entry
            List<String> meta = new ArrayList<>();
            meta.add(appLabel(it.pkg));
            if (it.remainingMin > 0) meta.add(it.remainingMin >= 60
                    ? I18n.resourceString(this, R.string.remaining_hours_minutes,
                            it.remainingMin / 60, it.remainingMin % 60)
                    : I18n.resourceString(this, R.string.remaining_minutes, it.remainingMin));
            heroMeta.setText(android.text.TextUtils.join("  \u00B7  ", meta));
            heroOverview.setText(it.overview);
            heroBtnText.setText("\u25B6  " + I18n.resourceString(this, R.string.text_resume_06852b));
            try {
                heroProvider.setImageDrawable(getPackageManager().getApplicationIcon(it.pkg));
                heroProvider.setVisibility(View.VISIBLE);
            } catch (PackageManager.NameNotFoundException e) {
                heroProvider.setVisibility(View.GONE);
            }
            heroBtnIcon.setVisibility(View.GONE);
            if (heroShown && dir != 0) {
                heroInfo.animate().cancel();
                heroInfo.setAlpha(0f);
                heroInfo.setTranslationX(dp(28) * dir);
                heroInfo.animate().withLayer().alpha(1f).translationX(0).setDuration(520).setInterpolator(EASE).start();
            }
            return;
        }
        if ("news".equals(it.type)) {
            // News: section and newsroom, how long ago. No button: stories are read on the shelf.
            String age = News.age(this, it.published);
            heroMeta.setText(it.genres + (age.isEmpty() ? "" : "  \u00B7  " + age));
            heroOverview.setText(it.overview);
            // Stories are for reading: the summary stays visible, up to four lines.
            heroOverview.setMaxLines(4);
            Ui.textSize(heroOverview, 13.5f);
            heroOverview.animate().cancel();
            heroOverview.setVisibility(it.overview.isEmpty() ? View.GONE : View.VISIBLE);
            heroOverview.setAlpha(0.85f);
            heroProvider.setVisibility(View.GONE);
            heroBtnIcon.setVisibility(View.GONE);
            if (heroShown && dir != 0) {
                heroInfo.animate().cancel();
                heroInfo.setAlpha(0f);
                heroInfo.setTranslationX(dp(28) * dir);
                heroInfo.animate().withLayer().alpha(1f).translationX(0).setDuration(520).setInterpolator(EASE).start();
            }
            return;
        }
        List<String> meta = new ArrayList<>();
        if (!it.year.isEmpty()) meta.add(it.year);
        meta.add(I18n.resourceString(this, it.type.equals("tv") ? R.string.badge_series : R.string.badge_movie));
        if (!it.genres.isEmpty()) meta.add(it.genres);
        if (it.rating > 0) meta.add(String.format(java.util.Locale.US, "\u2605 %.1f", it.rating));
        heroMeta.setText(String.join("  \u00B7  ", meta));
        heroOverview.setText(it.overview);
        Suggestions.Provider p = it.provider(this);
        heroBtnText.setText(p != null && !Suggestions.installed(this, p.pkg) ? I18n.resourceString(this, R.string.text_get) : "\u25B6  " + I18n.resourceString(this, R.string.text_open_55abf9));
        int icon = p == null ? 0 : getResources().getIdentifier("provider_" + p.jwShort, "drawable", getPackageName());
        heroProvider.setImageResource(icon);
        heroProvider.setVisibility(icon == 0 ? View.GONE : View.VISIBLE);
        heroBtnIcon.setVisibility(View.GONE);
        if (logo != null) {
            heroLogo.setImageBitmap(logo);
            heroLogo.setVisibility(View.VISIBLE);
            heroTitle.setVisibility(View.GONE);
        }
        if (heroShown && dir != 0) {
            // Text glides in from the side you pressed, like the artwork.
            heroInfo.animate().cancel();
            heroInfo.setAlpha(0f);
            heroInfo.setTranslationX(dp(28) * dir);
            heroInfo.animate().withLayer().alpha(1f).translationX(0).setDuration(520).setInterpolator(EASE).start();
        }
    }

    /**
     * Artwork transition (tvOS carousel): the new image slides in from the side you pressed and
     * fades up over the old one, which drifts the other way and fades out.
     */
    void crossfadeHero(Bitmap bd, int dir) {
        ImageView next = heroBack;
        heroBack = heroFront;
        heroFront = next;
        ImageView old = heroBack;
        next.animate().cancel();
        next.setImageBitmap(bd);
        float target = heroShown ? 1f : 0f;
        if (dir == 0 || !heroShown) {
            next.setTranslationX(0);
            next.setAlpha(target);
            old.setAlpha(0f);
            return;
        }
        next.setTranslationX(screenW * 0.12f * dir);
        next.setAlpha(0f);
        next.animate().translationX(0).alpha(1f).setDuration(650).setInterpolator(EASE).start();
        old.animate().cancel();
        old.animate().translationX(-screenW * 0.06f * dir).alpha(0f).setDuration(650)
                .setInterpolator(EASE).withEndAction(() -> old.setTranslationX(0)).start();
    }

    /** Carousel focused: the dock slides away and the artwork takes the whole screen (tvOS Top Shelf). */
    boolean heroRequested;

    ImageView avatarView, ccButton, refreshButton, searchButton, classicWeatherButton, netIcon;
    View timeChipView;
    TextClock statusClock;

    LinearLayout classicCwBox, classicCwRow;
    TextView classicCwHeader;
    android.widget.HorizontalScrollView classicCwScroll;
    final List<View> classicCwCards = new ArrayList<>();
    FrameLayout classicDashboardBox;
    final List<View> classicDashboardCards = new ArrayList<>();
    int focusedClassicDashboardIdx = 0;
    String activeClassicCwPkg = null;
    int classicCwLoadGen = 0;
    int pendingClassicCwFocusSlot = -1;

    void buildClassicShelfOverlays(FrameLayout shelf) {
        if (shelf == null) return;
        classicCwBox = new LinearLayout(this);
        classicCwBox.setOrientation(LinearLayout.VERTICAL);
        classicCwBox.setClipChildren(false);
        classicCwBox.setClipToPadding(false);
        classicCwBox.setVisibility(View.GONE);
        classicCwBox.setAlpha(0f);

        classicCwHeader = text(12f, Ui.font(this, "semibold"), 0.88f);
        classicCwHeader.setText(I18n.resourceString(this, R.string.text_continue_watching_5df929));
        classicCwHeader.setLetterSpacing(0.01f);
        classicCwHeader.setShadowLayer(dp(8), 0, dp(2), 0xCC000000);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.leftMargin = dp(14);
        hlp.bottomMargin = dp(4);
        classicCwBox.addView(classicCwHeader, hlp);

        classicCwScroll = new android.widget.HorizontalScrollView(this) {
            @Override public boolean executeKeyEvent(KeyEvent event) { return false; }
        };
        classicCwScroll.setHorizontalScrollBarEnabled(false);
        classicCwScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        classicCwScroll.setClipChildren(false);
        classicCwScroll.setClipToPadding(false);

        classicCwRow = new LinearLayout(this);
        classicCwRow.setOrientation(LinearLayout.HORIZONTAL);
        classicCwRow.setClipChildren(false);
        classicCwRow.setClipToPadding(false);
        int padH = dp(14);
        int padTop = dp(10);
        int padBot = dp(16);
        classicCwRow.setPadding(padH, padTop, side, padBot);
        classicCwScroll.addView(classicCwRow, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        classicCwBox.addView(classicCwScroll, new LinearLayout.LayoutParams(
                screenW - (side - padH), ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams wlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        wlp.leftMargin = side - padH;
        wlp.bottomMargin = dp(14);
        shelf.addView(classicCwBox, wlp);

        if (!Scenes.isScenesLook(this)) {
            rebuildClassicDashboardBox(shelf);
        }
    }

    void rebuildClassicDashboardBox(FrameLayout shelf) {
        if (shelf == null) return;
        if (classicDashboardBox != null) {
            shelf.removeView(classicDashboardBox);
        }
        classicDashboardBox = HomeDashboard.buildRow(
                this, unit, screenW, side, classicDashboardCards, glassSource);
        for (int i = 0; i < classicDashboardCards.size(); i++) {
            final int cardIdx = i;
            final View card = classicDashboardCards.get(i);
            final View.OnFocusChangeListener prev = card.getOnFocusChangeListener();
            card.setOnFocusChangeListener((v, has) -> {
                if (has) focusedClassicDashboardIdx = cardIdx;
                if (prev != null) prev.onFocusChange(v, has);
            });
        }
        if (focusedClassicDashboardIdx >= classicDashboardCards.size()) {
            focusedClassicDashboardIdx = Math.max(0, classicDashboardCards.size() - 1);
        }
        classicDashboardBox.setVisibility(View.GONE);
        classicDashboardBox.setAlpha(0f);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        dlp.bottomMargin = dp(16);
        shelf.addView(classicDashboardBox, dlp);
    }

    void focusRememberedClassicDashboardCard() {
        if (classicDashboardCards.isEmpty()) return;
        int idx = Math.max(0, Math.min(focusedClassicDashboardIdx, classicDashboardCards.size() - 1));
        focusedClassicDashboardIdx = idx;
        View target = classicDashboardCards.get(idx);
        if (idx == 0) {
            android.view.ViewParent p = target.getParent();
            while (p instanceof View) {
                if (p instanceof android.widget.HorizontalScrollView) {
                    ((android.widget.HorizontalScrollView) p).smoothScrollTo(0, 0);
                    break;
                }
                p = p.getParent();
            }
        }
        target.requestFocus();
    }

    void refreshClassicDashboard() {
        if (shelfView != null) {
            rebuildClassicDashboardBox(shelfView);
            syncClassicTopShelfForIndex(focusedIndex);
        }
    }

    void onClassicNonAppFocused() {
        if (Scenes.isScenesLook(this) || folderMode) return;
        activeClassicCwPkg = null;
        hideClassicCw();
        showClassicDashboard();
    }

    void syncClassicTopShelfForIndex(int index) {
        if (Scenes.isScenesLook(this) || folderMode) {
            activeClassicCwPkg = null;
            hideClassicCw();
            hideClassicDashboard();
            return;
        }
        if (statusFocused() || (weatherCard != null && weatherCard.isFocused())) {
            onClassicNonAppFocused();
            return;
        }
        // Do not show Continue Watching for apps below the dock row
        if (index >= Math.max(1, currentDockCols)) {
            activeClassicCwPkg = null;
            hideClassicCw();
            if (HomeDashboard.isShowWhenNoCw(this)) {
                showClassicDashboard();
            } else {
                hideClassicDashboard();
            }
            return;
        }
        AppEntry a = (index >= 0 && index < shown.size()) ? shown.get(index) : null;
        if (a == null || isSettings(a) || FOLDER_KEY.equals(a.key) || INPUTS_KEY.equals(a.key)
                || a.pkg == null || a.pkg.isEmpty()) {
            onClassicNonAppFocused();
            return;
        }
        if (!cwEnabled()) {
            activeClassicCwPkg = null;
            hideClassicCw();
            if (HomeDashboard.isShowWhenNoCw(this)) {
                showClassicDashboard();
            } else {
                hideClassicDashboard();
            }
            return;
        }
        showClassicCwForPackage(a.pkg);
    }

    void showClassicDashboard() {
        if (!HomeDashboard.isAnyEnabled(this) || folderMode) {
            hideClassicDashboard();
            return;
        }
        if ((classicDashboardBox == null || classicDashboardCards.isEmpty()) && shelfView != null) {
            rebuildClassicDashboardBox(shelfView);
        }
        if (classicDashboardBox == null || classicDashboardCards.isEmpty()) return;
        classicDashboardBox.animate().cancel();
        if (classicDashboardBox.getVisibility() != View.VISIBLE) {
            classicDashboardBox.setVisibility(View.VISIBLE);
            classicDashboardBox.setAlpha(0f);
            classicDashboardBox.setTranslationY(dp(8));
        }
        classicDashboardBox.animate().alpha(1f).translationY(0f).setDuration(210).setInterpolator(EASE).start();
    }

    void hideClassicDashboard() {
        if (classicDashboardBox == null || classicDashboardBox.getVisibility() != View.VISIBLE) return;
        classicDashboardBox.animate().cancel();
        classicDashboardBox.setAlpha(0f);
        classicDashboardBox.setVisibility(View.GONE);
    }

    void hideClassicCw() {
        classicCwLoadGen++;
        if (classicCwBox == null || classicCwBox.getVisibility() != View.VISIBLE) return;
        classicCwBox.animate().cancel();
        classicCwBox.setAlpha(0f);
        classicCwBox.setVisibility(View.GONE);
    }

    void showClassicCwForPackage(String pkg) {
        if (sceneHome == null || classicCwBox == null || pkg == null || pkg.isEmpty()) {
            hideClassicCw();
            if (HomeDashboard.isShowWhenNoCw(this)) showClassicDashboard();
            else hideClassicDashboard();
            return;
        }
        if (!cwEnabled()) {
            activeClassicCwPkg = null;
            hideClassicCw();
            if (HomeDashboard.isShowWhenNoCw(this)) showClassicDashboard();
            else hideClassicDashboard();
            return;
        }
        if (pkg.equals(activeClassicCwPkg) && classicCwBox.getVisibility() == View.VISIBLE && !classicCwCards.isEmpty()) {
            hideClassicDashboard();
            return;
        }
        if (!HomeDashboard.isShowWhenNoCw(this)) {
            hideClassicDashboard();
        }
        activeClassicCwPkg = pkg;
        final int gen = ++classicCwLoadGen;
        io.execute(() -> {
            List<SceneHome.WatchCardData> list = sceneHome.loadWatchCardsForPackage(pkg);
            handler.post(() -> {
                if (gen != classicCwLoadGen || !pkg.equals(activeClassicCwPkg) || folderMode || Scenes.isScenesLook(this)) {
                    return;
                }
                int restoreSlot = pendingClassicCwFocusSlot;
                pendingClassicCwFocusSlot = -1;
                classicCwRow.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                classicCwRow.removeAllViews();
                classicCwCards.clear();
                if (list.isEmpty()) {
                    classicCwRow.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
                    classicCwBox.animate().cancel();
                    classicCwBox.setAlpha(0f);
                    classicCwBox.setVisibility(View.GONE);
                    if (HomeDashboard.isShowWhenNoCw(this)) {
                        showClassicDashboard();
                    } else {
                        hideClassicDashboard();
                    }
                    if (restoreSlot >= 0) {
                        focusIndex(focusedIndex);
                    }
                    return;
                }
                hideClassicDashboard();
                if (classicCwHeader != null) {
                    classicCwHeader.setText(I18n.resourceString(this, R.string.text_continue_watching_5df929));
                }
                int cardW = dp(SceneHome.SHELF_CARD_W_DP);
                int cardH = dp(SceneHome.SHELF_CARD_H_DP);
                int cardGap = dp(SceneHome.SHELF_CARD_GAP_DP);
                for (int idx = 0; idx < list.size() && idx < SceneHome.MAX_SHELF_ITEMS; idx++) {
                    final int cardIndex = idx;
                    SceneHome.WatchCardData item = list.get(idx);
                    View card = sceneHome.buildWatchCard(item, cardIndex, cardW, cardH, (v, has) -> {
                        if (has && classicCwScroll != null) {
                            int scrollX = Math.max(0, v.getLeft() - dp(32));
                            classicCwScroll.smoothScrollTo(scrollX, 0);
                        }
                    });
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(cardW, cardH);
                    if (idx > 0) clp.leftMargin = cardGap;
                    classicCwRow.addView(card, clp);
                    classicCwCards.add(card);
                }
                if (classicCwScroll != null) classicCwScroll.scrollTo(0, 0);
                classicCwRow.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
                if (restoreSlot >= 0 && !classicCwCards.isEmpty()) {
                    classicCwCards.get(Math.min(restoreSlot, classicCwCards.size() - 1)).requestFocus();
                }
                classicCwBox.animate().cancel();
                if (classicCwBox.getVisibility() != View.VISIBLE) {
                    classicCwBox.setVisibility(View.VISIBLE);
                    classicCwBox.setAlpha(0f);
                    classicCwBox.setTranslationY(dp(8));
                }
                classicCwBox.animate().alpha(1f).translationY(0f).setDuration(210).setInterpolator(EASE).start();
            });
        });
    }

    void refreshClassicCwAfterRemove(String pkg, int focusSlot) {
        activeClassicCwPkg = null;
        pendingClassicCwFocusSlot = Math.max(0, focusSlot);
        syncClassicTopShelfForIndex(focusedIndex);
    }

    void updateStatusClockFormat() {
        if (statusClock == null) return;
        String fmt = Scenes.isClock24h(this) ? "H:mm" : "h:mm a";
        statusClock.setFormat12Hour(fmt);
        statusClock.setFormat24Hour(fmt);
    }
    /** The search screen while it is open (its layer is also pickerLayer, so Home and idle treat it as an overlay). */
    SearchPanel search;
    android.net.ConnectivityManager.NetworkCallback netCallback;
    WeatherView weatherCard;
    LiquidGlass weatherGlass;
    int avatarSize;
    FrameLayout pickerLayer;
    NotificationsPanel activeNotificationsPanel;

    void detachNotificationsPanel() {
        if (activeNotificationsPanel != null) {
            activeNotificationsPanel.detach();
            activeNotificationsPanel = null;
        }
    }
    BroadcastReceiver wakeReceiver;

    /** Top shelf content: "suggest" (carousel) or "continue" (Continue Watching). */
    String shelfMode;
    LinearLayout switcher;
    TextView tabSuggest, tabContinue;
    GradientDrawable tabSuggestBg, tabContinueBg;
    LinearLayout heroStrip;
    TextView shelfEmpty;

    void heroFocused(boolean has) {
        if (has && !heroRequested) {
            // Android parked focus here on its own (startup/rebuild): hand it back to the dock.
            handler.post(() -> focusIndex(Math.min(focusedIndex, Math.max(0, tiles.size() - 1))));
            return;
        }
        if (!has) heroRequested = false;
        if (has) {
            setHeroShown(true);
            heroButton.animate().scaleX(1.08f).scaleY(1.08f).setDuration(220).setInterpolator(LIFT).start();
            heroButton.setElevation(dp(10));
            heroBtnBg.setColor(0xFFFFFFFF);
            heroBtnText.setTextColor(0xFF111114);
            scroll.smoothScrollTo(0, 0);
            scroll.animate().translationY(screenH - shelfH + dp(30)).setDuration(380).setInterpolator(EASE)
                    .setUpdateListener(null).withEndAction(this::invalidateGlass).start();
            heroInfo.animate().translationY(0).setDuration(380).setInterpolator(EASE).start();
            heroDots.animate().translationY(0).setDuration(380).setInterpolator(EASE).start();
            heroOverview.setVisibility(View.VISIBLE);
            heroButton.setVisibility(heroIsNews() ? View.GONE : View.VISIBLE);
            heroRemove.setVisibility(heroIsContinue() ? View.VISIBLE : View.GONE);
            heroRemove.setAlpha(1f);
            if (continueMode() && heroStrip.getChildCount() > 0) heroStrip.setVisibility(View.VISIBLE);
            heroOverview.animate().alpha(0.85f).setDuration(320).setStartDelay(80).start();
            heroButton.animate().alpha(1f).setDuration(320).setStartDelay(80).start();
            handler.removeCallbacks(heroAdvance);
        } else {
            heroButton.animate().scaleX(1f).scaleY(1f).setDuration(180).start();
            heroButton.setElevation(0);
            heroBtnBg.setColor(0x47FFFFFF);
            heroBtnText.setTextColor(Color.WHITE);
            scroll.animate().translationY(0).setDuration(340).setInterpolator(EASE)
                    .setUpdateListener(null).withEndAction(this::invalidateGlass).start();
            heroInfo.animate().translationY(heroInfoRestY()).setDuration(340).setInterpolator(EASE).start();
            heroDots.animate().translationY(heroDotsRestY()).setDuration(340).setInterpolator(EASE).start();
            if (!heroIsNews()) {
                heroOverview.animate().alpha(0f).setDuration(160).setStartDelay(0)
                        .withEndAction(() -> heroOverview.setVisibility(View.GONE)).start();
            }
            heroButton.animate().alpha(0f).setDuration(160).setStartDelay(0)
                    .withEndAction(() -> heroButton.setVisibility(View.GONE)).start();
            if (removeSelected) selectRemove(false);
            heroRemove.setVisibility(View.GONE);
            heroStrip.setVisibility(View.GONE);
            scheduleAdvance();
        }
    }

    boolean heroIsContinue() {
        return heroIndex >= 0 && heroIndex < heroItems.size() && !heroItems.get(heroIndex).pkg.isEmpty();
    }

    /** Moves the highlight between Resume and Remove (the carousel keeps focus). */
    void selectRemove(boolean on) {
        removeSelected = on;
        heroBtnBg.setColor(on ? 0x47FFFFFF : 0xFFFFFFFF);
        heroBtnText.setTextColor(on ? Color.WHITE : 0xFF111114);
        heroRemoveBg.setColor(on ? 0xFFFFFFFF : 0x47FFFFFF);
        heroRemove.setTextColor(on ? 0xFF111114 : Color.WHITE);
        heroButton.animate().scaleX(on ? 1f : 1.08f).scaleY(on ? 1f : 1.08f).setDuration(180).start();
        heroRemove.animate().scaleX(on ? 1.08f : 1f).scaleY(on ? 1.08f : 1f).setDuration(180).start();
    }

    void removeHeroItem(Suggestions.Item it) {
        MediaWatchService.Store.remove(this, it.key);
        selectRemove(false);
        lastCwSig = "";
        heroVersion = -1;
        toast(I18n.resourceString(this, R.string.message_removed, it.title));
        loadHero();
    }

    /** News stories have no button: they are read right on the shelf. */
    boolean heroIsNews() {
        return heroIndex >= 0 && heroIndex < heroItems.size() && "news".equals(heroItems.get(heroIndex).type);
    }

    /** Carousel and capsule navigation: LEFT/RIGHT browse, OK opens, UP/DOWN move between capsule, carousel and dock. */
    boolean heroKeys(KeyEvent ev) {
        if (moveIndex >= 0) return false;
        int k = ev.getKeyCode();
        boolean down = ev.getAction() == KeyEvent.ACTION_DOWN;
        View f = getCurrentFocus();
        boolean heroActive = shelfView.isFocusable() && !folderMode;
        if (f == shelfView) {
            switch (k) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (down) {
                        if (removeSelected) selectRemove(false);
                        else heroStep(-1, true);
                    }
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (down) {
                        if (!removeSelected && heroIsContinue()) selectRemove(true);
                        else heroStep(1, true);
                    }
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                    if (!down && !heroItems.isEmpty()) {
                        if (removeSelected) removeHeroItem(heroItems.get(heroIndex));
                        else openHeroItem(heroItems.get(heroIndex));
                    }
                    return true;
                case KeyEvent.KEYCODE_MENU:
                    if (!down && !heroItems.isEmpty() && !heroItems.get(heroIndex).pkg.isEmpty()) {
                        Suggestions.Item it = heroItems.get(heroIndex);
                        List<String> l = new ArrayList<>();
                        List<Runnable> act = new ArrayList<>();
                        l.add(I18n.resourceString(this, R.string.text_resume_06852b));
                        act.add(() -> openHeroItem(it));
                        l.add(I18n.resourceString(this, R.string.text_remove_from_continue_watching));
                        act.add(() -> {
                            MediaWatchService.Store.remove(this, it.key);
                            heroItems = new ArrayList<>();
                            loadHero();
                        });
                        showMenu(heroButton, it.title, l, act, 1);
                    }
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP: if (down) focusTop(); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_BACK:
                    if (down) focusIndex(Math.min(focusedIndex, Math.max(1, currentDockCols) - 1));
                    return true;
                default: return false;
            }
        }
        if (f == switcher) {
            switch (k) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (down) {
                        if (continueMode()) setShelfMode("suggest");
                        else if (weatherShown()) weatherCard.requestFocus();
                    }
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    // Past the last tab, Right continues to the status row (Control Center).
                    if (down) {
                        if (continueMode()) ccButton.requestFocus();
                        else setShelfMode("continue");
                    }
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                    if (!down) setShelfMode(continueMode() ? "suggest" : "continue");
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP: if (down) ccButton.requestFocus(); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_BACK:
                    if (down) {
                        if (heroActive) {
                            heroRequested = true;
                            shelfView.requestFocus();
                        } else {
                            focusIndex(Math.min(focusedIndex, Math.max(1, currentDockCols) - 1));
                        }
                    }
                    return true;
                default: return false;
            }
        }
        if (f == classicWeatherButton || f == refreshButton || f == searchButton || f == ccButton || f == avatarView) {
            // Status row, left to right: Weather (if Big Clock), Refresh, Search, Control Center, profile.
            if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down) {
                    if (f == avatarView) ccButton.requestFocus();
                    else if (f == ccButton) {
                        if (searchButton != null && searchButton.getVisibility() == View.VISIBLE) {
                            searchButton.requestFocus();
                        } else {
                            refreshButton.requestFocus();
                        }
                    } else if (f == searchButton) refreshButton.requestFocus();
                    else if (f == refreshButton && classicWeatherButton != null && classicWeatherButton.getVisibility() == View.VISIBLE) {
                        classicWeatherButton.requestFocus();
                    } else if (switcher.getVisibility() == View.VISIBLE) switcher.requestFocus();
                    else if (weatherShown()) weatherCard.requestFocus();
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down) {
                    if (f == classicWeatherButton) refreshButton.requestFocus();
                    else if (f == refreshButton) {
                        if (searchButton != null && searchButton.getVisibility() == View.VISIBLE) {
                            searchButton.requestFocus();
                        } else {
                            ccButton.requestFocus();
                        }
                    } else if (f == searchButton) ccButton.requestFocus();
                    else if (f == ccButton && avatarView != null && avatarView.getVisibility() == View.VISIBLE) avatarView.requestFocus();
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_BACK) {
                if (down) focusBelowStatus();
                return true;
            }
            return k == KeyEvent.KEYCODE_DPAD_UP;
        }
        if (f == weatherCard) {
            switch (k) {
                case KeyEvent.KEYCODE_DPAD_RIGHT: if (down) focusTop(); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_BACK:
                    if (down) {
                        focusBelowStatus();
                    }
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    return true;
                default: return false;
            }
        }
        int dashIdx = classicDashboardCards.indexOf(f);
        if (dashIdx >= 0) {
            if (HomeDashboard.isMovingWidget()) {
                if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (down) HomeDashboard.moveActiveWidget(this, -1);
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (down) HomeDashboard.moveActiveWidget(this, 1);
                    return true;
                }
                if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (down) HomeDashboard.endMovingWidget(this);
                    return true;
                }
            }
            if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down && dashIdx > 0) classicDashboardCards.get(dashIdx - 1).requestFocus();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down && dashIdx + 1 < classicDashboardCards.size()) classicDashboardCards.get(dashIdx + 1).requestFocus();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_UP) {
                if (down) focusTop();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_BACK) {
                if (down) focusIndex(Math.min(focusedIndex, Math.max(1, currentDockCols) - 1));
                return true;
            }
            return false;
        }
        int cwIdx = classicCwCards.indexOf(f);
        if (cwIdx >= 0) {
            if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down && cwIdx > 0) classicCwCards.get(cwIdx - 1).requestFocus();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down && cwIdx + 1 < classicCwCards.size()) classicCwCards.get(cwIdx + 1).requestFocus();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_UP) {
                if (down) focusTop();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_BACK) {
                if (down) focusIndex(Math.min(focusedIndex, Math.max(1, currentDockCols) - 1));
                return true;
            }
            if (k == KeyEvent.KEYCODE_MENU) {
                if (!down && sceneHome != null && f.getTag() instanceof SceneHome.WatchCardData) {
                    SceneHome.WatchCardData item = (SceneHome.WatchCardData) f.getTag();
                    sceneHome.showWatchCardMenu(f, item);
                    activeClassicCwPkg = null;
                }
                return true;
            }
            return false;
        }
        int i = tiles.indexOf(f);
        if (i >= 0) {
            int cols = Math.max(1, currentDockCols);
            if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down && i > 0) focusIndex(i - 1);
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down && i + 1 < tiles.size()) focusIndex(i + 1);
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_UP) {
                if (down) {
                    if (i < cols) {
                        if (!folderMode && classicDashboardBox != null && classicDashboardBox.getVisibility() == View.VISIBLE
                                && !classicDashboardCards.isEmpty()) {
                            focusRememberedClassicDashboardCard();
                        } else if (!folderMode && classicCwBox != null && classicCwBox.getVisibility() == View.VISIBLE
                                && !classicCwCards.isEmpty()) {
                            classicCwCards.get(0).requestFocus();
                        } else if (heroActive) {
                            heroRequested = true;
                            shelfView.requestFocus();
                        } else {
                            focusTop();
                        }
                    } else {
                        focusIndex(i - cols);
                    }
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) {
                    int curGridRow = i / cols;
                    int totalGridRows = (tiles.size() + cols - 1) / cols;
                    if (curGridRow + 1 < totalGridRows) {
                        focusIndex(Math.min(i + cols, tiles.size() - 1));
                    }
                }
                return true;
            }
        }
        return false;
    }

    void openHeroItem(Suggestions.Item it) {
        if ("news".equals(it.type)) return;  // news is read on the shelf; there is nothing to open
        if (it.pkg.isEmpty()) {
            Suggestions.open(this, it);
            return;
        }
        MediaWatchService.Store.openContinueItem(this, it, () -> {
            for (AppEntry e : all.values()) {
                if (it.pkg.equals(e.pkg) && e.launch != null) {
                    launchAnimated(heroButton, e);
                    return;
                }
            }
            Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(it.pkg);
            if (i == null) i = getPackageManager().getLaunchIntentForPackage(it.pkg);
            if (i != null) {
                showLaunchDim();
                Suggestions.start(this, i);
                overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit);
                final String pkg = it.pkg;
                io.execute(() -> noteLaunched(pkg));
            }
        });
    }

    // ---------------------------------------------------------------- focus sway

    ValueAnimator sway;
    View swayView;

    /** Slow elliptical tilt of the focused card with the highlight drifting against it. */
    void startSway(View v, View glare) {
        if (moveIndex >= 0 || !v.hasFocus() && !v.isFocused()) return;
        stopSway(swayView);
        swayView = v;
        sway = ValueAnimator.ofFloat(0f, (float) (2 * Math.PI));
        sway.setDuration(5200);
        sway.setRepeatCount(ValueAnimator.INFINITE);
        sway.setInterpolator(new android.view.animation.LinearInterpolator());
        sway.addUpdateListener(an -> {
            float t = (float) an.getAnimatedValue();
            float sin = (float) Math.sin(t), cos = (float) Math.cos(t);
            v.setRotationY(2.2f * sin);
            v.setRotationX(-1.4f * cos);
        });
        sway.start();
    }

    void stopSway(View v) {
        if (sway != null && (v == null || v == swayView)) {
            sway.cancel();
            sway = null;
            if (swayView != null) {
                swayView.animate().rotationX(0).rotationY(0).setDuration(160).start();
            }
            swayView = null;
        }
    }

    // ---------------------------------------------------------------- launch

    View launchDimView;

    /**
     * Immediately halts all launcher animations and timers before starting an external app
     * (cleanyourtv style) so 100% of CPU/GPU goes to the opening app and WindowManager transition.
     */
    void prepareForAppLaunch() {
        stopSway(null);
        if (!folderMode && prefs != null) {
            prefs.edit().putInt("last_classic_idx", focusedIndex).apply();
        }
        if (sceneHome != null) sceneHome.sceneView.stop();
        if (scroll != null) scroll.animate().cancel();
        if (heroFront != null) heroFront.animate().cancel();
        if (heroBack != null) heroBack.animate().cancel();
        if (heroInfo != null) heroInfo.animate().cancel();
        if (heroDots != null) heroDots.animate().cancel();
        if (chevron != null) chevron.animate().cancel();
        handler.removeCallbacks(shelfUpdate);
        handler.removeCallbacks(heroAdvance);
        handler.removeCallbacks(weatherTick);
        handler.removeCallbacks(idleRunnable);
    }

    void showLaunchDim() {
        prepareForAppLaunch();
        if (launchDimView != null) {
            launchDimView.animate().cancel();
            launchDimView.setVisibility(View.VISIBLE);
            launchDimView.setAlpha(0f);
            launchDimView.animate()
                    .withLayer()
                    .alpha(1f)
                    .setDuration(150)
                    .setInterpolator(EASE)
                    .start();
        }
    }

    void clearLaunchDim() {
        if (launchDimView != null) {
            launchDimView.animate().cancel();
            launchDimView.setAlpha(0f);
            launchDimView.setVisibility(View.GONE);
        }
    }

    /**
     * Launches the selected app with a fast 60fps zoom-out + screen dim transition.
     */
    void launchAnimated(View tile, AppEntry a) {
        if (INPUTS_KEY.equals(a.key)) {
            ControlPanelOverlay.openInputs(this, () -> showInputs(tile));
            return;
        }
        if (a == null || a.launch == null) return;
        PinLock.guardAppLaunch(this, a.pkg, a.label, () -> performLaunchAnimated(tile, a));
    }

    private void performLaunchAnimated(View tile, AppEntry a) {
        if (a == null || a.launch == null) return;
        try {
            showLaunchDim();
            startActivity(a.launch);
            overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit);
            final String pkg = a.pkg;
            lastLaunchedPkg = pkg;
            io.execute(() -> noteLaunched(pkg));
        } catch (ActivityNotFoundException | SecurityException e) {
            clearLaunchDim();
            if (Scenes.isScenesLook(this) && sceneHome != null) sceneHome.sceneView.start();
            toast(I18n.resourceString(this, R.string.message_cannot_open_app, a.label));
        }
    }

    /** Coming back to Home after a launch: the card fades away and the grid zooms back in. */
    void finishLaunchReturn() {
        View ov = launchOverlay;
        View tile = launchTile;
        launchOverlay = null;
        launchTile = null;
        if (ov == null) return;
        handler.removeCallbacksAndMessages(null);

        scroll.setScaleX(1.06f);
        scroll.setScaleY(1.06f);
        scroll.animate().withLayer().scaleX(1f).scaleY(1f).alpha(1f).setDuration(420).setInterpolator(EASE)
                .setUpdateListener(null).withEndAction(this::invalidateGlass).start();
        clockBox.animate().alpha(clockAlpha()).setDuration(420).start();
        switcher.animate().alpha(folderMode ? 0f : clockAlpha()).setDuration(420).start();
        weatherCard.animate().alpha(weatherAlpha()).setDuration(420).start();
        if (tile != null) tile.animate().alpha(1f).setDuration(300).start();
        ov.animate().withLayer().alpha(0f).scaleX(0.96f).scaleY(0.96f).setDuration(300)
                .setListener(new AnimatorListenerAdapter() {
                    @Override public void onAnimationEnd(Animator animation) {
                        root.removeView(ov);
                    }
                }).start();
        if (tile != null) tile.requestFocus();
    }

    /**
     * The colour the app paints first: its Android 12 splash background, else its window
     * background. Ending the zoom on this colour makes the handoff to the app seamless.
     */
    int launchBackground(AppEntry a, int fallback) {
        ComponentName cn = a.launch.getComponent();
        if (cn == null) return fallback;
        try {
            ActivityInfo ai = getPackageManager().getActivityInfo(cn, 0);
            Context pc = createPackageContext(cn.getPackageName(), 0);
            Resources.Theme theme = pc.getResources().newTheme();
            theme.applyStyle(ai.getThemeResource(), true);
            int[] attrs = Build.VERSION.SDK_INT >= 31
                    ? new int[]{android.R.attr.windowSplashScreenBackground, android.R.attr.windowBackground}
                    : new int[]{android.R.attr.windowBackground};
            TypedArray ta = theme.obtainStyledAttributes(attrs);
            try {
                for (int i = 0; i < attrs.length; i++) {
                    TypedValue v = ta.peekValue(i);
                    if (v == null) continue;
                    int color = 0;
                    if (v.type >= TypedValue.TYPE_FIRST_COLOR_INT && v.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                        color = v.data;
                    } else {
                        Drawable d = ta.getDrawable(i);
                        if (d instanceof ColorDrawable) color = ((ColorDrawable) d).getColor();
                    }
                    if (Color.alpha(color) > 200) return color | 0xFF000000;
                }
            } finally {
                ta.recycle();
            }
        } catch (Exception e) {
            // Theme unreadable: keep the banner colour.
        }
        return fallback;
    }

    static int colorDistance(int x, int y) {
        return Math.abs(Color.red(x) - Color.red(y)) + Math.abs(Color.green(x) - Color.green(y))
                + Math.abs(Color.blue(x) - Color.blue(y));
    }

    static int blendArgb(int x, int y, float t) {
        return Color.argb(
                (int) (Color.alpha(x) + (Color.alpha(y) - Color.alpha(x)) * t),
                (int) (Color.red(x) + (Color.red(y) - Color.red(x)) * t),
                (int) (Color.green(x) + (Color.green(y) - Color.green(x)) * t),
                (int) (Color.blue(x) + (Color.blue(y) - Color.blue(x)) * t));
    }

    static int blend(int x, int y, float t) {
        return Color.rgb(
                (int) (Color.red(x) + (Color.red(y) - Color.red(x)) * t),
                (int) (Color.green(x) + (Color.green(y) - Color.green(x)) * t),
                (int) (Color.blue(x) + (Color.blue(y) - Color.blue(x)) * t));
    }

    /** Colour along the banner's edges, so the zoomed card blends with the banner art. */
    int edgeColor(AppEntry a) {
        Bitmap b = backdropSharp(a, 96, 54);
        int w = b.getWidth() - 3, h = b.getHeight() - 3;
        int[] px = {b.getPixel(2, 2), b.getPixel(w, 2), b.getPixel(2, h), b.getPixel(w, h),
                b.getPixel(w / 2, 2), b.getPixel(w / 2, h)};
        int r = 0, g = 0, bl = 0;
        for (int p : px) {
            r += Color.red(p);
            g += Color.green(p);
            bl += Color.blue(p);
        }
        b.recycle();
        return Color.rgb(r / px.length, g / px.length, bl / px.length);
    }

    String appLabel(String pkg) {
        AppEntry e = null;
        for (AppEntry a : all.values()) if (pkg.equals(a.pkg)) e = a;
        if (e != null) return e.label;
        try {
            return getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0)).toString();
        } catch (PackageManager.NameNotFoundException ex) {
            return pkg;
        }
    }

    /** Up Next strip: one thumbnail per entry with a progress bar; the current one is lifted. */
    void buildStrip(List<Suggestions.Item> items) {
        heroStrip.removeAllViews();
        if (!continueMode()) return;
        for (int i = 0; i < items.size() && i < 8; i++) {
            Suggestions.Item it = items.get(i);
            FrameLayout th = new FrameLayout(this);
            GradientDrawable tbg = new GradientDrawable();
            tbg.setCornerRadius(dp(6));
            tbg.setColor(0x33FFFFFF);
            th.setBackground(tbg);
            th.setOutlineProvider(roundedOutline(new float[]{dp(6)}));
            th.setClipToOutline(true);
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            th.addView(iv, match());
            if (it.progress >= 0) {
                View track = new View(this);
                track.setBackgroundColor(0x4DFFFFFF);
                FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3),
                        Gravity.BOTTOM);
                tlp.setMargins(dp(6), 0, dp(6), dp(5));
                th.addView(track, tlp);
                View bar = new View(this);
                bar.setBackgroundColor(Color.WHITE);
                FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                        Math.max(dp(3), Math.round((dp(100) - dp(12)) * it.progress)), dp(3), Gravity.BOTTOM | Gravity.START);
                blp.setMargins(dp(6), 0, 0, dp(5));
                th.addView(bar, blp);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(100), dp(56));
            lp.rightMargin = dp(10);
            heroStrip.addView(th, lp);
            io.execute(() -> {
                Bitmap b = Suggestions.image(this, it.backdrop, "w300", 240);
                if (b != null) handler.post(() -> iv.setImageBitmap(b));
            });
        }
    }

    void selectStrip(int index) {
        for (int i = 0; i < heroStrip.getChildCount(); i++) {
            View v = heroStrip.getChildAt(i);
            boolean on = i == index;
            v.animate().scaleX(on ? 1.12f : 1f).scaleY(on ? 1.12f : 1f).alpha(on ? 1f : 0.6f).setDuration(220)
                    .setInterpolator(LIFT).start();
        }
    }

    /** Banner rendered sharp, minus a hairline border so anti-aliased edges don't get extended. */
    Bitmap bannerArt(AppEntry a) {
        int w = 640, h = 360, in = 3;
        Bitmap full = backdropSharp(a, w, h);
        Bitmap art = Bitmap.createBitmap(full, in, in, w - 2 * in, h - 2 * in);
        if (art != full) full.recycle();
        return art;
    }

    /**
     * The launch card, drawn in one pass so nothing distorts: a rounded rect that grows from the
     * card's on-screen rect to full screen while its corners flatten. Banner apps draw the banner
     * centre-cropped exactly like the card, with its edge pixels clamped outward, so the whole
     * screen continues the card's own background; the logo settles at ~42% of the screen.
     */
    static class LaunchCard extends Drawable {
        final RectF card;
        final float r0;
        final Bitmap art;
        final Drawable icon;
        final int color0, color1;
        final Paint artPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        final android.graphics.Matrix m = new android.graphics.Matrix();
        final android.graphics.Path clip = new android.graphics.Path();
        final RectF o = new RectF(), br = new RectF();
        float f;

        LaunchCard(RectF card, float r0, Bitmap art, Drawable icon, int color0, int color1) {
            this.card = card;
            this.r0 = r0;
            this.art = art;
            this.icon = icon;
            this.color0 = color0;
            this.color1 = color1;
            if (art != null) {
                artPaint.setShader(new android.graphics.BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            }
        }

        void setProgress(float f) {
            this.f = f;
            invalidateSelf();
        }

        static float lerp(float a, float b, float t) {
            return a + (b - a) * t;
        }

        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            float W = b.width(), H = b.height();
            o.set(lerp(card.left, 0, f), lerp(card.top, 0, f), lerp(card.right, W, f), lerp(card.bottom, H, f));
            float rad = r0 * (1f - f);
            if (art != null) {
                // Banner rect: starts as the card itself, ends centred at 42% of the screen.
                float bw = lerp(card.width(), W * 0.42f, f), bh = lerp(card.height(), H * 0.42f, f);
                br.set(o.centerX() - bw / 2, o.centerY() - bh / 2, o.centerX() + bw / 2, o.centerY() + bh / 2);
                float scale = Math.max(br.width() / art.getWidth(), br.height() / art.getHeight());
                m.setScale(scale, scale);
                m.postTranslate(br.centerX() - art.getWidth() * scale / 2, br.centerY() - art.getHeight() * scale / 2);
                artPaint.getShader().setLocalMatrix(m);
                c.drawRoundRect(o, rad, rad, artPaint);
            } else {
                float t = Math.max(0f, Math.min(1f, (f - 0.55f) / 0.45f));
                fill.setColor(blend(color0, color1, t));
                c.drawRoundRect(o, rad, rad, fill);
                if (icon != null) {
                    float s = lerp(card.height() * 0.55f, H * 0.27f, f);
                    Rect old = icon.copyBounds();
                    icon.setBounds((int) (o.centerX() - s / 2), (int) (o.centerY() - s / 2),
                            (int) (o.centerX() + s / 2), (int) (o.centerY() + s / 2));
                    icon.draw(c);
                    icon.setBounds(old);
                }
            }
        }

        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    Drawable copyOf(Drawable d) {
        Drawable.ConstantState cs = d.getConstantState();
        return cs != null ? cs.newDrawable(getResources()).mutate() : d;
    }

    float clockAlpha() {
        return Math.max(0f, 1f - scroll.getScrollY() / (shelfH * 0.4f));
    }

    // ---------------------------------------------------------------- focus & shelf

    ObjectAnimator scrollAnim;

    void onTileFocused(int index) {
        focusedIndex = index;
        int cols = Math.max(1, currentDockCols);
        setHeroShown(false);
        syncClassicTopShelfForIndex(index);
        int row = index / cols;
        scrollToRow(row);
        handler.removeCallbacks(shelfUpdate);
        handler.postDelayed(shelfUpdate, 90);
    }

    /**
     * Row tops come from the fixed grid geometry rather than getTop(), so this also works right
     * after buildGrid() (e.g. while moving a card), before the new rows have been laid out.
     * Uses an explicit ObjectAnimator on scrollY instead of ScrollView.smoothScrollTo because
     * Android's ScrollView aborts smooth scroll and jumps immediately if called twice within 250ms.
     */
    void scrollToRow(int row) {
        int focusGrowY = Math.round(tileH * (FOCUS_SCALE - 1f) / 2f);
        int dockPadVScaled = focusGrowY + dp(12);
        int rowH = tileH + labelH + gap / 2;
        int rowTop = !hasDock() ? shelfH + row * rowH
                : row == 0 ? shelfH
                : shelfH + tileH + 2 * dockPadVScaled + dockGapBelow() + (row - 1) * rowH;
        int target = Math.max(0, row == 0 ? 0 : rowTop - (int) (screenH * 0.30f));
        int cur = scroll.getScrollY();
        if (scrollAnim != null) {
            scrollAnim.cancel();
            scrollAnim = null;
        }
        if (Math.abs(cur - target) <= 2) {
            scroll.scrollTo(0, target);
            return;
        }
        scrollAnim = ObjectAnimator.ofInt(scroll, "scrollY", cur, target);
        scrollAnim.setDuration(380);
        scrollAnim.setInterpolator(EASE);
        scrollAnim.start();
    }

    void updateShelf(AppEntry a) {
        shelfEntry = a;
    }

    void focusIndex(int i) {
        if (tiles.isEmpty()) return;
        i = Math.max(0, Math.min(i, tiles.size() - 1));
        tiles.get(i).requestFocus();
        focusedIndex = i;
        updateShelf(shown.get(i));
        int cols = Math.max(1, currentDockCols);
        int row = i / cols;
        if (content.isLayoutRequested()) {
            scroll.post(() -> scrollToRow(row));
        }
    }

    void goTop() {
        if (Scenes.isScenesLook(this) && sceneHome != null) {
            if (sceneHome.isSheetOpen()) sceneHome.closeSheet();
            sceneHome.focusDockPreserveState(sceneHome.focusedDockIdx);
            return;
        }
        focusIndex(focusedIndex);
    }

    String currentKey() {
        return focusedIndex >= 0 && focusedIndex < shown.size() ? shown.get(focusedIndex).key : null;
    }

    int indexOfKey(String key) {
        for (int j = 0; j < shown.size(); j++) if (shown.get(j).key.equals(key)) return j;
        return -1;
    }

    // ---------------------------------------------------------------- folder of hidden apps

    AppEntry folderEntry() {
        AppEntry f = new AppEntry();
        f.key = FOLDER_KEY;
        f.label = I18n.resourceString(this, R.string.text_other_apps_bdcc9c);
        f.color = 0xFF3A3A3C;
        f.banner = new BitmapDrawable(getResources(), folderArt());
        f.icon = f.banner;
        return f;
    }

    /** Folder card: dark glass gradient, 3x3 app-grid glyph, title and hidden-app count. */
    Bitmap folderArt() {
        int w = 360, h = 216;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        // tvOS system-icon style: a vivid vertical gradient, white glyph, no words.
        p.setShader(new LinearGradient(0, 0, 0, h, 0xFF6E7BF2, 0xFF3A3FC8, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        int cell = 28, gapPx = 11, grid = cell * 3 + gapPx * 2;
        float gx = (w - grid) / 2f, gy = (h - grid) / 2f;
        Paint sh = new Paint(Paint.ANTI_ALIAS_FLAG);
        sh.setColor(0x33000000);
        sh.setMaskFilter(new android.graphics.BlurMaskFilter(6, android.graphics.BlurMaskFilter.Blur.NORMAL));
        p.setColor(Color.WHITE);
        for (int i = 0; i < 9; i++) {
            float x = gx + (i % 3) * (cell + gapPx), y = gy + (i / 3) * (cell + gapPx);
            c.drawRoundRect(x, y + 3, x + cell, y + cell + 3, 8, 8, sh);
            c.drawRoundRect(x, y, x + cell, y + cell, 8, 8, p);
        }
        return b;
    }

    Bitmap backdropSharp(AppEntry e, int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(e.banner != null ? 0xFF1C1C1E : e.color);
        Drawable d = e.banner != null ? e.banner : e.icon;
        if (d != null) {
            Rect old = d.copyBounds();
            if (e.banner != null) {
                d.setBounds(0, 0, w, h);
            } else {
                int s = h * 6 / 10;
                d.setBounds((w - s) / 2, (h - s) / 2, (w + s) / 2, (h + s) / 2);
            }
            d.draw(c);
            d.setBounds(old);
        }
        return b;
    }

    void enterFolder() {
        if (effectiveOtherApps.isEmpty()) return;
        animateGridSwap(() -> {
            folderMode = true;
            setHeroShown(false);
            hideClassicCw();
            hideClassicDashboard();
            if (!Scenes.isScenesLook(this) && Scenes.isClassicBigClockEnabled(this) && sceneHome != null) {
                sceneHome.sceneView.setAlpha(0f);
            }
            switcher.setAlpha(0f);
            weatherCard.setAlpha(0f);
            shelfEmpty.setAlpha(0f);
            buildGrid();
            shelfEntry = null;
            scroll.scrollTo(0, 0);
            focusIndex(0);
        });
    }

    void exitFolder() {
        animateGridSwap(() -> {
            folderMode = false;
            if (!Scenes.isScenesLook(this) && Scenes.isClassicBigClockEnabled(this) && sceneHome != null) {
                sceneHome.sceneView.animate().alpha(clockAlpha()).setDuration(250).start();
            }
            switcher.animate().alpha(1f).setDuration(250).start();
            weatherCard.animate().alpha(weatherAlpha()).setDuration(250).start();
            buildGrid();
            shelfEntry = null;
            int i = indexOfKey(FOLDER_KEY);
            focusIndex(i >= 0 ? i : 0);
            syncClassicTopShelfForIndex(focusedIndex);
        });
    }

    /** Quick zoom-through between home and folder, so it reads as "opening" the folder. */
    void animateGridSwap(Runnable swap) {
        scroll.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).setDuration(140).setInterpolator(EASE)
                .withEndAction(() -> {
                    swap.run();
                    scroll.setScaleX(1.04f);
                    scroll.setScaleY(1.04f);
                    scroll.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(EASE)
                            .withEndAction(null).start();
                }).start();
    }

    // ---------------------------------------------------------------- keys

    @Override
    public boolean dispatchKeyEvent(KeyEvent ev) {
        if (ambientShowcase) {
            if (ev == null) return true;
            int action = ev.getAction();
            int code = ev.getKeyCode();
            if (action == KeyEvent.ACTION_DOWN) {
                if (android.os.SystemClock.uptimeMillis() - ambientEnterTime > 600L
                        && ev.getRepeatCount() == 0) {
                    ambientDownKeys.add(code);
                }
                return true;
            }
            if (action == KeyEvent.ACTION_UP) {
                if (ambientDownKeys.remove(code)) {
                    exitAmbientShowcase();
                }
                return true;
            }
            return true;
        }
        if (PowerService.instance == null && ButtonMapper.handleKeyEvent(this, ev)) {
            return true;
        }
        if (launchOverlay != null) return true;
        // Idle full-screen carousel: the first press only brings the Home Screen back.
        if (idle) {
            if (ev.getAction() == KeyEvent.ACTION_DOWN) {
                exitIdle();
                swallowUp = true;
            }
            return true;
        }
        if (swallowUp && ev.getAction() == KeyEvent.ACTION_UP) {
            swallowUp = false;
            return true;
        }
        resetIdle();
        if (!replayingBack) navSound(this, ev);  // a replayed Back already clicked
        if (search != null && pickerLayer == search.layer && menuLayer == null) {
            return search.dispatch(ev) || super.dispatchKeyEvent(ev);
        }
        if (AllAppsOverlay.isShowing()) {
            return AllAppsOverlay.handleActivityKeyEvent(ev) || super.dispatchKeyEvent(ev);
        }
        if (pickerLayer == null && menuLayer == null && PinLock.needsBootUnlock(this)) {
            enforceBootProfilePinIfNeeded();
            return true;
        }
        if (pickerLayer == null && menuLayer == null && moveIndex < 0 && keyboardSearch(ev)) return true;
        if (pickerLayer == null && menuLayer == null && moveIndex < 0 && holdBackSearch(ev)) return true;
        if (ev.getKeyCode() == KeyEvent.KEYCODE_SEARCH && pickerLayer == null && menuLayer == null && moveIndex < 0) {
            // The remote's search/mic button: open Search and start listening, like tvOS's Siri button.
            if (ev.getAction() == KeyEvent.ACTION_UP) {
                showSearch(null);
                if (search.mic != null) search.mic.requestFocus();
                search.listen();
            }
            return true;
        }
        if (pickerLayer != null && menuLayer == null) {
            int pk = ev.getKeyCode();
            boolean pd = ev.getAction() == KeyEvent.ACTION_DOWN;
            if (pk == KeyEvent.KEYCODE_BACK) {
                if (!pd && !bootLockActive) closeProfilePicker();
                return true;
            }
            if (pk == KeyEvent.KEYCODE_MENU || pk == KeyEvent.KEYCODE_DEL || pk == KeyEvent.KEYCODE_FORWARD_DEL) {
                if (!pd) {
                    if (activeNotificationsPanel != null
                            && activeNotificationsPanel.handleMenuOrDeleteKey(getCurrentFocus(), pk)) {
                        return true;
                    }
                    if (pk == KeyEvent.KEYCODE_MENU && !bootLockActive) profileMenu(getCurrentFocus());
                }
                return true;
            }
            if (pk == KeyEvent.KEYCODE_DPAD_UP || pk == KeyEvent.KEYCODE_DPAD_DOWN
                    || pk == KeyEvent.KEYCODE_DPAD_LEFT || pk == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (pk == KeyEvent.KEYCODE_DPAD_LEFT
                        && ev.getRepeatCount() > 0
                        && activeNotificationsPanel != null
                        && activeNotificationsPanel.isNotificationCardFocused(getCurrentFocus())) {
                    return true;
                }
                if (pd) {
                    if (activeNotificationsPanel != null && activeNotificationsPanel.handleDpadKey(getCurrentFocus(), pk)) {
                        return true;
                    }
                    pickerMove(pk);
                }
                return true;
            }
            if (pk == KeyEvent.KEYCODE_DPAD_CENTER || pk == KeyEvent.KEYCODE_ENTER || pk == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                View curF = getCurrentFocus();
                if (curF == null || !isDescendantOf(curF, pickerLayer)) {
                    if (pd && !pickerCells.isEmpty()) pickerCells.get(0).requestFocus();
                    return true;
                }
            }
            return super.dispatchKeyEvent(ev);
        }
        if (menuLayer != null) {
            int mk = ev.getKeyCode();
            if (mk == KeyEvent.KEYCODE_BACK || mk == KeyEvent.KEYCODE_MENU || mk == KeyEvent.KEYCODE_ESCAPE) {
                if (ev.getAction() == KeyEvent.ACTION_UP) closeMenu();
                return true;
            }
            return super.dispatchKeyEvent(ev);
        }
        if (sceneHome != null && sceneHome.isSheetOpen()) {
            if (sceneHome.dispatchKey(ev)) return true;
            return super.dispatchKeyEvent(ev);
        }
        if (Scenes.isScenesLook(this) && sceneHome != null) {
            if (sceneHome.dispatchKey(ev)) return true;
            return super.dispatchKeyEvent(ev);
        }
        if (heroKeys(ev)) return true;
        int k = ev.getKeyCode();
        boolean down = ev.getAction() == KeyEvent.ACTION_DOWN;

        if (moveIndex >= 0) {
            int cols = Math.max(1, currentDockCols);
            switch (k) {
                case KeyEvent.KEYCODE_DPAD_LEFT:   if (down) moveTo(moveIndex - 1); return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:  if (down) moveTo(moveIndex + 1); return true;
                case KeyEvent.KEYCODE_DPAD_UP:     if (down) moveTo(moveIndex - cols); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:   if (down) moveTo(moveIndex + cols); return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_BACK:
                case KeyEvent.KEYCODE_ESCAPE:      if (down) endMove(); return true;
                default: return super.dispatchKeyEvent(ev);
            }
        }
        if (k == KeyEvent.KEYCODE_MENU) {
            if (!down) {
                int i = tiles.indexOf(getCurrentFocus());
                if (i >= 0 && !FOLDER_KEY.equals(shown.get(i).key)) showOptions(i);
            }
            return true;
        }
        if (k == KeyEvent.KEYCODE_BACK) {
            if (!down) {
                if (folderMode) exitFolder();
                else goTop();
            }
            return true;
        }
        return super.dispatchKeyEvent(ev);
    }

    // ---------------------------------------------------------------- apps

    static final class AppsSnapshot {
        final Map<String, AppEntry> all = new LinkedHashMap<>();
        final List<AppEntry> apps = new ArrayList<>();
        final List<AppEntry> otherApps = new ArrayList<>();
        final List<AppEntry> hiddenApps = new ArrayList<>();
        List<Inputs.Input> inputs = new ArrayList<>();
    }

    void loadApps() {
        applyAppsSnapshot(collectApps());
    }

    void applyAppsSnapshot(AppsSnapshot snapshot) {
        all.clear();
        all.putAll(snapshot.all);
        apps.clear();
        apps.addAll(snapshot.apps);
        otherApps.clear();
        otherApps.addAll(snapshot.otherApps);
        hiddenApps.clear();
        hiddenApps.addAll(snapshot.hiddenApps);
        inputs = snapshot.inputs != null ? snapshot.inputs : new ArrayList<>();
    }

    AppsSnapshot collectApps() {
        AppsSnapshot snapshot = new AppsSnapshot();
        boolean scenesLook = Scenes.isScenesLook(this);
        PackageManager pm = getPackageManager();
        Set<String> pkgs = new HashSet<>();
        addResolved(pm, Intent.CATEGORY_LEANBACK_LAUNCHER, pkgs, true, scenesLook, snapshot.all);
        addResolved(pm, Intent.CATEGORY_LAUNCHER, pkgs, false, scenesLook, snapshot.all);
        if (!pkgs.contains(TV_SETTINGS)) addSettingsEntry(pm, snapshot.all);
        if (com.techgenius.tvoslauncher.present.Presenter.enabled(this)) addPresentEntry(snapshot.all);
        snapshot.inputs = Inputs.list(this);
        if (Inputs.showCard(this) && (!snapshot.inputs.isEmpty() || ControlPanelOverlay.hasCustomAction(this, ControlPanelOverlay.ACTION_INPUTS))) {
            addInputsEntry(snapshot.all);
        }
        for (AppEntry e : snapshot.all.values()) {
            if (CustomMedia.hasCustomAppIcon(this, e.key, e.pkg)) {
                Bitmap cIcon = CustomMedia.getCustomAppIcon(this, e.key, e.pkg);
                if (cIcon != null && !cIcon.isRecycled()) {
                    e.icon = new BitmapDrawable(getResources(), cIcon);
                    if (!scenesLook) {
                        e.banner = new BitmapDrawable(getResources(), CustomMedia.buildClassicBannerFromCustomIcon(cIcon, e.color));
                    }
                    continue;
                }
            }
            if (!scenesLook && (e.banner == null || TVOS_CARD_PKGS.contains(e.pkg))) {
                e.banner = new BitmapDrawable(getResources(), tvosCard(e));
            }
        }

        Set<String> hidden = prefs.getStringSet(PREF_HIDDEN, Collections.emptySet());
        Set<String> other = prefs.getStringSet(PREF_OTHER, Collections.emptySet());
        Map<String, AppEntry> pool = new LinkedHashMap<>();
        for (AppEntry e : snapshot.all.values()) {
            if (hidden.contains(e.key) || (e.pkg != null && hidden.contains(e.pkg))) {
                snapshot.hiddenApps.add(e);
            } else if (other.contains(e.key) || (e.pkg != null && other.contains(e.pkg))) {
                snapshot.otherApps.add(e);
            } else {
                pool.put(e.key, e);
            }
        }
        Collections.sort(snapshot.hiddenApps, (x, y) -> x.label.compareToIgnoreCase(y.label));
        Collections.sort(snapshot.otherApps, (x, y) -> x.label.compareToIgnoreCase(y.label));

        for (String key : prefs.getString(PREF_ORDER, "").split(",")) {
            AppEntry e = pool.remove(key);
            if (e != null) snapshot.apps.add(e);
        }
        List<AppEntry> rest = new ArrayList<>(pool.values());
        Collections.sort(rest, (x, y) -> {
            int px = priority(x), py = priority(y);
            return px != py ? Integer.compare(px, py) : x.label.compareToIgnoreCase(y.label);
        });
        snapshot.apps.addAll(rest);
        if (!Arrays.asList(prefs.getString(PREF_ORDER, "").split(",")).contains(INPUTS_KEY)) {
            for (int i = 0; i < snapshot.apps.size(); i++) {
                if (INPUTS_KEY.equals(snapshot.apps.get(i).key)) {
                    snapshot.apps.add(0, snapshot.apps.remove(i));
                    break;
                }
            }
        }
        return snapshot;
    }

    /** Fallback Settings tile for TVs whose settings app has no launcher entry. */
    void addSettingsEntry(PackageManager pm, Map<String, AppEntry> target) {
        AppEntry s = new AppEntry();
        s.key = SETTINGS_KEY;
        s.pkg = TV_SETTINGS;
        s.defaultLabel = I18n.resourceString(this, R.string.text_settings);
        s.label = getCustomAppName(this, s.key, s.pkg, s.defaultLabel);
        s.system = true;
        s.launch = new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            s.banner = pm.getApplicationBanner(s.pkg);
            s.icon = pm.getApplicationIcon(s.pkg);
        } catch (PackageManager.NameNotFoundException e) {
            s.icon = getDrawable(android.R.drawable.ic_menu_preferences);
        }
        s.color = 0xFF3A3A3C;
        target.put(s.key, s);
    }

    int priority(AppEntry e) {
        if (INPUTS_KEY.equals(e.key)) return -1;
        if (isSettings(e)) return 2000;
        if (PRESENT_KEY.equals(e.key)) return 1999;
        int i = DEFAULT_ORDER.indexOf(e.pkg);
        return i >= 0 ? i : 1000;
    }

    boolean isSettings(AppEntry e) {
        return SETTINGS_KEY.equals(e.key) || TV_SETTINGS.equals(e.pkg) || PRESENT_KEY.equals(e.key);
    }

    List<Inputs.Input> inputs = new ArrayList<>();

    /** Inputs card: a graphite tvOS-style card with the input glyph; OK opens the input picker. */
    void addInputsEntry(Map<String, AppEntry> target) {
        AppEntry e = new AppEntry();
        e.key = INPUTS_KEY;
        e.pkg = getPackageName();
        e.defaultLabel = I18n.resourceString(this, R.string.text_inputs);
        e.label = getCustomAppName(this, e.key, null, e.defaultLabel);
        e.system = true;
        e.color = 0xFF48484A;
        int w = 360, h = 216;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, h, 0xFF6E6E73, 0xFF2C2C2E, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        Bitmap g = Glyphs.get("input", (int) (h * 0.5f), Color.WHITE);
        c.drawBitmap(g, (w - g.getWidth()) / 2f, (h - g.getHeight()) / 2f, null);
        e.banner = new BitmapDrawable(getResources(), b);
        e.icon = e.banner;
        target.put(e.key, e);
    }

    /** Presentation tile (shown while Presentation mode is on): tvOS-style card. */
    void addPresentEntry(Map<String, AppEntry> target) {
        AppEntry e = new AppEntry();
        e.key = PRESENT_KEY;
        e.pkg = getPackageName();
        e.defaultLabel = I18n.resourceString(this, R.string.text_presentation);
        e.label = getCustomAppName(this, e.key, null, e.defaultLabel);
        e.system = true;
        e.color = 0xFF4370FF;
        e.launch = new Intent(this, com.techgenius.tvoslauncher.present.PresentationActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Bitmap b = com.techgenius.tvoslauncher.present.PresentIcon.banner(360, 216);
        e.banner = new BitmapDrawable(getResources(), b);
        e.icon = e.banner;
        target.put(e.key, e);
    }

    void addResolved(PackageManager pm, String category, Set<String> pkgs, boolean leanback, boolean scenesLook, Map<String, AppEntry> target) {
        Intent q = new Intent(Intent.ACTION_MAIN).addCategory(category);
        for (ResolveInfo ri : pm.queryIntentActivities(q, 0)) {
            ActivityInfo ai = ri.activityInfo;
            if (ai.packageName.equals(getPackageName()) || pkgs.contains(ai.packageName)) continue;
            AppEntry e = new AppEntry();
            ComponentName cn = new ComponentName(ai.packageName, ai.name);
            e.pkg = ai.packageName;
            e.key = cn.flattenToShortString();
            e.defaultLabel = TV_SETTINGS.equals(e.pkg)
                    ? I18n.resourceString(this, R.string.text_settings)
                    : ri.loadLabel(pm).toString();
            e.label = getCustomAppName(this, e.key, e.pkg, e.defaultLabel);
            e.banner = (leanback && !scenesLook) ? ai.loadBanner(pm) : null;
            e.icon = ri.loadIcon(pm);
            e.color = tintFrom(e.icon);
            e.system = (ai.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            Intent launch = new Intent(Intent.ACTION_MAIN)
                    .setComponent(cn)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            if (leanback) launch.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
            e.launch = launch;
            target.put(e.key, e);
            pkgs.add(e.pkg);
        }
    }

    /** Average colour of the icon, darkened so white logos stay readable on top of it. */
    static int tintFrom(Drawable d) {
        if (d == null) return 0xFF2C2C2E;
        Bitmap b = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        Rect old = d.copyBounds();
        d.setBounds(0, 0, 16, 16);
        d.draw(new Canvas(b));
        d.setBounds(old);
        long r = 0, g = 0, bl = 0, n = 0;
        for (int x = 0; x < 16; x++) {
            for (int y = 0; y < 16; y++) {
                int p = b.getPixel(x, y);
                if (Color.alpha(p) < 128) continue;
                r += Color.red(p);
                g += Color.green(p);
                bl += Color.blue(p);
                n++;
            }
        }
        b.recycle();
        if (n == 0) return 0xFF2C2C2E;
        float[] hsv = new float[3];
        Color.RGBToHSV((int) (r / n), (int) (g / n), (int) (bl / n), hsv);
        hsv[1] = Math.min(hsv[1], 0.8f);
        hsv[2] = Math.min(hsv[2], 0.5f);
        return Color.HSVToColor(hsv);
    }

    static List<AppEntry> loadVisibleAppsForOverlay(Context c) {
        if (c == null) return Collections.emptyList();
        final String selfPkg = c.getPackageName();
        SharedPreferences homePrefs = Profiles.homePrefs(c);
        Set<String> hidden = homePrefs.getStringSet(PREF_HIDDEN, Collections.emptySet());
        String orderStr = homePrefs.getString(PREF_ORDER, "");

        Map<String, AppEntry> pool = new LinkedHashMap<>();
        MainActivity inst = activeInstance;
        if (inst != null && !inst.all.isEmpty()) {
            for (AppEntry e : inst.all.values()) {
                if (e != null && e.key != null) pool.put(e.key, e);
            }
        } else {
            PackageManager pm = c.getPackageManager();
            Set<String> pkgs = new HashSet<>();
            String[] cats = {Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER};
            for (int ci = 0; ci < cats.length; ci++) {
                boolean lb = (ci == 0);
                Intent q = new Intent(Intent.ACTION_MAIN).addCategory(cats[ci]);
                for (ResolveInfo ri : pm.queryIntentActivities(q, 0)) {
                    ActivityInfo ai = ri.activityInfo;
                    if (ai == null || selfPkg.equals(ai.packageName) || pkgs.contains(ai.packageName)) continue;
                    AppEntry e = new AppEntry();
                    ComponentName cn = new ComponentName(ai.packageName, ai.name);
                    e.pkg = ai.packageName;
                    e.key = cn.flattenToShortString();
                    e.defaultLabel = TV_SETTINGS.equals(e.pkg)
                            ? I18n.resourceString(c, R.string.text_settings)
                            : ri.loadLabel(pm).toString();
                    e.label = getCustomAppName(c, e.key, e.pkg, e.defaultLabel);
                    e.icon = ri.loadIcon(pm);
                    e.color = tintFrom(e.icon);
                    e.system = (ai.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                    Intent launch = new Intent(Intent.ACTION_MAIN)
                            .setComponent(cn)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                    if (lb) launch.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
                    e.launch = launch;
                    pool.put(e.key, e);
                    pkgs.add(e.pkg);
                }
            }
            if (!pkgs.contains(TV_SETTINGS)) {
                Intent si = pm.getLaunchIntentForPackage(TV_SETTINGS);
                if (si != null) {
                    si.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                    AppEntry s = new AppEntry();
                    s.pkg = TV_SETTINGS;
                    s.key = SETTINGS_KEY;
                    s.defaultLabel = I18n.resourceString(c, R.string.text_settings);
                    s.label = getCustomAppName(c, s.key, s.pkg, s.defaultLabel);
                    s.system = true;
                    s.color = 0xFF3A3A3C;
                    s.launch = si;
                    try {
                        ApplicationInfo ai = pm.getApplicationInfo(TV_SETTINGS, 0);
                        s.icon = ai.loadIcon(pm);
                        s.color = tintFrom(s.icon);
                    } catch (Throwable ignored) { }
                    pool.put(s.key, s);
                }
            }
        }

        List<AppEntry> result = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        Set<String> seenPkgs = new HashSet<>();
        if (orderStr != null && !orderStr.isEmpty()) {
            for (String key : orderStr.split(",")) {
                if (key == null || key.isEmpty()) continue;
                AppEntry e = pool.get(key);
                if (e == null || seenKeys.contains(key)) continue;
                if (INPUTS_KEY.equals(e.key) || selfPkg.equals(e.pkg)) continue;
                if (hidden.contains(e.key) || (e.pkg != null && hidden.contains(e.pkg))) continue;
                if (e.pkg != null && seenPkgs.contains(e.pkg)) continue;
                seenKeys.add(key);
                if (e.pkg != null) seenPkgs.add(e.pkg);
                result.add(e);
            }
        }

        List<AppEntry> rest = new ArrayList<>();
        for (AppEntry e : pool.values()) {
            if (e == null || e.key == null || seenKeys.contains(e.key)) continue;
            if (INPUTS_KEY.equals(e.key) || selfPkg.equals(e.pkg)) continue;
            if (hidden.contains(e.key) || (e.pkg != null && hidden.contains(e.pkg))) continue;
            if (e.pkg != null && seenPkgs.contains(e.pkg)) continue;
            seenKeys.add(e.key);
            if (e.pkg != null) seenPkgs.add(e.pkg);
            rest.add(e);
        }
        Collections.sort(rest, (a, b) -> {
            boolean aSettings = SETTINGS_KEY.equals(a.key) || TV_SETTINGS.equals(a.pkg);
            boolean bSettings = SETTINGS_KEY.equals(b.key) || TV_SETTINGS.equals(b.pkg);
            int pa = aSettings ? 2000 : (DEFAULT_ORDER.contains(a.pkg) ? DEFAULT_ORDER.indexOf(a.pkg) : 1000);
            int pb = bSettings ? 2000 : (DEFAULT_ORDER.contains(b.pkg) ? DEFAULT_ORDER.indexOf(b.pkg) : 1000);
            if (pa != pb) return pa - pb;
            String la = a.label != null ? a.label : "";
            String lbStr = b.label != null ? b.label : "";
            return la.compareToIgnoreCase(lbStr);
        });
        result.addAll(rest);
        return result;
    }

    void reload(String focusKey) {
        loadApps();
        if (folderMode && otherApps.isEmpty()) folderMode = false;
        if (!Scenes.isScenesLook(this)) {
            buildGrid();
        }
        if (sceneHome != null) sceneHome.rebuildDock();
        shelfEntry = null;
        if (Scenes.isScenesLook(this) && sceneHome != null) {
            sceneHome.focusDock(Math.min(sceneHome.focusedDockIdx, Math.max(0, sceneHome.dockTiles.size() - 1)));
        } else {
            int i = focusKey == null ? -1 : indexOfKey(focusKey);
            focusIndex(i >= 0 ? i : Math.min(focusedIndex, Math.max(0, shown.size() - 1)));
        }
    }

    void saveOrder() {
        StringBuilder sb = new StringBuilder();
        for (AppEntry e : apps) {
            if (sb.length() > 0) sb.append(',');
            sb.append(e.key);
        }
        prefs.edit().putString(PREF_ORDER, sb.toString()).apply();
    }

    void setOtherApp(AppEntry a, boolean toOther) {
        if (a == null) return;
        Set<String> other = new HashSet<>(prefs.getStringSet(PREF_OTHER, Collections.emptySet()));
        Set<String> hidden = new HashSet<>(prefs.getStringSet(PREF_HIDDEN, Collections.emptySet()));
        if (toOther) {
            other.add(a.key);
            hidden.remove(a.key);
            if (a.pkg != null) hidden.remove(a.pkg);
        } else {
            other.remove(a.key);
            if (a.pkg != null) other.remove(a.pkg);
            hidden.remove(a.key);
            if (a.pkg != null) hidden.remove(a.pkg);
        }
        prefs.edit().putStringSet(PREF_OTHER, other).putStringSet(PREF_HIDDEN, hidden).apply();
        int i = focusedIndex;
        loadApps();
        if (!toOther) {
            // Ensure restored app sits in the first dock row (top 10 non-settings apps)
            ensureInFirstDockRow(a.key);
        }
        if (folderMode && otherApps.isEmpty()) folderMode = false;
        buildGrid();
        shelfEntry = null;
        if (!Scenes.isScenesLook(this)) {
            focusIndex(Math.min(i, Math.max(0, shown.size() - 1)));
        }
        toast(toOther
                ? I18n.resourceString(this, R.string.message_app_moved_to_other_apps, a.label)
                : I18n.resourceString(this, R.string.message_app_back_home, a.label));
    }

    void ensureInFirstDockRow(String key) {
        if (key == null) return;
        int curIdx = -1;
        int dockPos = 0;
        int tenthRealIdx = -1;
        for (int idx = 0; idx < apps.size(); idx++) {
            AppEntry e = apps.get(idx);
            if (SETTINGS_KEY.equals(e.key) || TV_SETTINGS.equals(e.pkg)) continue;
            if (dockPos == 9) tenthRealIdx = idx;
            if (key.equals(e.key)) {
                curIdx = idx;
                if (dockPos < 10) return; // Already on first dock row!
            }
            dockPos++;
        }
        if (curIdx >= 0 && tenthRealIdx >= 0 && curIdx > tenthRealIdx) {
            AppEntry moved = apps.remove(curIdx);
            apps.add(tenthRealIdx, moved);
            saveOrder();
        }
    }

    void setHidden(AppEntry a, boolean hide) {
        if (a == null) return;
        Set<String> hidden = new HashSet<>(prefs.getStringSet(PREF_HIDDEN, Collections.emptySet()));
        Set<String> other = new HashSet<>(prefs.getStringSet(PREF_OTHER, Collections.emptySet()));
        if (hide) {
            hidden.add(a.key);
            other.remove(a.key);
            if (a.pkg != null) other.remove(a.pkg);
        } else {
            hidden.remove(a.key);
            if (a.pkg != null) hidden.remove(a.pkg);
            other.remove(a.key);
            if (a.pkg != null) other.remove(a.pkg);
        }
        prefs.edit().putStringSet(PREF_HIDDEN, hidden).putStringSet(PREF_OTHER, other).apply();
        int i = focusedIndex;
        loadApps();
        if (folderMode && otherApps.isEmpty()) folderMode = false;
        buildGrid();
        shelfEntry = null;
        if (!Scenes.isScenesLook(this)) {
            focusIndex(Math.min(i, Math.max(0, shown.size() - 1)));
        }
        toast(hide
                ? I18n.resourceString(this, R.string.message_app_hidden, a.label)
                : I18n.resourceString(this, R.string.message_app_back_home, a.label));
    }

    void registerPackageReceiver() {
        pkgReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                handler.removeCallbacks(reloadRun);
                handler.postDelayed(reloadRun, 600);
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_CHANGED);
        f.addAction(Intent.ACTION_PACKAGE_REPLACED);
        f.addDataScheme("package");
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(pkgReceiver, f, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(pkgReceiver, f);
        }
    }

    // ---------------------------------------------------------------- options

    void promptRenameApp(AppEntry a, Runnable onDone) {
        if (a == null) return;
        android.widget.EditText in = new android.widget.EditText(this);
        in.setSingleLine(true);
        in.setText(a.label != null ? a.label : "");
        in.setSelection(in.getText().length());
        FrameLayout box = new FrameLayout(this);
        int pad = dp(16);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(in);

        String fallback = (a.defaultLabel != null && !a.defaultLabel.isEmpty()) ? a.defaultLabel : a.label;
        AlertDialog.Builder b = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(I18n.resourceString(this, R.string.text_rename_app))
                .setView(box)
                .setPositiveButton(I18n.resourceString(this, R.string.text_save), (d, w) -> {
                    String n = in.getText().toString().trim();
                    if (n.length() > 32) n = n.substring(0, 32);
                    if (n.isEmpty() || (fallback != null && n.equals(fallback))) {
                        setCustomAppName(this, a.key, a.pkg, "");
                        a.label = fallback;
                    } else {
                        setCustomAppName(this, a.key, a.pkg, n);
                        a.label = n;
                    }
                    if (onDone != null) onDone.run();
                })
                .setNegativeButton(I18n.resourceString(this, R.string.text_cancel), (d, w) -> {
                    if (onDone != null) onDone.run();
                })
                .setOnCancelListener(d -> {
                    if (onDone != null) onDone.run();
                });

        if (hasCustomAppName(this, a.key, a.pkg)) {
            b.setNeutralButton(I18n.resourceString(this, R.string.text_reset_a1f27d), (d, w) -> {
                setCustomAppName(this, a.key, a.pkg, "");
                if (fallback != null) a.label = fallback;
                if (onDone != null) onDone.run();
            });
        }

        AlertDialog dlg = b.show();
        Ui.setupDialogEditText(in, dlg);
        int[] btnIds = {
                android.content.DialogInterface.BUTTON_POSITIVE,
                android.content.DialogInterface.BUTTON_NEUTRAL,
                android.content.DialogInterface.BUTTON_NEGATIVE
        };
        int hMargin = dp(6);
        int vMargin = dp(5);
        for (int id : btnIds) {
            android.widget.Button btn = dlg.getButton(id);
            if (btn != null) {
                btn.setPadding(dp(14), dp(8), dp(14), dp(8));
                ViewGroup.LayoutParams lp = btn.getLayoutParams();
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                    mlp.leftMargin = hMargin;
                    mlp.rightMargin = hMargin;
                    mlp.topMargin = vMargin;
                    mlp.bottomMargin = vMargin;
                    btn.setLayoutParams(mlp);
                }
            }
        }
        in.requestFocus();
    }

    void promptChangeAppIcon(AppEntry a, Runnable onDone) {
        if (a == null) return;
        boolean hasCustom = CustomMedia.hasCustomAppIcon(this, a.key, a.pkg);
        String resetLabel = hasCustom
                ? I18n.resourceString(this, R.string.text_reset_to_default_icon)
                : null;
        Runnable onReset = hasCustom ? () -> {
            CustomMedia.clearCustomAppIcon(this, a.key, a.pkg);
            if (sceneHome != null) sceneHome.invalidateAppLogoCache(a);
            toast(I18n.resourceString(this, R.string.text_app_icon_reset_to_default));
            if (onDone != null) onDone.run();
        } : null;

        CustomMedia.showImageFilePicker(
                this,
                I18n.resourceString(this, R.string.text_change_app_icon) + " — " + a.label,
                true,
                512,
                512,
                resetLabel,
                onReset,
                bmp -> CustomMedia.showAppIconEditor(
                        this,
                        a.label,
                        bmp,
                        a.color,
                        editedBmp -> {
                            if (CustomMedia.setCustomAppIcon(this, a.key, a.pkg, editedBmp)) {
                                if (sceneHome != null) sceneHome.invalidateAppLogoCache(a);
                                toast(I18n.resourceString(this, R.string.text_app_icon_updated));
                                if (onDone != null) onDone.run();
                            }
                        }));
    }

    void showOptions(int index) {
        AppEntry a = shown.get(index);
        View tile = tiles.get(index);
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add(I18n.resourceString(this, R.string.text_open_4f0000));
        actions.add(() -> launchAnimated(tile, a));
        if (!FOLDER_KEY.equals(a.key)) {
            labels.add(I18n.resourceString(this, R.string.text_rename_f9a6a6));
            actions.add(() -> promptRenameApp(a, () -> reload(a.key)));
            labels.add(I18n.resourceString(this, R.string.text_change_app_icon));
            actions.add(() -> promptChangeAppIcon(a, () -> reload(a.key)));
        }
        if (folderMode) {
            labels.add(I18n.resourceString(this, R.string.text_show_on_home_screen));
            actions.add(() -> setOtherApp(a, false));
            if (!isSettings(a)) {
                labels.add(I18n.resourceString(this, R.string.text_hide));
                actions.add(() -> setHidden(a, true));
            }
        } else {
            labels.add(I18n.resourceString(this, R.string.text_move));
            actions.add(() -> startMove(index));
            if (!isSettings(a)) {
                labels.add(I18n.resourceString(this, R.string.text_move_to_other_apps));
                actions.add(() -> setOtherApp(a, true));
                labels.add(I18n.resourceString(this, R.string.text_hide));
                actions.add(() -> setHidden(a, true));
            }
        }
        String uninstLabel = I18n.resourceString(this, R.string.text_uninstall_3fd78c);
        if (!isSettings(a) && !INPUTS_KEY.equals(a.key)) {
            labels.add(I18n.resourceString(this, R.string.text_app_info_c575c9));
            actions.add(() -> startSafe(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + a.pkg))));
            if (!a.system) {
                labels.add(uninstLabel);
                actions.add(() -> startSafe(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + a.pkg))));
            }
        }
        if (!folderMode) {
            labels.add(I18n.resourceString(this, R.string.text_reset_layout));
            actions.add(() -> {
                prefs.edit().remove(PREF_ORDER).apply();
                reload(a.key);
            });
        }
        showMenu(tile, a.label, labels, actions, labels.indexOf(uninstLabel));
    }

    // ---------------------------------------------------------------- Control Center

    /**
     * tvOS 26 Control Center (per Apple's reference): glass tiles under the status row \u2014
     * a square Power tile, Wi-Fi and Do Not Disturb capsules, Audio and Sleep Timer capsules,
     * and a row of round shortcuts. Geometry in design units: 141-wide columns, 13 gaps.
     */
    void showControlCenter() {
        ControlPanelOverlay.dismiss();
        dropPicker();
        stopSway(null);
        popoverReturn = Scenes.isScenesLook(this) && sceneHome != null ? sceneHome.moonBtn : ccButton;
        FrameLayout layer = new FrameLayout(this);
        layer.setClickable(true);
        layer.setFocusable(false);
        layer.setClipChildren(false);
        boolean blurryBg = ControlPanelOverlay.isBlurryBgMode(this);
        if (blurryBg) {
            addBlurredBackdrop(layer, 0x80000000);
        } else {
            View dim = new View(this);
            dim.setBackgroundColor(0x38000000);
            layer.addView(dim, match());
        }

        List<View> cells = new ArrayList<>();
        FrameLayout panel = ControlPanelOverlay.buildControlPanelView(
                this,
                screenW,
                screenH,
                unit,
                glassSource,
                cells,
                () -> {
                    closeProfilePicker();
                    ControlPanelOverlay.openInputs(this, () -> showInputs(popoverReturn != null ? popoverReturn : ccButton));
                },
                () -> {
                    dropPicker();
                    pickerLayer = null;
                    popoverReturn = null;
                    weatherOpen = false;
                    controlCenterOpen = false;
                    returningFromSettings = true;
                    startActivity(LaunchTrust.markInternal(new Intent(this, SettingsActivity.class)
                            .putExtra("page", SettingsActivity.BUTTON_MAPPER)));
                },
                () -> {
                    View ret = popoverReturn != null ? popoverReturn : ccButton;
                    dropPicker();
                    pickerLayer = null;
                    popoverReturn = null;
                    weatherOpen = false;
                    controlCenterOpen = false;
                    if (sceneHome != null) {
                        sceneHome.showGearSheet(ret);
                    } else {
                        returningFromSettings = true;
                        startActivity(new Intent(this, SettingsActivity.class));
                    }
                },
                () -> {
                    closeProfilePicker();
                    showSearch(null);
                });

        FrameLayout.LayoutParams plp = (FrameLayout.LayoutParams) panel.getLayoutParams();
        int centeredTop = Math.max(dp(16), (screenH - Math.max(plp.height, dp(360))) / 2);
        plp.gravity = Gravity.CENTER_VERTICAL | Gravity.END;
        plp.topMargin = 0;
        plp.bottomMargin = 0;
        plp.rightMargin = dockOuter;
        layer.addView(panel, plp);

        int panelW = plp.width > 0 ? plp.width : dp(293);
        boolean showNotifs = ControlPanelOverlay.isItemEnabled(
                this, ControlPanelOverlay.ITEM_NOTIFICATIONS_PANEL);
        final NotificationsPanel notifPanel;
        if (showNotifs) {
            int notifW = Math.min(dp(390), Math.max(dp(260), screenW - panelW - dockOuter * 2 - dp(36)));
            int notifMaxH = Math.max(dp(280), screenH - centeredTop * 2);
            final List<View> rightCells = new ArrayList<>(cells);
            notifPanel = new NotificationsPanel(
                    this, notifW, notifMaxH, blurryBg, rightCells, cells);
            FrameLayout.LayoutParams nlp = new FrameLayout.LayoutParams(
                    notifW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
            nlp.topMargin = centeredTop;
            nlp.leftMargin = dockOuter;
            layer.addView(notifPanel.getRootView(), nlp);
            activeNotificationsPanel = notifPanel;
            MediaWatchService.setNotificationsListener(() -> {
                if (pickerLayer == layer && activeNotificationsPanel == notifPanel) {
                    notifPanel.refresh(true);
                }
            });
        } else {
            notifPanel = null;
            activeNotificationsPanel = null;
        }

        root.addView(layer, match());
        pickerLayer = layer;
        pickerCells = cells;
        controlCenterOpen = true;
        layer.setAlpha(0f);
        panel.setTranslationY(-dp(10));
        if (notifPanel != null) notifPanel.getRootView().setTranslationY(-dp(10));
        layer.animate().alpha(1f).setDuration(200).withEndAction(() -> {
            if (blurryBg) hideUnderOverlay(layer);
        }).start();
        panel.animate().translationY(0).setDuration(260).setInterpolator(EASE).start();
        if (notifPanel != null) {
            notifPanel.getRootView().animate().translationY(0).setDuration(260).setInterpolator(EASE).start();
        }
        if (!cells.isEmpty()) cells.get(0).requestFocus();
    }

    interface Status {
        String get();
    }

    /**
     * One Control Center tile: glass with glyph (+ title / live status). Square tiles stack the
     * glyph over the title; capsules put the glyph left of two lines; circles are glyph-only.
     * Focus: the glass lights up and the tile lifts.
     */
    View ccTile(FrameLayout panel, int x, int y, int w, int h, String glyph, String title, Status status,
                boolean square, View.OnClickListener click) {
        boolean circle = title == null;
        float radius = circle ? h / 2f : square ? dp(26) : h / 2f;
        LiquidGlass glass = new LiquidGlass(radius, 0x24FFFFFF, glassSource, screenW, screenH, unit).adaptive().darker(0x59);
        glass.lens = dp(7);
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(square ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        t.setGravity(Gravity.CENTER);
        t.setBackground(glass);
        t.setFocusable(true);
        t.setClickable(true);
        t.setPadding(circle ? 0 : dp(16), 0, circle ? 0 : dp(14), 0);
        int gs = square ? dp(54) : circle ? dp(30) : dp(28);
        ImageView gi = new ImageView(this);
        gi.setImageBitmap(Glyphs.get(glyph, gs, glyph.equals("wifi") ? 0xFF0A84FF : Color.WHITE));
        t.addView(gi, new LinearLayout.LayoutParams(gs, gs));
        TextView sub = null;
        TextView[] titleRef = {null};
        if (!circle) {
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setGravity(square ? Gravity.CENTER_HORIZONTAL : Gravity.START);
            TextView tt = text(square ? 13.5f : 13f, Ui.font(this, "medium"), 1f);
            titleRef[0] = tt;
            tt.setText(title);
            tt.setShadowLayer(dp(4), 0, dp(1), 0x99000000);
            tt.setMaxLines(2);
            texts.addView(tt);
            if (status != null) {
                sub = text(11.5f, Ui.font(this, "regular"), 0.85f);
                sub.setShadowLayer(dp(4), 0, dp(1), 0x99000000);
                sub.setText(status.get());
                sub.setSingleLine(true);
                sub.setEllipsize(TextUtils.TruncateAt.END);
                texts.addView(sub);
            }
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(square ? ViewGroup.LayoutParams.WRAP_CONTENT : 0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, square ? 0 : 1f);
            if (square) tlp.topMargin = dp(12);
            else tlp.leftMargin = dp(10);
            t.addView(texts, tlp);
        }
        TextView subRef = sub;
        // Focused (tvOS): the tile turns solid white with a dark glyph and text.
        GradientDrawable white = new GradientDrawable();
        white.setCornerRadius(radius);
        white.setColor(0xF7FFFFFF);
        int glyphColor = glyph.equals("wifi") ? 0xFF0A84FF : Color.WHITE;
        t.setOnFocusChangeListener((v, has) -> {
            t.setBackground(has ? white : glass);
            gi.setImageBitmap(Glyphs.get(glyph, gs, has ? (glyph.equals("wifi") ? 0xFF0A84FF : 0xFF111114) : glyphColor));
            TextView tt = titleRef[0];
            if (tt != null) {
                tt.setTextColor(has ? 0xFF111114 : Color.WHITE);
                tt.setShadowLayer(has ? 0 : dp(4), 0, has ? 0 : dp(1), 0x99000000);
            }
            if (subRef != null) {
                subRef.setTextColor(has ? 0xB3111114 : Color.WHITE);
                subRef.setShadowLayer(has ? 0 : dp(4), 0, has ? 0 : dp(1), 0x99000000);
            }
            if (memBarFill != null && memBarFill.getParent() != null && v == ((View) memBarFill.getParent()).getParent().getParent()) {
                ((GradientDrawable) ((View) memBarFill.getParent()).getBackground()).setColor(has ? 0x33111114 : 0x40FFFFFF);
                ((GradientDrawable) memBarFill.getBackground()).setColor(has ? 0xFF111114 : (memoryUsed() > 0.85f ? 0xFFFF9F0A : Color.WHITE));
            }
            v.animate().scaleX(has ? 1.06f : 1f).scaleY(has ? 1.06f : 1f)
                    .setDuration(200).setInterpolator(LIFT).start();
        });
        t.setOnClickListener(v -> {
            click.onClick(v);
            if (subRef != null && status != null) subRef.setText(status.get());
        });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.leftMargin = x;
        lp.topMargin = y;
        panel.addView(t, lp);
        return t;
    }

    // ---------------------------------------------------------------- memory

    float memoryUsed() {
        android.app.ActivityManager am = getSystemService(android.app.ActivityManager.class);
        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return mi.totalMem > 0 ? 1f - mi.availMem / (float) mi.totalMem : 0f;
    }

    String memoryState() {
        return Math.round(memoryUsed() * 100) + I18n.resourceString(this, R.string.text_used_clean);
    }

    View memBarFill;

    /** A thin usage bar under the Memory tile's text. */
    void addMemoryBar(View tile) {
        if (!(tile instanceof LinearLayout) || ((LinearLayout) tile).getChildCount() < 2) return;
        View texts = ((LinearLayout) tile).getChildAt(1);
        if (!(texts instanceof LinearLayout)) return;
        FrameLayout track = new FrameLayout(this);
        GradientDrawable tb = new GradientDrawable();
        tb.setCornerRadius(dp(2));
        tb.setColor(0x40FFFFFF);
        track.setBackground(tb);
        memBarFill = new View(this);
        GradientDrawable fb = new GradientDrawable();
        fb.setCornerRadius(dp(2));
        fb.setColor(Color.WHITE);
        memBarFill.setBackground(fb);
        track.addView(memBarFill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(78), dp(4));
        lp.topMargin = dp(4);
        ((LinearLayout) texts).addView(track, lp);
        track.post(this::updateMemoryBar);
    }

    void updateMemoryBar() {
        if (memBarFill == null || memBarFill.getParent() == null) return;
        View track = (View) memBarFill.getParent();
        float used = memoryUsed();
        ViewGroup.LayoutParams lp = memBarFill.getLayoutParams();
        lp.width = Math.round(track.getWidth() * used);
        memBarFill.setLayoutParams(lp);
        ((GradientDrawable) memBarFill.getBackground()).setColor(used > 0.85f ? 0xFFFF9F0A : Color.WHITE);
    }

    /** Apps opened from Home recently, newest first (Android hides other apps' processes). */
    void noteLaunched(String pkg) {
        if (pkg == null || pkg.equals(getPackageName())) return;
        RecentAppsOverlay.recordAppUsed(this, pkg);
        List<String> l = new ArrayList<>(Arrays.asList(getSharedPreferences("clean", MODE_PRIVATE).getString("recent", "").split(",")));
        l.remove(pkg);
        l.remove("");
        l.add(0, pkg);
        while (l.size() > 12) l.remove(l.size() - 1);
        getSharedPreferences("clean", MODE_PRIVATE).edit().putString("recent", android.text.TextUtils.join(",", l)).apply();
    }

    List<String> recentApps() {
        List<String> l = new ArrayList<>();
        for (String p : getSharedPreferences("clean", MODE_PRIVATE).getString("recent", "").split(",")) {
            if (!p.isEmpty() && Suggestions.installed(this, p)) l.add(p);
        }
        return l;
    }

    /**
     * Clean: close the apps you've opened since the last clean. With tvOS Launcher's accessibility switch on,
     * it presses Force stop on each app's info page (what you'd do by hand); otherwise Android is
     * asked to drop their background processes. The memory freed is measured.
     */
    void cleanMemory() {
        android.app.ActivityManager am = getSystemService(android.app.ActivityManager.class);
        List<String> apps = recentApps();
        if (apps.isEmpty()) {
            toast(I18n.resourceString(this, R.string.text_no_apps_to_close));
            return;
        }
        long before = availMem(am);
        for (String pkg : apps) {
            try {
                am.killBackgroundProcesses(pkg);
            } catch (Exception ignored) {
                // not allowed for this one
            }
        }
        Runnable done = () -> {
            RecentAppsOverlay.markPackagesCleaned(this, apps, null);
            long freed = Math.max(0, availMem(am) - before) / (1024 * 1024);
            updateMemoryBar();
            HomeDashboard.notifyMemoryCleaned();
            int forceStopFailures = PowerService.lastForceStopFailedCount();
            if (forceStopFailures > 0) {
                toast(I18n.resourceString(this, R.string.message_some_apps_could_not_be_force_stopped, forceStopFailures));
            } else {
                toast(I18n.resourceQuantityString(this, freed > 0
                        ? R.plurals.message_closed_apps_freed : R.plurals.message_closed_apps,
                        apps.size(), apps.size(), freed));
            }
        };
        if (PowerService.instance != null) {
            closeProfilePicker();
            PowerService.forceStop(this, apps, () -> handler.postDelayed(done, 600));
        } else {
            handler.postDelayed(done, 800);
        }
    }

    long availMem(android.app.ActivityManager am) {
        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return mi.availMem;
    }

    String wifiName() {
        try {
            android.net.ConnectivityManager cm = getSystemService(android.net.ConnectivityManager.class);
            android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
            if (nc == null) return I18n.resourceString(this, R.string.text_not_connected_85d0dd);
            if (nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)) return "Ethernet";
            if (!nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) return I18n.resourceString(this, R.string.text_connected);
            android.net.wifi.WifiManager wm = getApplicationContext().getSystemService(android.net.wifi.WifiManager.class);
            String ssid = wm.getConnectionInfo().getSSID();
            if (ssid == null || ssid.contains("unknown ssid")) return I18n.resourceString(this, R.string.text_connected);
            return ssid.replace("\"", "");
        } catch (Exception e) {
            return I18n.resourceString(this, R.string.text_connected);
        }
    }

    String dndState() {
        android.app.NotificationManager nm = getSystemService(android.app.NotificationManager.class);
        return nm.getCurrentInterruptionFilter() > android.app.NotificationManager.INTERRUPTION_FILTER_ALL
                ? I18n.resourceString(this, R.string.status_on) : I18n.resourceString(this, R.string.status_off);
    }

    void toggleDnd() {
        MediaWatchService svc = MediaWatchService.instance;
        if (svc == null) {
            Perms.requestListener(this);
            return;
        }
        android.app.NotificationManager nm = getSystemService(android.app.NotificationManager.class);
        boolean on = nm.getCurrentInterruptionFilter() > android.app.NotificationManager.INTERRUPTION_FILTER_ALL;
        svc.requestInterruptionFilter(on ? NotificationListenerService.INTERRUPTION_FILTER_ALL
                : NotificationListenerService.INTERRUPTION_FILTER_PRIORITY);
    }

    String audioOutput() {
        android.media.AudioManager am = getSystemService(android.media.AudioManager.class);
        for (android.media.AudioDeviceInfo d : am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)) {
            switch (d.getType()) {
                case android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP: return d.getProductName() + "";
                case android.media.AudioDeviceInfo.TYPE_HDMI_ARC:
                case android.media.AudioDeviceInfo.TYPE_HDMI_EARC: return "HDMI ARC";
                default: break;
            }
        }
        return I18n.resourceString(this, R.string.text_tv_speakers);
    }

    String timerState() {
        int left = SleepReceiver.timerLeft(this);
        return left > 0 ? left + I18n.resourceString(this, R.string.text_min_left) : I18n.resourceString(this, R.string.status_off);
    }

    /** Off \u2192 15 \u2192 30 \u2192 60 \u2192 90 \u2192 Off. */
    void cycleSleepTimer() {
        int left = SleepReceiver.timerLeft(this);
        int[] steps = {15, 30, 60, 90};
        int next = steps[0];
        if (left > 0) {
            next = 0;
            for (int st : steps) if (st > left + 1) { next = st; break; }
        }
        SleepReceiver.setTimer(this, next);
        if (sceneHome != null) sceneHome.refreshMoonBtn();
    }


    // ---------------------------------------------------------------- inputs

    /** Input picker under the status row: Control Center capsules, two columns. */
    void showInputs(View from) {
        List<Inputs.Input> list = Inputs.list(this);
        if (list.isEmpty()) {
            ControlPanelOverlay.showInputsOverlay(this);
            return;
        }
        dropPicker();
        stopSway(null);
        popoverReturn = from;
        FrameLayout layer = new FrameLayout(this);
        layer.setClickable(true);
        layer.setFocusable(false);
        layer.setClipChildren(false);
        View shade = new View(this);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.RIGHT_LEFT,
                new int[]{0x99000000, 0x40000000, 0x00000000}));
        layer.addView(shade, new FrameLayout.LayoutParams(screenW * 3 / 5, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END));

        int col = dp(141), gap = dp(13), cap = (col - gap) / 2;
        FrameLayout panel = new FrameLayout(this);
        panel.setClipChildren(false);
        List<View> cells = new ArrayList<>();
        TextView title = text(13, Ui.font(this, "semibold"), 0.75f);
        title.setText(I18n.resourceString(this, R.string.text_inputs));
        panel.addView(title, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(20)));
        int top = dp(26);
        for (int i = 0; i < list.size(); i++) {
            Inputs.Input in = list.get(i);
            int x = (i % 2) * (col + gap), y = top + (i / 2) * (cap + gap);
            cells.add(ccTile(panel, x, y, col, cap, Inputs.glyph(in), in.label,
                    in.disconnected ? () -> I18n.resourceString(this, R.string.text_not_connected_ebd8d2) : null, false, v -> {
                        closeProfilePicker();
                        if (!Inputs.open(this, in)) toast(I18n.resourceString(this, R.string.message_cannot_switch_input, in.label));
                    }));
        }
        int rows = (list.size() + 1) / 2;
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(2 * col + gap, top + rows * cap + (rows - 1) * gap,
                Gravity.TOP | Gravity.END);
        plp.topMargin = dp(72);
        plp.rightMargin = dockOuter;
        layer.addView(panel, plp);

        root.addView(layer, match());
        pickerLayer = layer;
        pickerCells = cells;
        layer.setAlpha(0f);
        panel.setTranslationY(-dp(10));
        layer.animate().alpha(1f).setDuration(200).start();
        panel.animate().translationY(0).setDuration(260).setInterpolator(EASE).start();
        cells.get(0).requestFocus();
    }

    // ---------------------------------------------------------------- internet status

    /** Follows the default network; Android marks it "validated" once the internet is reachable. */
    void watchNetwork() {
        updateNet();
        if (netCallback != null) return;
        netCallback = new android.net.ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(android.net.Network n) { handler.post(MainActivity.this::updateNet); }
            @Override public void onLost(android.net.Network n) { handler.post(MainActivity.this::updateNet); }
            @Override public void onCapabilitiesChanged(android.net.Network n, android.net.NetworkCapabilities nc) {
                handler.post(MainActivity.this::updateNet);
            }
        };
        try {
            android.net.ConnectivityManager cm = getSystemService(android.net.ConnectivityManager.class);
            if (cm != null) {
                if (android.os.Build.VERSION.SDK_INT >= 24) {
                    cm.registerDefaultNetworkCallback(netCallback);
                } else {
                    cm.registerNetworkCallback(new android.net.NetworkRequest.Builder().build(), netCallback);
                }
            }
        } catch (Exception e) {
            netCallback = null;
        }
    }

    int netState = -1, netBars = -1;
    boolean netEthernet;

    void updateNet() {
        if (netIcon == null) return;
        android.net.ConnectivityManager cm = getSystemService(android.net.ConnectivityManager.class);
        android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
        int state = nc == null ? 0
                : nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) ? 2 : 1;
        boolean eth = nc != null && nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET);
        int bars = 3;
        if (nc != null && !eth) {
            try {
                android.net.wifi.WifiManager wm = getApplicationContext().getSystemService(android.net.wifi.WifiManager.class);
                int level = android.net.wifi.WifiManager.calculateSignalLevel(wm.getConnectionInfo().getRssi(), 4);
                bars = level <= 1 ? 1 : level == 2 ? 2 : 3;
            } catch (Exception ignored) {
                // keep full bars
            }
        }
        boolean wasOffline = netState == 0;
        boolean back = netState == 0 || netState == 1;
        if (state == netState && eth == netEthernet && bars == netBars) return;
        netState = state;
        netEthernet = eth;
        netBars = bars;
        netIcon.setImageBitmap(netGlyph(state, eth, bars, dp(20)));
        netIcon.setContentDescription(I18n.resourceString(this, state == 2 ? R.string.network_online
                : state == 1 ? R.string.network_no_internet : R.string.network_offline));
        // Back online: refresh what needs the internet (including Live News & Home Dashboard widgets!).
        if (state == 2) AirPlayGuard.check(this, back);
        if (state == 2 && back) {
            Weather.refresh(this, true, this::updateWeather);
            loadHero();
            if (sceneHome != null) {
                sceneHome.refreshDashboardInPlace();
            }
            if (!classicDashboardCards.isEmpty()) {
                HomeDashboard.refreshCardsInPlace(classicDashboardCards);
            }
        } else if (state == 1 && wasOffline && HomeDashboard.needsNewsRefresh(this)) {
            // Wi-Fi associated right after boot: kick off Live News immediately without waiting for captive-portal validation.
            if (sceneHome != null) {
                sceneHome.refreshDashboardInPlace();
            }
            if (!classicDashboardCards.isEmpty()) {
                HomeDashboard.refreshCardsInPlace(classicDashboardCards);
            }
        }
    }

    /**
     * Apple-style network symbol, white only: Wi-Fi as a dot-wedge and two bands lit by signal
     * strength (unlit at 30%), or Ethernet; "!" beside it without internet (wifi.exclamationmark)
     * and a slash through dimmed bands with no network (wifi.slash).
     */
    Bitmap netGlyph(int state, boolean eth, int bars, int s) {
        int w = Math.round(s * 1.2f);
        Bitmap b = Bitmap.createBitmap(w, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        int on = Color.WHITE, off = 0x4DFFFFFF;
        if (eth && state != 0) drawEthernet(c, s, state == 2 ? on : off);
        else drawWifi(c, s, state == 2 ? bars : 0, on, off);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(on);
        p.setStrokeCap(Paint.Cap.ROUND);
        if (state == 1) {  // exclamation mark to the right
            p.setStrokeWidth(s * 0.13f);
            float x = s * 1.08f;
            c.drawLine(x, s * 0.2f, x, s * 0.6f, p);
            c.drawCircle(x, s * 0.82f, s * 0.075f, p);
        } else if (state == 0) {  // slash with a clear gap around it
            Paint cut = new Paint(Paint.ANTI_ALIAS_FLAG);
            cut.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR));
            cut.setStrokeCap(Paint.Cap.ROUND);
            cut.setStrokeWidth(s * 0.24f);
            c.drawLine(s * 0.12f, s * 0.1f, s * 0.9f, s * 0.92f, cut);
            p.setStrokeWidth(s * 0.1f);
            c.drawLine(s * 0.12f, s * 0.1f, s * 0.9f, s * 0.92f, p);
        }
        // Soft shadow behind everything, like the time's.
        Bitmap out = Bitmap.createBitmap(w, s, Bitmap.Config.ARGB_8888);
        Canvas oc = new Canvas(out);
        Paint sh = new Paint(Paint.ANTI_ALIAS_FLAG);
        sh.setColorFilter(new android.graphics.PorterDuffColorFilter(0x40000000, android.graphics.PorterDuff.Mode.SRC_IN));
        oc.drawBitmap(b, 0, s * 0.05f, sh);
        oc.drawBitmap(b, 0, 0, null);
        return out;
    }

    /** SF-style Wi-Fi: a wedge and two equal bands fanning 90 degrees from a point near the bottom. */
    void drawWifi(Canvas c, float s, int lit, int on, int off) {
        float cx = s * 0.5f, cy = s * 0.88f, rw = s * 0.24f, t = s * 0.15f, gap = s * 0.075f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(s * 0.05f);
        p.setStyle(Paint.Style.FILL_AND_STROKE);
        RectF r = new RectF();
        for (int i = 0; i < 3; i++) {
            android.graphics.Path path = new android.graphics.Path();
            if (i == 0) {
                path.moveTo(cx, cy);
                r.set(cx - rw, cy - rw, cx + rw, cy + rw);
                path.arcTo(r, -135, 90);
            } else {
                float inner = rw + gap + (i - 1) * (t + gap), outer = inner + t;
                r.set(cx - outer, cy - outer, cx + outer, cy + outer);
                path.arcTo(r, -135, 90, true);
                r.set(cx - inner, cy - inner, cx + inner, cy + inner);
                path.arcTo(r, -45, -90);
            }
            path.close();
            // Unlit bands: drawn opaque on a faded layer so fill and rounded edge don't overlap.
            boolean dim = i >= lit;
            if (dim) c.saveLayerAlpha(0, 0, c.getWidth(), c.getHeight(), Color.alpha(off));
            p.setColor(dim ? (off | 0xFF000000) : on);
            c.drawPath(path, p);
            if (dim) c.restore();
        }
    }

    /** Ethernet: three solid nodes joined by lines, drawn bolder to match the Wi-Fi weight. */
    void drawEthernet(Canvas c, float s, int col) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(col);
        p.setStrokeWidth(s * 0.09f);
        p.setStrokeCap(Paint.Cap.ROUND);
        float m = s * 0.5f;
        c.drawLine(m, s * 0.36f, m, s * 0.52f, p);
        c.drawLine(s * 0.24f, s * 0.52f, s * 0.76f, s * 0.52f, p);
        c.drawLine(s * 0.24f, s * 0.52f, s * 0.24f, s * 0.64f, p);
        c.drawLine(s * 0.76f, s * 0.52f, s * 0.76f, s * 0.64f, p);
        RectF r = new RectF(m - s * 0.15f, s * 0.08f, m + s * 0.15f, s * 0.36f);
        c.drawRoundRect(r, s * 0.06f, s * 0.06f, p);
        r.set(s * 0.09f, s * 0.62f, s * 0.39f, s * 0.9f);
        c.drawRoundRect(r, s * 0.06f, s * 0.06f, p);
        r.set(s * 0.61f, s * 0.62f, s * 0.91f, s * 0.9f);
        c.drawRoundRect(r, s * 0.06f, s * 0.06f, p);
    }

    /** Android TV's system click on D-pad moves, select and Back (Settings -> Home -> Navigation sounds). */
    static void navSound(Context c, KeyEvent ev) {
        if (ev.getAction() != KeyEvent.ACTION_DOWN) return;
        switch (ev.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                Clicks.move(c, ev.getKeyCode());
                break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (ev.getRepeatCount() == 0) Clicks.select(c);
                break;
            case KeyEvent.KEYCODE_BACK:
                if (ev.getRepeatCount() == 0) Clicks.back(c);
                break;
            default:
                break;
        }
    }

    /** Refresh button: fetch fresh recommendations and news, reload Continue Watching and weather. */
    void refreshAll() {
        refreshButton.animate().cancel();
        refreshButton.setRotation(0);
        refreshButton.animate().rotation(360).setDuration(700).setInterpolator(EASE).start();
        Suggestions.changed(this);
        lastCwSig = "";
        heroVersion = -1;
        heroItems = new ArrayList<>();
        loadHero();
        Weather.refresh(this, true, this::updateWeather);
        toast(I18n.resourceString(this, R.string.message_refreshing));
    }

    // ---------------------------------------------------------------- built-in ambient mode & idle carousel

    boolean ambientShowcase;
    boolean lockScreenActive;
    boolean lockScreenFromExternal;
    long ambientEnterTime;
    final Set<Integer> ambientDownKeys = new HashSet<>();
    boolean idle, swallowUp;
    float idleScrollY, idleInfoY, idleDotsY;
    boolean idleOverviewShown;

    public static void triggerBuiltInAmbient(Context c) {
        if (activeInstance != null && activeInstance.resumed) {
            activeInstance.runOnUiThread(() -> {
                activeInstance.lockScreenActive = false;
                activeInstance.lockScreenFromExternal = false;
                if (activeInstance.sceneHome != null) {
                    activeInstance.sceneHome.sceneView.setLockScreenMode(false);
                }
                activeInstance.enterAmbientShowcase();
            });
            return;
        }
        try {
            Intent i = new Intent(c, MainActivity.class)
                    .putExtra("panel", "ambient")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            c.startActivity(LaunchTrust.markInternal(i));
        } catch (Exception ignored) {
        }
    }

    /** Opens the All Apps / App Library overlay in Night Scenes, or Other Apps / app grid in Classic Mode. */
    public static void triggerAllApps(Context c) {
        if (c == null) return;
        if (activeInstance != null && activeInstance.resumed) {
            activeInstance.runOnUiThread(() -> activeInstance.openAllAppsFromShortcut());
            return;
        }
        try {
            Intent i = new Intent(c, MainActivity.class)
                    .putExtra("panel", "all_apps")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            c.startActivity(LaunchTrust.markInternal(i));
        } catch (Exception ignored) {
        }
    }

    void openAllAppsFromShortcut() {
        AllAppsOverlay.showInActivity(this);
    }

    public static void triggerLockScreen(Context c) {
        if (activeInstance != null && activeInstance.resumed) {
            activeInstance.runOnUiThread(() -> activeInstance.enterLockScreen(false));
            return;
        }
        try {
            Intent i = new Intent(c, MainActivity.class)
                    .putExtra("panel", "lock")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            c.startActivity(LaunchTrust.markInternal(i));
        } catch (Exception ignored) {
        }
    }

    void enterLockScreen(boolean fromExternal) {
        lockScreenActive = true;
        lockScreenFromExternal = fromExternal;
        if (sceneHome != null) {
            sceneHome.sceneView.setLockScreenMode(true);
        }
        enterAmbientShowcase();
    }

    /**
     * Built-in Ambient Mode fallback when the TV has no external Ambient Mode app installed:
     * hides the dock and Control Panel icon so the background scene, giant glass clock,
     * date, weather, and greeting are showcased full-screen. Any key press restores the UI.
     */
    void enterAmbientShowcase() {
        ControlPanelOverlay.dismiss();
        closeProfilePicker();
        closeMenu();
        if (sceneHome != null && sceneHome.isSheetOpen()) sceneHome.closeSheet();
        if (idle) exitIdle();
        handler.removeCallbacks(idleRunnable);
        handler.removeCallbacks(lockIdleRunnable);
        ambientShowcase = true;
        ambientEnterTime = android.os.SystemClock.uptimeMillis();
        ambientDownKeys.clear();
        if (root != null) root.setKeepScreenOn(true);

        if (sceneHome != null) {
            sceneHome.sceneView.setVisibility(View.VISIBLE);
            sceneHome.sceneView.syncSettings();
            sceneHome.sceneView.start();
            updateWeather();
            sceneHome.overlay.animate().cancel();
            sceneHome.overlay.animate().alpha(0f).setDuration(320).setInterpolator(EASE)
                    .withEndAction(() -> {
                        if (ambientShowcase && sceneHome != null) {
                            sceneHome.overlay.setVisibility(View.INVISIBLE);
                        }
                    }).start();
        }
        if (!Scenes.isScenesLook(this)) {
            scroll.setVisibility(View.GONE);
            clockBox.setVisibility(View.GONE);
            if (weatherCard != null) weatherCard.setVisibility(View.GONE);
            if (switcher != null) switcher.setVisibility(View.GONE);
            heroInfo.setVisibility(View.GONE);
            heroDots.setVisibility(View.GONE);
            heroFront.setVisibility(View.GONE);
            heroBack.setVisibility(View.GONE);
        }
    }

    void exitAmbientShowcase() {
        if (!ambientShowcase) return;
        ambientShowcase = false;
        boolean wasLock = lockScreenActive;
        boolean wasExternal = lockScreenFromExternal;
        lockScreenActive = false;
        lockScreenFromExternal = false;
        if (sceneHome != null && wasLock) {
            sceneHome.sceneView.setLockScreenMode(false);
        }
        if (root != null) root.setKeepScreenOn(false);
        if (Scenes.isScenesLook(this)) {
            if (sceneHome != null) {
                sceneHome.overlay.animate().cancel();
                sceneHome.overlay.setVisibility(View.VISIBLE);
                sceneHome.overlay.setAlpha(0f);
                sceneHome.overlay.animate().alpha(1f).setDuration(260).setInterpolator(EASE).start();
                sceneHome.focusDock(sceneHome.focusedDockIdx);
            }
        } else {
            if (sceneHome != null) {
                sceneHome.overlay.animate().cancel();
                sceneHome.overlay.setAlpha(1f);
            }
            applyLookMode();
        }
        resetIdle();
        if (wasLock && wasExternal) {
            moveTaskToBack(true);
        }
    }

    /** Seconds without input before the dock slides away (Settings -> Home); 0 = never. */
    int idleSeconds() {
        int sec = Profiles.homePrefs(this).getInt("idle_sec", 20);
        // tvOS Launcher carousel chosen as the screensaver: it always takes over when idle.
        if (sec == 0 && !getSharedPreferences("screensaver", MODE_PRIVATE).getBoolean("allow", true)) sec = 20;
        return sec;
    }

    final Runnable idleRunnable = this::enterIdle;
    final Runnable lockIdleRunnable = () -> {
        if (resumed && !ambientShowcase) {
            enterLockScreen(false);
        }
    };

    void resetIdle() {
        handler.removeCallbacks(idleRunnable);
        handler.removeCallbacks(lockIdleRunnable);
        int sec = idleSeconds();
        if (sec > 0 && resumed) handler.postDelayed(idleRunnable, sec * 1000L);
        int lockMin = Scenes.getLockIdleMinutes(this);
        if (lockMin > 0 && resumed && !ambientShowcase) {
            handler.postDelayed(lockIdleRunnable, lockMin * 60_000L);
        }
    }

    /**
     * No input for a while: the dock and grid slide down off screen, the weather card and tab bar
     * fade, and the carousel keeps playing full screen with its title and summary at the bottom.
     */
    void enterIdle() {
        if (idle || !resumed || !heroShown || heroItems.isEmpty() || continueMode() || folderMode
                || launchOverlay != null || pickerLayer != null || menuLayer != null || moveIndex >= 0) {
            resetIdle();
            return;
        }
        idle = true;
        idleScrollY = scroll.getTranslationY();
        idleInfoY = heroInfo.getTranslationY();
        idleDotsY = heroDots.getTranslationY();
        idleOverviewShown = heroOverview.getVisibility() == View.VISIBLE;
        scroll.animate().cancel();
        scroll.animate().withLayer().translationY(screenH).alpha(0f).setDuration(900).setInterpolator(EASE)
                .setUpdateListener(null).start();
        heroInfo.animate().withLayer().translationY(0).setDuration(900).setInterpolator(EASE).start();
        heroDots.animate().withLayer().translationY(dp(4)).setDuration(900).setInterpolator(EASE).start();
        weatherCard.animate().alpha(0f).setDuration(500).start();
        switcher.animate().alpha(0f).setDuration(500).start();
        heroButton.animate().alpha(0f).setDuration(300).start();
        heroOverview.animate().cancel();
        heroOverview.setVisibility(heroOverview.getText().length() > 0 ? View.VISIBLE : View.GONE);
        heroOverview.animate().alpha(0.85f).setDuration(600).start();
        handler.removeCallbacks(heroAdvance);
        scheduleAdvance();
    }

    void exitIdle() {
        if (!idle) return;
        idle = false;
        scroll.animate().cancel();
        scroll.animate().withLayer().translationY(idleScrollY).alpha(1f).setDuration(450).setInterpolator(EASE)
                .setUpdateListener(null).withEndAction(this::invalidateGlass).start();
        heroInfo.animate().withLayer().translationY(idleInfoY).setDuration(450).setInterpolator(EASE).start();
        heroDots.animate().withLayer().translationY(idleDotsY).setDuration(450).setInterpolator(EASE).start();
        weatherCard.animate().alpha(weatherAlpha()).setDuration(350).start();
        switcher.animate().alpha(folderMode ? 0f : clockAlpha()).setDuration(350).start();
        if (shelfView.isFocused()) {
            heroButton.animate().alpha(1f).setDuration(300).start();
            handler.removeCallbacks(heroAdvance);  // browsing by hand: no auto-advance
        }
        if (!idleOverviewShown && !heroIsNews()) {
            heroOverview.animate().alpha(0f).setDuration(200)
                    .withEndAction(() -> heroOverview.setVisibility(View.GONE)).start();
        }
        resetIdle();
    }

    // ---------------------------------------------------------------- weather

    /**
     * Once a minute: fetch when the forecast is due (every 15 minutes by default), move "Now" on,
     * and pick up Wi-Fi signal changes.
     */
    int tickCount;
    final Runnable weatherTick = new Runnable() {
        @Override public void run() {
            Weather.refresh(MainActivity.this, false, MainActivity.this::updateWeather);
            updateWeather();
            // Carousel content rotates even if Home stays open for hours (fetches only when stale).
            if (++tickCount % 5 == 0 && !shelfView.hasFocus()) loadHero();
            if (!Scenes.isScenesLook(MainActivity.this)) {
                if (CustomMedia.isCustomWallpaperEnabled(MainActivity.this, CustomMedia.SCOPE_CLASSIC)) {
                    int cm = CustomMedia.getCustomWallpaperSubMode(MainActivity.this, CustomMedia.SCOPE_CLASSIC);
                    if (cm == CustomMedia.CUSTOM_MODE_FOLDER_SHUFFLE) {
                        setWallpaper(wallStyle);
                    } else if (cm == CustomMedia.CUSTOM_MODE_REDDIT
                            && CustomMedia.isRedditChangeDue(MainActivity.this, CustomMedia.SCOPE_CLASSIC)) {
                        CustomMedia.fetchNextRedditWallpaperAsync(MainActivity.this, CustomMedia.SCOPE_CLASSIC,
                                () -> setWallpaper(wallStyle));
                    }
                } else if (FOLDER_SHUFFLE_WALL_KEY.equals(wallStyle)) {
                    setWallpaper(wallStyle);
                }
            }
            if (tickCount % 15 == 0) AirPlayGuard.check(MainActivity.this, false);
            LocalAdb.checkAndRepairPermissionsIfNeeded(MainActivity.this, false);
            updateNet();
            handler.postDelayed(this, 60 * 1000L);
        }
    };

    boolean weatherShown() {
        return weatherCard != null && weatherCard.getVisibility() == View.VISIBLE && weatherAlpha() > 0.5f;
    }

    void showSettingsSheet() {
        if (sceneHome != null) {
            sceneHome.showGearSheet(ccButton);
        } else {
            returningFromSettings = true;
            startActivity(new Intent(this, SettingsActivity.class));
        }
    }

    void syncCaffeineWindowFlag() {
        if (getWindow() == null) return;
        if (PowerService.isCaffeineEnabled(this)) {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    void warnIfSystemClockLooksWrong() {
        if (clockWarningShown || System.currentTimeMillis() >= PLAUSIBLE_SYSTEM_TIME_MS) return;
        clockWarningShown = true;
        toast(I18n.resourceString(this, R.string.text_check_tv_date_time));
    }

    boolean weatherOpen;
    boolean controlCenterOpen;

    float weatherAlpha() {
        return folderMode || weatherOpen ? 0f : clockAlpha();
    }

    /** Shows the cached forecast (hidden when weather is off or nothing has loaded yet). */
    void updateWeather() {
        if (weatherCard == null) return;
        Weather.Data d = Weather.enabled(this) ? Weather.cached(this) : null;
        if (sceneHome != null) {
            sceneHome.refreshWeatherBtn();
            if (d != null) {
                sceneHome.sceneView.setWeather(d.temp + "\u00b0", Weather.describe(this, d.code, d.day), d.code);
            } else {
                sceneHome.sceneView.setWeather(null, null, -1);
            }
        }
        boolean bigClock = !Scenes.isScenesLook(this) && Scenes.isClassicBigClockEnabled(this);
        if (classicWeatherButton != null) {
            boolean showShortcut = bigClock && SceneHome.isWeatherShortcutEnabled(this) && Weather.enabled(this);
            classicWeatherButton.setVisibility(showShortcut ? View.VISIBLE : View.GONE);
        }
        boolean show = d != null && !Scenes.isScenesLook(this) && !bigClock
                && SceneHome.isWeatherShortcutEnabled(this);
        if (!show && weatherCard.isFocused()) focusTop();
        weatherCard.setVisibility(show ? View.VISIBLE : View.GONE);
        weatherCard.setData(d);
        if (show && !weatherCard.isFocused() && launchOverlay == null) weatherCard.setAlpha(weatherAlpha());
    }

    /** The full forecast: a glass panel opening from the weather card in the top-left corner (or top-right weather shortcut in Night Scenes / Classic Big Clock). */
    void showWeather() {
        Weather.Data d = Weather.cached(this);
        if (d == null) {
            if (Weather.enabled(this)) {
                Weather.refresh(this, true, () -> {
                    updateWeather();
                    if (Weather.cached(this) != null) {
                        showWeather();
                    }
                });
            }
            return;
        }
        dropPicker();
        stopSway(null);
        boolean rightSide = false;
        if (Scenes.isScenesLook(this) && sceneHome != null && sceneHome.weatherBtn != null
                && sceneHome.weatherBtn.getVisibility() == View.VISIBLE) {
            popoverReturn = sceneHome.weatherBtn;
            rightSide = true;
        } else if (!Scenes.isScenesLook(this) && classicWeatherButton != null
                && classicWeatherButton.getVisibility() == View.VISIBLE) {
            popoverReturn = classicWeatherButton;
            rightSide = true;
        } else {
            popoverReturn = weatherCard;
        }
        FrameLayout layer = new FrameLayout(this);
        layer.setClickable(true);
        layer.setFocusable(false);
        layer.setClipChildren(false);
        View shade = new View(this);
        shade.setBackground(new GradientDrawable(
                rightSide ? GradientDrawable.Orientation.RIGHT_LEFT : GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xA6000000, 0x4D000000, 0x00000000}));
        layer.addView(shade, new FrameLayout.LayoutParams(screenW * 3 / 5, ViewGroup.LayoutParams.MATCH_PARENT,
                rightSide ? Gravity.END : Gravity.START));

        WeatherView panel = new WeatherView(this, true, unit);
        LiquidGlass glass = new LiquidGlass(dp(26), 0x33000000, glassSource, screenW, screenH, unit).adaptive();
        glass.lens = dp(7);
        panel.setBackground(glass);
        panel.setFocusable(true);
        panel.setData(d);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(dp(WeatherView.FULL_W), dp(WeatherView.FULL_H),
                Gravity.TOP | (rightSide ? Gravity.END : Gravity.START));
        plp.topMargin = dp(24);
        if (rightSide) plp.rightMargin = dockOuter;
        else plp.leftMargin = dockOuter;
        layer.addView(panel, plp);

        root.addView(layer, match());
        pickerLayer = layer;
        pickerCells = new ArrayList<>();
        pickerCells.add(panel);
        weatherOpen = true;
        weatherCard.animate().alpha(0f).setDuration(150).start();
        layer.setAlpha(0f);
        panel.setTranslationY(-dp(10));
        layer.animate().alpha(1f).setDuration(200).start();
        panel.animate().translationY(0).setDuration(260).setInterpolator(EASE).start();
        panel.requestFocus();
        Weather.refresh(this, false, () -> {
            Weather.Data nd = Weather.cached(this);
            if (nd != null && panel.isAttachedToWindow()) panel.setData(nd);
            updateWeather();
        });
    }

    // ---------------------------------------------------------------- profiles

    List<View> pickerCells = new ArrayList<>();

    /**
     * tvOS 26 profile switcher (per Apple's UI): a popover under the top-right status area with a
     * two-column grid of round avatars, names in soft grey, a green check on the current profile,
     * and a glass "+" Add User. Content stays visible behind it.
     */
    int profileAvatarSize;

    /**
     * The whole Home Screen (artwork, dock, cards, status row) blurred and dimmed behind an overlay:
     * a quarter-size snapshot taken once when the overlay opens, then blurred off the GPU path.
     */
    void addBlurredBackdrop(FrameLayout layer, int dim) {
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_XY);
        boolean bakedDim = false;
        try {
            int w = Math.max(1, screenW / 4), h = Math.max(1, screenH / 4);
            Bitmap snap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(snap);
            c.scale(w / (float) screenW, h / (float) screenH);
            root.draw(c);
            Bitmap blurred = Ui.blur(snap, w / 2, h / 2, 4, 3);
            snap.recycle();
            if (blurred != null) {
                new Canvas(blurred).drawColor(dim);
                iv.setImageBitmap(blurred);
                bakedDim = true;
            }
        } catch (Throwable e) {
            Bitmap bg = glassSource.get();
            if (bg != null) iv.setImageBitmap(bg);
        }
        layer.addView(iv, match());
        if (!bakedDim) {
            View v = new View(this);
            v.setBackgroundColor(dim);
            layer.addView(v, match());
        }
    }

    void enforceBootProfilePinIfNeeded() {
        if (!resumed || isFinishing() || isDestroyed()) return;
        if (!SetupActivity.done(this)) return;
        if (!PinLock.needsBootUnlock(this)) {
            bootLockActive = false;
            return;
        }
        if (PinLock.isShowing() || bootLockActive) return;
        final Profiles.Profile cur = Profiles.current(this);
        if (cur == null || !PinLock.hasProfilePin(this, cur.id)) return;
        final boolean multi = Profiles.list(this).size() > 1;
        String name = I18n.profileName(this, cur.name);
        String title = I18n.resourceString(this, R.string.profile_unlock_title, name);
        String sub = I18n.resourceString(this, R.string.pin_enter_to_switch_profile);
        PinLock.promptVerifyPin(
                this,
                title,
                sub,
                multi,
                pin -> PinLock.verifyProfilePin(this, cur.id, pin),
                () -> {
                    bootLockActive = false;
                    PinLock.markBootUnlocked(this);
                },
                multi ? () -> {
                    bootLockActive = true;
                    showProfilePicker(true);
                } : null);
    }

    /**
     * Full-screen profile switcher (Apple TV "Who's Watching?"): the Home Screen blurred and dimmed
     * behind, a centred title and a centred row of large avatars with a green check on the current
     * one, plus Add User.
     */
    void showProfilePicker(boolean onWake) {
        dropPicker();
        popoverReturn = onWake ? null : (Scenes.isScenesLook(this) && sceneHome != null ? sceneHome.whoBar : avatarView);
        stopSway(null);
        FrameLayout layer = new FrameLayout(this);
        layer.setClickable(true);
        layer.setFocusable(false);
        layer.setClipChildren(false);
        addBlurredBackdrop(layer, 0xB3000000);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        TextView title = text(30, Ui.font(this, "display"), 1f);
        title.setText(onWake
                ? I18n.resourceString(this, R.string.text_who_s_watching)
                : I18n.resourceString(this, R.string.text_switch_profile));
        title.setLetterSpacing(-0.02f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = dp(34);
        col.addView(title, tlp);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        profileAvatarSize = dp(120);
        List<Profiles.Profile> ps = Profiles.list(this);
        String cur = Profiles.current(this).id;
        List<View> cells = new ArrayList<>();
        for (Profiles.Profile p : ps) {
            boolean locked = PinLock.hasProfilePin(this, p.id);
            String label = (locked ? "\uD83D\uDD12 " : "") + I18n.profileName(this, p.name);
            View cell = profileCell(Profiles.avatar(this, p, profileAvatarSize), label, false, p.id.equals(cur));
            cell.setTag(p.id);
            final boolean requirePin = bootLockActive;
            cell.setOnClickListener(v -> PinLock.guardProfileSwitch(this, p, requirePin, () -> {
                bootLockActive = false;
                PinLock.markBootUnlocked(this);
                switchProfile(p.id);
                popoverReturn = null;
                closeProfilePicker();
            }));
            // Long-press OK (like the Menu key): Change Emoji, Rename, Change Colour, Delete.
            cell.setOnLongClickListener(v -> {
                if (!bootLockActive) profileMenu(v);
                return true;
            });
            cells.add(cell);
        }
        if (Profiles.canAdd(this) && !bootLockActive) {
            View add = profileCell(null, I18n.resourceString(this, R.string.text_add_user), true, false);
            add.setOnClickListener(v -> askName(I18n.resourceString(this, R.string.text_new_profile), "", name -> {
                if (Profiles.add(this, name) != null) {
                    refreshAvatar();
                    showProfilePicker(false);
                }
            }));
            cells.add(add);
        }
        // Each cell is as wide as its circle grown on focus plus room for the name, so they never overlap.
        for (View c : cells) {
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(profileAvatarSize + dp(44), ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.leftMargin = clp.rightMargin = dp(10);
            row.addView(c, clp);
        }
        profileAvatarSize = 0;
        col.addView(row);
        pickerCells = cells;
        layer.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        root.addView(layer, match());
        pickerLayer = layer;
        blockUnderPicker(layer);
        View oldFocus = getCurrentFocus();
        if (oldFocus != null && !isDescendantOf(oldFocus, layer)) oldFocus.clearFocus();
        layer.setAlpha(0f);
        col.setScaleX(0.96f);
        col.setScaleY(0.96f);
        layer.animate().alpha(1f).setDuration(onWake ? 380 : 260).withEndAction(() -> hideUnderOverlay(layer)).start();
        col.animate().scaleX(1f).scaleY(1f).setDuration(onWake ? 420 : 300).setInterpolator(EASE).start();
        View focus = cells.isEmpty() ? null : cells.get(0);
        for (View c : cells) if (cur.equals(c.getTag())) focus = c;
        if (focus != null) {
            focus.requestFocus();
            // Rebuilt from a dialog (Add User / Rename): take focus once the dialog has gone.
            View f = focus;
            handler.postDelayed(() -> {
                if (pickerLayer == layer && !pickerCells.contains(getCurrentFocus())) f.requestFocus();
            }, 350);
        }
    }

    // ---------------------------------------------------------------- Search

    /** Opens search over the blurred Home Screen; q (adb hook, voice) starts with that text. */
    void showSearch(String q) {
        dropPicker();
        closeMenu();
        stopSway(null);
        if (Scenes.isScenesLook(this) && sceneHome != null && sceneHome.searchBtn != null
                && sceneHome.searchBtn.getVisibility() == View.VISIBLE) {
            popoverReturn = sceneHome.searchBtn;
        } else if (!Scenes.isScenesLook(this) && searchButton != null && searchButton.getVisibility() == View.VISIBLE) {
            popoverReturn = searchButton;
        } else {
            popoverReturn = Scenes.isScenesLook(this) && sceneHome != null ? sceneHome.moonBtn : ccButton;
        }
        search = new SearchPanel(this);
        pickerLayer = search.layer;
        pickerCells = new ArrayList<>();
        root.addView(search.layer, match());
        search.firstKey().requestFocus();  // only possible once the layer is attached
        SearchPanel opened = search;
        search.layer.setAlpha(0f);
        // Once search covers the screen, the Home layers under it stop drawing (the backdrop is a snapshot).
        search.layer.animate().alpha(1f).setDuration(200).withEndAction(() -> {
            if (search != opened) return;
            hiddenUnderSearch.clear();
            for (int i = 0; i < root.getChildCount(); i++) {
                View c = root.getChildAt(i);
                if (c != opened.layer && c != launchOverlay && c.getVisibility() == View.VISIBLE) {
                    c.setVisibility(View.INVISIBLE);
                    hiddenUnderSearch.add(c);
                }
            }
        }).start();
        if (q != null && !q.isEmpty()) search.setQuery(q);
    }

    /** How long Back is held on Home to open Search. */
    static final long BACK_HOLD_MS = 1000;

    /** Back pressed on Home and held for BACK_HOLD_MS: open Search (the release is swallowed). */
    final Runnable backHold = () -> {
        backDown = null;
        swallowUp = true;
        showSearch(null);
    };
    KeyEvent backDown;
    boolean replayingBack;

    /**
     * The remote shortcut for Search: hold Back on Home. A short press must still behave exactly
     * as before, so Back is held back until it is released (or held long enough), then replayed.
     */
    boolean holdBackSearch(KeyEvent ev) {
        if (ev.getKeyCode() != KeyEvent.KEYCODE_BACK || replayingBack) return false;
        if (ev.getAction() == KeyEvent.ACTION_DOWN) {
            if (ev.getRepeatCount() == 0) {
                backDown = new KeyEvent(ev);
                handler.removeCallbacks(backHold);
                handler.postDelayed(backHold, BACK_HOLD_MS);
            }
            return true;
        }
        handler.removeCallbacks(backHold);
        KeyEvent d = backDown;
        backDown = null;
        if (d == null) return true;
        replayingBack = true;
        try {
            dispatchKeyEvent(d);
            dispatchKeyEvent(ev);
        } finally {
            replayingBack = false;
        }
        return true;
    }

    /**
     * Keyboard shortcuts on Home (a USB/Bluetooth keyboard, not the remote): typing a letter or
     * digit opens Search with it typed; "/", Ctrl+F and Ctrl+K open it empty.
     */
    boolean keyboardSearch(KeyEvent ev) {
        if (ev.getAction() != KeyEvent.ACTION_DOWN || ev.getRepeatCount() > 0) return false;
        android.view.InputDevice dev = ev.getDevice();
        if (dev == null || dev.getKeyboardType() != android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC) return false;
        int k = ev.getKeyCode();
        boolean shortcut = (ev.isCtrlPressed() && (k == KeyEvent.KEYCODE_F || k == KeyEvent.KEYCODE_K))
                || (k == KeyEvent.KEYCODE_SLASH && !ev.isCtrlPressed() && !ev.isAltPressed());
        int ch = ev.isCtrlPressed() || ev.isAltPressed() || ev.isMetaPressed() ? 0 : ev.getUnicodeChar();
        if (!shortcut && !Character.isLetterOrDigit(ch)) return false;
        swallowUp = true;  // the key's release must not reach the search screen
        showSearch(shortcut ? null : String.valueOf((char) ch).toLowerCase());
        return true;
    }

    void closeSearch() {
        if (search == null) return;
        FrameLayout l = search.layer;
        releaseSearch();
        if (pickerLayer == l) {
            pickerLayer = null;
            l.animate().alpha(0f).setDuration(200).withEndAction(() -> root.removeView(l)).start();
        }
        if (popoverReturn != null && popoverReturn.isAttachedToWindow()) popoverReturn.requestFocus();
        else goTop();
        popoverReturn = null;
    }

    final List<View> hiddenUnderSearch = new ArrayList<>();

    void hideUnderOverlay(FrameLayout activeLayer) {
        if (pickerLayer != activeLayer || activeLayer == null) return;
        hiddenUnderSearch.clear();
        for (int i = 0; i < root.getChildCount(); i++) {
            View c = root.getChildAt(i);
            if (c != activeLayer && c != launchOverlay && c.getVisibility() == View.VISIBLE) {
                c.setVisibility(View.INVISIBLE);
                hiddenUnderSearch.add(c);
            }
        }
    }

    void restoreUnderOverlay() {
        unblockUnderPicker();
        for (View c : hiddenUnderSearch) {
            if (c != null) c.setVisibility(View.VISIBLE);
        }
        hiddenUnderSearch.clear();
    }

    final List<ViewGroup> blockedUnderPicker = new ArrayList<>();

    void blockUnderPicker(FrameLayout activeLayer) {
        unblockUnderPicker();
        if (activeLayer == null || root == null) return;
        for (int i = 0; i < root.getChildCount(); i++) {
            View c = root.getChildAt(i);
            if (c != activeLayer && c != launchOverlay && c instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) c;
                if (vg.getDescendantFocusability() != ViewGroup.FOCUS_BLOCK_DESCENDANTS) {
                    vg.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                    blockedUnderPicker.add(vg);
                }
            }
        }
    }

    void unblockUnderPicker() {
        for (ViewGroup vg : blockedUnderPicker) {
            if (vg != null) vg.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        }
        blockedUnderPicker.clear();
    }

    static boolean isDescendantOf(View v, ViewGroup ancestor) {
        if (v == null || ancestor == null) return false;
        android.view.ViewParent p = v.getParent();
        while (p != null) {
            if (p == ancestor) return true;
            p = p.getParent();
        }
        return false;
    }

    void releaseSearch() {
        restoreUnderOverlay();
        if (search == null) return;
        search.release();
        search = null;
    }

    static void releaseOverlayTreeResources(View v) {
        if (v == null) return;
        try {
            Drawable bg = v.getBackground();
            if (bg instanceof LiquidGlass) {
                ((LiquidGlass) bg).releaseBake();
            }
            if (v instanceof ImageView) {
                ((ImageView) v).setImageDrawable(null);
            }
            if (v instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    releaseOverlayTreeResources(vg.getChildAt(i));
                }
            }
        } catch (Throwable ignored) { }
    }

    /** Removes whichever overlay is open (stopping search's work if it was search). */
    void dropPicker() {
        detachNotificationsPanel();
        controlCenterOpen = false;
        restoreUnderOverlay();
        pickerCells.clear();
        if (pickerLayer == null) return;
        FrameLayout old = pickerLayer;
        pickerLayer = null;
        if (search != null && old == search.layer) releaseSearch();
        root.removeView(old);
        releaseOverlayTreeResources(old);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (CustomMedia.onActivityResult(req, res, data)) return;
        if (req == SearchPanel.REQ_VOICE && res == RESULT_OK && search != null) search.onVoice(data);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req == SearchPanel.REQ_MIC && search != null) {
            search.onMicPermission(results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED);
        } else if (req == NotesCalendarWidgets.REQ_CALENDAR_PERM) {
            HomeDashboard.refreshHostDashboardAndFocus(this, HomeDashboard.WIDGET_CALENDAR);
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                NotesCalendarWidgets.showCalendarModal(this);
            }
        } else if (req == 901) {
            if (sceneHome != null && Scenes.isScenesLook(this)) {
                sceneHome.refreshKeepWatching();
            } else {
                loadHero();
            }
        }
    }

    boolean statusFocused() {
        View f = getCurrentFocus();
        return f != null && (f == ccButton || f == avatarView || f == refreshButton || f == searchButton || f == classicWeatherButton);
    }

    /** Directional focus inside a popover: nearest cell whose centre lies in that direction. */
    boolean pickerMove(int keyCode) {
        View cur = getCurrentFocus();
        if (!pickerCells.contains(cur)) {
            if (!pickerCells.isEmpty()) pickerCells.get(0).requestFocus();
            return true;
        }
        int[] a = new int[2];
        cur.getLocationOnScreen(a);
        float ax = a[0] + cur.getWidth() * cur.getScaleX() / 2f;
        float ay = a[1] + cur.getHeight() * cur.getScaleY() / 2f;
        View best = null;
        float bestScore = Float.MAX_VALUE;
        for (View v : pickerCells) {
            if (v == cur || !v.isAttachedToWindow() || !v.isShown()) continue;
            if ((keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
                    && !NotificationsPanel.isVisibleInScrollViewport(v)) continue;
            int[] b = new int[2];
            v.getLocationOnScreen(b);
            float dx = b[0] + v.getWidth() * v.getScaleX() / 2f - ax;
            float dy = b[1] + v.getHeight() * v.getScaleY() / 2f - ay;
            float main, cross;
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT: main = -dx; cross = dy; break;
                case KeyEvent.KEYCODE_DPAD_RIGHT: main = dx; cross = dy; break;
                case KeyEvent.KEYCODE_DPAD_UP: main = -dy; cross = dx; break;
                default: main = dy; cross = dx; break;
            }
            if (main <= dp(4)) continue;
            float score = main + Math.abs(cross) * 2.2f;
            if (score < bestScore) {
                bestScore = score;
                best = v;
            }
        }
        if (best == null && controlCenterOpen && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            best = ControlPanelOverlay.findBottomRowClosest(pickerCells, cur, ax, dp(24));
        }
        if (controlCenterOpen) {
            best = ControlPanelOverlay.redirectMediaEntry(cur, best);
        }
        if (best != null) best.requestFocus();
        return true;
    }

    /** Avatar (or glass +) with the name below; the current profile gets a green check. */
    View profileCell(Bitmap avatar, String name, boolean isAdd, boolean current) {
        int big = profileAvatarSize;
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setFocusable(true);
        cell.setFocusableInTouchMode(true);
        cell.setClickable(true);
        cell.setClipChildren(false);
        int size = big > 0 ? big : dp(80);
        FrameLayout picBox = new FrameLayout(this);
        picBox.setClipChildren(false);
        View pic;
        if (isAdd) {
            TextView plus = text(34, Ui.font(this, "regular"), 0.9f);
            plus.setText("+");
            plus.setGravity(Gravity.CENTER);
            plus.setShadowLayer(0, 0, 0, 0);
            LiquidGlass g = new LiquidGlass(size / 2f, 0x1AFFFFFF, glassSource, screenW, screenH, unit).adaptive();
            g.lens = dp(7);
            plus.setBackground(g);
            pic = plus;
        } else {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(avatar);
            pic = iv;
            pic.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View v, Outline o) {
                    o.setOval(0, 0, v.getWidth(), v.getHeight());
                }
            });
            pic.setElevation(dp(3));
        }
        picBox.addView(pic, new FrameLayout.LayoutParams(size, size));
        if (current) {
            int cs = dp(22);
            ImageView check = new ImageView(this);
            check.setImageBitmap(checkBadge(cs));
            check.setElevation(dp(5));
            FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(cs, cs, Gravity.TOP | Gravity.END);
            clp.topMargin = -dp(2);
            clp.rightMargin = -dp(2);
            picBox.addView(check, clp);
        }
        cell.addView(picBox, new LinearLayout.LayoutParams(size, size));
        TextView label = text(big > 0 ? 15 : 12.5f, Ui.font(this, big > 0 ? "medium" : "regular"), 0.7f);
        label.setText(name);
        label.setGravity(Gravity.CENTER);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(size + dp(16), ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.topMargin = dp(8);
        cell.addView(label, llp);
        cell.setOnFocusChangeListener((v, has) -> {
            picBox.animate().scaleX(has ? 1.12f : 1f).scaleY(has ? 1.12f : 1f).translationZ(has ? dp(12) : 0)
                    .setDuration(220).setInterpolator(LIFT).start();
            label.animate().alpha(has ? 1f : 0.7f).translationY(has ? dp(5) : 0).setDuration(200).start();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(8);
        lp.rightMargin = dp(8);
        cell.setLayoutParams(lp);
        return cell;
    }

    /** Green circle with a white check (current profile). */
    Bitmap checkBadge(int s) {
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFF34C759);
        c.drawCircle(s / 2f, s / 2f, s / 2f, p);
        p.setColor(Color.WHITE);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(s * 0.11f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        android.graphics.Path path = new android.graphics.Path();
        path.moveTo(s * 0.28f, s * 0.52f);
        path.lineTo(s * 0.44f, s * 0.67f);
        path.lineTo(s * 0.73f, s * 0.35f);
        c.drawPath(path, p);
        return b;
    }

    View popoverReturn;

    void closeProfilePicker() {
        detachNotificationsPanel();
        restoreUnderOverlay();
        pickerCells.clear();
        if (pickerLayer == null) return;
        FrameLayout l = pickerLayer;
        pickerLayer = null;
        l.animate().alpha(0f).setDuration(220).withEndAction(() -> {
            root.removeView(l);
            releaseOverlayTreeResources(l);
        }).start();
        weatherOpen = false;
        controlCenterOpen = false;
        weatherCard.animate().alpha(weatherAlpha()).setDuration(220).start();
        if (popoverReturn != null && popoverReturn.isAttachedToWindow()) popoverReturn.requestFocus();
        else goTop();
        popoverReturn = null;
    }

    /** Menu on a profile: Rename, Change Colour, Delete. */
    void profileMenu(View cell) {
        if (cell == null || !(cell.getTag() instanceof String)) return;
        String id = (String) cell.getTag();
        Profiles.Profile p = null;
        for (Profiles.Profile x : Profiles.list(this)) if (x.id.equals(id)) p = x;
        if (p == null) return;
        Profiles.Profile prof = p;
        List<String> l = new ArrayList<>();
        List<Runnable> act = new ArrayList<>();
        l.add(I18n.resourceString(this, R.string.text_rename_f9a6a6));
        act.add(() -> askName(I18n.resourceString(this, R.string.text_rename_profile), prof.name, name -> {
            prof.name = name;
            Profiles.update(this, prof);
            refreshAvatar();
            showProfilePicker(false);
        }));
        l.add(I18n.resourceString(this, R.string.text_change_emoji));
        act.add(() -> {
            List<String> free = Profiles.freeEmojis(this, prof.id);
            String[] items = new String[free.size()];
            int cur = -1;
            for (int i = 0; i < free.size(); i++) {
                items[i] = free.get(i) + "   " + Profiles.emojiName(this, free.get(i));
                if (free.get(i).equals(prof.emoji)) cur = i;
            }
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(I18n.resourceString(this, R.string.text_emoji))
                    .setSingleChoiceItems(items, cur, (d, w) -> {
                        prof.emoji = free.get(w);
                        Profiles.update(this, prof);
                        refreshAvatar();
                        d.dismiss();
                        showProfilePicker(false);
                    }).show();
        });
        l.add(I18n.resourceString(this, R.string.text_change_colour));
        act.add(() -> new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(I18n.resourceString(this, R.string.text_colour))
                .setSingleChoiceItems(Profiles.colorNames(this), prof.color, (d, w) -> {
                    prof.color = w;
                    Profiles.update(this, prof);
                    refreshAvatar();
                    d.dismiss();
                    showProfilePicker(false);
                }).show());
        if (!PinLock.hasProfilePin(this, prof.id)) {
            l.add(I18n.resourceString(this, R.string.profile_pin_set));
            act.add(() -> PinLock.promptSetPin(
                    this,
                    I18n.resourceString(this, R.string.profile_pin_set_title, I18n.profileName(this, prof.name)),
                    pin -> {
                        PinLock.setProfilePin(this, prof.id, pin);
                        toast(I18n.resourceString(this, R.string.profile_pin_saved));
                        showProfilePicker(false);
                    }));
        } else {
            l.add(I18n.resourceString(this, R.string.profile_pin_change));
            act.add(() -> PinLock.promptVerifyPin(
                    this,
                    I18n.profileName(this, prof.name),
                    I18n.resourceString(this, R.string.pin_enter_current_sub),
                    pin -> PinLock.verifyProfilePin(this, prof.id, pin),
                    () -> PinLock.promptSetPin(
                            this,
                            I18n.resourceString(this, R.string.profile_pin_change),
                            newPin -> {
                                PinLock.setProfilePin(this, prof.id, newPin);
                                toast(I18n.resourceString(this, R.string.profile_pin_saved));
                                showProfilePicker(false);
                            })));
            l.add(I18n.resourceString(this, R.string.profile_pin_remove));
            act.add(() -> PinLock.promptVerifyPin(
                    this,
                    I18n.profileName(this, prof.name),
                    I18n.resourceString(this, R.string.pin_enter_current_sub),
                    pin -> PinLock.verifyProfilePin(this, prof.id, pin),
                    () -> {
                        PinLock.clearProfilePin(this, prof.id);
                        toast(I18n.resourceString(this, R.string.profile_pin_removed));
                        showProfilePicker(false);
                    }));
        }
        int del = -1;
        if (Profiles.list(this).size() > 1) {
            del = l.size();
            l.add(I18n.resourceString(this, R.string.text_delete));
            act.add(() -> {
                Runnable showDeleteConfirm = () -> new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle(I18n.resourceString(this, R.string.message_delete_profile, prof.name))
                        .setMessage(I18n.resourceString(this, R.string.text_its_layout_and_continue_watching_list_wi))
                        .setPositiveButton(I18n.resourceString(this, R.string.text_delete), (d, w) -> {
                            boolean wasCurrent = Profiles.current(this).id.equals(prof.id);
                            Profiles.delete(this, prof.id);
                            if (wasCurrent) switchProfile(Profiles.current(this).id);
                            else refreshAvatar();
                            showProfilePicker(false);
                        })
                        .setNegativeButton(I18n.resourceString(this, R.string.text_cancel), null).show();
                if (PinLock.hasProfilePin(this, prof.id)) {
                    PinLock.promptVerifyPin(
                            this,
                            I18n.profileName(this, prof.name),
                            I18n.resourceString(this, R.string.pin_enter_current_sub),
                            pin -> PinLock.verifyProfilePin(this, prof.id, pin),
                            showDeleteConfirm);
                } else {
                    showDeleteConfirm.run();
                }
            });
        }
        showMenu(cell, I18n.profileName(this, prof.name), l, act, del);
    }

    interface NameResult {
        void ok(String name);
    }

    void askName(String title, String current, NameResult r) {
        android.widget.EditText in = new android.widget.EditText(this);
        in.setSingleLine(true);
        in.setText(current);
        in.setSelection(in.getText().length());
        FrameLayout box = new FrameLayout(this);
        int pad = dp(14);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(in);
        AlertDialog dlg = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setView(box)
                .setPositiveButton(I18n.resourceString(this, R.string.text_save), (d, w) -> {
                    String n = in.getText().toString().trim();
                    if (!n.isEmpty()) r.ok(n.length() > 20 ? n.substring(0, 20) : n);
                })
                .setNegativeButton(I18n.resourceString(this, R.string.text_cancel), null)
                .show();
        Ui.setupDialogEditText(in, dlg);
        in.requestFocus();
    }

    void refreshAvatar() {
        boolean multi = Profiles.list(this).size() > 1;
        if (avatarView != null) {
            avatarView.setImageBitmap(Profiles.avatar(this, Profiles.current(this), avatarSize));
            avatarView.setVisibility(multi ? View.VISIBLE : View.GONE);
        }
        if (sceneHome != null) sceneHome.refreshWhoBar();
    }

    /** Switch to a profile: its layout, background, top-shelf tab and Continue Watching. */
    void switchProfile(String id) {
        if (id.equals(Profiles.current(this).id) && prefs != null) {
            refreshAvatar();
            return;
        }
        Profiles.setCurrent(this, id);
        prefs = Profiles.homePrefs(this);
        refreshAvatar();
        folderMode = false;
        moveIndex = -1;
        String mode = prefs.getString("shelf_mode", "suggest");
        shelfMode = mode;
        styleTabs();
        heroItems = new ArrayList<>();
        heroIndex = 0;
        heroVersion = -1;
        heroFront.setImageDrawable(null);
        heroBack.setImageDrawable(null);

        boolean scenesMode = Scenes.isScenesLook(this) && sceneHome != null;
        if (scenesMode) {
            loadApps();
            shelfEntry = null;
            if (glassBg == null || glassBg.isRecycled()) {
                Bitmap curSceneBg = sceneHome.sceneView.getCurrentBgBitmap();
                if (curSceneBg != null && !curSceneBg.isRecycled()) {
                    glassBg = Ui.glassBackdrop(curSceneBg, 192, 108);
                }
            }
            sceneHome.refreshWhoBar();
            sceneHome.refreshKeepWatching();
            sceneHome.rebuildDock();
            LiquidGlass.clearBakedCaches();
            invalidateGlass();
            sceneHome.focusDock(0);
        } else {
            wallStyle = prefs.getString("wallpaper", "aurora");
            setWallpaper(wallStyle);
            setHeroShown(false);
            loadApps();
            buildGrid();
            shelfEntry = null;
            focusIndex(0);
            loadHero();
        }
    }

    // ---------------------------------------------------------------- tvOS context menu

    FrameLayout menuLayer;
    View menuReturnFocus;

    /**
     * tvOS-style context menu: a dark Liquid Glass panel beside the focused card, title on top,
     * rows below; the focused row becomes a white pill with dark text. Back closes it.
     */
    void showMenu(View anchor, String title, List<String> labels, List<Runnable> actions, int destructive) {
        closeMenu();
        menuReturnFocus = anchor;
        stopSway(null);
        menuLayer = new FrameLayout(this);
        menuLayer.setBackgroundColor(0x00000000);
        menuLayer.setClickable(true);

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(8), dp(12), dp(8), dp(10));
        // "Regular" Liquid Glass: heavier dimming so the menu text stays legible over anything.
        LiquidGlass glass = new LiquidGlass(dp(20), 0xB81A1A20, glassSource, screenW, screenH, unit);
        glass.lens = dp(8);
        panel.setBackground(glass);
        panel.setClipChildren(false);
        panel.setClipToPadding(false);

        TextView head = text(11, Ui.font(this, "semibold"), 0.55f);
        head.setText(title);
        head.setShadowLayer(0, 0, 0, 0);
        head.setPadding(dp(12), 0, dp(12), dp(8));
        head.setSingleLine(true);
        head.setEllipsize(TextUtils.TruncateAt.END);
        panel.addView(head);

        List<View> rows = new ArrayList<>();
        for (int i = 0; i < labels.size(); i++) {
            int idx = i;
            TextView row = text(14, Ui.font(this, "medium"), 1f);
            row.setText(labels.get(i));
            row.setShadowLayer(0, 0, 0, 0);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinHeight(dp(34));
            row.setPadding(dp(12), dp(6), dp(12), dp(8));
            row.setLineSpacing(0f, 1.08f);
            row.setFocusable(true);
            row.setClickable(true);
            int base = i == destructive ? 0xFFFF6B5E : Color.WHITE;
            row.setTextColor(base);
            GradientDrawable pill = new GradientDrawable();
            pill.setCornerRadius(dp(12));
            pill.setColor(Color.TRANSPARENT);
            row.setBackground(pill);
            row.setOnFocusChangeListener((v, has) -> {
                pill.setColor(has ? 0xFFFFFFFF : Color.TRANSPARENT);
                row.setTextColor(has ? (idx == destructive ? 0xFFD7372A : 0xFF111114) : base);
            });
            row.setOnClickListener(v -> {
                closeMenu();
                actions.get(idx).run();
            });
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = dp(2);
            panel.addView(row, rlp);
            rows.add(row);
        }
        // Wrap focus top <-> bottom and keep it inside the menu.
        for (int i = 0; i < rows.size(); i++) {
            View r = rows.get(i);
            r.setId(View.generateViewId());
        }
        for (int i = 0; i < rows.size(); i++) {
            View r = rows.get(i);
            r.setNextFocusUpId(rows.get((i - 1 + rows.size()) % rows.size()).getId());
            r.setNextFocusDownId(rows.get((i + 1) % rows.size()).getId());
            r.setNextFocusLeftId(r.getId());
            r.setNextFocusRightId(r.getId());
        }

        int w = dp(236);
        int[] loc = new int[2];
        anchor.getLocationInWindow(loc);
        float aw = anchor.getWidth() * anchor.getScaleX(), ah = anchor.getHeight() * anchor.getScaleY();
        int x = (int) (loc[0] + aw + dp(18));
        if (x + w > screenW - dp(24)) x = (int) (loc[0] - w - dp(18));
        x = Math.max(dp(24), x);
        panel.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED);
        int h = panel.getMeasuredHeight();
        int y = (int) (loc[1] + ah / 2 - h / 2f);
        y = Math.max(dp(24), Math.min(y, screenH - h - dp(24)));
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = x;
        plp.topMargin = y;
        menuLayer.addView(panel, plp);
        root.addView(menuLayer, match());

        // Pop in from the card's side.
        panel.setPivotX(x > loc[0] ? 0 : w);
        panel.setPivotY(h / 2f);
        panel.setAlpha(0f);
        panel.setScaleX(0.9f);
        panel.setScaleY(0.9f);
        panel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(LIFT).start();
        menuLayer.animate().setDuration(220).start();
        menuLayer.setBackgroundColor(0x59000000);
        if (!rows.isEmpty()) rows.get(0).requestFocus();
    }

    void closeMenu() {
        if (menuLayer == null) return;
        FrameLayout m = menuLayer;
        menuLayer = null;
        m.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        m.animate().alpha(0f).setDuration(150).withEndAction(() -> root.removeView(m)).start();
        if (menuReturnFocus != null && menuReturnFocus.isAttachedToWindow()) menuReturnFocus.requestFocus();
        menuReturnFocus = null;
    }

    void startSafe(Intent i) {
        try {
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException e) {
            toast(I18n.resourceString(this, R.string.message_not_available_on_tv));
        }
    }

    // ---------------------------------------------------------------- move mode

    void startMove(int index) {
        stopSway(null);
        moveIndex = index;
        focusIndex(index);
        startWiggle(tiles.get(index));
        toast(I18n.resourceString(this, R.string.message_use_arrows_to_move));
    }

    void moveTo(int to) {
        int cols = Math.max(1, currentDockCols);
        int last = apps.size() - 1;  // the folder tile always stays at the end
        if (to > last && moveIndex / cols < last / cols) to = last;
        if (to < 0 || to > last || to == moveIndex) return;
        Map<String, int[]> before = tilePositions();
        AppEntry e = apps.remove(moveIndex);
        apps.add(to, e);
        moveIndex = to;
        saveOrder();
        buildGrid();
        focusIndex(to);
        startWiggle(tiles.get(to));
        slideFrom(before);
    }

    /** Window position of every visible card, keyed by app, for the move animation. */
    Map<String, int[]> tilePositions() {
        Map<String, int[]> m = new LinkedHashMap<>();
        for (int i = 0; i < tiles.size(); i++) {
            int[] loc = new int[2];
            tiles.get(i).getLocationInWindow(loc);
            m.put(shown.get(i).key, loc);
        }
        return m;
    }

    /**
     * tvOS-style reflow: after the grid is rebuilt in its new order, every card starts at its old
     * on-screen position and glides to its new slot, so neighbours visibly make room.
     */
    void slideFrom(Map<String, int[]> before) {
        content.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                content.getViewTreeObserver().removeOnPreDrawListener(this);
                for (int i = 0; i < tiles.size(); i++) {
                    int[] old = before.get(shown.get(i).key);
                    if (old == null) continue;
                    View t = tiles.get(i);
                    int[] now = new int[2];
                    t.getLocationInWindow(now);
                    float dx = old[0] - now[0], dy = old[1] - now[1];
                    if (dx == 0 && dy == 0) continue;
                    if (Math.abs(dy) > tileH / 2f && Math.abs(dx) > tileW * 1.5f) {
                        // Wrapped to another row (end of a row): a slide would streak across the
                        // whole screen, so settle into the new slot instead, as tvOS does.
                        View cell = (View) t.getParent();
                        cell.setAlpha(0f);
                        cell.setScaleX(0.86f);
                        cell.setScaleY(0.86f);
                        cell.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(240).setInterpolator(EASE).start();
                        continue;
                    }
                    t.setTranslationX(dx);
                    t.setTranslationY(dy);
                    t.animate().translationX(0).translationY(0).setDuration(260).setInterpolator(EASE).start();
                }
                return true;
            }
        });
    }

    void endMove() {
        stopWiggle();
        moveIndex = -1;
    }

    void startWiggle(View v) {
        stopWiggle();
        wiggle = ObjectAnimator.ofFloat(v, View.ROTATION, -1.5f, 1.5f);
        wiggle.setDuration(130);
        wiggle.setRepeatCount(ValueAnimator.INFINITE);
        wiggle.setRepeatMode(ValueAnimator.REVERSE);
        wiggle.start();
    }

    void stopWiggle() {
        if (wiggle != null) {
            wiggle.cancel();
            Object t = wiggle.getTarget();
            if (t instanceof View) ((View) t).setRotation(0);
            wiggle = null;
        }
    }

    // ---------------------------------------------------------------- helpers

    TextView text(float sp, Typeface tf, float alpha) {
        TextView t = new TextView(this);
        Ui.textSize(t, sp);
        t.setTypeface(tf);
        t.setTextColor(Color.WHITE);
        t.setAlpha(alpha);
        t.setShadowLayer(10, 0, 2, 0x99000000);
        return t;
    }

    FrameLayout.LayoutParams match() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    /** Design units (1/960 of the screen width), so layout follows the display's resolution. */
    int dp(float v) {
        return Math.round(v * unit);
    }

    void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
