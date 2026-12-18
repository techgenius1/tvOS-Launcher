package com.techgenius.tvoslauncher;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import com.techgenius.tvoslauncher.present.BootReceiver;

import java.util.ArrayList;
import java.util.List;

/**
 * AccessibilityService for:
 *  - Global remote key interception & remapping (Button Mapper: 1x, 2x, 3x tap over any app + Send Key Code)
 *  - Control Panel overlay & Recent Apps overlay over any app
 *  - Fast boot launch & stock launcher interception on boot (when Launch on System Boot is enabled)
 *  - Volume key hold repeat fix (including Android 9 projectors like Magcubic HY320, without ADB getevent)
 *  - Turning the screen off (Android 9+ GLOBAL_ACTION_LOCK_SCREEN)
 *  - Pressing Force stop -> OK when cleaning background apps
 */
public class PowerService extends AccessibilityService {
    static PowerService instance;

    private static final List<String> queue = new ArrayList<>();
    private static Runnable onDone;
    private static String current;
    private static boolean clickedStop, clickedOk;
    private static int forceStopSucceeded, forceStopFailed, lastForceStopFailedCount;
    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static final Runnable timeout = () -> advance(true);

    // Volume hold repeat state (handles both LocalAdb getevent and Android 9 IR projector repeat/pulses)
    private AudioManager audioManager;
    private volatile int volDir = 0;
    private volatile long volDownTime = 0L;
    private volatile long lastKeyActiveTime = 0L;
    private volatile long lastDownTime = 0L;
    private volatile int lastDownDir = 0;
    private volatile long lastPulseDuration = 999L;
    private volatile long lastStepTime = 0L;
    private volatile long mode3LastReleaseMs = 0L;
    private volatile android.os.IBinder cachedInputBinder = null;
    private volatile boolean volWatchActive = false;
    private volatile boolean volLongPressRegistered = false;
    private Object volLongPressProxy;
    private Thread volWatchThread;
    private volatile boolean audioDumpWatchActive = false;
    private Thread audioDumpWatchThread;
    private final Object volDumpWakeLock = new Object();
    private static final java.util.concurrent.ExecutorService DUMP_WRITER_EXEC =
            Ui.newIdlePool(1, 15L, "vol-dump-writer");
    private android.content.BroadcastReceiver volumeChangedReceiver;
    private volatile boolean volumeReceiverRegistered = false;
    private volatile int pendingBroadcastVolDir = 0;
    private volatile long pendingBroadcastVolMs = 0L;
    private volatile long serviceConnectedElapsedMs = 0L;
    private volatile long lastDpadEventUptimeMs = 0L;
    private volatile boolean foregroundIsGame = false;
    private volatile boolean keyFilterCurrentlyEnabled = true;
    public static volatile String lastForegroundAppPackage = "";
    public static volatile String lastExternalForegroundPackage = "";
    private static final long VOL_REPEAT_INITIAL_MS = 280L;
    private static final long VOL_REPEAT_INTERVAL_MS = 85L;

    static boolean isTransientOverlayOrIme(String pkg) {
        if (pkg == null || pkg.isEmpty()) return true;
        if ("com.android.systemui".equals(pkg) || "android".equals(pkg)) return true;
        String lower = pkg.toLowerCase(java.util.Locale.US);
        return lower.contains("inputmethod")
                || lower.contains("keyboard")
                || lower.contains("gboard")
                || lower.contains("leanback.ime")
                || lower.endsWith(".ime")
                || "com.google.android.katniss".equals(pkg);
    }

