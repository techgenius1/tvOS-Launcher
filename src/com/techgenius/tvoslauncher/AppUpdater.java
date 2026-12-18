package com.techgenius.tvoslauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Checks GitHub Releases (https://api.github.com/repos/braindeadpt/tvOS-LauncherTuga/releases/latest)
 * and downloads/installs the latest APK from Settings -> Updates. Automatic checking is off by
 * default; every install needs an explicit on-screen tap and the downloaded APK is verified
 * against the SHA-256 published in the release's SHA256SUMS asset before installing.
 */
public final class AppUpdater {
    public static final String GITHUB_API_LATEST =
            "https://api.github.com/repos/braindeadpt/tvOS-LauncherTuga/releases/latest";
    private static final String PREF_NAME = "updates";
    private static final String KEY_AUTO_UPDATE = "auto_update";
    private static final String KEY_LATEST_VER = "latest_version";
    private static final String KEY_LATEST_URL = "latest_apk_url";
    private static final String KEY_LATEST_APK_NAME = "latest_apk_name";
    private static final String KEY_LATEST_SUMS_URL = "latest_sums_url";
    private static final String KEY_LATEST_CHANGELOG = "latest_changelog";
    private static final String KEY_LAST_CHECK = "last_check_ms";
    private static final String KEY_INCOMPATIBLE_VER = "incompatible_sig_version";

    private static final String ACTION_INSTALL_STATUS =
            "pt.oficinaos.tvlauncher.ACTION_INSTALL_STATUS";

    // Public SHA-256 fingerprint of the owner's release signing certificate. Debug builds are
    // expected to fail this check: they are development builds and never form the release chain.
    private static final String EXPECTED_RELEASE_CERT_SHA256 =
            "40:2A:88:D5:9F:FB:D6:3E:3F:EF:4B:5B:ED:20:76:A5:72:AB:40:0B:4B:F6:52:66:79:5C:73:02:B4:F1:6C:FD";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile boolean checking = false;
    private static volatile boolean downloading = false;
    private static volatile java.lang.ref.WeakReference<android.app.Dialog> activeUpdateDialogRef;
    private static volatile java.lang.ref.WeakReference<android.app.Dialog> activeManualDialogRef;
    private static volatile java.lang.ref.WeakReference<android.widget.TextView> activeManualStatusTvRef;
    private static volatile java.lang.ref.WeakReference<Activity> activeInstallerActivityRef;
    private static volatile File activePendingApkFile;
    private static volatile boolean sessionFallbackTriggered = false;

    public interface CheckCallback {
        void onResult(boolean success, String latestVersion, String downloadUrl, boolean updateAvailable, String errorMsg);
    }

    private AppUpdater() { }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public static boolean isAutoUpdateEnabled(Context c) {
        // Off by default: the launcher only looks for updates after the user turns this on
        // in Settings -> Updates, and even then every install needs an on-screen confirmation.
        return prefs(c).getBoolean(KEY_AUTO_UPDATE, false);
    }

    public static void setAutoUpdateEnabled(Context c, boolean enabled) {
        prefs(c).edit().putBoolean(KEY_AUTO_UPDATE, enabled).apply();
    }

    public static String getCurrentVersion(Context c) {
        if (c == null) return "2.3.0";
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            if (pi != null && pi.versionName != null && !pi.versionName.isEmpty()) {
                return pi.versionName;
            }
        } catch (Throwable ignored) {
        }
        return "2.3.0";
    }

    public static String getCachedLatestVersion(Context c) {
        return prefs(c).getString(KEY_LATEST_VER, "");
    }

    public static String getCachedDownloadUrl(Context c) {
        return prefs(c).getString(KEY_LATEST_URL, "");
    }

    public static String getCachedChangelog(Context c) {
        return prefs(c).getString(KEY_LATEST_CHANGELOG, "");
    }

    public static boolean isChecking() {
        return checking;
    }

    public static boolean isDownloading() {
        return downloading;
    }

    public static String cleanVersion(String v) {
        if (v == null) return "";
        String s = v.trim();
        while (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1).trim();
        }
        return s;
    }

    /** Returns true if remoteVer is strictly newer than currentVer (e.g. "2.0.4" > "2.0.3"). */
    public static boolean isNewerVersion(String currentVer, String remoteVer) {
        String c = cleanVersion(currentVer);
        String r = cleanVersion(remoteVer);
        if (r.isEmpty()) return false;
        if (c.isEmpty()) return true;
        if (c.equals(r)) return false;
        String[] cp = c.split("[^0-9]+");
        String[] rp = r.split("[^0-9]+");
        int len = Math.max(cp.length, rp.length);
        for (int i = 0; i < len; i++) {
            int cv = 0;
            int rv = 0;
            try {
                if (i < cp.length && !cp[i].isEmpty()) cv = Integer.parseInt(cp[i]);
            } catch (NumberFormatException ignored) {
            }
            try {
                if (i < rp.length && !rp[i].isEmpty()) rv = Integer.parseInt(rp[i]);
            } catch (NumberFormatException ignored) {
            }
            if (rv > cv) return true;
            if (rv < cv) return false;
        }
        return false;
    }

    /**
     * Queries GitHub Releases API for the latest release version and APK download URL.
     */
    public static void checkForUpdates(Context c, CheckCallback cb) {
        if (c == null) return;
        final Context appCtx = c.getApplicationContext();
        checking = true;
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                conn = openHttpsConnection(GITHUB_API_LATEST, 10000, 10000, "application/vnd.github+json");

                int code = conn.getResponseCode();
                if (code != 200) {
                    throw new Exception("HTTP " + code);
                }
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        sb.append(line).append('\n');
                    }
                }
                JSONObject json = new JSONObject(sb.toString());
                String tag = json.optString("tag_name", "").trim();
                if (tag.isEmpty()) {
                    tag = json.optString("name", "").trim();
                }
                String cleanTag = cleanVersion(tag);
                String changelog = json.optString("body", "").trim();
                String apkUrl = "";
                String apkName = "";
                String sumsUrl = "";
                JSONArray assets = json.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject asset = assets.optJSONObject(i);
                        if (asset == null) continue;
                        String name = asset.optString("name", "");
                        String dl = asset.optString("browser_download_url", "");
                        if (dl.isEmpty()) continue;
                        if (name.toLowerCase(java.util.Locale.ROOT).endsWith(".apk") && apkUrl.isEmpty()) {
                            apkUrl = dl;
                            apkName = name;
                        } else if ("SHA256SUMS".equals(name)) {
                            sumsUrl = dl;
                        }
                    }
                }
                if (apkUrl.isEmpty()) {
                    throw new Exception("Release has no APK asset");
                }
                prefs(appCtx).edit()
                        .putString(KEY_LATEST_VER, cleanTag)
                        .putString(KEY_LATEST_URL, apkUrl)
                        .putString(KEY_LATEST_APK_NAME, apkName)
                        .putString(KEY_LATEST_SUMS_URL, sumsUrl)
                        .putString(KEY_LATEST_CHANGELOG, changelog)
                        .putLong(KEY_LAST_CHECK, System.currentTimeMillis())
                        .apply();
                final String finalVer = cleanTag;
                final String finalUrl = apkUrl;
                final boolean newer = isNewerVersion(getCurrentVersion(appCtx), cleanTag);
                checking = false;
                if (cb != null) {
                    MAIN.post(() -> cb.onResult(true, finalVer, finalUrl, newer, null));
                }
            } catch (Throwable t) {
                checking = false;
                final String err = NetErrors.isCertificateTimeError(t)
                        ? NetErrors.CLOCK_ERROR
                        : t.getMessage() != null ? t.getMessage() : "Network error";
                if (cb != null) {
                    MAIN.post(() -> cb.onResult(false, getCachedLatestVersion(appCtx), getCachedDownloadUrl(appCtx), false, err));
                }
            } finally {
                if (conn != null) conn.disconnect();
            }
        }, "github-update-check").start();
    }

    public static File getUpdatesFolder(Context c) {
        File primary = new File("/storage/emulated/0/Download/tvOSLauncherUpdates");
        try {
            if (!primary.exists()) primary.mkdirs();
            if (primary.exists() && primary.isDirectory() && primary.canWrite()) {
                return primary;
            }
        } catch (Throwable ignored) {
        }
        try {
            File dl = android.os.Environment.getExternalStoragePublicDirectory(
                    android.os.Environment.DIRECTORY_DOWNLOADS);
            if (dl != null) {
                File sub = new File(dl, "tvOSLauncherUpdates");
                if (!sub.exists()) sub.mkdirs();
                if (sub.exists() && sub.isDirectory() && sub.canWrite()) {
                    return sub;
                }
            }
        } catch (Throwable ignored) {
        }
        // Fallback before private internal cache: app external cache dir requires NO storage
        // runtime permission on Android 6-10 and remains readable by ADB shell (uid 2000).
        try {
            File extCache = c.getExternalCacheDir();
            if (extCache != null) {
                File sub = new File(extCache, "tvOSLauncherUpdates");
                if (!sub.exists()) sub.mkdirs();
                if (sub.exists() && sub.isDirectory() && sub.canWrite()) {
                    return sub;
                }
            }
        } catch (Throwable ignored) {
        }
        File fallback = new File(c.getCacheDir(), "tvOSLauncherUpdates");
        if (!fallback.exists()) fallback.mkdirs();
        return fallback;
    }

    /**
     * Called on MainActivity startup (first opening after update): checks the installed version
     * and clears `/storage/emulated/0/Download/tvOSLauncherUpdates` if the app was updated or
     * if any downloaded APK is for the current or an older version, leaving zero leftovers.
     */
    public static void cleanupUpdatesFolderOnStartup(Context c) {
        if (c == null) return;
        final Context appCtx = c.getApplicationContext();
        new Thread(() -> {
            try {
                String curVer = getCurrentVersion(appCtx);
                SharedPreferences sp = prefs(appCtx);
                String lastCleanedVer = sp.getString("last_cleaned_installed_ver", "");
                boolean versionChanged = !curVer.equals(lastCleanedVer);

                File extCache = null;
                try { extCache = appCtx.getExternalCacheDir(); } catch (Throwable ignored) {}
                File[] dirs = new File[]{
                    new File("/storage/emulated/0/Download/tvOSLauncherUpdates"),
                    new File("/sdcard/Download/tvOSLauncherUpdates"),
                    extCache != null ? new File(extCache, "tvOSLauncherUpdates") : null,
                    new File(appCtx.getCacheDir(), "tvOSLauncherUpdates")
                };
                for (File dir : dirs) {
                    if (dir == null || !dir.exists() || !dir.isDirectory()) continue;
                    File[] files = dir.listFiles();
                    if (files == null) continue;
                    for (File f : files) {
                        if (f == null || !f.isFile()) continue;
                        String name = f.getName();
                        boolean shouldDelete = versionChanged || name.endsWith(".part") || name.endsWith(".tmp");
                        if (!shouldDelete && name.startsWith("tvOS-Launcher-v") && name.endsWith(".apk")) {
                            String fileVer = cleanVersion(name.substring("tvOS-Launcher-v".length(), name.length() - 4));
                            if (!isNewerVersion(curVer, fileVer)) {
                                shouldDelete = true;
                            }
                        }
                        if (shouldDelete) {
                            try { f.delete(); } catch (Throwable ignored) {}
                        }
                    }
                }
                // Also remove legacy temporary files if present
                try { new File(appCtx.getCacheDir(), "tvos-update.apk").delete(); } catch (Throwable ignored) {}
                if (extCache != null) {
                    try { new File(extCache, "tvos-update.apk").delete(); } catch (Throwable ignored) {}
                }
                try { new File("/storage/emulated/0/Download/tvos-update.apk").delete(); } catch (Throwable ignored) {}

                if (versionChanged) {
                    sp.edit().putString("last_cleaned_installed_ver", curVer).apply();
                }
            } catch (Throwable ignored) {
            }
        }, "updater-cleanup").start();
    }

    private static boolean isValidDownloadedApk(Context c, File apkFile, String expectedVersion) {
        if (c == null || apkFile == null || !apkFile.exists() || apkFile.length() < 100_000) {
            return false;
        }
        try {
            PackageInfo pi = c.getPackageManager().getPackageArchiveInfo(apkFile.getAbsolutePath(), 0);
            if (pi == null || !c.getPackageName().equals(pi.packageName)) {
                return false;
            }
            if (expectedVersion != null && !expectedVersion.isEmpty() && pi.versionName != null) {
                return cleanVersion(expectedVersion).equals(cleanVersion(pi.versionName));
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Called on MainActivity startup / network online: if Automatic Updates is ON, checks GitHub
     * in the background and shows the Update Available popup (with Changelog & Install buttons)
     * when a newer release is found.
     */
    public static void checkAutoUpdateIfNeeded(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        cleanupUpdatesFolderOnStartup(activity);
        if (!isAutoUpdateEnabled(activity)) return;
        if (checking || downloading) return;
        long last = prefs(activity).getLong(KEY_LAST_CHECK, 0L);
        long now = System.currentTimeMillis();
        // Throttle automatic background checks to once every 15 minutes
        if (now - last < 15 * 60 * 1000L) return;

        checkForUpdates(activity, (success, latestVersion, downloadUrl, updateAvailable, errorMsg) -> {
            if (success && updateAvailable && !activity.isFinishing()) {
                String incomp = prefs(activity).getString(KEY_INCOMPATIBLE_VER, "");
                if (latestVersion != null && latestVersion.equals(incomp)) {
                    // Suppress automatic popup if this exact version was previously confirmed incompatible
                    return;
                }
                showUpdateAvailableDialog(
                        activity,
                        latestVersion,
                        downloadUrl,
                        getCachedChangelog(activity),
                        null);
            }
        });
    }

    /**
     * Shows interactive update check / prompt from Settings -> Updates.
     */
    public static void manualCheckAndPrompt(Activity activity, Runnable onUiRefresh) {
        if (activity == null || activity.isFinishing()) return;
        if (checking || downloading) return;
        if (onUiRefresh != null) onUiRefresh.run();
        checkForUpdates(activity, (success, latestVersion, downloadUrl, updateAvailable, errorMsg) -> {
            if (onUiRefresh != null) onUiRefresh.run();
            if (activity.isFinishing()) return;
            if (!success) {
                Toast.makeText(activity,
                        I18n.resourceString(activity, NetErrors.CLOCK_ERROR.equals(errorMsg)
                                ? R.string.text_check_tv_date_time
                                : R.string.text_could_not_check_for_updates),
                        Toast.LENGTH_SHORT).show();
                return;
            }
            String cur = getCurrentVersion(activity);
            if (updateAvailable) {
                showUpdateAvailableDialog(
                        activity,
                        latestVersion,
                        downloadUrl,
                        getCachedChangelog(activity),
                        onUiRefresh);
            } else {
                Toast.makeText(activity,
                        I18n.resourceString(activity, R.string.message_update_current, cur),
                        Toast.LENGTH_SHORT).show();
            }
        });
    }

    /**
     * Shows the Update Available popup with 2 buttons:
     * 1) Show Changelog (opens the GitHub Release changelog)
     * 2) Install (selected/focused by default: auto-updates via ADB if ADB is active, or launches system PackageInstaller if ADB is off)
     */
    public static void showUpdateAvailableDialog(
            Activity activity,
            String latestVersion,
            String downloadUrl,
            String changelog,
            Runnable onUiRefresh) {
        if (activity == null || activity.isFinishing()) return;
        try {
            if (activeUpdateDialogRef != null) {
                android.app.Dialog prev = activeUpdateDialogRef.get();
                if (prev != null && prev.isShowing()) {
                    prev.dismiss();
                }
            }
        } catch (Throwable ignored) {
        }

        String cur = getCurrentVersion(activity);
        int adbMode = LocalAdb.getAdbMode(activity);
        boolean adbOn = (adbMode == LocalAdb.ADB_MODE_PERSISTENT || adbMode == LocalAdb.ADB_MODE_WIFI)
                ? (LocalAdb.isPaired(activity) || LocalAdb.portReachable || LocalAdb.isAdbSettingEnabled(activity))
                : (LocalAdb.isPaired(activity) && LocalAdb.portReachable);

        android.app.Dialog dlg = new android.app.Dialog(activity);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        }

        float d = activity.getResources().getDisplayMetrics().density;
        android.widget.LinearLayout card = new android.widget.LinearLayout(activity);
        card.setOrientation(android.widget.LinearLayout.VERTICAL);
        int padH = Math.round(28 * d);
        int padV = Math.round(24 * d);
        card.setPaddingRelative(padH, padV, padH, padV);
        android.graphics.drawable.GradientDrawable cardBg = new android.graphics.drawable.GradientDrawable();
        cardBg.setColor(0xF2181A22);
        cardBg.setCornerRadius(22f * d);
        cardBg.setStroke(Math.max(1, Math.round(1.2f * d)), 0x38FFFFFF);
        card.setBackground(cardBg);

        android.widget.TextView titleTv = new android.widget.TextView(activity);
        titleTv.setText(I18n.resourceString(activity, R.string.text_update_available) + " — v" + latestVersion);
        titleTv.setTextColor(0xFFFFFFFF);
        titleTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 20);
        titleTv.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD));
        card.addView(titleTv);

        android.widget.TextView msgTv = new android.widget.TextView(activity);
        String modeNote = adbOn
                ? I18n.resourceString(activity, R.string.text_adb_is_active_selecting_install_will_dow)
                : I18n.resourceString(activity, R.string.text_adb_is_turned_off_secure_mode_selecting);
        msgTv.setText(I18n.resourceString(activity, R.string.message_update_available_details,
                cur, latestVersion, modeNote));
        msgTv.setTextColor(0xCCFFFFFF);
        msgTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14);
        msgTv.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL));
        msgTv.setLineSpacing(0f, 1.18f);
        android.widget.LinearLayout.LayoutParams msgLp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        msgLp.topMargin = Math.round(12 * d);
        msgLp.bottomMargin = Math.round(22 * d);
        card.addView(msgTv, msgLp);

        android.widget.LinearLayout btnRow = new android.widget.LinearLayout(activity);
        btnRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        btnRow.setGravity(android.view.Gravity.END);

        // Button 1: Show Changelog
        android.widget.TextView changelogBtn = createDialogActionButton(
                activity,
                I18n.resourceString(activity, R.string.text_show_changelog),
                false,
                () -> {
                    dlg.dismiss();
                    showChangelogDialog(activity, latestVersion, downloadUrl, changelog, onUiRefresh);
                });
        android.widget.LinearLayout.LayoutParams b1Lp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        b1Lp.setMarginEnd(Math.round(12 * d));
        btnRow.addView(changelogBtn, b1Lp);

        // Button 2: Install (Default Selected / Focused)
        android.widget.TextView installBtn = createDialogActionButton(
                activity,
                I18n.resourceString(activity, R.string.text_install),
                true,
                () -> {
                    dlg.dismiss();
                    downloadAndInstall(activity, downloadUrl, latestVersion, false, onUiRefresh);
                });
        btnRow.addView(installBtn);

        card.addView(btnRow, new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT));

        android.widget.FrameLayout wrapper = new android.widget.FrameLayout(activity);
        android.widget.FrameLayout.LayoutParams cardLp = new android.widget.FrameLayout.LayoutParams(
                Math.round(520 * d),
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.gravity = android.view.Gravity.CENTER;
        wrapper.addView(card, cardLp);

        dlg.setContentView(wrapper);
        activeUpdateDialogRef = new java.lang.ref.WeakReference<>(dlg);
        dlg.show();

        // Keep Install button selected by default
        installBtn.post(installBtn::requestFocus);
    }

    private static void showChangelogDialog(
            Activity activity,
            String latestVersion,
            String downloadUrl,
            String changelog,
            Runnable onUiRefresh) {
        if (activity == null || activity.isFinishing()) return;

        android.app.Dialog dlg = new android.app.Dialog(activity);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        }

        float d = activity.getResources().getDisplayMetrics().density;
        android.widget.LinearLayout card = new android.widget.LinearLayout(activity);
        card.setOrientation(android.widget.LinearLayout.VERTICAL);
        int padH = Math.round(26 * d);
        int padV = Math.round(22 * d);
        card.setPaddingRelative(padH, padV, padH, padV);
        android.graphics.drawable.GradientDrawable cardBg = new android.graphics.drawable.GradientDrawable();
        cardBg.setColor(0xF2181A22);
        cardBg.setCornerRadius(22f * d);
        cardBg.setStroke(Math.max(1, Math.round(1.2f * d)), 0x38FFFFFF);
        card.setBackground(cardBg);

        android.widget.TextView titleTv = new android.widget.TextView(activity);
        titleTv.setText(I18n.resourceString(activity, R.string.message_update_changelog, latestVersion));
        titleTv.setTextColor(0xFFFFFFFF);
        titleTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 19);
        titleTv.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD));
        card.addView(titleTv);

        android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
        scroll.setFocusable(true);
        android.widget.TextView bodyTv = new android.widget.TextView(activity);
        String bodyText = (changelog != null && !changelog.trim().isEmpty())
                ? changelog.trim()
                : I18n.resourceString(activity, R.string.text_no_changelog_text_provided_for_this_rele);
        bodyTv.setText(bodyText);
        bodyTv.setTextColor(0xDDFFFFFF);
        bodyTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13);
        bodyTv.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL));
        bodyTv.setLineSpacing(0f, 1.18f);
        int sPad = Math.round(12 * d);
        bodyTv.setPaddingRelative(sPad, sPad, sPad, sPad);
        scroll.addView(bodyTv);

        android.graphics.drawable.GradientDrawable scrollBg = new android.graphics.drawable.GradientDrawable();
        scrollBg.setColor(0x18FFFFFF);
        scrollBg.setCornerRadius(12f * d);
        scroll.setBackground(scrollBg);

        android.widget.LinearLayout.LayoutParams scrollLp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                Math.round(280 * d));
        scrollLp.topMargin = Math.round(12 * d);
        scrollLp.bottomMargin = Math.round(18 * d);
        card.addView(scroll, scrollLp);

        android.widget.LinearLayout btnRow = new android.widget.LinearLayout(activity);
        btnRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        btnRow.setGravity(android.view.Gravity.END);

        android.widget.TextView backBtn = createDialogActionButton(
                activity,
                I18n.resourceString(activity, R.string.text_back),
                false,
                () -> {
                    dlg.dismiss();
                    showUpdateAvailableDialog(activity, latestVersion, downloadUrl, changelog, onUiRefresh);
                });
        android.widget.LinearLayout.LayoutParams backLp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        backLp.setMarginEnd(Math.round(12 * d));
        btnRow.addView(backBtn, backLp);

        android.widget.TextView installBtn = createDialogActionButton(
                activity,
                I18n.resourceString(activity, R.string.text_install),
                true,
                () -> {
                    dlg.dismiss();
                    downloadAndInstall(activity, downloadUrl, latestVersion, false, onUiRefresh);
                });
        btnRow.addView(installBtn);

        card.addView(btnRow, new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT));

        android.widget.FrameLayout wrapper = new android.widget.FrameLayout(activity);
        int screenW = activity.getResources().getDisplayMetrics().widthPixels;
        int cardW = Math.min(Math.round(640 * d), Math.max(Math.round(480 * d), screenW - Math.round(64 * d)));
        android.widget.FrameLayout.LayoutParams cardLp = new android.widget.FrameLayout.LayoutParams(
                cardW,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.gravity = android.view.Gravity.CENTER;
        wrapper.addView(card, cardLp);

        dlg.setContentView(wrapper);
        dlg.show();
        installBtn.post(installBtn::requestFocus);
    }

    private static android.widget.TextView createDialogActionButton(
            Context c, String label, boolean primary, Runnable onClick) {
        float d = c.getResources().getDisplayMetrics().density;
        android.widget.TextView btn = new android.widget.TextView(c);
        btn.setText(label);
        btn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14);
        btn.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD));
        btn.setGravity(android.view.Gravity.CENTER);
        btn.setPaddingRelative(Math.round(22 * d), Math.round(11 * d), Math.round(22 * d), Math.round(11 * d));
        btn.setFocusable(true);
        btn.setClickable(true);

        Runnable applyStyle = () -> {
            boolean f = btn.isFocused();
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setCornerRadius(12f * d);
            if (f) {
                bg.setColor(0xFFFFFFFF);
                btn.setTextColor(0xFF11131A);
            } else if (primary) {
                bg.setColor(0x38FFFFFF);
                bg.setStroke(Math.max(1, Math.round(1f * d)), 0x55FFFFFF);
                btn.setTextColor(0xFFFFFFFF);
            } else {
                bg.setColor(0x1FFFFFFF);
                bg.setStroke(Math.max(1, Math.round(1f * d)), 0x33FFFFFF);
                btn.setTextColor(0xDDFFFFFF);
            }
            btn.setBackground(bg);
            btn.animate().scaleX(f ? 1.05f : 1f).scaleY(f ? 1.05f : 1f).setDuration(120).start();
        };
        applyStyle.run();
        btn.setOnFocusChangeListener((v, hasFocus) -> applyStyle.run());
        btn.setOnClickListener(v -> {
            if (onClick != null) onClick.run();
        });
        return btn;
    }

    public static void downloadAndInstall(
            Activity activity,
            String apkUrl,
            String version,
            boolean autoSilent,
            Runnable onUiRefresh) {
        if (activity == null || downloading) return;
        downloading = true;
        if (onUiRefresh != null) MAIN.post(onUiRefresh);
        final Context appCtx = activity.getApplicationContext();
        final String cleanVer = cleanVersion(version);
        // Snapshot the checksum metadata of the release the user tapped Install on. A later
        // update check can overwrite these preferences while this download is still running;
        // verifying this APK against a NEWER release's sums would fail (or worse) — so the
        // values captured here travel with this download and are never re-read from prefs.
        final String sumsUrl = prefs(appCtx).getString(KEY_LATEST_SUMS_URL, "");
        final String apkAssetName = prefs(appCtx).getString(KEY_LATEST_APK_NAME, "");

        new Thread(() -> {
            HttpURLConnection conn = null;
            File updatesDir = getUpdatesFolder(appCtx);
            String targetName = "tvOS-Launcher-v" + (cleanVer.isEmpty() ? "latest" : cleanVer) + ".apk";
            File apkFile = new File(updatesDir, targetName);
            try {
                // Remove any other leftover APK files in tvOSLauncherUpdates that don't match targetName
                File[] existingFiles = updatesDir.listFiles();
                if (existingFiles != null) {
                    for (File f : existingFiles) {
                        if (f != null && f.isFile() && !targetName.equals(f.getName())) {
                            try { f.delete(); } catch (Throwable ignored) {}
                        }
                    }
                }

                // If the update APK for this version was already downloaded and is valid, reuse it without re-downloading!
                boolean alreadyDownloaded = isValidDownloadedApk(appCtx, apkFile, cleanVer);
                if (!alreadyDownloaded) {
                    if (apkFile.exists()) {
                        try { apkFile.delete(); } catch (Throwable ignored) {}
                    }
                    MAIN.post(() -> Toast.makeText(appCtx,
                            I18n.resourceString(appCtx, R.string.message_update_downloading, version),
                            Toast.LENGTH_SHORT).show());

                    File partFile = new File(updatesDir, targetName + ".part");
                    if (partFile.exists()) {
                        try { partFile.delete(); } catch (Throwable ignored) {}
                    }

                    if (apkUrl == null || apkUrl.isEmpty()) {
                        throw new Exception("No download URL known for this release");
                    }
                    conn = openHttpsConnection(apkUrl, 15000, 30000);
                    if (conn == null || conn.getResponseCode() != 200) {
                        throw new Exception("Download failed");
                    }
                    try (InputStream in = conn.getInputStream();
                         FileOutputStream fos = new FileOutputStream(partFile)) {
                        byte[] buf = new byte[32768];
                        int r;
                        while ((r = in.read(buf)) > 0) {
                            fos.write(buf, 0, r);
                        }
                        fos.flush();
                    }
                    if (!partFile.exists() || partFile.length() < 10_000) {
                        try { partFile.delete(); } catch (Throwable ignored) {}
                        throw new Exception("Downloaded APK invalid");
                    }
                    if (!partFile.renameTo(apkFile)) {
                        copyFile(partFile, apkFile);
                        try { partFile.delete(); } catch (Throwable ignored) {}
                    }
                }

                if (!apkFile.exists() || apkFile.length() < 10_000) {
                    throw new Exception("Downloaded APK invalid");
                }
                // Make readable for shell/system installer if needed
                try {
                    updatesDir.setExecutable(true, false);
                    updatesDir.setReadable(true, false);
                    apkFile.setReadable(true, false);
                } catch (Throwable ignored) {
                }

                // Mandatory integrity verification: the downloaded APK must match the SHA-256
                // published in the release's SHA256SUMS asset. No sums, no match, no install.
                String verifyError = verifyAgainstPublishedSums(apkFile, sumsUrl, apkAssetName);
                if (verifyError != null) {
                    downloading = false;
                    try { if (apkFile.exists()) apkFile.delete(); } catch (Throwable ignored) {
                    }
                    if (onUiRefresh != null) MAIN.post(onUiRefresh);
                    final String finalVerifyError = verifyError;
                    MAIN.post(() -> {
                        if (activity != null && !activity.isFinishing()) {
                            new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                    .setTitle(I18n.resourceString(activity, R.string.text_update_verification_failed))
                                    .setMessage(I18n.resourceString(activity,
                                            R.string.message_update_verification_failed, finalVerifyError))
                                    .setPositiveButton(I18n.resourceString(activity, R.string.text_ok), null)
                                    .show();
                        } else {
                            Toast.makeText(appCtx,
                                    I18n.resourceString(appCtx, R.string.text_update_verification_failed),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                    return;
                }

                // Verify package signature compatibility before attempting to install
                if (!isSignatureCompatible(appCtx, apkFile)) {
                    downloading = false;
                    try {
                        if (apkFile.exists()) apkFile.delete();
                    } catch (Throwable ignored) {
                    }
                    prefs(appCtx).edit().putString(KEY_INCOMPATIBLE_VER, version).apply();
                    if (onUiRefresh != null) MAIN.post(onUiRefresh);
                    MAIN.post(() -> {
                        if (activity != null && !activity.isFinishing()) {
                            new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                    .setTitle(I18n.resourceString(activity, R.string.text_update_signature_mismatch))
                                    .setMessage(I18n.resourceString(activity,
                                            R.string.message_update_signature_mismatch, version))
                                    .setPositiveButton(I18n.resourceString(activity, R.string.text_ok), null)
                                    .show();
                        } else {
                            Toast.makeText(appCtx,
                                    I18n.resourceString(appCtx, R.string.text_update_signature_mismatch_cannot_update),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                    return;
                }
                prefs(appCtx).edit().remove(KEY_INCOMPATIBLE_VER).apply();

                // 1. If Persistent ADB Mode or ADB WiFi Mode is selected (or classic ADB is paired & open), install automatically via LocalAdb
                int adbMode = LocalAdb.getAdbMode(appCtx);
                boolean adbPaired = LocalAdb.isPaired(appCtx);
                boolean useAdbInstall = false;
                if (adbMode == LocalAdb.ADB_MODE_PERSISTENT || adbMode == LocalAdb.ADB_MODE_WIFI) {
                    useAdbInstall = adbPaired || LocalAdb.isAdbSettingEnabled(appCtx);
                } else if (adbPaired) {
                    useAdbInstall = LocalAdb.isAdbPortCurrentlyOpen(appCtx);
                }

                LocalAdb.AdbInstallResult adbFailure = null;
                if (useAdbInstall) {
                    MAIN.post(() -> Toast.makeText(appCtx,
                            I18n.resourceString(appCtx, R.string.message_update_installing_adb, version),
                            Toast.LENGTH_LONG).show());
                    LocalAdb.AdbInstallResult adbRes = LocalAdb.installApkViaAdbDetailed(appCtx, apkFile);
                    if (adbRes.success) {
                        downloading = false;
                        if (onUiRefresh != null) MAIN.post(onUiRefresh);
                        return;
                    }
                    adbFailure = adbRes;
                }

                // 2. If ADB is disabled (Secure Mode) or ADB install failed, launch the manual install fallback flow
                downloading = false;
                if (onUiRefresh != null) MAIN.post(onUiRefresh);
                final LocalAdb.AdbInstallResult finalAdbFailure = adbFailure;
                final String displayVer = cleanVer.isEmpty() ? version : cleanVer;
                MAIN.post(() -> startManualInstallFallback(activity, apkFile, displayVer, finalAdbFailure));
            } catch (Throwable t) {
                downloading = false;
                if (onUiRefresh != null) MAIN.post(onUiRefresh);
                MAIN.post(() -> Toast.makeText(appCtx,
                        I18n.resourceString(appCtx, R.string.text_update_download_failed),
                        Toast.LENGTH_SHORT).show());
            } finally {
                if (conn != null) conn.disconnect();
            }
        }, "github-apk-download").start();
    }

    /**
     * Verifies the downloaded APK against the SHA-256 published in the release's SHA256SUMS asset.
     * Returns null when the hash matches, or a short machine-readable reason otherwise.
     * Fails closed: any problem fetching or parsing the sums means refusal.
     */
    private static String verifyAgainstPublishedSums(File apkFile, String sumsUrl, String apkAssetName) {
        try {
            if (sumsUrl == null || sumsUrl.isEmpty()) return "SHA256SUMS missing from the release";
            if (apkAssetName == null || apkAssetName.isEmpty()) return "APK asset name unknown";
            String sums = downloadSmallText(sumsUrl, 64 * 1024);
            if (sums == null) return "could not download SHA256SUMS";
            String expected = null;
            for (String line : sums.split("\r?\n")) {
                String t = line.trim();
                if (t.isEmpty() || t.startsWith("#")) continue;
                // sha256sum format: "<hex>  <name>" (text mode) or "<hex> *<name>" (binary mode)
                int sp = t.indexOf(' ');
                if (sp <= 0) continue;
                String hex = t.substring(0, sp).trim();
                String name = t.substring(sp).trim();
                if (name.startsWith("*")) name = name.substring(1);
                int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
                if (slash >= 0) name = name.substring(slash + 1);
                if (name.equals(apkAssetName) && hex.matches("[0-9a-fA-F]{64}")) {
                    expected = hex.toLowerCase(java.util.Locale.ROOT);
                    break;
                }
            }
            if (expected == null) return "no SHA256SUMS entry for " + apkAssetName;
            String actual = sha256Hex(apkFile);
            if (actual == null) return "could not hash the downloaded APK";
            if (!expected.equals(actual)) return "hash mismatch";
            return null;
        } catch (Throwable t) {
            return "verification error";
        }
    }

    /**
     * Opens an HTTPS connection and follows redirects manually. Automatic redirect following is
     * deliberately not used here: it can silently downgrade a release download from https:// to
     * http://, and this updater must fail closed instead.
     */
    private static HttpURLConnection openHttpsConnection(String urlStr, int connectTimeoutMs, int readTimeoutMs) throws Exception {
        return openHttpsConnection(urlStr, connectTimeoutMs, readTimeoutMs, null);
    }

    private static HttpURLConnection openHttpsConnection(String urlStr, int connectTimeoutMs, int readTimeoutMs, String accept) throws Exception {
        String currentUrl = urlStr;
        for (int redirects = 0; redirects < 6; redirects++) {
            URL url = new URL(currentUrl);
            if (!"https".equalsIgnoreCase(url.getProtocol())) {
                throw new Exception("Refusing non-HTTPS download URL");
            }
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestProperty("User-Agent", "tvOS-Launcher-Updater");
            if (accept != null && !accept.isEmpty()) {
                conn.setRequestProperty("Accept", accept);
            }
            int status = conn.getResponseCode();
            if (status == HttpURLConnection.HTTP_MOVED_TEMP
                    || status == HttpURLConnection.HTTP_MOVED_PERM
                    || status == HttpURLConnection.HTTP_SEE_OTHER
                    || status == 307 || status == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new Exception("Redirect without Location");
                }
                URL next = new URL(url, loc);
                if (!"https".equalsIgnoreCase(next.getProtocol())) {
                    throw new Exception("Refusing non-HTTPS redirect");
                }
                currentUrl = next.toExternalForm();
                continue;
            }
            return conn;
        }
        throw new Exception("Too many redirects");
    }

    private static String downloadSmallText(String urlStr, int maxBytes) {
        HttpURLConnection conn = null;
        try {
            conn = openHttpsConnection(urlStr, 10000, 15000);
            if (conn == null || conn.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int r;
                while ((r = br.read(buf)) > 0) {
                    sb.append(buf, 0, r);
                    if (sb.length() > maxBytes) return null;
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String sha256Hex(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[32768];
            int r;
            while ((r = in.read(buf)) > 0) {
                md.update(buf, 0, r);
            }
            byte[] digest = md.digest();
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static void copyFile(File src, File dst) throws Exception {
        try (FileInputStream fis = new FileInputStream(src);
             FileOutputStream fos = new FileOutputStream(dst)) {
            byte[] buf = new byte[32768];
            int r;
            while ((r = fis.read(buf)) > 0) {
                fos.write(buf, 0, r);
            }
            fos.flush();
        }
    }

    private static boolean canRequestPackageInstallsSafe(Context c) {
        if (c == null) return false;
        if (Build.VERSION.SDK_INT < 26) return true;
        try {
            return c.getPackageManager().canRequestPackageInstalls();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static String formatFriendlyApkPath(File apkFile) {
        if (apkFile == null) return "";
        String p = apkFile.getAbsolutePath();
        String extPrefix = "/storage/emulated/0/";
        if (p.startsWith(extPrefix)) {
            return p.substring(extPrefix.length());
        }
        return p;
    }

    private static String formatAdbFailureMessage(Context c, LocalAdb.AdbInstallResult fail) {
        if (fail == null) return "";
        if (LocalAdb.AdbInstallResult.CODE_PORT_CLOSED.equals(fail.code)) {
            return I18n.resourceString(c, R.string.update_adb_fail_port_closed);
        }
        if (LocalAdb.AdbInstallResult.CODE_AUTH_REQUIRED.equals(fail.code)) {
            return I18n.resourceString(c, R.string.update_adb_fail_auth_required);
        }
        if (LocalAdb.AdbInstallResult.CODE_WIFI_UNAVAILABLE.equals(fail.code)) {
            return I18n.resourceString(c, R.string.update_adb_fail_wifi_unavailable);
        }
        if (LocalAdb.AdbInstallResult.CODE_BLOCKED.equals(fail.code)) {
            return I18n.resourceString(c, R.string.update_adb_fail_blocked,
                    fail.detail.isEmpty() ? "INSTALL_FAILED_USER_RESTRICTED" : fail.detail);
        }
        return I18n.resourceString(c, R.string.update_adb_fail_generic,
                fail.detail.isEmpty() ? "ADB error" : fail.detail);
    }

    private static void startManualInstallFallback(
            Activity activity,
            File apkFile,
            String version,
            LocalAdb.AdbInstallResult adbFailure) {
        Activity host = activity;
        if (host == null || host.isFinishing() || host.isDestroyed()) {
            Activity fallbackAct = MainActivity.activeInstance;
            if (fallbackAct != null && !fallbackAct.isFinishing() && !fallbackAct.isDestroyed()) {
                host = fallbackAct;
            }
        }
        if (host == null || host.isFinishing() || apkFile == null || !apkFile.exists()) return;
        final Activity targetActivity = host;
        activeInstallerActivityRef = new java.lang.ref.WeakReference<>(targetActivity);
        activePendingApkFile = apkFile;
        sessionFallbackTriggered = false;

        boolean canInstall = canRequestPackageInstallsSafe(targetActivity);
        showManualInstallDialog(targetActivity, apkFile, version, adbFailure, canInstall);

        if (canInstall) {
            if (adbFailure != null) {
                Toast.makeText(targetActivity,
                        I18n.resourceString(targetActivity, R.string.text_adb_install_failed_opening_package_insta),
                        Toast.LENGTH_SHORT).show();
            }
            // Auto-launch the system installer on top of the fallback dialog so zero extra clicks are needed
            // when the TV's installer works normally, while keeping the dialog underneath if it cancels or fails.
            MAIN.postDelayed(() -> {
                if (!targetActivity.isFinishing() && apkFile.exists()) {
                    launchSystemInstallerIntent(targetActivity, apkFile, true);
                }
            }, 220L);
        }
    }

    private static void showManualInstallDialog(
            Activity activity,
            File apkFile,
            String version,
            LocalAdb.AdbInstallResult adbFailure,
            boolean initialCanInstall) {
        if (activity == null || activity.isFinishing()) return;
        try {
            if (activeManualDialogRef != null) {
                android.app.Dialog prev = activeManualDialogRef.get();
                if (prev != null && prev.isShowing()) {
                    prev.dismiss();
                }
            }
        } catch (Throwable ignored) {
        }

        android.app.Dialog dlg = new android.app.Dialog(activity);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        }

        float d = activity.getResources().getDisplayMetrics().density;
        android.widget.LinearLayout card = new android.widget.LinearLayout(activity);
        card.setOrientation(android.widget.LinearLayout.VERTICAL);
        int padH = Math.round(28 * d);
        int padV = Math.round(24 * d);
        card.setPaddingRelative(padH, padV, padH, padV);
        android.graphics.drawable.GradientDrawable cardBg = new android.graphics.drawable.GradientDrawable();
        cardBg.setColor(0xF2181A22);
        cardBg.setCornerRadius(22f * d);
        cardBg.setStroke(Math.max(1, Math.round(1.2f * d)), 0x38FFFFFF);
        card.setBackground(cardBg);

        android.widget.TextView titleTv = new android.widget.TextView(activity);
        titleTv.setText(adbFailure != null
                ? I18n.resourceString(activity, R.string.update_adb_failed_title, version)
                : I18n.resourceString(activity, R.string.update_manual_title, version));
        titleTv.setTextColor(0xFFFFFFFF);
        titleTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 20);
        titleTv.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD));
        card.addView(titleTv);

        android.widget.TextView msgTv = new android.widget.TextView(activity);
        msgTv.setTextColor(0xCCFFFFFF);
        msgTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14);
        msgTv.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL));
        msgTv.setLineSpacing(0f, 1.2f);
        android.widget.LinearLayout.LayoutParams msgLp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        msgLp.topMargin = Math.round(12 * d);
        msgLp.bottomMargin = Math.round(14 * d);
        card.addView(msgTv, msgLp);

        android.widget.TextView statusTv = new android.widget.TextView(activity);
        statusTv.setTextColor(0xFFFFD166);
        statusTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13);
        statusTv.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        statusTv.setLineSpacing(0f, 1.15f);
        statusTv.setVisibility(android.view.View.GONE);
        android.widget.LinearLayout.LayoutParams statusLp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLp.bottomMargin = Math.round(16 * d);
        card.addView(statusTv, statusLp);
        activeManualStatusTvRef = new java.lang.ref.WeakReference<>(statusTv);

        android.widget.LinearLayout btnRow = new android.widget.LinearLayout(activity);
        btnRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        btnRow.setGravity(android.view.Gravity.END);
        card.addView(btnRow, new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT));

        final String friendlyPath = formatFriendlyApkPath(apkFile);
        final boolean[] lastCanInstall = new boolean[]{initialCanInstall};

        final Runnable refreshContent = () -> {
            boolean canInst = canRequestPackageInstallsSafe(activity);
            StringBuilder body = new StringBuilder();
            if (adbFailure != null) {
                body.append(formatAdbFailureMessage(activity, adbFailure)).append("\n\n");
            }
            if (!canInst) {
                body.append(I18n.resourceString(activity, R.string.update_manual_perm_needed)).append("\n\n");
            }
            body.append(I18n.resourceString(activity, R.string.update_manual_saved_apk, friendlyPath))
                    .append("\n\n")
                    .append(I18n.resourceString(activity, R.string.update_manual_file_hint));
            msgTv.setText(body.toString());

            btnRow.removeAllViews();
            android.widget.TextView focusTarget;
            if (!canInst) {
                android.widget.TextView closeBtn = createDialogActionButton(
                        activity,
                        I18n.resourceString(activity, R.string.text_close),
                        false,
                        dlg::dismiss);
                android.widget.LinearLayout.LayoutParams cLp = new android.widget.LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
                cLp.setMarginEnd(Math.round(10 * d));
                btnRow.addView(closeBtn, cLp);

                android.widget.TextView tryBtn = createDialogActionButton(
                        activity,
                        I18n.resourceString(activity, R.string.update_manual_btn_install),
                        false,
                        () -> launchSystemInstallerIntent(activity, apkFile, true));
                android.widget.LinearLayout.LayoutParams tLp = new android.widget.LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
                tLp.setMarginEnd(Math.round(10 * d));
                btnRow.addView(tryBtn, tLp);

                android.widget.TextView allowBtn = createDialogActionButton(
                        activity,
                        I18n.resourceString(activity, R.string.update_manual_btn_allow_unknown),
                        true,
                        () -> openUnknownAppsSettings(activity));
                btnRow.addView(allowBtn);
                focusTarget = allowBtn;
            } else {
                android.widget.TextView closeBtn = createDialogActionButton(
                        activity,
                        I18n.resourceString(activity, R.string.text_close),
                        false,
                        dlg::dismiss);
                android.widget.LinearLayout.LayoutParams cLp = new android.widget.LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
                cLp.setMarginEnd(Math.round(10 * d));
                btnRow.addView(closeBtn, cLp);

                android.widget.TextView altBtn = createDialogActionButton(
                        activity,
                        I18n.resourceString(activity, R.string.update_manual_btn_alt_installer),
                        false,
                        () -> {
                            sessionFallbackTriggered = false;
                            launchPackageInstallerSessionAsync(activity, apkFile);
                        });
                android.widget.LinearLayout.LayoutParams aLp = new android.widget.LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
                aLp.setMarginEnd(Math.round(10 * d));
                btnRow.addView(altBtn, aLp);

                android.widget.TextView installBtn = createDialogActionButton(
                        activity,
                        I18n.resourceString(activity, R.string.update_manual_btn_install),
                        true,
                        () -> {
                            sessionFallbackTriggered = false;
                            launchSystemInstallerIntent(activity, apkFile, true);
                        });
                btnRow.addView(installBtn);
                focusTarget = installBtn;
            }
            focusTarget.post(focusTarget::requestFocus);
        };
        refreshContent.run();

        android.widget.FrameLayout wrapper = new android.widget.FrameLayout(activity);
        int screenW = activity.getResources().getDisplayMetrics().widthPixels;
        int cardW = Math.min(Math.round(640 * d), Math.max(Math.round(480 * d), screenW - Math.round(64 * d)));
        android.widget.FrameLayout.LayoutParams cardLp = new android.widget.FrameLayout.LayoutParams(
                cardW,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.gravity = android.view.Gravity.CENTER;
        wrapper.addView(card, cardLp);

        dlg.setContentView(wrapper);
        activeManualDialogRef = new java.lang.ref.WeakReference<>(dlg);
        dlg.setOnShowListener(di -> {
            try {
                android.view.View decor = dlg.getWindow() != null ? dlg.getWindow().getDecorView() : null;
                if (decor != null) {
                    decor.getViewTreeObserver().addOnWindowFocusChangeListener(hasFocus -> {
                        if (!hasFocus || activity.isFinishing() || !dlg.isShowing()) return;
                        boolean nowCanInstall = canRequestPackageInstallsSafe(activity);
                        if (!lastCanInstall[0] && nowCanInstall) {
                            lastCanInstall[0] = true;
                            refreshContent.run();
                            MAIN.postDelayed(() -> {
                                if (!activity.isFinishing() && apkFile.exists()) {
                                    launchSystemInstallerIntent(activity, apkFile, true);
                                }
                            }, 180L);
                        }
                    });
                }
            } catch (Throwable ignored) {
            }
        });
        dlg.show();
    }

    private static void updateManualDialogStatus(Context c, String errorDetail) {
        if (c == null || errorDetail == null || errorDetail.trim().isEmpty()) return;
        final String text = I18n.resourceString(c, R.string.update_manual_installer_failed, errorDetail.trim());
        MAIN.post(() -> {
            android.widget.TextView tv = activeManualStatusTvRef != null ? activeManualStatusTvRef.get() : null;
            android.app.Dialog dlg = activeManualDialogRef != null ? activeManualDialogRef.get() : null;
            if (tv != null && dlg != null && dlg.isShowing()) {
                tv.setText(text);
                tv.setVisibility(android.view.View.VISIBLE);
            } else {
                Toast.makeText(c.getApplicationContext(), text, Toast.LENGTH_LONG).show();
            }
        });
    }

    private static void openUnknownAppsSettings(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        Intent[] candidates = new Intent[]{
                Build.VERSION.SDK_INT >= 26
                        ? new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + activity.getPackageName()))
                        : null,
                Build.VERSION.SDK_INT >= 26
                        ? new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                        : null,
                new Intent(Settings.ACTION_SECURITY_SETTINGS),
                new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + activity.getPackageName()))
        };
        for (Intent intent : candidates) {
            if (intent == null) continue;
            try {
                activity.startActivity(intent);
                return;
            } catch (Throwable ignored) {
            }
        }
        Toast.makeText(activity,
                I18n.resourceString(activity, R.string.text_please_allow_install_unknown_apps_for_tv),
                Toast.LENGTH_LONG).show();
    }

    /**
     * Primary manual installer: launches the TV's system PackageInstallerActivity via a read-only
     * {@link UpdateFileProvider} content:// URI directly from the foreground Activity (never blocked
     * by Android 10–14 Background Activity Launch restrictions). Automatically falls back to
     * {@link #launchPackageInstallerSessionAsync(Activity, File)} if no Activity can handle the intent.
     */
    private static void launchSystemInstallerIntent(Activity activity, File apkFile, boolean fallbackToSessionOnError) {
        if (activity == null || activity.isFinishing() || apkFile == null || !apkFile.exists()) return;
        Uri contentUri = UpdateFileProvider.getUriForApk(apkFile);

        // 1. Standard ACTION_VIEW with content:// URI + APK MIME type
        try {
            Intent viewIntent = new Intent(Intent.ACTION_VIEW);
            viewIntent.setDataAndType(contentUri, UpdateFileProvider.APK_MIME);
            viewIntent.setClipData(android.content.ClipData.newRawUri(null, contentUri));
            viewIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(viewIntent);
            return;
        } catch (Throwable t) {
            android.util.Log.w("tvOSLauncher", "ACTION_VIEW APK installer failed, trying ACTION_INSTALL_PACKAGE", t);
        }

        // 2. ACTION_INSTALL_PACKAGE with content:// URI
        try {
            @SuppressWarnings("deprecation")
            Intent installIntent = new Intent(Intent.ACTION_INSTALL_PACKAGE);
            installIntent.setData(contentUri);
            installIntent.setClipData(android.content.ClipData.newRawUri(null, contentUri));
            installIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            installIntent.putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true);
            activity.startActivity(installIntent);
            return;
        } catch (Throwable t) {
            android.util.Log.w("tvOSLauncher", "ACTION_INSTALL_PACKAGE failed", t);
        }

        // 3. Android 6 (API 23) file:// fallback
        if (Build.VERSION.SDK_INT < 24) {
            try {
                Intent legacyIntent = new Intent(Intent.ACTION_VIEW);
                legacyIntent.setDataAndType(Uri.fromFile(apkFile), UpdateFileProvider.APK_MIME);
                activity.startActivity(legacyIntent);
                return;
            } catch (Throwable ignored) {
            }
        }

        if (fallbackToSessionOnError) {
            sessionFallbackTriggered = true;
            launchPackageInstallerSessionAsync(activity, apkFile);
        } else {
            updateManualDialogStatus(activity, I18n.resourceString(activity, R.string.text_could_not_start_installer));
        }
    }

    /**
     * Secondary / alternate manual installer: streams the APK into an Android {@link PackageInstaller.Session}
     * on a background thread (never blocking UI) and commits it to {@link InstallStatusReceiver}, which
     * launches the user confirmation prompt from the foreground Activity to bypass Android 10–14 BAL limits.
     */
    private static void launchPackageInstallerSessionAsync(Activity activity, File apkFile) {
        if (activity == null || activity.isFinishing() || apkFile == null || !apkFile.exists()) return;
        if (Build.VERSION.SDK_INT >= 26 && !canRequestPackageInstallsSafe(activity)) {
            openUnknownAppsSettings(activity);
            return;
        }
        activeInstallerActivityRef = new java.lang.ref.WeakReference<>(activity);
        activePendingApkFile = apkFile;
        final Context appCtx = activity.getApplicationContext();

        new Thread(() -> {
            PackageInstaller.Session session = null;
            int sessionId = -1;
            try {
                PackageInstaller pi = appCtx.getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams params =
                        new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                params.setAppPackageName(appCtx.getPackageName());
                if (Build.VERSION.SDK_INT >= 31) {
                    params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_UNSPECIFIED);
                }
                sessionId = pi.createSession(params);
                session = pi.openSession(sessionId);
                try (OutputStream out = session.openWrite("tvos-update.apk", 0, apkFile.length());
                     FileInputStream in = new FileInputStream(apkFile)) {
                    byte[] buf = new byte[32768];
                    int r;
                    while ((r = in.read(buf)) > 0) {
                        out.write(buf, 0, r);
                    }
                    session.fsync(out);
                }
                Intent callbackIntent = new Intent(appCtx, InstallStatusReceiver.class);
                callbackIntent.setAction(ACTION_INSTALL_STATUS);
                int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= 31) {
                    flags |= PendingIntent.FLAG_MUTABLE;
                }
                PendingIntent piCallback = PendingIntent.getBroadcast(appCtx, sessionId, callbackIntent, flags);
                session.commit(piCallback.getIntentSender());
            } catch (Throwable t) {
                android.util.Log.w("tvOSLauncher", "PackageInstaller session failed", t);
                if (session != null) {
                    try { session.abandon(); } catch (Throwable ignored) { }
                }
                String err = t.getMessage() != null && !t.getMessage().trim().isEmpty()
                        ? t.getMessage().trim() : t.getClass().getSimpleName();
                updateManualDialogStatus(appCtx, err);
                if (!sessionFallbackTriggered) {
                    sessionFallbackTriggered = true;
                    MAIN.post(() -> {
                        if (!activity.isFinishing() && apkFile.exists()) {
                            launchSystemInstallerIntent(activity, apkFile, false);
                        }
                    });
                }
            } finally {
                if (session != null) {
                    try { session.close(); } catch (Throwable ignored) { }
                }
            }
        }, "pkg-installer-session").start();
    }

    /**
     * Checks whether the downloaded APK has a signing certificate compatible with the installed app.
     * Android strictly forbids replacing an installed app with an APK signed with a different key
     * (INSTALL_FAILED_UPDATE_INCOMPATIBLE). The updater is stricter than Android on purpose:
     * the archive must also carry the owner's release certificate fingerprint, and every parsing
     * problem fails closed.
     */
    public static boolean isSignatureCompatible(Context c, File apk) {
        if (c == null || apk == null || !apk.exists()) return false;
        try {
            android.content.pm.PackageManager pm = c.getPackageManager();
            int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ? android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
                    : android.content.pm.PackageManager.GET_SIGNATURES;
            PackageInfo curPi = pm.getPackageInfo(c.getPackageName(), flags);
            PackageInfo arcPi = pm.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
            android.content.pm.Signature[] curSigs = extractSigners(curPi, false);
            android.content.pm.Signature[] arcSigs = extractSigners(arcPi, false);
            android.content.pm.Signature[] arcContentSigs = extractSigners(arcPi, true);
            if (curSigs == null || curSigs.length == 0 || arcSigs == null || arcSigs.length == 0) {
                return false;
            }
            if (!hasExpectedReleaseCertificate(arcContentSigs)) {
                return false;
            }
            for (android.content.pm.Signature cs : curSigs) {
                for (android.content.pm.Signature as : arcSigs) {
                    if (cs.equals(as)) return true;
                }
            }
        } catch (Throwable t) {
            return false;
        }
        return false;
    }

    private static android.content.pm.Signature[] extractSigners(PackageInfo pi, boolean apkContentsOnly) {
        if (pi == null) return null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && pi.signingInfo != null) {
            if (apkContentsOnly || pi.signingInfo.hasMultipleSigners()) {
                return pi.signingInfo.getApkContentsSigners();
            }
            return pi.signingInfo.getSigningCertificateHistory();
        }
        return pi.signatures;
    }

    private static boolean hasExpectedReleaseCertificate(android.content.pm.Signature[] signatures) {
        if (signatures == null || signatures.length == 0) return false;
        String expected = normalizeFingerprint(EXPECTED_RELEASE_CERT_SHA256);
        for (android.content.pm.Signature signature : signatures) {
            if (signature == null) continue;
            String actual = sha256Hex(signature.toByteArray());
            if (expected.equals(actual)) return true;
        }
        return false;
    }

    private static String normalizeFingerprint(String fingerprint) {
        return fingerprint == null ? "" : fingerprint.replace(":", "").replace(" ", "")
                .toLowerCase(java.util.Locale.ROOT);
    }

    private static String sha256Hex(byte[] data) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static String statusNameForCode(int status) {
        switch (status) {
            case PackageInstaller.STATUS_FAILURE_BLOCKED: return "INSTALL_FAILED_BLOCKED";
            case PackageInstaller.STATUS_FAILURE_CONFLICT: return "INSTALL_FAILED_CONFLICT";
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE: return "INSTALL_FAILED_INCOMPATIBLE";
            case PackageInstaller.STATUS_FAILURE_INVALID: return "INSTALL_FAILED_INVALID";
            case PackageInstaller.STATUS_FAILURE_STORAGE: return "INSTALL_FAILED_STORAGE";
            default: return "INSTALL_FAILED (" + status + ")";
        }
    }

    /**
     * Receives PackageInstaller status callbacks, launches user confirmation from the live foreground
     * Activity when possible (avoiding Android 10–14 BAL blocks), and automatically falls back to
     * {@link UpdateFileProvider} intent install on session failure.
     */
    public static final class InstallStatusReceiver extends BroadcastReceiver {
        @Override
        @SuppressWarnings("deprecation")
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) {
                try {
                    cleanupUpdatesFolderOnStartup(context);
                    PowerService.onBootOrPackageReplaced(context, false);
                    Intent launch = new Intent(context, MainActivity.class);
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    context.startActivity(launch);
                } catch (Throwable ignored) {
                }
                return;
            }
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1);
            Activity liveAct = activeInstallerActivityRef != null ? activeInstallerActivityRef.get() : null;
            if (liveAct != null && liveAct.isFinishing()) {
                liveAct = null;
            }
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                boolean started = false;
                if (confirm != null) {
                    // 1. Prefer starting from the live foreground Activity (bypasses Android 10-14 BAL limits)
                    if (liveAct != null) {
                        try {
                            liveAct.startActivity(confirm);
                            started = true;
                        } catch (Throwable ignored) {
                        }
                    }
                    // 2. Fallback to receiver context with NEW_TASK
                    if (!started) {
                        try {
                            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            context.startActivity(confirm);
                            started = true;
                        } catch (Throwable t) {
                            android.util.Log.w("tvOSLauncher", "Failed to launch PackageInstaller confirmation", t);
                        }
                    }
                }
                if (!started && liveAct != null && activePendingApkFile != null && activePendingApkFile.exists()
                        && !sessionFallbackTriggered) {
                    sessionFallbackTriggered = true;
                    final Activity act = liveAct;
                    final File apk = activePendingApkFile;
                    MAIN.post(() -> launchSystemInstallerIntent(act, apk, false));
                }
            } else if (status == PackageInstaller.STATUS_SUCCESS) {
                MAIN.post(() -> {
                    try {
                        android.app.Dialog dlg = activeManualDialogRef != null ? activeManualDialogRef.get() : null;
                        if (dlg != null && dlg.isShowing()) dlg.dismiss();
                    } catch (Throwable ignored) {
                    }
                    Toast.makeText(context.getApplicationContext(),
                            I18n.resourceString(context, R.string.text_update_installed),
                            Toast.LENGTH_SHORT).show();
                });
            } else if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
                // User pressed Cancel on the system install prompt; keep the fallback dialog ready underneath.
            } else if (status != -1) {
                String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                String detail = (msg != null && !msg.trim().isEmpty()) ? msg.trim() : statusNameForCode(status);
                android.util.Log.w("tvOSLauncher", "PackageInstaller session error (" + status + "): " + detail);
                updateManualDialogStatus(context, detail);
                if (!sessionFallbackTriggered && liveAct != null && activePendingApkFile != null && activePendingApkFile.exists()) {
                    sessionFallbackTriggered = true;
                    final Activity act = liveAct;
                    final File apk = activePendingApkFile;
                    MAIN.post(() -> launchSystemInstallerIntent(act, apk, false));
                }
            }
        }
    }
}
