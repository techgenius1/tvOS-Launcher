package com.techgenius.tvoslauncher;

import android.content.Context;
import android.provider.Settings;
import android.util.Base64;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import javax.crypto.Cipher;

/**
 * Pure-Java local ADB client (127.0.0.1:5555) for granting tvOS Launcher's system permissions
 * automatically during Easy Setup when ADB / Network Debugging is enabled on the TV.
 */
final class LocalAdb {
    // Result tokens prefixed to the revokeAllPermissions callback message: they tell the caller
    // whether the hidden API policy reset actually ran (it only exists in the ADB shell path).
    static final String REVOKE_HIDDEN_API_RESET_OK = "RESET_OK:";
    static final String REVOKE_HIDDEN_API_NOT_RESET = "NO_ADB:";

    /** SHA-256 of a file as lowercase hex, or null on any error. Used to prove two paths hold the same bytes. */
    private static String sha256File(File f) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            FileInputStream in = new FileInputStream(f);
            try {
                int n;
                while ((n = in.read(buf)) > 0) {
                    md.update(buf, 0, n);
                }
            } finally {
                try { in.close(); } catch (Throwable ignored) { }
            }
            byte[] dig = md.digest();
            StringBuilder sb = new StringBuilder(dig.length * 2);
            for (byte b : dig) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static final int A_CNXN = 0x4e584e43;
    private static final int A_AUTH = 0x48545541;
    private static final int A_STLS = 0x534c5453;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_CLSE = 0x45534c43;
    private static final int A_WRTE = 0x45545257;

    private static final int A_VERSION = 0x01000000;
    private static final int A_STLS_VERSION = 0x01000000;
    private static final int MAX_PAYLOAD = 4096;

    private static final int ADB_AUTH_TOKEN = 1;
    private static final int ADB_AUTH_SIGNATURE = 2;
    private static final int ADB_AUTH_RSAPUBLICKEY = 3;

    // ASN.1 DigestInfo prefix for SHA-1 (15 bytes) + 20-byte SHA-1 token = 35 bytes
    private static final byte[] SHA1_DIGEST_INFO_PREFIX = new byte[]{
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
        0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    };

    interface Callback {
        void onResult(boolean success, String message);
    }

    interface VolumeKeyListener {
        void onVolumeKey(int dir, boolean down, boolean isRepeat);
    }

    interface BooleanSupplier {
        boolean getAsBoolean();
    }

    /** Mode 0: Grant WRITE_SECURE_SETTINGS once via ADB, then close ADB port 5555 (Recommended / Secure). */
    public static final int ADB_MODE_SECURE_CLOSE = 0;
    /** Mode 1: Keep network ADB enabled on port 5555 for runtime ADB features (CleanYourTV, etc.). */
    public static final int ADB_MODE_PERSISTENT = 1;
    /** Mode 2: Android 11+ ADB WiFi (Wireless Debugging TLS/SPAKE2 pairing, for Chromecast Google TV Android 14+). */
    public static final int ADB_MODE_WIFI = 2;

    static volatile boolean portReachable = false;
    static volatile boolean volWatchConnected = false;
    static volatile int activeAdbPort = 5555;
    private static final Object ADB_SESSION_LOCK = new Object();
    static volatile boolean setupGrantInProgress = false;
    private static final android.os.Handler KEEP_ALIVE_HANDLER =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private static Context keepAliveAppCtx;
    private static boolean keepAliveWatchdogScheduled = false;
    private static android.database.ContentObserver accSettingsObserver;
    private static volatile boolean repairInProgress = false;
    private static volatile long lastRepairAttemptMs = 0L;
    private static final long KEEP_ALIVE_INTERVAL_MS = 60_000L;
    private static final long REPAIR_COOLDOWN_MS = 2_500L;
    private static final long SERVICE_CONNECT_GRACE_MS = 15_000L;
    private static final long SERVICE_RECONNECT_COOLDOWN_MS = 300_000L;
    private static final int SERVICE_RECONNECT_MAX_ATTEMPTS = 3;
    private static boolean serviceCheckScheduled = false;
    private static boolean serviceReconnectInProgress = false;
    private static int serviceReconnectAttempts = 0;
    private static long lastServiceReconnectMs = 0L;

    private static final Runnable KEEP_ALIVE_TICK = new Runnable() {
        @Override
        public void run() {
            KEEP_ALIVE_HANDLER.removeCallbacks(this);
            if (keepAliveAppCtx == null || !shouldAutoRepairAccessibility(keepAliveAppCtx)) {
                keepAliveWatchdogScheduled = false;
                return;
            }
            try {
                android.os.PowerManager pm = keepAliveAppCtx.getSystemService(android.os.PowerManager.class);
                if (pm == null || pm.isInteractive()) {
                    if (!serviceReconnectInProgress) restoreInterruptedServiceReconnect(keepAliveAppCtx);
                    checkAndRepairPermissionsIfNeeded(keepAliveAppCtx, false);
                }
            } catch (Throwable ignored) {
            }
            KEEP_ALIVE_HANDLER.postDelayed(this, KEEP_ALIVE_INTERVAL_MS);
        }
    };

    private LocalAdb() { }

    static int getActiveAdbPort(Context c) {
        if (c != null && getAdbMode(c) == ADB_MODE_WIFI) {
            int wp = AdbWifi.getSavedConnectPort(c);
            if (wp > 0) return wp;
        }
        int savedWifi = c != null ? AdbWifi.getSavedConnectPort(c) : -1;
        if (c != null && activeAdbPort == 5555) {
            int saved = c.getSharedPreferences("adb_state", Context.MODE_PRIVATE).getInt("adb_port", 5555);
            if (saved > 0 && saved <= 5600 && (savedWifi <= 0 || saved != savedWifi)) {
                activeAdbPort = saved;
            }
        }
        // Self-heal if an ADB WiFi high port (e.g. 34069) was ever stored in adb_port
        if (activeAdbPort > 5600 || (savedWifi > 0 && activeAdbPort == savedWifi)) {
            activeAdbPort = 5555;
            if (c != null) {
                try {
                    c.getSharedPreferences("adb_state", Context.MODE_PRIVATE).edit().putInt("adb_port", 5555).apply();
                } catch (Throwable ignored) {
                }
            }
        }
        return activeAdbPort > 0 ? activeAdbPort : 5555;
    }

    private static void saveActiveAdbPort(Context c, int port) {
        if (port <= 0) return;
        // Keep ADB WiFi TLS high ports strictly separate from classic TCP ADB ports (e.g. 5555)
        if (c != null && getAdbMode(c) == ADB_MODE_WIFI) return;
        int savedWifi = c != null ? AdbWifi.getSavedConnectPort(c) : -1;
        if (port > 5600 || (savedWifi > 0 && port == savedWifi)) return;
        activeAdbPort = port;
        if (c != null) {
            try {
                c.getSharedPreferences("adb_state", Context.MODE_PRIVATE).edit().putInt("adb_port", port).apply();
            } catch (Throwable ignored) {
            }
        }
    }

    private static List<Integer> getCandidateAdbPorts(Context c) {
        List<Integer> ports = new ArrayList<>();
        int savedWifi = c != null ? AdbWifi.getSavedConnectPort(c) : -1;
        int cur = getActiveAdbPort(c);
        if (cur > 0 && cur <= 5600 && (savedWifi <= 0 || cur != savedWifi)) {
            ports.add(cur);
        }
        // Check system properties (e.g. service.adb.tcp.port, persist.adb.tcp.port)
        String[] propNames = {"service.adb.tcp.port", "persist.adb.tcp.port", "persist.vendor.adb.tcp.port"};
        for (String prop : propNames) {
            int p = readSystemPropertyInt(prop.trim());
            if (p > 0 && p <= 65535 && (savedWifi <= 0 || p != savedWifi) && !ports.contains(p)) {
                ports.add(p);
            }
        }
        int[] common = {5555, 5070, 5556, 5558, 5037};
        for (int p : common) {
            if (!ports.contains(p)) ports.add(p);
        }
        // Also scan /proc/net/tcp6 and /proc/net/tcp for listening standard ADB ports if needed
        for (int p : scanProcListeningPorts()) {
            if (!ports.contains(p)) ports.add(p);
        }
        return ports;
    }