    /**
     * Returns the package name of the topmost live application window (ignoring accessibility
     * overlays, system UI, and IMEs). Returns {@code selfPkg} when our own Activity is on top,
     * an external package name when another app is in the foreground, or {@code ""} if unavailable.
     */
    public static String getTopApplicationWindowPackage(Context c) {
        PowerService svc = instance;
        if (svc == null) return "";
        try {
            if (Build.VERSION.SDK_INT >= 21) {
                List<android.view.accessibility.AccessibilityWindowInfo> windows = svc.getWindows();
                if (windows != null && !windows.isEmpty()) {
                    String bestPkg = "";
                    int bestLayer = Integer.MIN_VALUE;
                    for (android.view.accessibility.AccessibilityWindowInfo w : windows) {
                        if (w == null) continue;
                        if (w.getType() != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) {
                            continue;
                        }
                        AccessibilityNodeInfo root = null;
                        try {
                            root = w.getRoot();
                            if (root == null || root.getPackageName() == null) continue;
                            String pkg = root.getPackageName().toString();
                            if (isTransientOverlayOrIme(pkg)) continue;
                            int layer = w.getLayer();
                            if (bestPkg.isEmpty() || layer >= bestLayer) {
                                bestLayer = layer;
                                bestPkg = pkg;
                            }
                        } catch (Throwable ignored) {
                        } finally {
                            if (root != null) {
                                try { root.recycle(); } catch (Throwable ignored) { }
                            }
                        }
                    }
                    if (!bestPkg.isEmpty()) return bestPkg;
                }
            }
        } catch (Throwable ignored) {
        }
        AccessibilityNodeInfo activeRoot = null;
        try {
            activeRoot = svc.getRootInActiveWindow();
            if (activeRoot != null && activeRoot.getPackageName() != null) {
                String pkg = activeRoot.getPackageName().toString();
                if (!isTransientOverlayOrIme(pkg)) {
                    return pkg;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (activeRoot != null) {
                try { activeRoot.recycle(); } catch (Throwable ignored) { }
            }
        }
        return "";
    }

    public static Context getActiveContextOr(Context fallback) {
        PowerService s = instance;
        return s != null ? s : fallback;
    }

    /**
     * Repairs Accessibility Service on unlocked boot / package update (fixes MIUI TV resetting
     * enabled_accessibility_services on reboot or adb install -r) and reports whether Home
     * should be forced to foreground because FallbackHome or Home Fix is active.
     */
    public static boolean onBootOrPackageReplaced(Context c, boolean isLockedBoot) {
        if (c == null || isLockedBoot) return false;
        Context appCtx = c.getApplicationContext();
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                android.os.UserManager um = (android.os.UserManager) appCtx.getSystemService(Context.USER_SERVICE);
                if (um != null && !um.isUserUnlocked()) return false;
            } catch (Throwable ignored) {
            }
        }
        try {
            LocalAdb.ensureKeepAliveWatchdog(appCtx);
            LocalAdb.checkAndRepairPermissionsIfNeeded(appCtx, true);
            LocalAdb.scheduleKeepAliveRepair(appCtx, 4_000L);
            LocalAdb.scheduleKeepAliveRepair(appCtx, 12_000L);
        } catch (Throwable ignored) {
        }
        try {
            return ButtonMapper.isHomeFixEnabled(appCtx) || Perms.isFallbackHomeActive(appCtx);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void setKeyFilteringEnabled(boolean enable) {
        if (keyFilterCurrentlyEnabled == enable) return;
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info != null) {
                if (enable) {
                    info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
                            | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                            | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                            | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
                } else {
                    info.flags &= ~AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
                }
                setServiceInfo(info);
                keyFilterCurrentlyEnabled = enable;
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isGameOrEmulatorPackage(Context c, String pkg) {
        if (c == null || pkg == null || pkg.isEmpty()) return false;
        if (pkg.equals(c.getPackageName())) return false;
        String lower = pkg.toLowerCase(java.util.Locale.US);
        if (lower.contains("ppsspp")
                || lower.contains("retroarch")
                || lower.contains("dolphinemu")
                || lower.contains("aethersx2")
                || lower.contains("duckstation")
                || lower.contains("epsxe")
                || lower.contains("citra")
                || lower.contains("lime3ds")
                || lower.contains("lemuroid")
                || lower.contains("mupen64")
                || lower.contains("drastic")
                || lower.contains("redream")
                || lower.contains("flycast")
                || lower.contains("vita3k")
                || lower.contains("yuzu")
                || lower.contains("sudachi")
                || lower.contains("skyline")
                || lower.contains("winlator")
                || lower.contains("steamlink")
                || lower.contains("limelight")
                || lower.contains("moonlight")
                || lower.contains("geforcenow")) {
            return true;
        }
        try {
            android.content.pm.ApplicationInfo ai = c.getPackageManager().getApplicationInfo(pkg, 0);
            if (ai != null) {
                if ((ai.flags & android.content.pm.ApplicationInfo.FLAG_IS_GAME) != 0) {
                    return true;
                }
                if (Build.VERSION.SDK_INT >= 26 && ai.category == android.content.pm.ApplicationInfo.CATEGORY_GAME) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    // Caffeine Mode (denies Android TV idle / sleep / automatic ambient mode)
    private static android.os.PowerManager.WakeLock caffeineWakeLock;
    private static final Runnable caffeineHeartbeat = new Runnable() {
        @Override
        public void run() {
            Context ctx = instance != null ? instance : MainActivity.activeInstance;
            if (ctx != null && isCaffeineEnabled(ctx)) {
                ensureCaffeineWakeLock(ctx, true);
                handler.postDelayed(this, 45_000L);
            }
        }
    };

    public static boolean isCaffeineEnabled(Context c) {
        if (c == null) return false;
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getBoolean("caffeine_mode", false);
    }

    public static void setCaffeineEnabled(Context c, boolean enabled) {
        if (c == null) return;
        c.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .edit().putBoolean("caffeine_mode", enabled).apply();
        syncCaffeine(c);
    }

    public static void syncCaffeine(Context c) {
        if (c == null) return;
        boolean en = isCaffeineEnabled(c);
        ensureCaffeineWakeLock(c.getApplicationContext(), en);
        handler.removeCallbacks(caffeineHeartbeat);
        if (en) {
            handler.postDelayed(caffeineHeartbeat, 45_000L);
        }
        if (MainActivity.activeInstance != null) {
            MainActivity.activeInstance.runOnUiThread(() -> {
                if (MainActivity.activeInstance != null) {
                    MainActivity.activeInstance.syncCaffeineWindowFlag();
                }
            });
        }
    }

    @SuppressWarnings("deprecation")
    private static synchronized void ensureCaffeineWakeLock(Context appCtx, boolean acquire) {
        try {
            if (acquire) {
                if (caffeineWakeLock == null) {
                    android.os.PowerManager pm = (android.os.PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
                    if (pm != null) {
                        caffeineWakeLock = pm.newWakeLock(
                                android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                                        | android.os.PowerManager.ON_AFTER_RELEASE,
                                "tvoslauncher:CaffeineWakeLock");
                        caffeineWakeLock.setReferenceCounted(false);
                    }
                }
                if (caffeineWakeLock != null && !caffeineWakeLock.isHeld()) {
                    caffeineWakeLock.acquire();
                }
            } else {
                if (caffeineWakeLock != null && caffeineWakeLock.isHeld()) {
                    caffeineWakeLock.release();
                }
            }
        } catch (Throwable ignored) {}
    }

    private void stepVolume(int dir) {
        if (dir == 0) return;
        if (audioManager == null) {
            audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        }
        if (audioManager == null) return;
        lastStepTime = SystemClock.uptimeMillis();
        int adjust = dir > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER;
        try {
            int before = -1;
            if (Build.VERSION.SDK_INT <= 28) {
                try {
                    before = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                } catch (Throwable ignored) {
                }
            }
            audioManager.adjustSuggestedStreamVolume(
                    adjust,
                    AudioManager.USE_DEFAULT_STREAM_TYPE,
                    AudioManager.FLAG_SHOW_UI);
            if (Build.VERSION.SDK_INT <= 28) {
                int after = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                if (before >= 0 && after == before) {
                    audioManager.adjustStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            adjust,
                            AudioManager.FLAG_SHOW_UI);
                }
            }
        } catch (Throwable t) {
            try {
                audioManager.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        adjust,
                        AudioManager.FLAG_SHOW_UI);
            } catch (Throwable ignored) {
            }
        }
    }

    private final Runnable volRepeatRunnable = new Runnable() {
        @Override
        public void run() {
            int d = volDir;
            if (d == 0) return;
            int mode = ButtonMapper.getVolumeHoldFixMode(PowerService.this);
            if (mode == ButtonMapper.VOLUME_FIX_MODE_3) {
                if (SystemClock.uptimeMillis() - mode3LastReleaseMs < 240L) {
                    volDir = 0;
                    return;
                }
                android.os.IBinder ib = cachedInputBinder;
                if (ib != null && checkHardwareKeyDownState(ib) == 0) {
                    volDir = 0;
                    mode3LastReleaseMs = SystemClock.uptimeMillis();
                    return;
                }
            }
            long activeRef = Math.max(volDownTime, lastKeyActiveTime);
            if (SystemClock.uptimeMillis() - activeRef > 4500L) {
                volDir = 0;
                return;
            }
            if (volDir != d) return;
            stepVolume(d);
            if (volDir == d) {
                handler.postDelayed(this, VOL_REPEAT_INTERVAL_MS);
            }
        }
    };

    private void onVolumeKeyState(int dir, boolean down, boolean isRepeat) {
        if (!ButtonMapper.isVolumeHoldFixEnabled(this)) {
            volDir = 0;
            handler.removeCallbacks(volRepeatRunnable);
            return;
        }
        int mode = ButtonMapper.getVolumeHoldFixMode(this);
        if (mode == ButtonMapper.VOLUME_FIX_MODE_3) {
            // Mode 3 (Onn TV Box): Zero-overshoot release speed for both ADB and Secure modes
            if (isRepeat) {
                return;
            }
            if (!down) {
                volDir = 0;
                mode3LastReleaseMs = SystemClock.uptimeMillis();
                handler.removeCallbacks(volRepeatRunnable);
                return;
            }
            long now = SystemClock.uptimeMillis();
            if (now - mode3LastReleaseMs < 180L) {
                return;
            }
            if (volDir == dir) {
                return;
            }
            handler.removeCallbacks(volRepeatRunnable);
            volDir = dir;
            volDownTime = now;
            lastKeyActiveTime = now;
            handler.postDelayed(volRepeatRunnable, 270L);
            return;
        }
        if (mode == ButtonMapper.VOLUME_FIX_MODE_1) {
            // Mode 1 (Standard - Default): Original v2.0.5 timing & behavior (320ms initial delay, no pulse-burst/repeat injection)
            if (isRepeat) {
                return;
            }
            if (!down) {
                handler.removeCallbacks(volRepeatRunnable);
                if (dir == 0 || volDir == dir) {
                    volDir = 0;
                }
                return;
            }
            if (volDir == dir) {
                return;
            }
            handler.removeCallbacks(volRepeatRunnable);
            volDir = dir;
            long now = SystemClock.uptimeMillis();
            volDownTime = now;
            lastKeyActiveTime = now;
            handler.postDelayed(volRepeatRunnable, 320L);
            return;
        }

        // Mode 2 (HY320 / Projector): 280ms initial delay + IR repeat & pulse-burst handling
        long now = SystemClock.uptimeMillis();
        if (down) {
            lastKeyActiveTime = now;
            if (volDir != dir) {
                volDownTime = now;
            }
            if (isRepeat) {
                if (now - lastStepTime >= 70L) {
                    stepVolume(dir);
                }
                volDir = dir;
                handler.removeCallbacks(volRepeatRunnable);
                handler.postDelayed(volRepeatRunnable, VOL_REPEAT_INTERVAL_MS);
                return;
            }
            // Magcubic HY320 rapid DOWN/UP pulse burst when holding volume button:
            // if the previous press was a short IR pulse (<110ms) and a new DOWN in the same direction arrives within 240ms
            if (lastDownDir == dir && lastPulseDuration < 110L && (now - lastDownTime) < 240L) {
                lastDownTime = now;
                if (now - lastStepTime >= 70L) {
                    stepVolume(dir);
                }
                volDir = dir;
                handler.removeCallbacks(volRepeatRunnable);
                handler.postDelayed(volRepeatRunnable, VOL_REPEAT_INTERVAL_MS);
                return;
            }
            lastDownDir = dir;
            lastDownTime = now;
            if (volDir != dir) {
                volDir = dir;
                volDownTime = now;
                handler.removeCallbacks(volRepeatRunnable);
                handler.postDelayed(volRepeatRunnable, VOL_REPEAT_INITIAL_MS);
            }
        } else {
            if (volDownTime > 0L) {
                lastPulseDuration = Math.max(0L, now - volDownTime);
            }
            if (dir == 0 || volDir == dir) {
                volDir = 0;
                handler.removeCallbacks(volRepeatRunnable);
            }
        }
    }

    @Override
    protected void onServiceConnected() {
        instance = this;
        LocalAdb.onAccessibilityServiceConnected();
        serviceConnectedElapsedMs = SystemClock.elapsedRealtime();

        // If "Launch Automatically on System Boot" is enabled and the system just booted,
        // AccessibilityService connects much earlier than BOOT_COMPLETED on many TVs: launch Home immediately!
        if (SystemClock.elapsedRealtime() < 150_000L) {
            try {
                if (BootReceiver.isLaunchOnBootEnabled(this)) {
                    BootReceiver.triggerFastBootSequenceIfNeeded(this);
                }
            } catch (Throwable ignored) {
            }
        }

        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info != null) {
                info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
                        | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                        | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                        | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
                setServiceInfo(info);
            }
        } catch (Throwable ignored) {
        }

        handler.post(() -> {
            try {
                audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                syncVolumeHoldFix();
                syncCaffeine(this);
                LocalAdb.ensureKeepAliveWatchdog(this);
                MediaWatchService.ensureSessionTracking(this);
            } catch (Throwable ignored) {
            }
        });
    }

    @Override
    public boolean onUnbind(Intent intent) {
        unregisterVolumeLongPressListener();
        stopVolumeWatcher();
        stopAudioDumpVolumeWatcher();
        if (instance == this) instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        unregisterVolumeLongPressListener();
        unregisterVolumeChangedReceiver();
        stopVolumeWatcher();
        stopAudioDumpVolumeWatcher();
        if (instance == this) instance = null;
        Context appCtx = getApplicationContext();
        if (LocalAdb.shouldAutoRepairAccessibility(appCtx)) {
            LocalAdb.scheduleKeepAliveRepair(appCtx, 1000L);
        }
        super.onDestroy();
    }

    private synchronized void registerVolumeChangedReceiver() {
        if (volumeReceiverRegistered) return;
        try {
            if (volumeChangedReceiver == null) {
                volumeChangedReceiver = new android.content.BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        if (intent == null || !"android.media.VOLUME_CHANGED_ACTION".equals(intent.getAction())) {
                            return;
                        }
                        if (!ButtonMapper.isVolumeHoldFixEnabled(PowerService.this)) return;
                        long now = SystemClock.uptimeMillis();
                        // Ignore broadcasts triggered by our own stepVolume() repeat ticks
                        if (now - lastStepTime < 160L) return;
                        int stream = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
                        if (stream != AudioManager.STREAM_MUSIC
                                && stream != AudioManager.STREAM_SYSTEM
                                && stream != AudioManager.STREAM_RING
                                && stream != AudioManager.STREAM_ALARM
                                && stream != AudioManager.STREAM_VOICE_CALL
                                && stream != -1) {
                            return;
                        }
                        int cur = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
                        int prev = intent.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1);
                        int dir = 0;
                        if (cur >= 0 && prev >= 0 && cur != prev) {
                            dir = cur > prev ? 1 : -1;
                        }
                        if (dir != 0) {
                            pendingBroadcastVolDir = dir;
                            pendingBroadcastVolMs = now;
                            synchronized (volDumpWakeLock) {
                                volDumpWakeLock.notifyAll();
                            }
                        }
                    }
                };
            }
            android.content.IntentFilter filter = new android.content.IntentFilter("android.media.VOLUME_CHANGED_ACTION");
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(volumeChangedReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(volumeChangedReceiver, filter);
            }
            volumeReceiverRegistered = true;
        } catch (Throwable ignored) {
            volumeReceiverRegistered = false;
        }
    }