    private static int readSystemPropertyInt(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method m = sp.getMethod("get", String.class, String.class);
            String val = (String) m.invoke(null, key, "");
            if (val != null && !val.trim().isEmpty()) {
                return Integer.parseInt(val.trim());
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static List<Integer> scanProcListeningPorts() {
        List<Integer> res = new ArrayList<>();
        String[] files = {"/proc/net/tcp6", "/proc/net/tcp"};
        for (String path : files) {
            File f = new File(path);
            if (!f.exists() || !f.canRead()) continue;
            try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(f))) {
                String line;
                while ((line = br.readLine()) != null) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("sl")) continue;
                    String[] parts = trimmed.split("\\s+");
                    if (parts.length < 4) continue;
                    // State 0A = TCP_LISTEN
                    if (!"0A".equalsIgnoreCase(parts[3])) continue;
                    String localAddr = parts[1];
                    int colon = localAddr.lastIndexOf(':');
                    if (colon > 0 && colon + 1 < localAddr.length()) {
                        int port = Integer.parseInt(localAddr.substring(colon + 1), 16);
                        if ((port >= 5000 && port <= 5600) && !res.contains(port)) {
                            res.add(port);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return res;
    }

    static int resolveOpenPort(Context c, String host, int timeoutMs) {
        if (host == null || host.isEmpty()) return -1;
        if (c != null && getAdbMode(c) == ADB_MODE_WIFI) {
            AdbWifi.Endpoint ep = AdbWifi.resolveConnectEndpoint(c, timeoutMs);
            if (ep != null && ep.port > 0) {
                if (host.equals(ep.host) || isPortOpen(host, ep.port, timeoutMs)) {
                    AdbWifi.saveConnectEndpoint(c, ep.host != null && !ep.host.isEmpty() ? ep.host : host, ep.port);
                    return ep.port;
                }
            }
            return -1;
        }
        List<Integer> candidates = getCandidateAdbPorts(c);
        for (int port : candidates) {
            if (isPortOpen(host, port, timeoutMs)) {
                saveActiveAdbPort(c, port);
                return port;
            }
        }
        return -1;
    }

    static boolean isPaired(Context c) {
        if (c == null) return false;
        if (getAdbMode(c) == ADB_MODE_WIFI) {
            return AdbWifi.isWifiPaired(c);
        }
        return c.getSharedPreferences("adb_state", Context.MODE_PRIVATE).getBoolean("paired", false);
    }

    static void setPairedPublic(Context c, boolean val) {
        setPaired(c, val);
    }

    private static void setPaired(Context c, boolean val) {
        if (c == null) return;
        c.getSharedPreferences("adb_state", Context.MODE_PRIVATE).edit().putBoolean("paired", val).apply();
    }

    static int getAdbMode(Context c) {
        if (c == null) return ADB_MODE_SECURE_CLOSE;
        int m = c.getSharedPreferences("adb_state", Context.MODE_PRIVATE)
                .getInt("adb_mode", ADB_MODE_SECURE_CLOSE);
        if (m == ADB_MODE_WIFI && !AdbWifi.isSupported()) {
            return ADB_MODE_SECURE_CLOSE;
        }
        return m;
    }

    static String getAdbModeLabel(Context c) {
        int m = getAdbMode(c);
        if (m == ADB_MODE_WIFI) {
            int wp = AdbWifi.getSavedConnectPort(c);
            return wp > 0
                    ? I18n.resourceString(c, R.string.adb_mode_wifi_port, wp)
                    : I18n.resourceString(c, R.string.adb_mode_wifi);
        }
        int p = getActiveAdbPort(c);
        if (m == ADB_MODE_PERSISTENT) {
            return I18n.resourceString(c, R.string.message_persistent_adb_mode_keep_port_1_s_open, p);
        }
        return I18n.resourceString(c, R.string.text_secure_mode_write_secure_settings_close);
    }

    static void setAdbMode(Context c, int mode) {
        if (c == null) return;
        if (mode == ADB_MODE_WIFI && !AdbWifi.isSupported()) {
            mode = ADB_MODE_SECURE_CLOSE;
        }
        int prev = getAdbMode(c);
        c.getSharedPreferences("adb_state", Context.MODE_PRIVATE)
                .edit()
                .putInt("adb_mode", mode)
                .apply();
        if (mode == ADB_MODE_SECURE_CLOSE || mode != prev) {
            portReachable = false;
            volWatchConnected = false;
        }
        if (mode == ADB_MODE_PERSISTENT || mode == ADB_MODE_SECURE_CLOSE) {
            int savedWifi = AdbWifi.getSavedConnectPort(c);
            if (activeAdbPort > 5600 || (savedWifi > 0 && activeAdbPort == savedWifi)) {
                activeAdbPort = 5555;
                c.getSharedPreferences("adb_state", Context.MODE_PRIVATE)
                        .edit()
                        .putInt("adb_port", 5555)
                        .apply();
            }
        }
        if (PowerService.instance != null) {
            PowerService.instance.syncVolumeHoldFix();
        }
    }

    static boolean isIntentionalRevokeActive(Context c) {
        if (c == null) return false;
        return c.getSharedPreferences("adb_state", Context.MODE_PRIVATE)
                .getBoolean("intentional_revoke", false);
    }

    static void setIntentionalRevokeActive(Context c, boolean val) {
        if (c == null) return;
        c.getSharedPreferences("adb_state", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("intentional_revoke", val)
                .apply();
    }

    static boolean hasWriteSecureSettings(Context c) {
        if (c == null) return false;
        try {
            return c.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Keep Alive is ON by default since v2.0.7 (works with Secure Mode via WRITE_SECURE_SETTINGS
     * without touching ADB, or via Local ADB when Persistent ADB Mode is selected).
     */
    static boolean isKeepAliveEnabled(Context c) {
        if (c == null) return true;
        android.content.SharedPreferences sp = c.getSharedPreferences("adb_state", Context.MODE_PRIVATE);
        if (!sp.getBoolean("keep_alive_v207_default_on", false)) {
            sp.edit()
                    .putBoolean("keep_alive_v207_default_on", true)
                    .putBoolean("keep_alive", true)
                    .apply();
        }
        return sp.getBoolean("keep_alive", true);
    }

    static boolean shouldAutoRepairAccessibility(Context c) {
        if (c == null || isIntentionalRevokeActive(c)) return false;
        return isKeepAliveEnabled(c);
    }

    static void setKeepAliveEnabled(Context c, boolean enabled) {
        if (c == null) return;
        c.getSharedPreferences("adb_state", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("keep_alive_v207_default_on", true)
                .putBoolean("keep_alive", enabled)
                .apply();
        if (enabled) {
            setIntentionalRevokeActive(c, false);
            ensureKeepAliveWatchdog(c);
            checkAndRepairPermissionsIfNeeded(c, true);
        } else {
            KEEP_ALIVE_HANDLER.removeCallbacks(KEEP_ALIVE_TICK);
            KEEP_ALIVE_HANDLER.removeCallbacks(CHECK_DISCONNECTED_SERVICE);
            serviceCheckScheduled = false;
            keepAliveWatchdogScheduled = false;
            if (accSettingsObserver != null) {
                try {
                    c.getApplicationContext().getContentResolver().unregisterContentObserver(accSettingsObserver);
                } catch (Throwable ignored) {
                }
                accSettingsObserver = null;
            }
        }
    }

    static void ensureKeepAliveWatchdog(Context c) {
        if (c == null) return;
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            Context appCtx = c.getApplicationContext();
            KEEP_ALIVE_HANDLER.post(() -> ensureKeepAliveWatchdog(appCtx));
            return;
        }
        keepAliveAppCtx = c.getApplicationContext();
        if (!serviceReconnectInProgress) restoreInterruptedServiceReconnect(keepAliveAppCtx);
        registerAccessibilityObserverIfNeeded(keepAliveAppCtx);
        if (!shouldAutoRepairAccessibility(keepAliveAppCtx)) return;
        if (!keepAliveWatchdogScheduled) {
            keepAliveWatchdogScheduled = true;
            KEEP_ALIVE_HANDLER.removeCallbacks(KEEP_ALIVE_TICK);
            KEEP_ALIVE_HANDLER.postDelayed(KEEP_ALIVE_TICK, 3_000L);
        }
    }

    static void onAccessibilityServiceConnected() {
        serviceReconnectAttempts = 0;
        if (serviceCheckScheduled) {
            KEEP_ALIVE_HANDLER.removeCallbacks(CHECK_DISCONNECTED_SERVICE);
            serviceCheckScheduled = false;
        }
    }

    private static void registerAccessibilityObserverIfNeeded(Context appCtx) {
        if (appCtx == null || accSettingsObserver != null) return;
        try {
            accSettingsObserver = new android.database.ContentObserver(KEEP_ALIVE_HANDLER) {
                @Override
                public void onChange(boolean selfChange) {
                    if (keepAliveAppCtx == null || !shouldAutoRepairAccessibility(keepAliveAppCtx)) return;
                    if (serviceReconnectInProgress) return;
                    if (!ButtonMapper.isServiceEnabled(keepAliveAppCtx)
                            || hasConflictingAccessibilityService(keepAliveAppCtx)) {
                        KEEP_ALIVE_HANDLER.postDelayed(() -> {
                            if (keepAliveAppCtx != null && shouldAutoRepairAccessibility(keepAliveAppCtx)) {
                                checkAndRepairPermissionsIfNeeded(keepAliveAppCtx, true);
                            }
                        }, 900L);
                    }
                }
            };
            android.content.ContentResolver cr = appCtx.getContentResolver();
            cr.registerContentObserver(
                    Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
                    false, accSettingsObserver);
            cr.registerContentObserver(
                    Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED),
                    false, accSettingsObserver);
        } catch (Throwable ignored) {
        }
    }

    static void scheduleKeepAliveRepair(Context c, long delayMs) {
        if (c == null) return;
        final Context appCtx = c.getApplicationContext();
        keepAliveAppCtx = appCtx;
        registerAccessibilityObserverIfNeeded(appCtx);
        if (!shouldAutoRepairAccessibility(appCtx)) return;
        KEEP_ALIVE_HANDLER.postDelayed(
                () -> checkAndRepairPermissionsIfNeeded(appCtx, true),
                Math.max(1_000L, delayMs));
    }

    /**
     * Checks whether a known conflicting firmware AccessibilityService (such as Wanbo's
     * {@code com.sdt.projector.observer/com.sdt.hdmi.MyAccessibilityService}, which swallows all
     * D-Pad, OK, and Back key events in its {@code onKeyEvent}) is currently enabled alongside ours.
     */
    static boolean hasConflictingAccessibilityService(Context c) {
        if (c == null) return false;
        try {
            String existingAcc = Settings.Secure.getString(
                    c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (existingAcc != null && (existingAcc.contains("com.sdt.hdmi.MyAccessibilityService")
                    || existingAcc.contains("com.sdt.projector.observer"))) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    static String buildCleanAccessibilityServicesList(Context c, String existingAcc) {
        String pkg = c.getPackageName();
        String ourAcc = pkg + "/" + PowerService.class.getName();
        String ourShort = pkg + "/.PowerService";
        StringBuilder sb = new StringBuilder();
        if (existingAcc != null && !existingAcc.trim().isEmpty() && !"null".equalsIgnoreCase(existingAcc.trim())) {
            for (String part : existingAcc.split(":")) {
                String trimmed = part == null ? "" : part.trim();
                if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed)) continue;
                if (trimmed.equals(ourAcc) || trimmed.equals(ourShort)) continue;
                // Exclude Wanbo HDMI observer accessibility service which intercepts & drops all remote keys
                if (trimmed.contains("com.sdt.hdmi.MyAccessibilityService")
                        || trimmed.contains("com.sdt.projector.observer")) {
                    continue;
                }
                if (sb.length() > 0) sb.append(':');
                sb.append(trimmed);
            }
        }
        if (sb.length() > 0) sb.append(':');
        sb.append(ourAcc);
        return sb.toString();
    }

    /**
     * Restores the Accessibility Service (and Notification Listener if supported) directly in-process
     * using WRITE_SECURE_SETTINGS (ServiceRepair / GuardKeep style), without needing ADB or port 5555!
     */
    static boolean repairPermissionsViaSecureSettings(Context c) {
        if (c == null || !hasWriteSecureSettings(c)) return false;
        try {
            android.content.ContentResolver cr = c.getContentResolver();
            String existingAcc = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            String newAcc = buildCleanAccessibilityServicesList(c, existingAcc);
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, newAcc);
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            try {
                Settings.Global.putInt(cr, "hidden_api_policy", 1);
                Settings.Global.putInt(cr, "hidden_api_policy_p_apps", 1);
                Settings.Global.putInt(cr, "hidden_api_policy_pre_p_apps", 1);
            } catch (Throwable ignored) {
            }

            // Also restore NotificationListener in-process (even on low-RAM TVs where ro.config.low_ram=true,
            // setting enabled_notification_listeners allows MediaSessionManager.getActiveSessions to work!)
            try {
                if (!MediaWatchService.granted(c)) {
                    String pkg = c.getPackageName();
                    String ourNotif = pkg + "/" + MediaWatchService.class.getName();
                    String curNotif = Settings.Secure.getString(cr, "enabled_notification_listeners");
                    if (curNotif == null || curNotif.trim().isEmpty() || "null".equalsIgnoreCase(curNotif.trim())) {
                        Settings.Secure.putString(cr, "enabled_notification_listeners", ourNotif);
                    } else if (!curNotif.contains(ourNotif)) {
                        Settings.Secure.putString(cr, "enabled_notification_listeners", curNotif + ":" + ourNotif);
                    }
                }
                MediaWatchService.ensureSessionTracking(c);
            } catch (Throwable ignored) {
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Lightweight, zero-allocation permission status check for background Keep Alive / ServiceRepair.
     */
    static boolean needsPermissionRepair(Context c) {
        if (c == null || isIntentionalRevokeActive(c)) return false;
        if (!ButtonMapper.isServiceEnabled(c) || hasConflictingAccessibilityService(c)) {
            return true;
        }
        return false;
    }

    private static final Runnable CHECK_DISCONNECTED_SERVICE = () -> {
        serviceCheckScheduled = false;
        Context c = keepAliveAppCtx;
        if (c == null || !shouldAutoRepairAccessibility(c) || setupGrantInProgress
                || serviceReconnectInProgress) return;
        if (PowerService.instance != null) {
            serviceReconnectAttempts = 0;
            return;
        }
        if (!ButtonMapper.isServiceEnabled(c)) return;

        long now = android.os.SystemClock.elapsedRealtime();
        if (serviceReconnectAttempts >= SERVICE_RECONNECT_MAX_ATTEMPTS
                || (lastServiceReconnectMs != 0L
                    && now - lastServiceReconnectMs < SERVICE_RECONNECT_COOLDOWN_MS)) return;
        serviceReconnectAttempts++;
        lastServiceReconnectMs = now;

        if (!hasWriteSecureSettings(c)) {
            if (getAdbMode(c) == ADB_MODE_SECURE_CLOSE || !isPaired(c)) {
                android.util.Log.w("tvOSLauncher", "Cannot reconnect accessibility service: WRITE_SECURE_SETTINGS unavailable");
                return;
            }
            repairAccessibilityOnly(c, (success, message) -> KEEP_ALIVE_HANDLER.post(() -> {
                if (!success || !hasWriteSecureSettings(c)) {
                    android.util.Log.w("tvOSLauncher", "Cannot grant permission for accessibility reconnect: " + message);
                    return;
                }
                reconnectDisconnectedService(c);
            }));
            return;
        }
        reconnectDisconnectedService(c);
    };

    private static void reconnectDisconnectedService(Context c) {
        if (!shouldAutoRepairAccessibility(c) || setupGrantInProgress || serviceReconnectInProgress
                || PowerService.instance != null || !ButtonMapper.isServiceEnabled(c)) return;
        android.content.ContentResolver cr = c.getContentResolver();
        android.content.ComponentName ourService = new android.content.ComponentName(c, PowerService.class);
        try {
            String existing = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            StringBuilder remaining = new StringBuilder();
            boolean found = false;
            if (existing != null) {
                for (String part : existing.split(":")) {
                    String entry = part.trim();
                    if (entry.isEmpty()) continue;
                    if (ourService.equals(android.content.ComponentName.unflattenFromString(entry))) {
                        found = true;
                    } else {
                        if (remaining.length() > 0) remaining.append(':');
                        remaining.append(entry);
                    }
                }
            }
            if (!found) return;
            if (!c.getSharedPreferences("adb_state", Context.MODE_PRIVATE).edit()
                    .putBoolean("accessibility_reconnect_pending", true).commit()) {
                android.util.Log.e("tvOSLauncher", "Cannot persist accessibility reconnect state");
                return;
            }
            serviceReconnectInProgress = true;
            if (!Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, remaining.toString())) {
                serviceReconnectInProgress = false;
                clearPendingServiceReconnect(c);
                android.util.Log.w("tvOSLauncher", "Failed to disconnect accessibility service for recovery");
                return;
            }
            android.util.Log.w("tvOSLauncher", "Reconnecting unbound accessibility service");
            KEEP_ALIVE_HANDLER.postDelayed(() -> {
                try {
                    restoreInterruptedServiceReconnect(c);
                } finally {
                    serviceReconnectInProgress = false;
                }
            }, 1_000L);
        } catch (RuntimeException e) {
            serviceReconnectInProgress = false;
            android.util.Log.e("tvOSLauncher", "Failed to reconnect accessibility service", e);
            restoreInterruptedServiceReconnect(c);
        }
    }

    private static void clearPendingServiceReconnect(Context c) {
        if (!c.getSharedPreferences("adb_state", Context.MODE_PRIVATE).edit()
                .remove("accessibility_reconnect_pending").commit()) {
            android.util.Log.e("tvOSLauncher", "Cannot clear accessibility reconnect state");
        }
    }

    private static void restoreInterruptedServiceReconnect(Context c) {
        if (!c.getSharedPreferences("adb_state", Context.MODE_PRIVATE)
                .getBoolean("accessibility_reconnect_pending", false)) return;
        if (isIntentionalRevokeActive(c)) {
            clearPendingServiceReconnect(c);
            return;
        }
        try {
            android.content.ContentResolver cr = c.getContentResolver();
            android.content.ComponentName ourService = new android.content.ComponentName(c, PowerService.class);
            String current = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            StringBuilder restored = new StringBuilder();
            boolean alreadyPresent = false;
            if (current != null) {
                for (String part : current.split(":")) {
                    String entry = part.trim();
                    if (entry.isEmpty()) continue;
                    if (ourService.equals(android.content.ComponentName.unflattenFromString(entry))) {
                        alreadyPresent = true;
                    }
                    if (restored.length() > 0) restored.append(':');
                    restored.append(entry);
                }
            }
            if (!alreadyPresent) {
                if (restored.length() > 0) restored.append(':');
                restored.append(ourService.flattenToString());
                if (!Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, restored.toString())) {
                    android.util.Log.e("tvOSLauncher", "Failed to restore accessibility service after reconnect");
                    return;
                }
            }
            if (!Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)) {
                android.util.Log.e("tvOSLauncher", "Failed to enable accessibility after reconnect");
                return;
            }
            clearPendingServiceReconnect(c);
        } catch (RuntimeException e) {
            android.util.Log.e("tvOSLauncher", "Failed to restore accessibility service after reconnect", e);
        }
    }

    static void checkAndRepairPermissionsIfNeeded(Context c, boolean forceNow) {
        if (c == null) return;
        final Context appCtx = c.getApplicationContext();
        keepAliveAppCtx = appCtx;
        if (isIntentionalRevokeActive(appCtx) || setupGrantInProgress || serviceReconnectInProgress) return;
        if (!forceNow && !shouldAutoRepairAccessibility(appCtx)) return;
        if (!needsPermissionRepair(appCtx)) {
            if (PowerService.instance != null) {
                serviceReconnectAttempts = 0;
            } else if (shouldAutoRepairAccessibility(appCtx) && !serviceCheckScheduled) {
                serviceCheckScheduled = true;
                KEEP_ALIVE_HANDLER.postDelayed(CHECK_DISCONNECTED_SERVICE, SERVICE_CONNECT_GRACE_MS);
            }
            return;
        }
        // 1. First try in-process ServiceRepair via WRITE_SECURE_SETTINGS (instant, no network ADB needed!)
        if (hasWriteSecureSettings(appCtx)) {
            if (repairPermissionsViaSecureSettings(appCtx)) {
                return;
            }
        }
        // 2. If Secure Mode is selected, never connect to ADB port in the background even if ADB is enabled on the TV
        if (getAdbMode(appCtx) == ADB_MODE_SECURE_CLOSE) {
            return;
        }
        // 3. Fallback to Local ADB in Persistent ADB Mode only if Keep Alive (or forceNow) is active and already paired
        if (!isPaired(appCtx)) return;
        if (!forceNow && !isKeepAliveEnabled(appCtx)) return;
        if (repairInProgress) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (!forceNow && lastRepairAttemptMs > 0L && (now - lastRepairAttemptMs) < REPAIR_COOLDOWN_MS) {
            return;
        }
        repairInProgress = true;
        lastRepairAttemptMs = now;
        repairAccessibilityOnly(appCtx, (success, msg) -> {
            repairInProgress = false;
        });
    }

    private static void repairAccessibilityOnly(Context c, Callback cb) {
        if (hasWriteSecureSettings(c) && repairPermissionsViaSecureSettings(c)) {
            if (cb != null) cb.onResult(true, "SECURE_SETTINGS");
            return;
        }
        if (setupGrantInProgress || !isPaired(c)) {
            if (cb != null) cb.onResult(false, "NOT_PAIRED");
            return;
        }
        new Thread(() -> {
            String pkg = c.getPackageName();
            String existingAcc = "";
            try {
                existingAcc = Settings.Secure.getString(c.getContentResolver(), "enabled_accessibility_services");
            } catch (Exception ignored) {
            }
            String newAcc = buildCleanAccessibilityServicesList(c, existingAcc);
            String script = "pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS 2>/dev/null; "
                    + "appops set " + pkg + " ACCESS_RESTRICTED_SETTINGS allow 2>/dev/null; "
                    + "settings put secure enabled_accessibility_services '" + newAcc + "'; "
                    + "settings put secure accessibility_enabled 1";
            String[] hosts = {"127.0.0.1", localLanIp()};
            for (String h : hosts) {
                if (h == null || h.isEmpty()) continue;
                int port = resolveOpenPort(c, h, 600);
                if (port <= 0) continue;
                try {
                    runShellCommand(c, h, port, script);
                    portReachable = true;
                    setPaired(c, true);
                    if (cb != null) cb.onResult(true, null);
                    return;
                } catch (Exception ignored) {
                }
            }
            if (cb != null) cb.onResult(false, "PORT_CLOSED");
        }, "local-adb-acc").start();
    }

    /**
     * Streams `getevent -l` over a persistent LocalAdb shell session to detect hardware/IR/BT
     * KEY_VOLUMEUP / KEY_VOLUMEDOWN press, release, and repeat states in real time.
     * Required on Android TV because PhoneWindowManager intercepts volume keys before AccessibilityService.onKeyEvent,
     * while AccessibilityService key filtering disables Android's default volume repeat in InputDispatcher.
     */
    static void watchVolumeKeys(Context c, VolumeKeyListener listener, BooleanSupplier shouldRun) {
        while (shouldRun.getAsBoolean()) {
            if (setupGrantInProgress || !isPaired(c)) {
                try {
                    Thread.sleep(2500L);
                } catch (InterruptedException ie) {
                    break;
                }
                continue;
            }
            boolean connectedOnce = false;
            String[] hosts = {"127.0.0.1", localLanIp()};
            for (String host : hosts) {
                if (!shouldRun.getAsBoolean() || setupGrantInProgress) break;
                if (host == null || host.isEmpty()) continue;
                int port = resolveOpenPort(c, host, 600);
                if (port <= 0) continue;
                try {
                    KeyPair kp = getOrCreateKeyPair(c);
                    try (Socket s = new Socket()) {
                        s.connect(new InetSocketAddress(host, port), 1500);
                        s.setSoTimeout(0);
                        s.setTcpNoDelay(true);
                        DataInputStream in = new DataInputStream(s.getInputStream());
                        OutputStream out = s.getOutputStream();

                        byte[] banner = "host::tvoslauncher\0".getBytes(StandardCharsets.UTF_8);
                        sendPacket(out, A_CNXN, A_VERSION, MAX_PAYLOAD, banner);

                        Packet msg = readPacket(in);
                        javax.net.ssl.SSLSocket tlsSock = null;
                        try {
                            if (msg.command == A_STLS) {
                                sendPacket(out, A_STLS, A_STLS_VERSION, 0, null);
                                tlsSock = AdbWifi.upgradeSocketToTls(kp, s, host, port);
                                in = new DataInputStream(tlsSock.getInputStream());
                                out = tlsSock.getOutputStream();
                                msg = readPacket(in);
                            } else if (msg.command == A_AUTH && msg.arg0 == ADB_AUTH_TOKEN) {
                                byte[] sig = signToken((RSAPrivateKey) kp.getPrivate(), msg.data);
                                sendPacket(out, A_AUTH, ADB_AUTH_SIGNATURE, 0, sig);
                                msg = readPacket(in);
                                if (msg.command == A_AUTH) {
                                    // Do not send public key from background watcher to avoid duplicate RSA prompts
                                    continue;
                                }
                            }
                            if (msg.command != A_CNXN) {
                                continue;
                            }
                        portReachable = true;
                        setPaired(c, true);
                        connectedOnce = true;

                        int localId = 77;
                        byte[] openPayload = "shell:getevent -l 2>/dev/null\0".getBytes(StandardCharsets.UTF_8);
                        sendPacket(out, A_OPEN, localId, 0, openPayload);
                        volWatchConnected = true;

                        StringBuilder lineBuf = new StringBuilder();
                        while (shouldRun.getAsBoolean()) {
                            Packet m = readPacket(in);
                            if (m.command == A_OKAY) {
                                continue;
                            } else if (m.command == A_WRTE) {
                                int remoteId = m.arg0;
                                sendPacket(out, A_OKAY, localId, remoteId, null);
                                if (m.data != null && m.data.length > 0) {
                                    String chunk = new String(m.data, StandardCharsets.UTF_8);
                                    for (int i = 0; i < chunk.length(); i++) {
                                        char ch = chunk.charAt(i);
                                        if (ch == '\n' || ch == '\r') {
                                            if (lineBuf.length() > 0) {
                                                String line = lineBuf.toString();
                                                lineBuf.setLength(0);
                                                int dir = 0;
                                                if (line.contains("KEY_VOLUMEUP") || line.contains(" 0073 ")) {
                                                    dir = 1;
                                                } else if (line.contains("KEY_VOLUMEDOWN") || line.contains(" 0072 ")) {
                                                    dir = -1;
                                                }
                                                if (dir != 0) {
                                                    String trimmed = line.trim();
                                                    boolean isDown = trimmed.endsWith("DOWN") || trimmed.endsWith("00000001");
                                                    boolean isUp = trimmed.endsWith("UP") || trimmed.endsWith("00000000");
                                                    boolean isRepeat = trimmed.endsWith("REPEAT") || trimmed.endsWith("00000002");
                                                    if (isDown) {
                                                        listener.onVolumeKey(dir, true, false);
                                                    } else if (isRepeat) {
                                                        listener.onVolumeKey(dir, true, true);
                                                    } else if (isUp) {
                                                        listener.onVolumeKey(dir, false, false);
                                                    }
                                                }
                                            }
                                        } else {
                                            if (lineBuf.length() < 512) {
                                                lineBuf.append(ch);
                                            }
                                        }
                                    }
                                }
                            } else if (m.command == A_CLSE) {
                                sendPacket(out, A_CLSE, localId, m.arg0, null);
                                break;
                            } else {
                                break;
                            }
                        }
                        } finally {
                            if (tlsSock != null) {
                                try { tlsSock.close(); } catch (Throwable ignored) { }
                            }
                        }
                    }
                    if (connectedOnce) break;
                } catch (Exception ignored) {
                } finally {
                    volWatchConnected = false;
                    listener.onVolumeKey(0, false, false);
                }
            }
            if (!shouldRun.getAsBoolean()) break;
            try {
                Thread.sleep(connectedOnce ? 2000L : 5000L);
            } catch (InterruptedException ie) {
                break;
            }
        }
    }

    static boolean hasDumpPermission(Context c) {
        if (c == null) return false;
        try {
            return c.checkSelfPermission(android.Manifest.permission.DUMP)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean hasVolumeLongPressPermission(Context c) {
        if (c == null) return false;
        try {
            return c.checkSelfPermission("android.permission.SET_VOLUME_KEY_LONG_PRESS_LISTENER")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    static void grantVolumeLongPressPermissionIfNeeded(Context c, Runnable onGranted) {
        if (c == null) return;
        if (hasDumpPermission(c) && hasVolumeLongPressPermission(c)) {
            if (onGranted != null) onGranted.run();
            return;
        }
        if (getAdbMode(c) == ADB_MODE_SECURE_CLOSE || setupGrantInProgress || !isPaired(c)) {
            return;
        }
        new Thread(() -> {
            String pkg = c.getPackageName();
            String script = "pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS 2>/dev/null; "
                    + "pm grant " + pkg + " android.permission.DUMP 2>/dev/null; "
                    + "pm grant " + pkg + " android.permission.SET_VOLUME_KEY_LONG_PRESS_LISTENER 2>/dev/null; "
                    + "pm grant " + pkg + " android.permission.READ_TV_LISTINGS 2>/dev/null; "
                    + "appops set " + pkg + " READ_TV_LISTINGS allow 2>/dev/null; "
                    + "settings put global hidden_api_policy 1 2>/dev/null; "
                    + "settings put global hidden_api_policy_p_apps 1 2>/dev/null; "
                    + "settings put global hidden_api_policy_pre_p_apps 1 2>/dev/null";
            String[] hosts = {"127.0.0.1", localLanIp()};
            for (String h : hosts) {
                if (h == null || h.isEmpty()) continue;
                int port = resolveOpenPort(c, h, 500);
                if (port <= 0) continue;
                try {
                    runShellCommand(c, h, port, script);
                    break;
                } catch (Exception ignored) {
                }
            }
            if ((hasDumpPermission(c) || hasVolumeLongPressPermission(c)) && onGranted != null) {
                KEEP_ALIVE_HANDLER.post(onGranted);
            }
        }, "local-adb-volperm").start();
    }

    static void probePortAsync(Context c, Runnable onDone) {
        if (c != null && getAdbMode(c) == ADB_MODE_SECURE_CLOSE) {
            portReachable = false;
            if (onDone != null) onDone.run();
            return;
        }
        new Thread(() -> {
            String[] hosts = {"127.0.0.1", localLanIp()};
            boolean open = false;
            for (String h : hosts) {
                if (h == null || h.isEmpty()) continue;
                if (resolveOpenPort(c, h, 450) > 0) {
                    open = true;
                    break;
                }
            }
            portReachable = (c == null || getAdbMode(c) == ADB_MODE_PERSISTENT || getAdbMode(c) == ADB_MODE_WIFI) && open;
            if (onDone != null) onDone.run();
        }, "adb-probe").start();
    }

    static String getStatusLabel(Context c) {
        boolean secureGranted = hasWriteSecureSettings(c);
        int mode = getAdbMode(c);
        if (mode == ADB_MODE_SECURE_CLOSE) {
            if (secureGranted) {
                return I18n.resourceString(c, R.string.text_secure_mode_active_adb_not_used_self_rep);
            }
            return I18n.resourceString(c, R.string.text_secure_mode_needs_one_time_pair_to_grant);
        }
        if (mode == ADB_MODE_WIFI) {
            int wp = AdbWifi.getSavedConnectPort(c);
            boolean wifiPaired = AdbWifi.isWifiPaired(c);
            boolean wifiOn = AdbWifi.isWirelessDebuggingSettingEnabled(c);
            if (portReachable && wifiPaired) {
                return I18n.resourceString(c, R.string.adb_status_wifi_connected, wp > 0 ? wp : getActiveAdbPort(c));
            }
            if (wifiPaired && wifiOn) {
                return I18n.resourceString(c, R.string.adb_status_wifi_paired_on);
            }
            if (wifiPaired) {
                return I18n.resourceString(c, R.string.adb_status_wifi_paired_off);
            }
            return I18n.resourceString(c, R.string.adb_status_wifi_not_paired);
        }
        int p = getActiveAdbPort(c);
        boolean adbOn = isAdbSettingEnabled(c);
        boolean paired = isPaired(c);
        if (portReachable && paired) {
            return I18n.resourceString(c, R.string.message_connected_paired_port_1_s_open, p);
        }
        if (portReachable) {
            return I18n.resourceString(c, R.string.message_port_1_s_open_ready_to_pair, p);
        }
        if (adbOn && paired) {
            return I18n.resourceString(c, R.string.text_paired_adb_enabled);
        }
        if (adbOn) {
            return I18n.resourceString(c, R.string.text_adb_enabled_not_paired);
        }
        return I18n.resourceString(c, R.string.text_disconnected_adb_off);
    }

    static boolean isUsbAdbSettingEnabled(Context c) {
        try {
            return Settings.Global.getInt(c.getContentResolver(), Settings.Global.ADB_ENABLED, 0) == 1;
        } catch (Exception ignored) {
            return false;
        }
    }

    static boolean isAdbSettingEnabled(Context c) {
        if (c != null && getAdbMode(c) == ADB_MODE_WIFI) {
            return AdbWifi.isWirelessDebuggingSettingEnabled(c);
        }
        return isUsbAdbSettingEnabled(c);
    }

    static boolean isPortOpen(String host, int port, int timeoutMs) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static String localLanIp() {
        try {
            for (java.net.NetworkInterface ni : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (java.net.InetAddress a : java.util.Collections.list(ni.getInetAddresses())) {
                    if (a instanceof java.net.Inet4Address && !a.isLoopbackAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * Closes ADB after granting WRITE_SECURE_SETTINGS, DUMP,
     * and SET_VOLUME_KEY_LONG_PRESS_LISTENER, switches to Secure Mode, and verifies the ADB port is closed.
     */
    static void closeAdbPort(Context c, Callback cb) {
        if (c != null) {
            setAdbMode(c, ADB_MODE_SECURE_CLOSE);
        }
        new Thread(() -> {
            String pkg = c.getPackageName();
            String script = "pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS 2>/dev/null; "
                    + "pm grant " + pkg + " android.permission.DUMP 2>/dev/null; "
                    + "pm grant " + pkg + " android.permission.SET_VOLUME_KEY_LONG_PRESS_LISTENER 2>/dev/null; "
                    + "pm grant " + pkg + " android.permission.READ_TV_LISTINGS 2>/dev/null; "
                    + "appops set " + pkg + " READ_TV_LISTINGS allow 2>/dev/null; "
                    + "settings put global hidden_api_policy 1 2>/dev/null; "
                    + "settings put global hidden_api_policy_p_apps 1 2>/dev/null; "
                    + "settings put global hidden_api_policy_pre_p_apps 1 2>/dev/null; "
                    + "settings put global adb_enabled 0 2>/dev/null";
            String[] hosts = {"127.0.0.1", localLanIp()};
            for (String h : hosts) {
                if (h == null || h.isEmpty()) continue;
                int port = resolveOpenPort(c, h, 600);
                if (port <= 0) continue;
                try {
                    runShellCommand(c, h, port, script);
                    break;
                } catch (Exception ignored) {
                }
            }
            if (hasWriteSecureSettings(c)) {
                try {
                    android.content.ContentResolver cr = c.getContentResolver();
                    Settings.Global.putInt(cr, "hidden_api_policy", 1);
                    Settings.Global.putInt(cr, "hidden_api_policy_p_apps", 1);
                    Settings.Global.putInt(cr, "hidden_api_policy_pre_p_apps", 1);
                    Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 0);
                } catch (Throwable ignored) {
                }
            }
            try {
                Thread.sleep(500L);
            } catch (InterruptedException ignored) {
            }
            boolean stillOpen = resolveOpenPort(c, "127.0.0.1", 350) > 0;
            String lan = localLanIp();
            if (!stillOpen && lan != null && !lan.isEmpty()) {
                stillOpen = resolveOpenPort(c, lan, 350) > 0;
            }
            portReachable = stillOpen;
            if (PowerService.instance != null) {
                PowerService.instance.syncVolumeHoldFix();
            }
            if (cb != null) {
                cb.onResult(!stillOpen, stillOpen ? "PORT_STILL_OPEN" : "CLOSED");
            }
        }, "local-adb-close").start();
    }

    /**
     * Turns USB Debugging (ADB) back ON when WRITE_SECURE_SETTINGS is granted (without enabling Wireless Debugging).
     * If WRITE_SECURE_SETTINGS is not granted, invokes cb.onResult(false, "NO_PERMISSION")
     * so the caller can open Developer Options.
     */
    static void enableAdbPort(Context c, Callback cb) {
        if (c == null) {
            if (cb != null) cb.onResult(false, "NO_CONTEXT");
            return;
        }
        new Thread(() -> {
            boolean enabledSetting = false;
            if (hasWriteSecureSettings(c)) {
                try {
                    android.content.ContentResolver cr = c.getContentResolver();
                    Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1);
                    enabledSetting = true;
                } catch (Throwable ignored) {
                }
            }
            if (!enabledSetting && !isAdbSettingEnabled(c) && resolveOpenPort(c, "127.0.0.1", 350) <= 0) {
                if (cb != null) cb.onResult(false, "NO_PERMISSION");
                return;
            }
            try {
                Thread.sleep(550L);
            } catch (InterruptedException ignored) {
            }
            boolean open = resolveOpenPort(c, "127.0.0.1", 450) > 0;
            if (!open) {
                String lan = localLanIp();
                if (lan != null && !lan.isEmpty()) {
                    open = resolveOpenPort(c, lan, 450) > 0;
                }
            }
            portReachable = open;
            if (PowerService.instance != null) {
                PowerService.instance.syncVolumeHoldFix();
            }
            if (cb != null) {
                cb.onResult(true, open ? "PORT_OPEN" : "ADB_ENABLED");
            }
        }, "local-adb-enable").start();
    }

    static void grantAllPermissions(Context c, Callback cb) {
        grantAllPermissions(c, c != null && getAdbMode(c) == ADB_MODE_SECURE_CLOSE, cb);
    }

    static void grantAllPermissions(Context c, boolean closeAdbAfter, Callback cb) {
        if (c == null) {
            if (cb != null) cb.onResult(false, "NO_CONTEXT");
            return;
        }
        setIntentionalRevokeActive(c, false);
        // If Secure Mode is active and WRITE_SECURE_SETTINGS + DUMP are already granted, repair in-process without touching ADB!
        if (getAdbMode(c) == ADB_MODE_SECURE_CLOSE
                && hasWriteSecureSettings(c)
                && hasDumpPermission(c)
                && repairPermissionsViaSecureSettings(c)) {
            portReachable = false;
            ensureKeepAliveWatchdog(c);
            if (PowerService.instance != null) {
                PowerService.instance.syncVolumeHoldFix();
            }
            if (cb != null) cb.onResult(true, "SECURE_SETTINGS");
            return;
        }
        if (setupGrantInProgress) {
            return;
        }
        setupGrantInProgress = true;
        new Thread(() -> {
            try {
                String pkg = c.getPackageName();
                List<String> cmds = new ArrayList<>();

                // 0. Grant WRITE_SECURE_SETTINGS, DUMP, SET_VOLUME_KEY_LONG_PRESS_LISTENER, and READ_TV_LISTINGS
                cmds.add("pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS 2>/dev/null");
                cmds.add("pm grant " + pkg + " android.permission.DUMP 2>/dev/null");
                cmds.add("pm grant " + pkg + " android.permission.SET_VOLUME_KEY_LONG_PRESS_LISTENER 2>/dev/null");
                cmds.add("pm grant " + pkg + " android.permission.READ_TV_LISTINGS 2>/dev/null");
                cmds.add("appops set " + pkg + " READ_TV_LISTINGS allow 2>/dev/null");
                cmds.add("settings put global hidden_api_policy 1 2>/dev/null");
                cmds.add("settings put global hidden_api_policy_p_apps 1 2>/dev/null");
                cmds.add("settings put global hidden_api_policy_pre_p_apps 1 2>/dev/null");

                // 1. Runtime Location permissions (only if not already granted)
                try {
                    if (c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        cmds.add("pm grant " + pkg + " android.permission.ACCESS_FINE_LOCATION 2>/dev/null");
                        cmds.add("pm grant " + pkg + " android.permission.ACCESS_COARSE_LOCATION 2>/dev/null");
                    }
                } catch (Throwable ignored) {
                }

                // 2. Storage permissions (only if not already granted — avoids Android 11/12 StorageManagerService killUid loop!)
                try {
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        if (!android.os.Environment.isExternalStorageManager()) {
                            cmds.add("appops set " + pkg + " MANAGE_EXTERNAL_STORAGE allow 2>/dev/null");
                        }
                    } else {
                        if (c.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            cmds.add("pm grant " + pkg + " android.permission.READ_EXTERNAL_STORAGE 2>/dev/null");
                        }
                        if (c.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            cmds.add("pm grant " + pkg + " android.permission.WRITE_EXTERNAL_STORAGE 2>/dev/null");
                        }
                    }
                } catch (Throwable ignored) {
                }

                try {
                    if (android.os.Build.VERSION.SDK_INT < 26 || !c.getPackageManager().canRequestPackageInstalls()) {
                        cmds.add("appops set " + pkg + " REQUEST_INSTALL_PACKAGES allow 2>/dev/null");
                    }
                } catch (Throwable ignored) {
                }
                cmds.add("appops set " + pkg + " GET_USAGE_STATS allow 2>/dev/null");
                cmds.add("appops set " + pkg + " ACCESS_RESTRICTED_SETTINGS allow 2>/dev/null");

                // 3. Notification Listener & MediaSession access (both cmd notification allow_listener and
                // enabled_notification_listeners setting, so low-RAM Android TVs also allow MediaSessionManager!)
                cmds.add("pm grant " + pkg + " android.permission.MEDIA_CONTENT_CONTROL 2>/dev/null");
                if (!MediaWatchService.granted(c)) {
                    cmds.add("cmd notification allow_listener " + pkg + "/" + MediaWatchService.class.getName() + " 2>/dev/null");
                    String ourNotif = pkg + "/" + MediaWatchService.class.getName();
                    String curNotif = "";
                    try {
                        curNotif = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
                    } catch (Throwable ignored) {
                    }
                    String newNotif = (curNotif == null || curNotif.trim().isEmpty() || "null".equalsIgnoreCase(curNotif.trim()))
                            ? ourNotif
                            : (curNotif.contains(ourNotif) ? curNotif : (curNotif + ":" + ourNotif));
                    cmds.add("settings put secure enabled_notification_listeners '" + newNotif + "'");
                }

                // 4. Accessibility Service (never toggle accessibility_enabled 0, only update if needed)
                String existingAcc = "";
                try {
                    existingAcc = Settings.Secure.getString(c.getContentResolver(), "enabled_accessibility_services");
                } catch (Exception ignored) {
                }
                String newAcc = buildCleanAccessibilityServicesList(c, existingAcc);
                cmds.add("settings put secure enabled_accessibility_services '" + newAcc + "'");
                cmds.add("settings put secure accessibility_enabled 1");

                // 5. Default Home Role + Preferred Home Activity (compatible with Android 9, 10, 11, 12, 14)
                cmds.add("cmd role add-role-holder --user 0 android.app.role.HOME " + pkg + " 1 2>/dev/null");
                cmds.add("cmd role add-role-holder --user 0 android.app.role.HOME " + pkg + " 2>/dev/null");
                cmds.add("cmd package set-home-activity --user 0 " + pkg + "/" + MainActivity.class.getName() + " 2>/dev/null");
                    cmds.add("cmd package set-home-activity " + pkg + "/" + MainActivity.class.getName() + " 2>/dev/null");
                cmds.add("pm set-home-activity --user 0 " + pkg + "/" + MainActivity.class.getName() + " 2>/dev/null");

                // 6. If Secure Mode (closeAdbAfter) was requested, close ADB right at the end of setup
                if (closeAdbAfter) {
                    cmds.add("settings put global adb_enabled 0 2>/dev/null");
                }

                // Connect to the first reachable host/port only so we NEVER trigger a second RSA key prompt!
                String[] hosts = {"127.0.0.1", localLanIp()};
                String targetHost = null;
                int targetPort = -1;
                for (String h : hosts) {
                    if (h == null || h.isEmpty()) continue;
                    int p = resolveOpenPort(c, h, 800);
                    if (p > 0) {
                        targetHost = h;
                        targetPort = p;
                        break;
                    }
                }

                Exception lastErr = null;
                if (targetHost != null && targetPort > 0) {
                    try {
                        runShellCommandsOnHost(c, targetHost, targetPort, cmds, null);
                        setPaired(c, true);
                        repairPermissionsViaSecureSettings(c);
                        setupGrantInProgress = false;
                        ensureKeepAliveWatchdog(c);
                        if (closeAdbAfter || getAdbMode(c) == ADB_MODE_SECURE_CLOSE) {
                            try { Thread.sleep(350L); } catch (InterruptedException ignored) { }
                            portReachable = false;
                        } else {
                            portReachable = true;
                        }
                        if (PowerService.instance != null) {
                            PowerService.instance.syncVolumeHoldFix();
                        }
                        if (cb != null) cb.onResult(true, closeAdbAfter ? "CLOSED_ADB" : null);
                        return;
                    } catch (Exception e) {
                        lastErr = e;
                    }
                }

                // If ADB port is already closed, check if WRITE_SECURE_SETTINGS is already granted!
                if (hasWriteSecureSettings(c) && repairPermissionsViaSecureSettings(c)) {
                    setupGrantInProgress = false;
                    ensureKeepAliveWatchdog(c);
                    if (cb != null) cb.onResult(true, "SECURE_SETTINGS");
                    return;
                }

                if (cb != null) {
                    if (lastErr != null) {
                        cb.onResult(false, lastErr.getMessage());
                    } else {
                        cb.onResult(false, "PORT_CLOSED");
                    }
                }
            } finally {
                setupGrantInProgress = false;
            }
        }, "local-adb").start();
    }

    static void setDefaultLauncherViaAdb(Context c, Callback cb) {
        new Thread(() -> {
            String pkg = c.getPackageName();
            List<String> cmds = new ArrayList<>();
            // Remove stock home role holders first (fixes Android 11 TVs where add-role-holder fails if stock holds it)
            for (String stockPkg : Perms.getStockTvHomePackages()) {
                cmds.add("cmd role remove-role-holder --user 0 android.app.role.HOME " + stockPkg + " 2>/dev/null");
            }
            cmds.add("cmd role add-role-holder --user 0 android.app.role.HOME " + pkg + " 1 2>/dev/null");
            cmds.add("cmd role add-role-holder --user 0 android.app.role.HOME " + pkg + " 2>/dev/null");
            cmds.add("cmd package set-home-activity --user 0 " + pkg + "/" + MainActivity.class.getName() + " 2>/dev/null");
            cmds.add("cmd package set-home-activity --user 0 " + pkg + "/.MainActivity 2>/dev/null");
            cmds.add("cmd package set-home-activity " + pkg + "/" + MainActivity.class.getName() + " 2>/dev/null");
            cmds.add("pm set-home-activity --user 0 " + pkg + "/" + MainActivity.class.getName() + " 2>/dev/null");
            cmds.add("pm set-home-activity " + pkg + "/" + MainActivity.class.getName() + " 2>/dev/null");

            String[] hosts = {"127.0.0.1", localLanIp()};
            Exception lastErr = null;
            for (String h : hosts) {
                if (h == null || h.isEmpty()) continue;
                int port = resolveOpenPort(c, h, 800);
                if (port <= 0) continue;
                try {
                    runShellCommandsOnHost(c, h, port, cmds, null);
                    portReachable = true;
                    setPaired(c, true);
                    // On Android 11 TVs where the OS still ignores ROLE_HOME, also enable Home Button Fix if Accessibility is ready
                    if (!Perms.isDefaultHome(c)) {
                        ButtonMapper.setHomeFixEnabled(c, true);
                        if (hasWriteSecureSettings(c)) {
                            repairPermissionsViaSecureSettings(c);
                        }
                    }
                    if (cb != null) cb.onResult(true, null);
                    return;
                } catch (Exception e) {
                    lastErr = e;
                }
            }
            // Fallback when ADB port is closed but WRITE_SECURE_SETTINGS is available: enable Home Button Fix + Accessibility
            if (hasWriteSecureSettings(c) && repairPermissionsViaSecureSettings(c)) {
                ButtonMapper.setHomeFixEnabled(c, true);
                if (cb != null) cb.onResult(true, "HOME_FIX");
                return;
            }
            if (cb != null) {
                cb.onResult(false, lastErr != null ? lastErr.getMessage() : "PORT_CLOSED");
            }
        }, "local-adb-home").start();
    }

    /**
     * Revokes Device Admin, Accessibility, Notification Listener, and Default Home cleanly
     * so the user can uninstall the app on any TV without crashing the app process or locking out ADB on Android 9.
     */
    static void revokeAllPermissions(Context c, Callback cb) {
        if (c == null) {
            if (cb != null) cb.onResult(false, "NO_CONTEXT");
            return;
        }
        final Context appCtx = c.getApplicationContext();
        // 1. Mark intentional revoke and disable Keep Alive so auto-repair does not re-enable Accessibility
        setIntentionalRevokeActive(appCtx, true);
        setKeepAliveEnabled(appCtx, false);

        // 2. Clear sleep timer and preferred Home activity via standard non-destructive Android APIs
        try {
            SleepReceiver.setTimer(appCtx, 0);
        } catch (Throwable ignored) { }
        try {
            appCtx.getPackageManager().clearPackagePreferredActivities(appCtx.getPackageName());
        } catch (Throwable ignored) { }

        String pkg = appCtx.getPackageName();
        String existingAcc = "";
        try {
            existingAcc = Settings.Secure.getString(appCtx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        } catch (Exception ignored) { }
        String ourAcc = pkg + "/" + PowerService.class.getName();
        String ourShort = pkg + "/.PowerService";
        StringBuilder cleanAcc = new StringBuilder();
        if (existingAcc != null && !existingAcc.trim().isEmpty() && !"null".equalsIgnoreCase(existingAcc.trim())) {
            for (String part : existingAcc.split(":")) {
                String trimmed = part == null ? "" : part.trim();
                if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed)
                        || trimmed.equals(ourAcc) || trimmed.equals(ourShort)) {
                    continue;
                }
                if (cleanAcc.length() > 0) cleanAcc.append(':');
                cleanAcc.append(trimmed);
            }
        }
        final String cleanAccStr = cleanAcc.toString();

        // 3. If WRITE_SECURE_SETTINGS is granted, cleanly remove our Accessibility & Notification Listener in-process
        boolean updatedInProcess = false;
        if (hasWriteSecureSettings(appCtx)) {
            try {
                android.content.ContentResolver cr = appCtx.getContentResolver();
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, cleanAccStr);
                if (cleanAccStr.isEmpty()) {
                    Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0);
                }
                String ourNotif = pkg + "/" + MediaWatchService.class.getName();
                String curNotif = Settings.Secure.getString(cr, "enabled_notification_listeners");
                if (curNotif != null && curNotif.contains(ourNotif)) {
                    StringBuilder cleanNotif = new StringBuilder();
                    for (String p : curNotif.split(":")) {
                        String t = p == null ? "" : p.trim();
                        if (t.isEmpty() || t.equals(ourNotif)) continue;
                        if (cleanNotif.length() > 0) cleanNotif.append(':');
                        cleanNotif.append(t);
                    }
                    Settings.Secure.putString(cr, "enabled_notification_listeners", cleanNotif.toString());
                }
                updatedInProcess = true;
            } catch (Throwable ignored) { }
        }

        final boolean localUpdated = updatedInProcess;
        // 4. Also run non-destructive ADB cleanup commands if ADB port is open (NO `pm revoke` so Android 9 never kills the app!)
        new Thread(() -> {
            List<String> cmds = new ArrayList<>();
            cmds.add("settings put secure enabled_accessibility_services '" + cleanAccStr + "'");
            if (cleanAccStr.isEmpty()) {
                cmds.add("settings put secure accessibility_enabled 0");
            }
            cmds.add("cmd notification disallow_listener " + pkg + "/" + MediaWatchService.class.getName() + " 2>/dev/null");
            cmds.add("cmd role remove-role-holder --user 0 android.app.role.HOME " + pkg + " 2>/dev/null");
            cmds.add("cmd package clear-package-preferred-activities " + pkg + " 2>/dev/null");
            // Undo the hidden-API relaxation the ADB setup applied: delete the overrides so the
            // device goes back to its factory enforcement (a plain put of any value would itself
            // be an override; there is no delete in the public Settings API, hence the shell).
            cmds.add("settings delete global hidden_api_policy 2>/dev/null");
            cmds.add("settings delete global hidden_api_policy_p_apps 2>/dev/null");
            cmds.add("settings delete global hidden_api_policy_pre_p_apps 2>/dev/null");

            String[] hosts = {"127.0.0.1", localLanIp()};
            boolean adbRan = false;
            for (String h : hosts) {
                if (h == null || h.isEmpty()) continue;
                int port = resolveOpenPort(appCtx, h, 600);
                if (port <= 0) continue;
                try {
                    runShellCommandsOnHost(appCtx, h, port, cmds, null);
                    adbRan = true;
                    break;
                } catch (Exception ignored) { }
            }
            // Honest reporting: the hidden_api_policy reset only exists in the shell commands,
            // so it only happened when ADB was reachable. Settings.Global has no delete in the
            // public API and writing any value would itself be an override — the caller must
            // know when the reset did NOT run instead of hearing a blanket success.
            String token = adbRan ? REVOKE_HIDDEN_API_RESET_OK : REVOKE_HIDDEN_API_NOT_RESET;
            int msgRes = adbRan
                    ? R.string.text_permissions_revoked_hidden_api_reset
                    : R.string.text_permissions_revoked_hidden_api_pending;
            if (cb != null) cb.onResult(true, token + I18n.resourceString(appCtx, msgRes));
        }, "local-adb-revoke").start();
    }

    static void forceStopPackagesAsync(Context c, java.util.List<String> pkgs) {
        if (c == null || getAdbMode(c) == ADB_MODE_SECURE_CLOSE || pkgs == null || pkgs.isEmpty() || !isPaired(c)) return;
        new Thread(() -> {
            StringBuilder sb = new StringBuilder();
            for (String p : pkgs) {
                if (p == null || p.isEmpty() || p.equals(c.getPackageName())) continue;
                if (sb.length() > 0) sb.append("; ");
                sb.append("am force-stop ").append(p);
            }
            if (sb.length() == 0) return;
            String[] hosts = {"127.0.0.1", localLanIp()};
            for (String h : hosts) {
                if (h == null || h.isEmpty()) continue;
                int port = resolveOpenPort(c, h, 400);
                if (port <= 0) continue;
                try {
                    runShellCommand(c, h, port, sb.toString());
                    return;
                } catch (Exception ignored) {
                }
            }
        }, "local-adb-forcestop").start();
    }

    static boolean startActivityViaAdbAsync(Context c, String pkg, String cls) {
        if (c == null || getAdbMode(c) == ADB_MODE_SECURE_CLOSE || pkg == null || pkg.isEmpty() || !isPaired(c)) return false;
        new Thread(() -> {
            String cmd = (cls != null && !cls.isEmpty())
                    ? ("am start -n " + pkg + "/" + cls)
                    : ("monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1");
            String[] hosts = {"127.0.0.1", localLanIp()};
            for (String h : hosts) {
                if (h == null || h.isEmpty()) continue;
                int port = resolveOpenPort(c, h, 400);
                if (port <= 0) continue;
                try {
                    runShellCommand(c, h, port, cmd);
                    return;
                } catch (Exception ignored) {
                }
            }
        }, "local-adb-start").start();
        return true;
    }

    static boolean sendKeyEventViaAdbAsync(Context c, int keyCode) {
        if (c == null || getAdbMode(c) == ADB_MODE_SECURE_CLOSE || keyCode <= 0 || !isPaired(c)) return false;
        new Thread(() -> {
            String cmd = "input keyevent " + keyCode;
            String[] hosts = {"127.0.0.1", localLanIp()};
            for (String h : hosts) {
                if (h == null || h.isEmpty()) continue;
                int port = resolveOpenPort(c, h, 350);
                if (port <= 0) continue;
                try {
                    runShellCommand(c, h, port, cmd);
                    return;
                } catch (Exception ignored) {
                }
            }
        }, "local-adb-keyevent").start();
        return true;
    }

    static boolean sendLongPressKeyEventViaAdbAsync(Context c, int keyCode) {
        if (c == null || getAdbMode(c) == ADB_MODE_SECURE_CLOSE || keyCode <= 0 || !isPaired(c)) return false;
        new Thread(() -> {
            String cmd = "input keyevent --longpress " + keyCode;
            String[] hosts = {"127.0.0.1", localLanIp()};
            for (String h : hosts) {
                if (h == null || h.isEmpty()) continue;
                int port = resolveOpenPort(c, h, 350);
                if (port <= 0) continue;
                try {
                    runShellCommand(c, h, port, cmd);
                    return;
                } catch (Exception ignored) {
                }
            }
        }, "local-adb-longpress").start();
        return true;
    }

    /**
     * Executes a power command (such as {@code svc power reboot} or {@code svc power shutdown})
     * asynchronously over paired Local ADB when not in Secure Close mode.
     */
    static boolean runPowerCommandViaAdbAsync(Context c, String shellCmd) {
        if (c == null || getAdbMode(c) == ADB_MODE_SECURE_CLOSE || shellCmd == null || shellCmd.isEmpty() || !isPaired(c)) {
            return false;
        }
        final Context appCtx = c.getApplicationContext();
        new Thread(() -> {
            String[] hosts = {"127.0.0.1", localLanIp()};
            for (String h : hosts) {
                if (h == null || h.isEmpty()) continue;
                int port = resolveOpenPort(appCtx, h, 500);
                if (port <= 0) continue;
                try {
                    runShellCommand(appCtx, h, port, shellCmd);
                    return;
                } catch (Exception ignored) {
                }
            }
        }, "local-adb-power").start();
        return true;
    }

    interface BatchProgressListener {
        void onStep(int index, int total, String cmd, String output);
    }

    static String execShellOutput(Context c, String shellCmd) throws Exception {
        String[] hosts = {"127.0.0.1", localLanIp()};
        Exception lastErr = null;
        for (String h : hosts) {
            if (h == null || h.isEmpty()) continue;
            int port = resolveOpenPort(c, h, 600);
            if (port <= 0) continue;
            try {
                String out = runShellCommandOutput(c, h, port, shellCmd);
                portReachable = true;
                setPaired(c, true);
                return out;
            } catch (Exception e) {
                lastErr = e;
            }
        }
        if (lastErr != null) throw lastErr;
        throw new Exception("PORT_CLOSED");
    }

    /**
     * Runs each shell command in its own separate `shell:` stream over a single authenticated ADB socket
     * (matching CleanYourTV's rule: "Run pm commands one per shell call, chained commands may silently stop after the first").
     */
    static boolean execShellSequential(Context c, List<String> commands, BatchProgressListener progress) {
        String[] hosts = {"127.0.0.1", localLanIp()};
        for (String h : hosts) {
            if (h == null || h.isEmpty()) continue;
            int port = resolveOpenPort(c, h, 600);
            if (port <= 0) continue;
            try {
                runShellCommandsOnHost(c, h, port, commands, progress);
                portReachable = true;
                setPaired(c, true);
                return true;
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    static boolean isAdbPortCurrentlyOpen() {
        return isAdbPortCurrentlyOpen(keepAliveAppCtx);
    }

    static boolean isAdbPortCurrentlyOpen(Context c) {
        String[] hosts = {"127.0.0.1", localLanIp()};
        for (String h : hosts) {
            if (h == null || h.isEmpty()) continue;
            if (resolveOpenPort(c, h, 450) > 0) {
                portReachable = true;
                return true;
            }
        }
        portReachable = false;
        return false;
    }

    static final class AdbInstallResult {
        static final String CODE_OK = "OK";
        static final String CODE_PORT_CLOSED = "PORT_CLOSED";
        static final String CODE_WIFI_UNAVAILABLE = "WIFI_UNAVAILABLE";
        static final String CODE_AUTH_REQUIRED = "AUTH_REQUIRED";
        static final String CODE_BLOCKED = "BLOCKED";
        static final String CODE_FAILED = "FAILED";

        final boolean success;
        final String code;
        final String detail;

        private AdbInstallResult(boolean success, String code, String detail) {
            this.success = success;
            this.code = code;
            this.detail = detail == null ? "" : detail;
        }

        static AdbInstallResult ok() {
            return new AdbInstallResult(true, CODE_OK, "");
        }

        static AdbInstallResult fail(String code, String detail) {
            return new AdbInstallResult(false, code, detail);
        }
    }

    static boolean installApkViaAdb(Context c, File apkFile) {
        return installApkViaAdbDetailed(c, apkFile).success;
    }

    /**
     * Installs {@code apkFile} over Local ADB (classic TCP or Android 11+ Wireless Debugging TLS)
     * on a single authenticated socket:
     * <ul>
     *   <li>Never toggles {@code MANAGE_EXTERNAL_STORAGE} or {@code REQUEST_INSTALL_PACKAGES} appops
     *       mid-update (which causes Android 11–14 StorageManagerService to {@code killUid} our process
     *       before {@code pm install-commit} can run).</li>
     *   <li>Uses plain {@code pm install-create -r} (and {@code cmd package install-create -r} fallback)
     *       without {@code -d}/{@code -g} flags that fail on non-debuggable production TV builds.</li>
     *   <li>Fails fast (&lt;1s) when ADB RSA authorization was revoked instead of hanging 70 seconds.</li>
     *   <li>Stages via readable shell pipe first, falling back to direct Java-to-ADB {@code exec:}
     *       streaming and finally legacy {@code pm install -r} on the same socket.</li>
     *   <li>Uses {@code trap '' HUP} so post-commit Accessibility restore + {@code am start} still
     *       completes even after {@code PackageManagerService} kills our process during install.</li>
     * </ul>
     */
    static AdbInstallResult installApkViaAdbDetailed(Context c, File apkFile) {
        if (c == null || apkFile == null || !apkFile.exists() || apkFile.length() < 10_000) {
            return AdbInstallResult.fail(AdbInstallResult.CODE_FAILED, "APK file missing or invalid");
        }
        final String pkg = c.getPackageName();
        final long apkSize = apkFile.length();
        final String apkAbsPath = apkFile.getAbsolutePath();
        final String sdcardUpdatesPath = "/storage/emulated/0/Download/tvOSLauncherUpdates/" + apkFile.getName();
        final File sdcardFile = new File(sdcardUpdatesPath);
        // The public staging file is only a valid substitute when it is byte-identical to the
        // verified APK — same name and size prove nothing. Hash both and compare; otherwise the
        // shell could stream bytes that never passed the update checksum verification.
        boolean useSdcard = false;
        if (sdcardFile.isFile() && sdcardFile.length() == apkSize) {
            String verifiedHash = sha256File(apkFile);
            String stagedHash = sha256File(sdcardFile);
            useSdcard = verifiedHash != null && verifiedHash.equals(stagedHash);
        }
        final String apkPath = useSdcard ? sdcardUpdatesPath : apkAbsPath;

        // 1. Resolve a single reachable ADB endpoint cleanly once
        final int adbMode = getAdbMode(c);
        String targetHost = null;
        int targetPort = -1;
        if (adbMode == ADB_MODE_WIFI) {
            if (!AdbWifi.isWifiPaired(c)) {
                return AdbInstallResult.fail(AdbInstallResult.CODE_AUTH_REQUIRED, "ADB WiFi not paired");
            }
            AdbWifi.Endpoint ep = AdbWifi.resolveConnectEndpoint(c, 800);
            if (ep == null || ep.port <= 0) {
                portReachable = false;
                return AdbInstallResult.fail(AdbInstallResult.CODE_WIFI_UNAVAILABLE, "Wireless Debugging not reachable");
            }
            targetHost = ep.host;
            targetPort = ep.port;
        } else {
            int p = resolveOpenPort(c, "127.0.0.1", 600);
            if (p > 0) {
                targetHost = "127.0.0.1";
                targetPort = p;
            } else {
                String lan = localLanIp();
                if (lan != null && !lan.isEmpty()) {
                    p = resolveOpenPort(c, lan, 600);
                    if (p > 0) {
                        targetHost = lan;
                        targetPort = p;
                    }
                }
            }
            if (targetHost == null || targetPort <= 0) {
                portReachable = false;
                return AdbInstallResult.fail(AdbInstallResult.CODE_PORT_CLOSED, "ADB port not open");
            }
        }

        // 2. Authenticate non-interactively and stage + commit on a single ADB socket
        synchronized (ADB_SESSION_LOCK) {
            boolean commitStarted = false;
            try {
                KeyPair kp = getOrCreateKeyPair(c);
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress(targetHost, targetPort), 2500);
                    socket.setTcpNoDelay(true);
                    socket.setSoTimeout(6000);
                    DataInputStream in = new DataInputStream(socket.getInputStream());
                    OutputStream out = socket.getOutputStream();

                    byte[] banner = "host::tvoslauncher\0".getBytes(StandardCharsets.UTF_8);
                    sendPacket(out, A_CNXN, A_VERSION, MAX_PAYLOAD, banner);

                    boolean sentSignature = false;
                    int remoteMaxPayload = MAX_PAYLOAD;
                    javax.net.ssl.SSLSocket tlsSock = null;
                    try {
                        while (true) {
                            Packet p = readPacket(in);
                            if (p.command == A_CNXN) {
                                if (p.arg1 > 0) {
                                    remoteMaxPayload = p.arg1;
                                }
                                if (tlsSock == null) {
                                    saveActiveAdbPort(c, targetPort);
                                    setPaired(c, true);
                                }
                                portReachable = true;
                                break;
                            } else if (p.command == A_STLS) {
                                sendPacket(out, A_STLS, A_STLS_VERSION, 0, null);
                                tlsSock = AdbWifi.upgradeSocketToTls(kp, socket, targetHost, targetPort);
                                tlsSock.setSoTimeout(8000);
                                in = new DataInputStream(tlsSock.getInputStream());
                                out = tlsSock.getOutputStream();
                            } else if (p.command == A_AUTH && p.arg0 == ADB_AUTH_TOKEN) {
                                if (!sentSignature) {
                                    sentSignature = true;
                                    byte[] sig = signToken((RSAPrivateKey) kp.getPrivate(), p.data);
                                    sendPacket(out, A_AUTH, ADB_AUTH_SIGNATURE, 0, sig);
                                } else {
                                    // Never hang 35-70s waiting for an RSA prompt during auto-update;
                                    // fail fast so the manual installer fallback opens immediately.
                                    setPaired(c, false);
                                    android.util.Log.w("tvOSLauncher", "ADB update auth rejected on " + targetHost + ":" + targetPort);
                                    return AdbInstallResult.fail(AdbInstallResult.CODE_AUTH_REQUIRED, "ADB RSA authorization required");
                                }
                            } else {
                                return AdbInstallResult.fail(AdbInstallResult.CODE_AUTH_REQUIRED, "Unexpected ADB handshake: " + p.command);
                            }
                        }

                        if (tlsSock != null) {
                            tlsSock.setSoTimeout(45000);
                        } else {
                            socket.setSoTimeout(45000);
                        }

                        int[] nextLocalId = new int[]{1};
                        String quotedApkPath = shellSingleQuote(apkPath);
                        String lastStageErr = "";

                        // 2a. Create PackageInstaller session (plain -r works across Android 6-15 production builds)
                        String[] createRes = createAdbInstallSession(in, out, nextLocalId);
                        String sid = createRes[0];
                        if (sid.isEmpty()) {
                            lastStageErr = createRes[1];
                        }

                        // 2b. Stage Strategy 1: fast shell pipe if apkPath is readable by uid 2000
                        boolean staged = false;
                        if (!sid.isEmpty()) {
                            String pipeCmd = "if [ -r " + quotedApkPath + " ]; then "
                                    + "cat " + quotedApkPath + " | pm install-write -S " + apkSize + " " + sid + " base.apk - 2>&1; "
                                    + "else echo STAGE_UNREADABLE; fi";
                            String pipeOut = runSingleShellStream(in, out, nextLocalId[0]++, pipeCmd);
                            if (pipeOut.contains("Success")) {
                                staged = true;
                            } else {
                                lastStageErr = pipeOut.trim();
                                android.util.Log.w("tvOSLauncher", "ADB stage pipe fallback on "
                                        + targetHost + ":" + targetPort + " (" + apkPath + "): " + lastStageErr);
                                if (!pipeOut.contains("STAGE_UNREADABLE")) {
                                    // Abandon possibly partial session and create a clean one for exec stream
                                    runSingleShellStream(in, out, nextLocalId[0]++, "pm install-abandon " + sid + " 2>/dev/null");
                                    createRes = createAdbInstallSession(in, out, nextLocalId);
                                    sid = createRes[0];
                                    if (sid.isEmpty()) {
                                        lastStageErr = createRes[1];
                                    }
                                }
                            }
                        }

                        // 2c. Stage Strategy 2: stream APK directly from Java over ADB exec: (works even from private cache)
                        if (!staged && !sid.isEmpty()) {
                            int chunkCap = Math.min(MAX_PAYLOAD, Math.max(1024, remoteMaxPayload));
                            String execCmd = "pm install-write -S " + apkSize + " " + sid + " base.apk -";
                            String writeOut = runExecWriteStream(in, out, nextLocalId[0]++, execCmd, apkFile, chunkCap);
                            if (writeOut.contains("Success")) {
                                staged = true;
                                android.util.Log.i("tvOSLauncher", "ADB exec stream staged session " + sid + " (" + apkSize + " bytes)");
                            } else {
                                lastStageErr = writeOut.trim();
                                android.util.Log.w("tvOSLauncher", "ADB exec stream write failed for session " + sid + ": " + lastStageErr);
                                runSingleShellStream(in, out, nextLocalId[0]++, "pm install-abandon " + sid + " 2>/dev/null");
                                sid = "";
                            }
                        }

                        String existingAcc = "";
                        try {
                            existingAcc = Settings.Secure.getString(c.getContentResolver(), "enabled_accessibility_services");
                        } catch (Throwable ignored) {
                        }
                        String quotedNewAcc = shellSingleQuote(buildCleanAccessibilityServicesList(c, existingAcc));
                        String postInstallSubshell = "("
                                + "sleep 1; "
                                + "appops set " + pkg + " ACCESS_RESTRICTED_SETTINGS allow 2>/dev/null; "
                                + "settings put secure enabled_accessibility_services " + quotedNewAcc + " 2>/dev/null; "
                                + "settings put secure accessibility_enabled 1 2>/dev/null; "
                                + "am start -n " + pkg + "/.MainActivity -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null "
                                + "|| am start -n " + pkg + "/" + MainActivity.class.getName() + " 2>/dev/null"
                                + ") </dev/null >/dev/null 2>&1 &";

                        // 2d. Commit staged session
                        if (staged && !sid.isEmpty()) {
                            String commitCmd = "trap '' HUP; "
                                    + "OUT=$(pm install-commit " + sid + " 2>&1); "
                                    + "echo \"COMMIT_OUT:$OUT\"; "
                                    + "case \"$OUT\" in "
                                    + "*Success*) " + postInstallSubshell + " ;; "
                                    + "*) pm install-abandon " + sid + " 2>/dev/null ;; "
                                    + "esac";
                            commitStarted = true;
                            String rawOut = runSingleShellStream(in, out, nextLocalId[0]++, commitCmd);
                            String commitOut = extractCommitOutput(rawOut);
                            if (commitOut.contains("Success") && !commitOut.contains("Failure")) {
                                return AdbInstallResult.ok();
                            }
                            android.util.Log.w("tvOSLauncher", "ADB install-commit failed on "
                                    + targetHost + ":" + targetPort + ": " + commitOut);
                            return classifyAdbInstallFailure(commitOut.isEmpty() ? rawOut : commitOut);
                        }

                        // 2e. Stage Strategy 3: legacy direct `pm install -r` fallback (e.g. older Android 6/7 ROMs)
                        String readableCheck = runSingleShellStream(in, out, nextLocalId[0]++,
                                "if [ -r " + quotedApkPath + " ]; then echo READABLE; fi");
                        if (readableCheck.contains("READABLE")) {
                            String legacyCmd = "trap '' HUP; "
                                    + "OUT=$(pm install -r " + quotedApkPath + " 2>&1); "
                                    + "echo \"COMMIT_OUT:$OUT\"; "
                                    + "case \"$OUT\" in "
                                    + "*Success*) " + postInstallSubshell + " ;; "
                                    + "esac";
                            commitStarted = true;
                            String rawOut = runSingleShellStream(in, out, nextLocalId[0]++, legacyCmd);
                            String commitOut = extractCommitOutput(rawOut);
                            if (commitOut.contains("Success") && !commitOut.contains("Failure")) {
                                return AdbInstallResult.ok();
                            }
                            android.util.Log.w("tvOSLauncher", "ADB legacy pm install failed on "
                                    + targetHost + ":" + targetPort + ": " + commitOut);
                            return classifyAdbInstallFailure(commitOut.isEmpty() ? lastStageErr : commitOut);
                        }

                        return classifyAdbInstallFailure(lastStageErr.isEmpty() ? "Could not stage APK over ADB" : lastStageErr);
                    } finally {
                        if (tlsSock != null) {
                            try { tlsSock.close(); } catch (Throwable ignored) { }
                        }
                    }
                }
            } catch (Throwable t) {
                // If socket closed/reset because PackageManagerService killed our process during commit, install is succeeding!
                if (commitStarted && (t instanceof java.io.EOFException
                        || t instanceof java.net.SocketException
                        || t instanceof javax.net.ssl.SSLException)) {
                    return AdbInstallResult.ok();
                }
                android.util.Log.w("tvOSLauncher", "ADB install failed on " + targetHost + ":" + targetPort
                        + " (commitStarted=" + commitStarted + ")", t);
                String msg = t.getMessage() != null && !t.getMessage().trim().isEmpty()
                        ? t.getMessage().trim() : t.getClass().getSimpleName();
                if (!commitStarted && adbMode == ADB_MODE_WIFI
                        && (t instanceof javax.net.ssl.SSLException || t instanceof java.io.EOFException)) {
                    return AdbInstallResult.fail(AdbInstallResult.CODE_AUTH_REQUIRED, msg);
                }
                return AdbInstallResult.fail(AdbInstallResult.CODE_FAILED, msg);
            }
        }
    }

    private static String shellSingleQuote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static String[] createAdbInstallSession(DataInputStream in, OutputStream out, int[] nextLocalId) throws Exception {
        String out1 = runSingleShellStream(in, out, nextLocalId[0]++, "pm install-create -r 2>&1");
        String sid = extractSessionId(out1);
        if (!sid.isEmpty()) {
            return new String[]{sid, out1};
        }
        String out2 = runSingleShellStream(in, out, nextLocalId[0]++, "cmd package install-create -r 2>&1");
        sid = extractSessionId(out2);
        if (!sid.isEmpty()) {
            return new String[]{sid, out2};
        }
        String err = !out2.trim().isEmpty() ? out2.trim() : out1.trim();
        return new String[]{"", err};
    }

    private static String runSingleShellStream(DataInputStream in, OutputStream out, int localId, String cmd) throws Exception {
        sendPacket(out, A_OPEN, localId, 0, ("shell:" + cmd + "\0").getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        while (true) {
            Packet p = readPacket(in);
            if (p.arg1 != localId) {
                continue;
            }
            if (p.command == A_WRTE) {
                sendPacket(out, A_OKAY, localId, p.arg0, null);
                if (p.data != null && p.data.length > 0) {
                    sb.append(new String(p.data, StandardCharsets.UTF_8));
                }
            } else if (p.command == A_CLSE) {
                sendPacket(out, A_CLSE, localId, p.arg0, null);
                break;
            }
        }
        return sb.toString();
    }

    private static String runExecWriteStream(
            DataInputStream in, OutputStream out, int localId, String execCmd, File file, int chunkCap) throws Exception {
        sendPacket(out, A_OPEN, localId, 0, ("exec:" + execCmd + "\0").getBytes(StandardCharsets.UTF_8));
        int remoteId = -1;
        StringBuilder writeOut = new StringBuilder();
        boolean closedEarly = false;
        while (remoteId < 0) {
            Packet resp = readPacket(in);
            if (resp.arg1 != localId) {
                continue;
            }
            if (resp.command == A_OKAY) {
                remoteId = resp.arg0;
            } else if (resp.command == A_CLSE) {
                sendPacket(out, A_CLSE, localId, resp.arg0, null);
                closedEarly = true;
                break;
            } else if (resp.command == A_WRTE) {
                sendPacket(out, A_OKAY, localId, resp.arg0, null);
                if (resp.data != null && resp.data.length > 0) {
                    writeOut.append(new String(resp.data, StandardCharsets.UTF_8));
                }
            }
        }
        if (!closedEarly && remoteId >= 0) {
            try (FileInputStream fis = new FileInputStream(file)) {
                byte[] buf = new byte[chunkCap];
                int r;
                while (!closedEarly && (r = fis.read(buf)) > 0) {
                    byte[] chunk = (r == buf.length) ? buf : java.util.Arrays.copyOf(buf, r);
                    sendPacket(out, A_WRTE, localId, remoteId, chunk);
                    while (true) {
                        Packet ack = readPacket(in);
                        if (ack.arg1 != localId) {
                            continue;
                        }
                        if (ack.command == A_OKAY) {
                            break;
                        } else if (ack.command == A_WRTE) {
                            sendPacket(out, A_OKAY, localId, ack.arg0, null);
                            if (ack.data != null && ack.data.length > 0) {
                                writeOut.append(new String(ack.data, StandardCharsets.UTF_8));
                            }
                        } else if (ack.command == A_CLSE) {
                            sendPacket(out, A_CLSE, localId, ack.arg0, null);
                            closedEarly = true;
                            break;
                        }
                    }
                }
            }
            while (!closedEarly) {
                Packet p = readPacket(in);
                if (p.arg1 != localId) {
                    continue;
                }
                if (p.command == A_WRTE) {
                    sendPacket(out, A_OKAY, localId, p.arg0, null);
                    if (p.data != null && p.data.length > 0) {
                        writeOut.append(new String(p.data, StandardCharsets.UTF_8));
                    }
                } else if (p.command == A_CLSE) {
                    sendPacket(out, A_CLSE, localId, p.arg0, null);
                    break;
                }
            }
        }
        return writeOut.toString();
    }

    private static String extractCommitOutput(String rawOut) {
        if (rawOut == null) return "";
        int idx = rawOut.indexOf("COMMIT_OUT:");
        if (idx >= 0) {
            return rawOut.substring(idx + "COMMIT_OUT:".length()).trim();
        }
        return rawOut.trim();
    }

    private static AdbInstallResult classifyAdbInstallFailure(String raw) {
        String s = raw == null ? "" : raw.replace('\r', ' ').replace('\n', ' ').trim();
        String tag = s;
        int bOpen = s.indexOf('[');
        int bClose = bOpen >= 0 ? s.indexOf(']', bOpen + 1) : -1;
        if (bOpen >= 0 && bClose > bOpen + 1) {
            tag = s.substring(bOpen + 1, bClose).trim();
        } else if (tag.length() > 90) {
            tag = tag.substring(0, 90).trim() + "…";
        }
        String upper = s.toUpperCase(java.util.Locale.US);
        if (upper.contains("USER_RESTRICTED")
                || upper.contains("VERIFICATION_FAILURE")
                || upper.contains("BLOCKED")
                || upper.contains("SECURITYEXCEPTION")
                || upper.contains("DISALLOWED")
                || upper.contains("PERMISSION")) {
            return AdbInstallResult.fail(AdbInstallResult.CODE_BLOCKED, tag.isEmpty() ? "INSTALL_FAILED_USER_RESTRICTED" : tag);
        }
        return AdbInstallResult.fail(AdbInstallResult.CODE_FAILED, tag.isEmpty() ? "INSTALL_FAILED" : tag);
    }

    private static String extractSessionId(String pmCreateOutput) {
        if (pmCreateOutput == null) return "";
        int open = pmCreateOutput.indexOf('[');
        if (open < 0) return "";
        int close = pmCreateOutput.indexOf(']', open + 1);
        if (close <= open + 1) return "";
        String candidate = pmCreateOutput.substring(open + 1, close).trim();
        for (int i = 0; i < candidate.length(); i++) {
            char ch = candidate.charAt(i);
            if (ch < '0' || ch > '9') return "";
        }
        return candidate;
    }

    private static void runShellCommand(Context c, String host, int port, String shellCmd) throws Exception {
        runShellCommandOutput(c, host, port, shellCmd);
    }

    private static String runShellCommandOutput(Context c, String host, int port, String shellCmd) throws Exception {
        return runShellCommandOutput(c, host, port, shellCmd, 15000);
    }

    private static String runShellCommandOutput(Context c, String host, int port, String shellCmd, int readTimeoutMs) throws Exception {
        List<String> res = runShellCommandsOnHost(c, host, port, java.util.Collections.singletonList(shellCmd), null, readTimeoutMs);
        return res.isEmpty() ? "" : res.get(0);
    }

    private static List<String> runShellCommandsOnHost(
            Context c, String host, int port, List<String> commands, BatchProgressListener progress) throws Exception {
        return runShellCommandsOnHost(c, host, port, commands, progress, 15000);
    }

    private static List<String> runShellCommandsOnHost(
            Context c, String host, int port, List<String> commands, BatchProgressListener progress, int readTimeoutMs) throws Exception {
        synchronized (ADB_SESSION_LOCK) {
            KeyPair kp = getOrCreateKeyPair(c);
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, port), 2500);
                socket.setTcpNoDelay(true);
                socket.setSoTimeout(35000); // Allow up to 35s for user to tap "Allow USB debugging" on TV
                DataInputStream in = new DataInputStream(socket.getInputStream());
                OutputStream out = socket.getOutputStream();

                // 1. Send CNXN with consistent host identity so adbd only prompts once for our RSA key
                byte[] banner = "host::tvoslauncher\0".getBytes(StandardCharsets.UTF_8);
                sendPacket(out, A_CNXN, A_VERSION, MAX_PAYLOAD, banner);

                javax.net.ssl.SSLSocket tlsSock = null;
                try {
                    boolean sentSignature = false;
                    boolean sentPubKey = false;
                    while (true) {
                        Packet p = readPacket(in);
                        if (p.command == A_CNXN) {
                            if (tlsSock == null) {
                                saveActiveAdbPort(c, port);
                                setPaired(c, true);
                            }
                            break;
                        } else if (p.command == A_STLS) {
                            sendPacket(out, A_STLS, A_STLS_VERSION, 0, null);
                            tlsSock = AdbWifi.upgradeSocketToTls(kp, socket, host, port);
                            in = new DataInputStream(tlsSock.getInputStream());
                            out = tlsSock.getOutputStream();
                        } else if (p.command == A_AUTH) {
                            if (p.arg0 == ADB_AUTH_TOKEN) {
                                if (!sentSignature) {
                                    sentSignature = true;
                                    byte[] sig = signToken((RSAPrivateKey) kp.getPrivate(), p.data);
                                    sendPacket(out, A_AUTH, ADB_AUTH_SIGNATURE, 0, sig);
                                } else if (!sentPubKey) {
                                    sentPubKey = true;
                                    byte[] pubKeyPayload = encodeAndroidRsaPublicKey((RSAPublicKey) kp.getPublic());
                                    sendPacket(out, A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, pubKeyPayload);
                                } else {
                                    throw new Exception("ADB_AUTH_REJECTED");
                                }
                            } else {
                                throw new Exception("Unexpected AUTH arg0: " + p.arg0);
                            }
                        } else {
                            throw new Exception("Unexpected ADB response: " + p.command);
                        }
                    }

                    if (tlsSock != null) {
                        tlsSock.setSoTimeout(Math.max(15000, readTimeoutMs));
                    } else {
                        socket.setSoTimeout(Math.max(15000, readTimeoutMs));
                    }
                    List<String> outputs = new java.util.ArrayList<>(commands.size());
                    int total = commands.size();
                    for (int i = 0; i < total; i++) {
                        String shellCmd = commands.get(i);
                        int localId = i + 1;
                        byte[] openData = ("shell:" + shellCmd + "\0").getBytes(StandardCharsets.UTF_8);
                        sendPacket(out, A_OPEN, localId, 0, openData);

                        StringBuilder sb = new StringBuilder();
                        while (true) {
                            Packet p = readPacket(in);
                            if (p.command == A_WRTE) {
                                sendPacket(out, A_OKAY, localId, p.arg0, null);
                                if (p.data != null && p.data.length > 0) {
                                    sb.append(new String(p.data, StandardCharsets.UTF_8));
                                }
                            } else if (p.command == A_CLSE) {
                                sendPacket(out, A_CLSE, localId, p.arg0, null);
                                break;
                            }
                        }
                        String outStr = sb.toString();
                        outputs.add(outStr);
                        if (progress != null) {
                            progress.onStep(i + 1, total, shellCmd, outStr);
                        }
                    }
                    return outputs;
                } finally {
                    if (tlsSock != null) {
                        try { tlsSock.close(); } catch (Throwable ignored) { }
                    }
                }
            }
        }
    }

    private static final class Packet {
        int command;
        int arg0;
        int arg1;
        byte[] data;
    }

    private static void sendPacket(OutputStream out, int command, int arg0, int arg1, byte[] data) throws Exception {
        int len = data == null ? 0 : data.length;
        int sum = 0;
        if (data != null) {
            for (byte b : data) {
                sum += (b & 0xFF);
            }
        }
        ByteBuffer pkt = ByteBuffer.allocate(24 + len).order(ByteOrder.LITTLE_ENDIAN);
        pkt.putInt(command);
        pkt.putInt(arg0);
        pkt.putInt(arg1);
        pkt.putInt(len);
        pkt.putInt(sum);
        pkt.putInt(~command);
        if (len > 0) {
            pkt.put(data);
        }
        out.write(pkt.array());
        out.flush();
    }

    private static Packet readPacket(DataInputStream in) throws Exception {
        byte[] hdrBytes = new byte[24];
        in.readFully(hdrBytes);
        ByteBuffer hdr = ByteBuffer.wrap(hdrBytes).order(ByteOrder.LITTLE_ENDIAN);
        Packet p = new Packet();
        p.command = hdr.getInt();
        p.arg0 = hdr.getInt();
        p.arg1 = hdr.getInt();
        int len = hdr.getInt();
        hdr.getInt(); // checksum
        hdr.getInt(); // magic
        if (len > 0) {
            p.data = new byte[len];
            in.readFully(p.data);
        } else {
            p.data = new byte[0];
        }
        return p;
    }

    private static byte[] signToken(RSAPrivateKey privKey, byte[] token) throws Exception {
        byte[] digestInfo = new byte[SHA1_DIGEST_INFO_PREFIX.length + token.length];
        System.arraycopy(SHA1_DIGEST_INFO_PREFIX, 0, digestInfo, 0, SHA1_DIGEST_INFO_PREFIX.length);
        System.arraycopy(token, 0, digestInfo, SHA1_DIGEST_INFO_PREFIX.length, token.length);
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, privKey);
        return cipher.doFinal(digestInfo);
    }

    /**
     * Encodes an RSAPublicKey into Android's 524-byte RSAPublicKey struct (Base64 + " tvoslauncher@tv\0").
     */
    static byte[] encodeAndroidRsaPublicKey(RSAPublicKey pub) {
        BigInteger n = pub.getModulus();
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = r32.subtract(n.mod(r32).modInverse(r32)).mod(r32);
        BigInteger r = BigInteger.ONE.shiftLeft(2048);
        BigInteger rr = r.multiply(r).mod(n);

        ByteBuffer buf = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(64); // 2048 bits / 32 bits
        buf.putInt((int) n0inv.longValue());
        buf.put(toLittleEndian256(n));
        buf.put(toLittleEndian256(rr));
        buf.putInt(pub.getPublicExponent().intValue());

        String b64 = Base64.encodeToString(buf.array(), Base64.NO_WRAP);
        return (b64 + " tvoslauncher@tv\0").getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] toLittleEndian256(BigInteger val) {
        byte[] be = val.toByteArray();
        byte[] le = new byte[256];
        int srcEnd = be.length;
        int copyLen = Math.min(256, srcEnd);
        for (int i = 0; i < copyLen; i++) {
            le[i] = be[srcEnd - 1 - i];
        }
        return le;
    }

    private static volatile KeyPair cachedKeyPair;

    static synchronized KeyPair getOrCreateKeyPair(Context c) throws Exception {
        if (cachedKeyPair != null) return cachedKeyPair;
        File privFile = new File(c.getFilesDir(), "adb_rsa.priv");
        File pubFile = new File(c.getFilesDir(), "adb_rsa.pub");
        if (privFile.exists() && pubFile.exists()) {
            try {
                byte[] privBytes = readAll(privFile);
                byte[] pubBytes = readAll(pubFile);
                KeyFactory kf = KeyFactory.getInstance("RSA");
                cachedKeyPair = new KeyPair(
                        kf.generatePublic(new X509EncodedKeySpec(pubBytes)),
                        kf.generatePrivate(new PKCS8EncodedKeySpec(privBytes)));
                return cachedKeyPair;
            } catch (Exception ignored) {
            }
        }
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair kp = kpg.generateKeyPair();
        try (FileOutputStream fos = new FileOutputStream(privFile)) {
            fos.write(kp.getPrivate().getEncoded());
        }
        try (FileOutputStream fos = new FileOutputStream(pubFile)) {
            fos.write(kp.getPublic().getEncoded());
        }
        cachedKeyPair = kp;
        return kp;
    }

    private static byte[] readAll(File f) throws Exception {
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream fis = new FileInputStream(f)) {
            int off = 0;
            while (off < b.length) {
                int r = fis.read(b, off, b.length - off);
                if (r <= 0) break;
                off += r;
            }
        }
        return b;
    }
}