    private synchronized void unregisterVolumeChangedReceiver() {
        if (!volumeReceiverRegistered) return;
        volumeReceiverRegistered = false;
        pendingBroadcastVolDir = 0;
        pendingBroadcastVolMs = 0L;
        try {
            if (volumeChangedReceiver != null) {
                unregisterReceiver(volumeChangedReceiver);
            }
        } catch (Throwable ignored) {
        }
    }

    private void ensureHiddenApiPolicyForBinderDump() {
        if (LocalAdb.hasWriteSecureSettings(this)) {
            try {
                android.content.ContentResolver cr = getContentResolver();
                Settings.Global.putInt(cr, "hidden_api_policy", 1);
                Settings.Global.putInt(cr, "hidden_api_policy_p_apps", 1);
                Settings.Global.putInt(cr, "hidden_api_policy_pre_p_apps", 1);
            } catch (Throwable ignored) {
            }
        }
    }

    void syncVolumeHoldFix() {
        volDir = 0;
        handler.removeCallbacks(volRepeatRunnable);
        if (ButtonMapper.isVolumeHoldFixEnabled(this)) {
            int mode = ButtonMapper.getVolumeHoldFixMode(this);
            boolean persistentAdbMode = LocalAdb.getAdbMode(this) == LocalAdb.ADB_MODE_PERSISTENT;
            ensureHiddenApiPolicyForBinderDump();
            registerVolumeChangedReceiver();
            // On Android 8/9 (API <= 28), MediaSessionManager.setOnVolumeKeyLongPressListener buffers
            // ACTION_DOWN in MediaSessionService until ACTION_UP when FLAG_REQUEST_FILTER_KEY_EVENTS is set,
            // which blocks AudioService/VOLUME_CHANGED_ACTION during hold on Xiaomi MiTV-AXS00 & Philips TVs.
            // Only register it on API >= 29 OR when DUMP + getevent are both unavailable.
            boolean avoidLongPressApi = Build.VERSION.SDK_INT <= 28
                    && (LocalAdb.hasDumpPermission(this) || persistentAdbMode);
            if (avoidLongPressApi) {
                unregisterVolumeLongPressListener();
            } else {
                registerVolumeLongPressListener();
            }
            // Only connect to Local ADB in the background when Persistent ADB Mode is selected
            if (persistentAdbMode && (!LocalAdb.hasDumpPermission(this) || !LocalAdb.hasVolumeLongPressPermission(this))) {
                LocalAdb.grantVolumeLongPressPermissionIfNeeded(this, () -> {
                    if (instance == this && ButtonMapper.isVolumeHoldFixEnabled(this)) {
                        ensureHiddenApiPolicyForBinderDump();
                        boolean avoidLp = Build.VERSION.SDK_INT <= 28
                                && (LocalAdb.hasDumpPermission(this)
                                || LocalAdb.getAdbMode(this) == LocalAdb.ADB_MODE_PERSISTENT);
                        if (avoidLp) {
                            unregisterVolumeLongPressListener();
                        } else {
                            registerVolumeLongPressListener();
                        }
                        startAudioDumpVolumeWatcher();
                        if (ButtonMapper.getVolumeHoldFixMode(this) == ButtonMapper.VOLUME_FIX_MODE_2
                                && LocalAdb.hasDumpPermission(this)) {
                            stopVolumeWatcher();
                        }
                    }
                });
            }
            if (mode == ButtonMapper.VOLUME_FIX_MODE_2) {
                // Mode 2 (HY320 / Projector): AudioService binder dump watcher for both Secure & Persistent modes
                startAudioDumpVolumeWatcher();
                if (persistentAdbMode && !LocalAdb.hasDumpPermission(this)) {
                    startVolumeWatcher();
                } else {
                    stopVolumeWatcher();
                }
            } else {
                // Mode 1 (Standard - Default) & Mode 3 (Onn): LocalAdb getevent only in Persistent ADB Mode;
                // AudioService + VOLUME_CHANGED_ACTION + InputReader dump in Secure / ADB WiFi Mode.
                if (persistentAdbMode) {
                    startVolumeWatcher();
                } else {
                    stopVolumeWatcher();
                }
                startAudioDumpVolumeWatcher();
            }
        } else {
            unregisterVolumeLongPressListener();
            unregisterVolumeChangedReceiver();
            stopVolumeWatcher();
            stopAudioDumpVolumeWatcher();
        }
    }

    private synchronized boolean registerVolumeLongPressListener() {
        if (volLongPressRegistered) return true;
        if (!LocalAdb.hasVolumeLongPressPermission(this)) return false;
        try {
            if (LocalAdb.hasWriteSecureSettings(this)) {
                try {
                    android.content.ContentResolver cr = getContentResolver();
                    Settings.Global.putInt(cr, "hidden_api_policy", 1);
                    Settings.Global.putInt(cr, "hidden_api_policy_p_apps", 1);
                    Settings.Global.putInt(cr, "hidden_api_policy_pre_p_apps", 1);
                } catch (Throwable ignored) {
                }
            }
            android.media.session.MediaSessionManager msm =
                    (android.media.session.MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm == null) return false;
            Class<?> listenerClass = Class.forName(
                    "android.media.session.MediaSessionManager$OnVolumeKeyLongPressListener");
            java.lang.reflect.Method setMethod = android.media.session.MediaSessionManager.class
                    .getMethod("setOnVolumeKeyLongPressListener", listenerClass, Handler.class);
            if (volLongPressProxy == null) {
                volLongPressProxy = java.lang.reflect.Proxy.newProxyInstance(
                        listenerClass.getClassLoader(),
                        new Class<?>[]{listenerClass},
                        (proxy, method, args) -> {
                            String mName = method.getName();
                            if ("onVolumeKeyLongPress".equals(mName)
                                    && args != null && args.length == 1 && args[0] instanceof KeyEvent) {
                                onSystemVolumeKeyLongPress((KeyEvent) args[0]);
                                return null;
                            }
                            if ("equals".equals(mName) && args != null && args.length == 1) {
                                return proxy == args[0];
                            }
                            if ("hashCode".equals(mName)) {
                                return System.identityHashCode(proxy);
                            }
                            if ("toString".equals(mName)) {
                                return "PowerServiceVolumeKeyLongPressListener";
                            }
                            return null;
                        });
            }
            setMethod.invoke(msm, volLongPressProxy, handler);
            volLongPressRegistered = true;
            return true;
        } catch (Throwable t) {
            volLongPressRegistered = false;
            return false;
        }
    }

    private synchronized void unregisterVolumeLongPressListener() {
        volDir = 0;
        handler.removeCallbacks(volRepeatRunnable);
        if (!volLongPressRegistered) return;
        volLongPressRegistered = false;
        try {
            android.media.session.MediaSessionManager msm =
                    (android.media.session.MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm != null) {
                Class<?> listenerClass = Class.forName(
                        "android.media.session.MediaSessionManager$OnVolumeKeyLongPressListener");
                java.lang.reflect.Method setMethod = android.media.session.MediaSessionManager.class
                        .getMethod("setOnVolumeKeyLongPressListener", listenerClass, Handler.class);
                setMethod.invoke(msm, null, null);
            }
        } catch (Throwable ignored) {
        }
    }

    private void onSystemVolumeKeyLongPress(KeyEvent event) {
        if (event == null || !ButtonMapper.isVolumeHoldFixEnabled(this)) {
            volDir = 0;
            handler.removeCallbacks(volRepeatRunnable);
            return;
        }
        int code = event.getKeyCode();
        if (ButtonMapper.isKeyCustomMapped(this, code)) {
            return;
        }
        int dir = (code == KeyEvent.KEYCODE_VOLUME_UP) ? 1
                : (code == KeyEvent.KEYCODE_VOLUME_DOWN ? -1 : 0);
        if (dir == 0) return;
        int action = event.getAction();
        int mode = ButtonMapper.getVolumeHoldFixMode(this);
        if (action == KeyEvent.ACTION_DOWN) {
            if (mode == ButtonMapper.VOLUME_FIX_MODE_3
                    && SystemClock.uptimeMillis() - mode3LastReleaseMs < 180L) {
                return;
            }
            volDownTime = SystemClock.uptimeMillis();
            if (volDir != dir) {
                volDir = dir;
                stepVolume(dir);
                handler.removeCallbacks(volRepeatRunnable);
                handler.postDelayed(volRepeatRunnable, VOL_REPEAT_INTERVAL_MS);
            }
        } else if (action == KeyEvent.ACTION_UP) {
            volDir = 0;
            if (mode == ButtonMapper.VOLUME_FIX_MODE_3) {
                mode3LastReleaseMs = SystemClock.uptimeMillis();
            }
            handler.removeCallbacks(volRepeatRunnable);
        }
    }

    private synchronized void startVolumeWatcher() {
        if (volWatchActive && volWatchThread != null && volWatchThread.isAlive()) {
            return;
        }
        volWatchActive = true;
        final Context appCtx = getApplicationContext();
        volWatchThread = new Thread(() -> {
            LocalAdb.watchVolumeKeys(
                    appCtx,
                    (dir, down, isRepeat) -> {
                        if (!down && ButtonMapper.getVolumeHoldFixMode(appCtx) == ButtonMapper.VOLUME_FIX_MODE_3) {
                            volDir = 0;
                            mode3LastReleaseMs = SystemClock.uptimeMillis();
                            handler.removeCallbacks(volRepeatRunnable);
                        }
                        handler.post(() -> onVolumeKeyState(dir, down, isRepeat));
                    },
                    () -> instance == this && volWatchActive
                            && LocalAdb.getAdbMode(appCtx) == LocalAdb.ADB_MODE_PERSISTENT
                            && ButtonMapper.isVolumeHoldFixEnabled(appCtx)
                            && (ButtonMapper.getVolumeHoldFixMode(appCtx) == ButtonMapper.VOLUME_FIX_MODE_1
                                || ButtonMapper.getVolumeHoldFixMode(appCtx) == ButtonMapper.VOLUME_FIX_MODE_3
                                || !LocalAdb.hasDumpPermission(appCtx))
            );
        }, "vol-hold-watch");
        volWatchThread.setDaemon(true);
        volWatchThread.start();
    }

    private synchronized void stopVolumeWatcher() {
        volWatchActive = false;
        volDir = 0;
        handler.removeCallbacks(volRepeatRunnable);
        if (volWatchThread != null) {
            volWatchThread.interrupt();
            volWatchThread = null;
        }
    }

    /**
     * Queries InputManagerService ("input" binder) InputReader state in-process using DUMP permission.
     * Returns:
     *   1 if at least one hardware input device reports KeyDowns > 0 ("KeyDowns: 1 keys currently down", etc.)
     *   0 if InputReader state was read and all devices report "KeyDowns: 0 keys currently down"
     *  -1 if inputBinder is unavailable or dump could not be parsed
     */
    private static int checkHardwareKeyDownState(android.os.IBinder inputBinder) {
        if (inputBinder == null) return -1;
        android.os.ParcelFileDescriptor[] pipe = null;
        try {
            pipe = android.os.ParcelFileDescriptor.createPipe();
            final android.os.ParcelFileDescriptor readPfd = pipe[0];
            final android.os.ParcelFileDescriptor writePfd = pipe[1];
            DUMP_WRITER_EXEC.execute(() -> {
                try {
                    inputBinder.dump(writePfd.getFileDescriptor(), new String[0]);
                } catch (Throwable ignored) {
                } finally {
                    try {
                        writePfd.close();
                    } catch (Throwable ignored) {
                    }
                }
            });

            boolean sawAnyKeyDownsLine = false;
            boolean anyDown = false;
            try (java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(
                            new android.os.ParcelFileDescriptor.AutoCloseInputStream(readPfd),
                            java.nio.charset.StandardCharsets.UTF_8), 4096)) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.contains("KeyDowns:")) {
                        sawAnyKeyDownsLine = true;
                        if (!line.contains("KeyDowns: 0 ")) {
                            anyDown = true;
                            break;
                        }
                    } else if (line.startsWith("Input Dispatcher State:")) {
                        break;
                    }
                }
            }
            if (!sawAnyKeyDownsLine) return -1;
            return anyDown ? 1 : 0;
        } catch (Throwable ignored) {
            if (pipe != null) {
                try { pipe[0].close(); } catch (Throwable ignored2) {}
                try { pipe[1].close(); } catch (Throwable ignored2) {}
            }
            return -1;
        }
    }

    /**
     * Volume Hold Fix Engine using AudioService + InputManagerService Binder dumps:
     * - Mode 1 (Standard - Default): Active when LocalAdb getevent is NOT connected (Secure Mode).
     *   Matches both "Audio event log: volume changes" (Android 9-12) and "Events log: volume changes"
     *   (Android 13-14+), and uses InputManagerService InputReader ("KeyDowns: N keys currently down")
     *   for instant, deterministic key-hold and key-release detection.
     * - Mode 2 (HY320 / Projector): Active in both Secure Mode and Persistent ADB Mode, matching
     *   "volume changes" plus IR pulse-burst handling.
     * - Mode 3 (Onn TV Box): Ultra-fast 10ms InputReader release polling while held + 260ms post-release
     *   cooldown so releasing the button stops volume steps immediately with 0 extra taps.
     */
    private static boolean isExternalVolumeEventLine(String line, String myPkg) {
        if (line == null || line.isEmpty()) return false;
        if (myPkg != null && !myPkg.isEmpty() && line.contains(myPkg)) return false;
        boolean isAdjustCall = line.contains("adjustSuggestedStreamVolume")
                || line.contains("adjustStreamVolume")
                || line.contains("adjustVolume");
        if (!isAdjustCall) return false;
        // Match AOSP ("from android/WindowManager", "from android"), SystemUI, Xiaomi MiTV / PatchWall,
        // Philips, MediaTek, Amlogic, Realtek OEM volume dispatchers.
        return line.contains("from android")
                || line.contains("from com.android.systemui")
                || line.contains("from com.xiaomi.")
                || line.contains("from com.mitv.")
                || line.contains("from com.miui.")
                || line.contains("WindowManager")
                || line.contains("MediaSession")
                || line.contains("from system");
    }

    private static int parseVolumeEventDirection(String line) {
        if (line == null) return 0;
        if (line.contains("dir:ADJUST_RAISE")
                || line.contains("dir:1 ")
                || line.contains("dir:1)")
                || line.contains("dir: 1 ")
                || line.contains("direction:1")) {
            return 1;
        }
        if (line.contains("dir:ADJUST_LOWER")
                || line.contains("dir:-1 ")
                || line.contains("dir:-1)")
                || line.contains("dir: -1 ")
                || line.contains("direction:-1")) {
            return -1;
        }
        return 0;
    }

    private synchronized void startAudioDumpVolumeWatcher() {
        if (audioDumpWatchActive && audioDumpWatchThread != null && audioDumpWatchThread.isAlive()) {
            return;
        }
        audioDumpWatchActive = true;
        final Context appCtx = getApplicationContext();
        final String myPkg = appCtx.getPackageName();
        audioDumpWatchThread = new Thread(() -> {
            android.os.IBinder audioBinder = null;
            android.os.IBinder inputBinder = null;
            android.os.PowerManager pm = (android.os.PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
            String prevLastWmLine = null;
            boolean baselineInitialized = false;
            boolean wmKeyIsDown = false;
            int zeroKeyDownTicks = 0;
            long lastFastPulseMs = 0L;
            int lastFastPulseDir = 0;

            while (instance == this && audioDumpWatchActive && ButtonMapper.isVolumeHoldFixEnabled(appCtx)) {
                try {
                    long nowLoopMs = SystemClock.uptimeMillis();
                    boolean hasPendingBroadcast = pendingBroadcastVolDir != 0 && (nowLoopMs - pendingBroadcastVolMs) < 350L;
                    // Pause binder dump polling while a game/emulator is in the foreground or during brief D-Pad bursts
                    // (never pause if a volume key is actively held or a VOLUME_CHANGED broadcast just arrived)
                    if (foregroundIsGame || (!wmKeyIsDown && !hasPendingBroadcast && (nowLoopMs - lastDpadEventUptimeMs) < 250L)) {
                        Thread.sleep(foregroundIsGame ? 250L : 80L);
                        continue;
                    }
                    int mode = ButtonMapper.getVolumeHoldFixMode(appCtx);
                    // In Mode 1 or Mode 3, when Persistent ADB Mode is active and getevent stream is connected, let getevent handle it
                    if ((mode == ButtonMapper.VOLUME_FIX_MODE_1 || mode == ButtonMapper.VOLUME_FIX_MODE_3)
                            && LocalAdb.volWatchConnected) {
                        if (wmKeyIsDown) {
                            wmKeyIsDown = false;
                            volDir = 0;
                            handler.removeCallbacks(volRepeatRunnable);
                            handler.post(() -> onVolumeKeyState(0, false, false));
                        }
                        prevLastWmLine = null;
                        baselineInitialized = false;
                        Thread.sleep(1000L);
                        continue;
                    }
                    // Require android.permission.DUMP and interactive screen
                    if (!LocalAdb.hasDumpPermission(appCtx) || (pm != null && !pm.isInteractive())) {
                        if (wmKeyIsDown) {
                            wmKeyIsDown = false;
                            volDir = 0;
                            handler.removeCallbacks(volRepeatRunnable);
                            handler.post(() -> onVolumeKeyState(0, false, false));
                        }
                        prevLastWmLine = null;
                        baselineInitialized = false;
                        Thread.sleep(1200L);
                        continue;
                    }
                    if (audioBinder == null || inputBinder == null) {
                        try {
                            Class<?> sm = Class.forName("android.os.ServiceManager");
                            java.lang.reflect.Method getService = sm.getMethod("getService", String.class);
                            if (audioBinder == null) {
                                audioBinder = (android.os.IBinder) getService.invoke(null, Context.AUDIO_SERVICE);
                            }
                            if (inputBinder == null) {
                                inputBinder = (android.os.IBinder) getService.invoke(null, Context.INPUT_SERVICE);
                                cachedInputBinder = inputBinder;
                            }
                        } catch (Throwable ignored) {
                        }
                        if (audioBinder == null && inputBinder == null) {
                            Thread.sleep(2000L);
                            continue;
                        }
                    }

                    // Fast universal broadcast + InputReader trigger (works on Android 8 Philips, Android 9 MiTV-AXS00,
                    // and any OEM TV even when dumpsys audio lacks or formats volume event logs differently!)
                    if (!wmKeyIsDown && pendingBroadcastVolDir != 0) {
                        int bDir = pendingBroadcastVolDir;
                        long bAge = SystemClock.uptimeMillis() - pendingBroadcastVolMs;
                        pendingBroadcastVolDir = 0;
                        if (bAge < 350L
                                && !(mode == ButtonMapper.VOLUME_FIX_MODE_3
                                    && SystemClock.uptimeMillis() - mode3LastReleaseMs < 260L)) {
                            int kd = checkHardwareKeyDownState(inputBinder);
                            if (kd == 1) {
                                wmKeyIsDown = true;
                                zeroKeyDownTicks = 0;
                                lastKeyActiveTime = SystemClock.uptimeMillis();
                                final int d = bDir;
                                handler.post(() -> onVolumeKeyState(d, true, false));
                            }
                        }
                    }

                    // Mode 3 (Onn TV Box) fast release loop: while key is down, skip AudioService dump completely
                    // and poll InputReader KeyDowns every 10ms so release stops volume steps with 0 overshoot!
                    if (mode == ButtonMapper.VOLUME_FIX_MODE_3 && (wmKeyIsDown || volDir != 0)) {
                        int kd = checkHardwareKeyDownState(inputBinder);
                        if (kd == 0) {
                            wmKeyIsDown = false;
                            zeroKeyDownTicks = 0;
                            volDir = 0;
                            mode3LastReleaseMs = SystemClock.uptimeMillis();
                            handler.removeCallbacks(volRepeatRunnable);
                            handler.post(() -> onVolumeKeyState(0, false, false));
                            Thread.sleep(25L);
                            continue;
                        } else if (kd == 1) {
                            lastKeyActiveTime = SystemClock.uptimeMillis();
                            Thread.sleep(10L);
                            continue;
                        }
                    }

                    // Fast idle path: on Android 10+ Mode 1 with native OnVolumeKeyLongPressListener active,
                    // avoid polling AudioService.dump() while completely idle; VOLUME_CHANGED_ACTION still
                    // wakes this thread in <1ms via volDumpWakeLock.notifyAll().
                    if (mode == ButtonMapper.VOLUME_FIX_MODE_1
                            && volLongPressRegistered
                            && Build.VERSION.SDK_INT >= 29
                            && !wmKeyIsDown
                            && !hasPendingBroadcast
                            && volDir == 0) {
                        synchronized (volDumpWakeLock) {
                            volDumpWakeLock.wait(1000L);
                        }
                        continue;
                    }

                    String secondLastWmLine = null;
                    String lastWmLine = null;
                    if (audioBinder != null) {
                        android.os.ParcelFileDescriptor[] pipe = android.os.ParcelFileDescriptor.createPipe();
                        final android.os.ParcelFileDescriptor readPfd = pipe[0];
                        final android.os.ParcelFileDescriptor writePfd = pipe[1];
                        final android.os.IBinder binderRef = audioBinder;

                        // Run dump() on the shared daemon writer pool (zero per-tick thread creation)
                        DUMP_WRITER_EXEC.execute(() -> {
                            try {
                                binderRef.dump(writePfd.getFileDescriptor(), new String[0]);
                            } catch (Throwable ignored) {
                            } finally {
                                try {
                                    writePfd.close();
                                } catch (Throwable ignored) {
                                }
                            }
                        });

                        try (java.io.BufferedReader br = new java.io.BufferedReader(
                                new java.io.InputStreamReader(
                                        new android.os.ParcelFileDescriptor.AutoCloseInputStream(readPfd),
                                        java.nio.charset.StandardCharsets.UTF_8), 8192)) {
                            String line;
                            boolean inVolumeEvents = false;
                            while ((line = br.readLine()) != null) {
                                if (!inVolumeEvents) {
                                    if (line.contains("volume changes")) {
                                        inVolumeEvents = true;
                                    }
                                    continue;
                                }
                                if (isExternalVolumeEventLine(line, myPkg)) {
                                    secondLastWmLine = lastWmLine;
                                    lastWmLine = line;
                                } else if (line.startsWith("Events log:") || line.startsWith("Audio event log:")) {
                                    break;
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }

                    if (!baselineInitialized) {
                        prevLastWmLine = lastWmLine;
                        baselineInitialized = true;
                    } else if (lastWmLine == null) {
                        if (!wmKeyIsDown) {
                            prevLastWmLine = null;
                        }
                    } else if (!lastWmLine.equals(prevLastWmLine)) {
                        int dir = parseVolumeEventDirection(lastWmLine);
                        if (mode == ButtonMapper.VOLUME_FIX_MODE_3) {
                            // Mode 3 (Onn TV Box): Ignore trailing AudioService lines during 260ms cooldown after release,
                            // and require live hardware KeyDowns == 1 before starting repeat
                            if (SystemClock.uptimeMillis() - mode3LastReleaseMs < 260L) {
                                prevLastWmLine = lastWmLine;
                            } else if (dir != 0) {
                                int kd = checkHardwareKeyDownState(inputBinder);
                                if (kd == 1) {
                                    wmKeyIsDown = true;
                                    zeroKeyDownTicks = 0;
                                    lastKeyActiveTime = SystemClock.uptimeMillis();
                                    prevLastWmLine = lastWmLine;
                                    final int d = dir;
                                    handler.post(() -> onVolumeKeyState(d, true, false));
                                } else {
                                    prevLastWmLine = lastWmLine;
                                    if (wmKeyIsDown || volDir != 0) {
                                        wmKeyIsDown = false;
                                        volDir = 0;
                                        mode3LastReleaseMs = SystemClock.uptimeMillis();
                                        handler.removeCallbacks(volRepeatRunnable);
                                        handler.post(() -> onVolumeKeyState(0, false, false));
                                    }
                                }
                            } else {
                                prevLastWmLine = lastWmLine;
                                if (wmKeyIsDown || volDir != 0) {
                                    wmKeyIsDown = false;
                                    volDir = 0;
                                    mode3LastReleaseMs = SystemClock.uptimeMillis();
                                    handler.removeCallbacks(volRepeatRunnable);
                                    handler.post(() -> onVolumeKeyState(0, false, false));
                                }
                            }
                        } else if (mode == ButtonMapper.VOLUME_FIX_MODE_1) {
                            // Mode 1 (Standard): Use InputReader hardware key-down state to distinguish active hold vs released tap
                            boolean singleNewEvent = (prevLastWmLine == null && secondLastWmLine == null)
                                    || (prevLastWmLine != null && secondLastWmLine != null && secondLastWmLine.equals(prevLastWmLine));
                            if (dir != 0) {
                                int kd = checkHardwareKeyDownState(inputBinder);
                                if (kd == 1 || (kd == -1 && !wmKeyIsDown && singleNewEvent)) {
                                    wmKeyIsDown = true;
                                    zeroKeyDownTicks = 0;
                                    lastKeyActiveTime = SystemClock.uptimeMillis();
                                    prevLastWmLine = lastWmLine;
                                    final int d = dir;
                                    handler.post(() -> onVolumeKeyState(d, true, false));
                                } else {
                                    prevLastWmLine = lastWmLine;
                                    if (wmKeyIsDown) {
                                        wmKeyIsDown = false;
                                        zeroKeyDownTicks = 0;
                                        handler.post(() -> onVolumeKeyState(0, false, false));
                                    }
                                }
                            } else {
                                // dir == 0 (e.g. dir:ADJUST_SAME logged on ACTION_UP)
                                prevLastWmLine = lastWmLine;
                                if (wmKeyIsDown) {
                                    wmKeyIsDown = false;
                                    zeroKeyDownTicks = 0;
                                    handler.post(() -> onVolumeKeyState(0, false, false));
                                }
                            }
                        } else {
                            // Mode 2 (HY320 / Projector): Combine AudioService dump with InputReader hardware key state
                            // so holding longer than ~1.5s never gets out-of-phase or mistakes ACTION_UP for ACTION_DOWN
                            int kd = checkHardwareKeyDownState(inputBinder);
                            if (dir == 0 || kd == 0) {
                                // Hardware key is already UP (released) or dir is ADJUST_SAME
                                prevLastWmLine = lastWmLine;
                                if (wmKeyIsDown) {
                                    wmKeyIsDown = false;
                                    zeroKeyDownTicks = 0;
                                    handler.post(() -> onVolumeKeyState(0, false, false));
                                } else if (dir != 0) {
                                    long nowMs = SystemClock.uptimeMillis();
                                    if (lastFastPulseDir == dir && (nowMs - lastFastPulseMs) < 220L) {
                                        final int d = dir;
                                        handler.post(() -> stepVolume(d));
                                    }
                                    lastFastPulseDir = dir;
                                    lastFastPulseMs = nowMs;
                                }
                            } else if (kd == 1) {
                                // Hardware key is physically held DOWN right now
                                zeroKeyDownTicks = 0;
                                lastKeyActiveTime = SystemClock.uptimeMillis();
                                prevLastWmLine = lastWmLine;
                                if (!wmKeyIsDown) {
                                    wmKeyIsDown = true;
                                    final int d = dir;
                                    handler.post(() -> onVolumeKeyState(d, true, false));
                                }
                            } else {
                                // Fallback when InputReader state is unavailable (kd == -1)
                                if (!wmKeyIsDown) {
                                    boolean singleNewEvent = (prevLastWmLine == null && secondLastWmLine == null)
                                            || (prevLastWmLine != null && secondLastWmLine != null && secondLastWmLine.equals(prevLastWmLine));
                                    if (singleNewEvent && dir != 0) {
                                        wmKeyIsDown = true;
                                        zeroKeyDownTicks = 0;
                                        lastKeyActiveTime = SystemClock.uptimeMillis();
                                        prevLastWmLine = lastWmLine;
                                        final int d = dir;
                                        handler.post(() -> onVolumeKeyState(d, true, false));
                                    } else {
                                        long nowMs = SystemClock.uptimeMillis();
                                        if (dir != 0 && lastFastPulseDir == dir && (nowMs - lastFastPulseMs) < 250L) {
                                            final int d = dir;
                                            handler.post(() -> stepVolume(d));
                                        }
                                        lastFastPulseDir = dir;
                                        lastFastPulseMs = nowMs;
                                        prevLastWmLine = lastWmLine;
                                    }
                                } else {
                                    wmKeyIsDown = false;
                                    zeroKeyDownTicks = 0;
                                    prevLastWmLine = lastWmLine;
                                    handler.post(() -> onVolumeKeyState(0, false, false));
                                }
                            }
                        }
                    }

                    // While wmKeyIsDown is true (Mode 1, Mode 2, Mode 3), poll InputReader hardware KeyDowns
                    // so releasing the button after a short or long hold always stops volume adjustment immediately.
                    if (wmKeyIsDown) {
                        int kd = checkHardwareKeyDownState(inputBinder);
                        if (kd == 0) {
                            zeroKeyDownTicks++;
                            if (mode == ButtonMapper.VOLUME_FIX_MODE_3) {
                                wmKeyIsDown = false;
                                zeroKeyDownTicks = 0;
                                volDir = 0;
                                mode3LastReleaseMs = SystemClock.uptimeMillis();
                                handler.removeCallbacks(volRepeatRunnable);
                                handler.post(() -> onVolumeKeyState(0, false, false));
                            } else if (mode == ButtonMapper.VOLUME_FIX_MODE_1 || zeroKeyDownTicks >= 2) {
                                wmKeyIsDown = false;
                                zeroKeyDownTicks = 0;
                                handler.post(() -> onVolumeKeyState(0, false, false));
                            }
                        } else if (kd == 1) {
                            zeroKeyDownTicks = 0;
                            lastKeyActiveTime = SystemClock.uptimeMillis();
                        }
                    }

                    long sleepMs = (mode == ButtonMapper.VOLUME_FIX_MODE_3)
                            ? (wmKeyIsDown ? 12L : 80L)
                            : (wmKeyIsDown ? 45L : 160L);
                    synchronized (volDumpWakeLock) {
                        volDumpWakeLock.wait(sleepMs);
                    }
                } catch (InterruptedException ie) {
                    break;
                } catch (Throwable t) {
                    try {
                        Thread.sleep(500L);
                    } catch (InterruptedException ie) {
                        break;
                    }
                }
            }
            if (wmKeyIsDown) {
                handler.post(() -> onVolumeKeyState(0, false, false));
            }
        }, "vol-audio-dump-watch");
        audioDumpWatchThread.setDaemon(true);
        audioDumpWatchThread.start();
    }

    private synchronized void stopAudioDumpVolumeWatcher() {
        audioDumpWatchActive = false;
        volDir = 0;
        handler.removeCallbacks(volRepeatRunnable);
        synchronized (volDumpWakeLock) {
            volDumpWakeLock.notifyAll();
        }
        if (audioDumpWatchThread != null) {
            audioDumpWatchThread.interrupt();
            audioDumpWatchThread = null;
        }
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event == null) return false;
        int code = event.getKeyCode();
        // Fast-bypass D-Pad arrow keys immediately so holding down arrow keys never stutters or gets stuck
        if (code == KeyEvent.KEYCODE_DPAD_UP
                || code == KeyEvent.KEYCODE_DPAD_DOWN
                || code == KeyEvent.KEYCODE_DPAD_LEFT
                || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            lastDpadEventUptimeMs = SystemClock.uptimeMillis();
            return false;
        }
        // Fast-bypass standard gamepad controller buttons (A/B/X/Y/L1/R1/L2/R2/Start/Select/Thumb/Mode)
        // without checking SOURCE_GAMEPAD/SOURCE_JOYSTICK, because many Bluetooth TV remotes (Xiaomi, TCL, etc.)
        // advertise SOURCE_GAMEPAD in their HID descriptor. Games/emulators also disable key filtering via foregroundIsGame.
        if (code >= KeyEvent.KEYCODE_BUTTON_A && code <= KeyEvent.KEYCODE_BUTTON_MODE) {
            return false;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN
                && event.getRepeatCount() == 0
                && (code == KeyEvent.KEYCODE_BACK
                    || code == KeyEvent.KEYCODE_HOME
                    || code == KeyEvent.KEYCODE_ESCAPE
                    || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                    || code == KeyEvent.KEYCODE_MEDIA_STOP
                    || code == KeyEvent.KEYCODE_MEDIA_PAUSE
                    || code == KeyEvent.KEYCODE_DPAD_CENTER)) {
            MediaWatchService.pollActiveSessionsImmediate(this);
        }
        // Fallback when LocalAdb getevent watcher is not connected (all modes)
        int vMode = ButtonMapper.getVolumeHoldFixMode(this);
        if (!LocalAdb.volWatchConnected
                && (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN)
                && ButtonMapper.isVolumeHoldFixEnabled(this)
                && !ButtonMapper.isKeyCustomMapped(this, code)) {
            int dir = (code == KeyEvent.KEYCODE_VOLUME_UP) ? 1 : -1;
            int action = event.getAction();
            if (action == KeyEvent.ACTION_DOWN) {
                onVolumeKeyState(dir, true, event.getRepeatCount() > 0);
            } else if (action == KeyEvent.ACTION_UP) {
                if (vMode == ButtonMapper.VOLUME_FIX_MODE_3) {
                    volDir = 0;
                    mode3LastReleaseMs = SystemClock.uptimeMillis();
                    handler.removeCallbacks(volRepeatRunnable);
                }
                onVolumeKeyState(dir, false, false);
            }
            return false;
        }
        if (ButtonMapper.handleKeyEvent(this, event)) {
            return true;
        }
        return super.onKeyEvent(event);
    }

    static boolean sleep() {
        PowerService s = instance;
        return s != null && Build.VERSION.SDK_INT >= 28 && s.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
    }

    static boolean showPowerDialog() {
        PowerService s = instance;
        return s != null && Build.VERSION.SDK_INT >= 21 && s.performGlobalAction(GLOBAL_ACTION_POWER_DIALOG);
    }

    static boolean sendGlobalAction(int action) {
        PowerService s = instance;
        return s != null && s.performGlobalAction(action);
    }

    static void forceStop(Context c, List<String> pkgs, Runnable done) {
        if (instance == null || pkgs.isEmpty()) {
            if (done != null) done.run();
            return;
        }
        queue.clear();
        queue.addAll(pkgs);
        forceStopSucceeded = 0;
        forceStopFailed = 0;
        lastForceStopFailedCount = 0;
        onDone = done;
        next(c);
    }

    private static void next(Context c) {
        handler.removeCallbacks(timeout);
        if (queue.isEmpty() || instance == null) {
            current = null;
            lastForceStopFailedCount = forceStopFailed;
            Runnable r = onDone;
            onDone = null;
            if (c != null) {
                c.startActivity(new Intent(c, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            }
            if (r != null) r.run();
            return;
        }
        current = queue.remove(0);
        clickedStop = false;
        clickedOk = false;
        try {
            c.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + current))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
            handler.postDelayed(timeout, 2500);
        } catch (Exception e) {
            next(c);
        }
    }

    private static void advance(boolean timedOut) {
        if (timedOut && current != null) {
            if (clickedStop && clickedOk) forceStopSucceeded++;
            else forceStopFailed++;
        }
        if (instance != null) next(instance);
    }

    static int lastForceStopFailedCount() {
        return lastForceStopFailedCount;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e != null && e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && e.getPackageName() != null) {
            try {
                String fgPkg = e.getPackageName().toString();
                String clsName = e.getClassName() != null ? e.getClassName().toString() : "";
                // Ignore system UI overlays (volume dialog, toast, status bar) when updating game/foreground state
                if (!isTransientOverlayOrIme(fgPkg)) {
                    boolean isOwnOverlay = fgPkg.equals(getPackageName())
                            && (ControlPanelOverlay.isShowing()
                                || RecentAppsOverlay.isShowing()
                                || AllAppsOverlay.isShowing()
                                || PinLock.isShowing()
                                || clsName.startsWith("android.widget."));
                    if (!isOwnOverlay) {
                        lastForegroundAppPackage = fgPkg;
                        if (!fgPkg.equals(getPackageName())) {
                            lastExternalForegroundPackage = fgPkg;
                        }
                    }
                    boolean isGame = isGameOrEmulatorPackage(this, fgPkg);
                    foregroundIsGame = isGame;
                    setKeyFilteringEnabled(!isGame);
                }
                try {
                    RecentAppsOverlay.recordAppUsed(this, fgPkg);
                } catch (Throwable ignored) {
                }
                try {
                    MediaWatchService.pollActiveSessionsAsync(this);
                } catch (Throwable ignored) {
                }

                // Escape Android FallbackHome (e.g. Xiaomi MiTV-ASTP0 when stock launcher is disabled)
                String lowCls = clsName.toLowerCase(java.util.Locale.US);
                if (lowCls.contains("fallbackhome")) {
                    boolean unlocked = true;
                    if (Build.VERSION.SDK_INT >= 24) {
                        try {
                            android.os.UserManager um = (android.os.UserManager) getSystemService(Context.USER_SERVICE);
                            if (um != null && !um.isUserUnlocked()) unlocked = false;
                        } catch (Throwable ignored) { }
                    }
                    if (unlocked) {
                        BootReceiver.launchHomeImmediately(this);
                        return;
                    }
                }

                // Caffeine Mode: deny Android TV's automatic Ambient Mode / Backdrop / Dream screensaver
                if (isCaffeineEnabled(this)
                        && ("com.google.android.backdrop".equals(fgPkg)
                            || clsName.contains("Somnambulator")
                            || clsName.contains("DreamService"))) {
                    ensureCaffeineWakeLock(getApplicationContext(), true);
                    performGlobalAction(GLOBAL_ACTION_BACK);
                    return;
                }

                // OEM Home Button Fix (Fire TV, Google TV, Android TV):
                // On Google TV & Fire OS, the OS intercepts KEYCODE_HOME before onKeyEvent and launches the stock launcher.
                // When Home Button Fix is enabled, intercept its window immediately!
                if (ButtonMapper.isHomeFixEnabled(this)) {
                    if (Perms.isAnySystemLauncherPackage(this, fgPkg)) {
                        CharSequence cls = e.getClassName();
                        if ("com.google.android.apps.tv.launcherx".equals(fgPkg)
                                && (cls == null || !cls.toString().contains("HomeActivity"))) {
                            // Allow Google TV Dashboard / Quick Settings and ReauthActivity through
                        } else {
                            BootReceiver.launchHomeImmediately(this);
                            return;
                        }
                    }
                }

                // Fast boot guard: during the first 60s after system boot, if "Launch on System Boot" is enabled
                // and any stock OEM/Chinese TV launcher pops to the foreground, immediately bring tvOS Launcher to front!
                if (SystemClock.elapsedRealtime() < 180_000L
                        && (SystemClock.elapsedRealtime() - serviceConnectedElapsedMs) < 60_000L
                        && BootReceiver.isLaunchOnBootEnabled(this)) {
                    if (Perms.isAnySystemLauncherPackage(this, fgPkg)) {
                        CharSequence cls = e.getClassName();
                        if ("com.google.android.apps.tv.launcherx".equals(fgPkg)
                                && (cls == null || !cls.toString().contains("HomeActivity"))) {
                            // Allow Google TV settings/dialogs
                        } else {
                            BootReceiver.launchHomeImmediately(this);
                            return;
                        }
                    }
                }
            } catch (Throwable t) {
                android.util.Log.w("tvOSLauncher", "onAccessibilityEvent error", t);
            }
        }
        if (current == null) return;
        AccessibilityNodeInfo root = null;
        try {
            root = getRootInActiveWindow();
            if (root == null) return;
            if (!clickedStop) {
                AccessibilityNodeInfo stop = findButton(root,
                        "force stop", "force_stop", "forcestop",
                        "zorla durdur", "durdurmaya zorla",
                        "forçar paragem", "forçar parada", "forçar interrupção",
                        "arr\u00eater", "forzar detenci\u00f3n", "beenden erzwingen", "\u5f3a\u884c\u505c\u6b62",
                        "\u05d0\u05d9\u05dc\u05d5\u05e5 \u05e2\u05e6\u05d9\u05e8\u05d4", "\u05e2\u05e6\u05d9\u05e8\u05d4 \u05d1\u05db\u05e4\u05d9\u05d9\u05d4", "\u05e2\u05e6\u05d9\u05e8\u05d4 \u05de\u05d0\u05d5\u05dc\u05e6\u05ea");
                if (stop != null) {
                    if (!stop.isEnabled()) {
                        forceStopSucceeded++;
                        advance(false);
                        return;
                    }
                    stop.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    clickedStop = true;
                    handler.removeCallbacks(timeout);
                    handler.postDelayed(timeout, 1500);
                    return;
                }
            }
            if (clickedStop && !clickedOk) {
                AccessibilityNodeInfo ok = findButton(root,
                        "android:id/button1", "ok", "tamam", "force stop", "zorla durdur", "\u05d0\u05d9\u05e9\u05d5\u05e8");
                if (ok != null && ok.isEnabled()) {
                    ok.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    clickedOk = true;
                    handler.removeCallbacks(timeout);
                    handler.postDelayed(timeout, 250);
                }
            }
        } catch (Throwable t) {
            android.util.Log.w("tvOSLauncher", "onAccessibilityEvent forceStop error", t);
        } finally {
            if (root != null) {
                try { root.recycle(); } catch (Throwable ignored) { }
            }
        }
    }

    private static AccessibilityNodeInfo findButton(AccessibilityNodeInfo n, String... needles) {
        if (n == null) return null;
        String id = n.getViewIdResourceName() != null ? n.getViewIdResourceName().toLowerCase() : "";
        String txt = n.getText() != null ? n.getText().toString().toLowerCase() : "";
        String desc = n.getContentDescription() != null ? n.getContentDescription().toString().toLowerCase() : "";
        for (String s : needles) {
            if (id.contains(s) || txt.equals(s) || desc.equals(s)) {
                for (AccessibilityNodeInfo p = n; p != null; p = p.getParent()) {
                    if (p.isClickable()) return p;
                }
            }
        }
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo r = findButton(n.getChild(i), needles);
            if (r != null) return r;
        }
        return null;
    }

    static final class PairingScreenScan {
        String pairCode = "";
        String pairHost = "";
        int pairPort = 0;
        String connectHost = "";
        int connectPort = 0;
        boolean isPairingDialog = false;
    }

    private static final java.util.regex.Pattern P_SIX_DIGITS = java.util.regex.Pattern.compile("^\\d{6}$");
    private static final java.util.regex.Pattern P_IPV4_PORT = java.util.regex.Pattern.compile(
            "\\b((?:\\d{1,3}\\.){3}\\d{1,3}):(\\d{4,5})\\b");

    /**
     * Scans Android Settings' Wireless Debugging screen via AccessibilityNodeInfo (only called while
     * the ADB WiFi Auto-Pair overlay is active) to read the 6-digit pairing code and IP:Port without
     * leaving the pairing dialog.
     */
    static PairingScreenScan scanWirelessPairingScreen() {
        PowerService s = instance;
        if (s == null) return null;
        // Clear Android's client-side AccessibilityNodeInfo cache before scanning so fragment
        // transitions inside Android TV Settings (Wireless debugging -> Pair with code) are
        // read live even without listening to noisy TYPE_WINDOW_CONTENT_CHANGED events.
        if (Build.VERSION.SDK_INT >= 33) {
            try { s.clearCache(); } catch (Throwable ignored) { }
        }
        PairingScreenScan out = new PairingScreenScan();
        String selfPkg = s.getPackageName();
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        try {
            AccessibilityNodeInfo active = s.getRootInActiveWindow();
            if (active != null) roots.add(active);
        } catch (Throwable ignored) { }
        try {
            if (Build.VERSION.SDK_INT >= 21) {
                List<android.view.accessibility.AccessibilityWindowInfo> wins = s.getWindows();
                if (wins != null) {
                    for (android.view.accessibility.AccessibilityWindowInfo w : wins) {
                        if (w == null) continue;
                        try {
                            AccessibilityNodeInfo r = w.getRoot();
                            if (r != null) roots.add(r);
                        } catch (Throwable ignored) { }
                    }
                }
            }
        } catch (Throwable ignored) { }

        String[] fallbackCode = {""};
        String[] fallbackHost = {""};
        int[] fallbackPort = {0};
        boolean[] sawSettingsPkg = {false};

        for (AccessibilityNodeInfo r : roots) {
            try {
                try { r.refresh(); } catch (Throwable ignored) { }
                CharSequence pkgCs = r.getPackageName();
                String pkg = pkgCs != null ? pkgCs.toString() : "";
                if (selfPkg.equals(pkg)) continue;
                if (pkg.contains("settings") || pkg.contains("systemui")) {
                    sawSettingsPkg[0] = true;
                }
                walkPairingNodes(r, out, fallbackCode, fallbackHost, fallbackPort);
            } catch (Throwable ignored) {
            } finally {
                try { r.recycle(); } catch (Throwable ignored) { }
            }
        }

        if (out.pairCode.isEmpty() && !fallbackCode[0].isEmpty()
                && (out.isPairingDialog || (sawSettingsPkg[0] && (out.pairPort > 0 || fallbackPort[0] > 0)))) {
            out.pairCode = fallbackCode[0];
            out.isPairingDialog = true;
        }
        if (out.pairPort <= 0 && fallbackPort[0] > 0) {
            if (out.isPairingDialog || !out.pairCode.isEmpty()) {
                out.pairHost = fallbackHost[0];
                out.pairPort = fallbackPort[0];
            } else if (sawSettingsPkg[0]) {
                // Main Wireless Debugging screen shows the live Connect IP:Port (e.g. 192.168.1.85:34069)
                out.connectHost = fallbackHost[0];
                out.connectPort = fallbackPort[0];
            }
        }
        return out;
    }

    private static void walkPairingNodes(AccessibilityNodeInfo n, PairingScreenScan out,
                                         String[] fallbackCode, String[] fallbackHost, int[] fallbackPort) {
        if (n == null) return;
        if (Build.VERSION.SDK_INT < 33) {
            try { n.refresh(); } catch (Throwable ignored) { }
        }
        String resId = n.getViewIdResourceName() != null ? n.getViewIdResourceName().toLowerCase() : "";
        String txt = n.getText() != null ? n.getText().toString().trim() : "";
        String desc = n.getContentDescription() != null ? n.getContentDescription().toString().trim() : "";
        String val = !txt.isEmpty() ? txt : desc;

        if (resId.endsWith(":id/pairing_code_title") || resId.contains("pairing_code")) {
            out.isPairingDialog = true;
        }
        if (!val.isEmpty()) {
            String digitsOnly = val.replace(" ", "").replace("-", "");
            if (resId.endsWith(":id/pairing_code") && P_SIX_DIGITS.matcher(digitsOnly).matches()) {
                out.pairCode = digitsOnly;
                out.isPairingDialog = true;
            } else if (fallbackCode[0].isEmpty() && P_SIX_DIGITS.matcher(digitsOnly).matches()) {
                fallbackCode[0] = digitsOnly;
            }

            java.util.regex.Matcher m = P_IPV4_PORT.matcher(val);
            if (m.find()) {
                String h = m.group(1);
                int p = 0;
                try { p = Integer.parseInt(m.group(2)); } catch (Throwable ignored) { }
                if (p >= 1024 && p <= 65535) {
                    if (resId.endsWith(":id/ip_address_port") || resId.endsWith(":id/ip_addr")
                            || resId.endsWith(":id/adb_ip_addr")) {
                        out.pairHost = h;
                        out.pairPort = p;
                        out.isPairingDialog = true;
                    } else if (fallbackPort[0] <= 0) {
                        fallbackHost[0] = h;
                        fallbackPort[0] = p;
                    }
                }
            }
        }

        int count = n.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo ch = null;
            try {
                ch = n.getChild(i);
                if (ch != null) walkPairingNodes(ch, out, fallbackCode, fallbackHost, fallbackPort);
            } catch (Throwable ignored) {
            } finally {
                if (ch != null) {
                    try { ch.recycle(); } catch (Throwable ignored) { }
                }
            }
        }
    }

    @Override
    public void onInterrupt() {
    }
}
