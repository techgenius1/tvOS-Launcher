package com.techgenius.tvoslauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * System-wide Remote Button Mapper powered by {@link PowerService} (AccessibilityService).
 * Remaps any remote control button with independent actions for Single Tap (1x),
 * Double Tap (2x), and Triple Tap (3x) to open the Control Panel overlay, Recent Apps Switcher
 * overlay, or launch any installed app.
 */
public final class ButtonMapper {

    public static final String TARGET_CONTROL_PANEL = "control_panel";
    public static final String TARGET_RECENT_APPS = "recent_apps";
    public static final String TARGET_INPUTS_OVERLAY = "inputs_overlay";
    public static final String TARGET_SEARCH_OVERLAY = "search_overlay";
    public static final String TARGET_AMBIENT = "ambient";
    public static final String TARGET_LOCK_SCREEN = "lock_screen";
    public static final String TARGET_ALL_APPS = "all_apps";
    public static final String TARGET_STANDBY = "standby";
    public static final String TARGET_POWER_OFF = "power_off";
    public static final String TARGET_REBOOT = "reboot";
    public static final String TARGET_SHUTDOWN = "shutdown";
    public static final String TARGET_APP_PREFIX = "app:";
    public static final String TARGET_KEYCODE_PREFIX = "keycode:";
    public static final String TARGET_PICK_KEYCODE = "__pick_keycode__";

    private static volatile int injectedKeyCode = -1;
    private static volatile long injectedKeyTimeMs = 0L;

    public static final int[][] COMMON_SEND_KEYCODES = {
        {KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0},
        {KeyEvent.KEYCODE_MEDIA_PLAY, 0},
        {KeyEvent.KEYCODE_MEDIA_PAUSE, 0},
        {KeyEvent.KEYCODE_MEDIA_STOP, 0},
        {KeyEvent.KEYCODE_MEDIA_NEXT, 0},
        {KeyEvent.KEYCODE_MEDIA_PREVIOUS, 0},
        {KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0},
        {KeyEvent.KEYCODE_MEDIA_REWIND, 0},
        {KeyEvent.KEYCODE_VOLUME_MUTE, 0},
        {KeyEvent.KEYCODE_VOLUME_UP, 0},
        {KeyEvent.KEYCODE_VOLUME_DOWN, 0},
        {KeyEvent.KEYCODE_TV_INPUT, 0},
        {KeyEvent.KEYCODE_GUIDE, 0},
        {KeyEvent.KEYCODE_INFO, 0},
        {KeyEvent.KEYCODE_CAPTIONS, 0},
        {KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK, 0},
        {KeyEvent.KEYCODE_CHANNEL_UP, 0},
        {KeyEvent.KEYCODE_CHANNEL_DOWN, 0},
        {KeyEvent.KEYCODE_LAST_CHANNEL, 0},
        {KeyEvent.KEYCODE_MENU, 0},
        {KeyEvent.KEYCODE_SETTINGS, 0},
        {KeyEvent.KEYCODE_SEARCH, 0},
        {KeyEvent.KEYCODE_BACK, 0},
        {KeyEvent.KEYCODE_HOME, 0},
        {KeyEvent.KEYCODE_APP_SWITCH, 0},
        {KeyEvent.KEYCODE_NOTIFICATION, 0},
        {KeyEvent.KEYCODE_SLEEP, 0},
        {KeyEvent.KEYCODE_PROG_RED, 0},
        {KeyEvent.KEYCODE_PROG_GREEN, 0},
        {KeyEvent.KEYCODE_PROG_YELLOW, 0},
        {KeyEvent.KEYCODE_PROG_BLUE, 0}
    };

    public static String sendKeyCodeName(Context c, int code) {
        switch (code) {
            case KeyEvent.KEYCODE_VOLUME_MUTE: return I18n.resourceString(c, R.string.text_mute_unmute_164);
            case KeyEvent.KEYCODE_VOLUME_UP: return I18n.resourceString(c, R.string.text_volume_up_24);
            case KeyEvent.KEYCODE_VOLUME_DOWN: return I18n.resourceString(c, R.string.text_volume_down_25);
            case KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK: return I18n.resourceString(c, R.string.text_audio_track_222);
            case KeyEvent.KEYCODE_BACK: return I18n.resourceString(c, R.string.text_back_4);
            case KeyEvent.KEYCODE_HOME: return I18n.resourceString(c, R.string.text_home_3);
            case KeyEvent.KEYCODE_APP_SWITCH: return I18n.resourceString(c, R.string.text_app_switch_recents_187);
            case KeyEvent.KEYCODE_NOTIFICATION: return I18n.resourceString(c, R.string.text_notifications_83);
            case KeyEvent.KEYCODE_SLEEP: return I18n.resourceString(c, R.string.text_sleep_standby_223);
            default: return keyLabel(c, code) + " (" + code + ")";
        }
    }

    public static final int TAP_SINGLE = 1;
    public static final int TAP_DOUBLE = 2;
    public static final int TAP_TRIPLE = 3;

    /** Mode 1 (Default): Original standard volume hold repeat timing (320ms delay, no IR pulse-burst injection). */
    public static final int VOLUME_FIX_MODE_1 = 1;
    /** Mode 2 (HY320 / Projector): AudioService dump watcher (Android 9-14) + IR pulse-burst handling. */
    public static final int VOLUME_FIX_MODE_2 = 2;
    /** Mode 3 (Onn TV Box): Fast key-release polling & zero-overshoot stop on release (ADB & Secure Mode). */
    public static final int VOLUME_FIX_MODE_3 = 3;

    private static final long MULTI_TAP_WINDOW_MS = 300L;
    private static final String PREFS = "button_mapper";
    private static final String KEY_ORDER = "mapped_keys";
    private static final String KEY_VOLUME_HOLD_FIX = "volume_hold_fix";
    private static final String KEY_VOLUME_HOLD_FIX_MODE = "volume_hold_fix_mode";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final Map<Integer, Integer> pendingTapCounts = new HashMap<>();
    private static final Map<Integer, Runnable> pendingTapRunnables = new HashMap<>();

    public interface KeyCaptureListener {
        void onKeyCaptured(int keyCode);
    }

    public static volatile KeyCaptureListener captureListener;
    private static volatile java.lang.ref.WeakReference<AlertDialog> captureDialogRef;

    private ButtonMapper() { }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isVolumeHoldFixEnabled(Context c) {
        SharedPreferences sp = prefs(c);
        if (!sp.getBoolean("volume_hold_fix_default_on", false)) {
            sp.edit()
                    .putBoolean("volume_hold_fix_default_on", true)
                    .putBoolean(KEY_VOLUME_HOLD_FIX, true)
                    .apply();
        }
        return sp.getBoolean(KEY_VOLUME_HOLD_FIX, true);
    }

    public static void setVolumeHoldFixEnabled(Context c, boolean enabled) {
        prefs(c).edit().putBoolean(KEY_VOLUME_HOLD_FIX, enabled).apply();
        if (PowerService.instance != null) {
            PowerService.instance.syncVolumeHoldFix();
        }
    }

    public static int getVolumeHoldFixMode(Context c) {
        if (c == null) return VOLUME_FIX_MODE_1;
        int m = prefs(c).getInt(KEY_VOLUME_HOLD_FIX_MODE, VOLUME_FIX_MODE_1);
        if (m == VOLUME_FIX_MODE_2 || m == VOLUME_FIX_MODE_3) return m;
        return VOLUME_FIX_MODE_1;
    }

    public static void setVolumeHoldFixMode(Context c, int mode) {
        if (c == null) return;
        int valid = (mode == VOLUME_FIX_MODE_2 || mode == VOLUME_FIX_MODE_3) ? mode : VOLUME_FIX_MODE_1;
        prefs(c).edit().putInt(KEY_VOLUME_HOLD_FIX_MODE, valid).apply();
        if (PowerService.instance != null) {
            PowerService.instance.syncVolumeHoldFix();
        }
    }

    public static String getVolumeHoldFixModeLabel(Context c) {
        int m = getVolumeHoldFixMode(c);
        if (m == VOLUME_FIX_MODE_2) {
            return I18n.resourceString(c, R.string.text_mode_2_hy320_projector);
        }
        if (m == VOLUME_FIX_MODE_3) {
            return I18n.resourceString(c, R.string.bm_vol_fix_mode_3);
        }
        return I18n.resourceString(c, R.string.text_mode_1_standard_default);
    }

    public static int extractKeyCode(int keyId) {
        return keyId > 0 ? (keyId & 0xFFFF) : keyId;
    }

    public static int extractScanCode(int keyId) {
        return keyId > 0 ? ((keyId >>> 16) & 0xFFFF) : 0;
    }

    public static int makeKeyId(int keyCode, int scanCode) {
        if (keyCode <= 0) return keyCode;
        if (scanCode > 0 && scanCode <= 0x7FFF) {
            return ((scanCode & 0x7FFF) << 16) | (keyCode & 0xFFFF);
        }
        return keyCode & 0xFFFF;
    }

    public static boolean isKeyCustomMapped(Context c, int keyCode) {
        if (hasAnyMapping(c, keyCode)) return true;
        int rawCode = extractKeyCode(keyCode);
        for (int mapped : getMappedKeys(c)) {
            if (extractKeyCode(mapped) == rawCode) return true;
        }
        return false;
    }

    private static final String KEY_HOME_FIX = "home_button_fix";

    /**
     * Home button fix (off by default): when on, tvOS Launcher's accessibility service catches the
     * remote's HOME key and opens tvOS Launcher, for TVs whose firmware keeps sending HOME to the
     * stock launcher even after another home app was chosen.
     */
    public static boolean isHomeFixEnabled(Context c) {
        return c != null && prefs(c).getBoolean(KEY_HOME_FIX, true);
    }

    public static void setHomeFixEnabled(Context c, boolean enabled) {
        if (c == null) return;
        prefs(c).edit().putBoolean(KEY_HOME_FIX, enabled).apply();
    }

    /** Opens tvOS Launcher's Home screen from anywhere (used by the Home button fix). */
    public static void launchHome(Context c) {
        if (c == null) return;
        try {
            ControlPanelOverlay.dismiss();
            RecentAppsOverlay.dismiss();
            SearchOverlayActivity.dismissActive();
        } catch (Throwable ignored) { }
        try {
            Intent home = new Intent(c, MainActivity.class)
                    .setAction(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            c.startActivity(home);
        } catch (Throwable ignored) { }
    }

    public static boolean isServiceEnabled(Context c) {
        if (PowerService.instance != null) return true;
        try {
            String enabled = Settings.Secure.getString(
                    c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled != null) {
                String comp1 = c.getPackageName() + "/" + PowerService.class.getName();
                String comp2 = c.getPackageName() + "/.PowerService";
                return enabled.contains(comp1) || enabled.contains(comp2);
            }
        } catch (Exception ignored) { }
        return false;
    }

    public static boolean isCapturableKey(int keyId) {
        int keyCode = extractKeyCode(keyId);
        switch (keyCode) {
            case KeyEvent.KEYCODE_UNKNOWN:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
            case KeyEvent.KEYCODE_HOME:
            case KeyEvent.KEYCODE_POWER:
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
                return false;
            default:
                return keyCode > 0;
        }
    }

    /** Returns ordered list of all keyCodes that have at least one tap action (1x, 2x, or 3x) mapped. */
    public static List<Integer> getMappedKeys(Context c) {
        SharedPreferences sp = prefs(c);
        Set<Integer> keys = new LinkedHashSet<>();
        String order = sp.getString(KEY_ORDER, "");
        if (!order.isEmpty()) {
            for (String part : order.split(",")) {
                try {
                    int code = Integer.parseInt(part.trim());
                    if (hasAnyMapping(c, code)) {
                        keys.add(code);
                    }
                } catch (NumberFormatException ignored) { }
            }
        }
        for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
            String k = e.getKey();
            if (k.startsWith("key_") && e.getValue() instanceof String) {
                String val = (String) e.getValue();
                if (val == null || val.isEmpty()) continue;
                String sub = k.substring(4);
                int us = sub.indexOf('_');
                if (us > 0) sub = sub.substring(0, us);
                try {
                    int code = Integer.parseInt(sub);
                    if (hasAnyMapping(c, code)) {
                        keys.add(code);
                    }
                } catch (NumberFormatException ignored) { }
            }
        }
        return new ArrayList<>(keys);
    }

    /** Backward-compatible map of keyCode -> summary or primary target. */
    public static Map<Integer, String> getMappings(Context c) {
        Map<Integer, String> out = new LinkedHashMap<>();
        for (int code : getMappedKeys(c)) {
            out.put(code, keySummaryLabel(c, code));
        }
        return out;
    }

    public static boolean hasAnyMapping(Context c, int keyCode) {
        return !getTarget(c, keyCode, TAP_SINGLE).isEmpty()
                || !getTarget(c, keyCode, TAP_DOUBLE).isEmpty()
                || !getTarget(c, keyCode, TAP_TRIPLE).isEmpty();
    }

    public static String getTarget(Context c, int keyCode) {
        return getTarget(c, keyCode, TAP_SINGLE);
    }

    public static String getTarget(Context c, int keyCode, int tapCount) {
        SharedPreferences sp = prefs(c);
        if (tapCount == TAP_SINGLE) {
            String t1 = sp.getString("key_" + keyCode + "_1", null);
            if (t1 != null) return t1;
            String legacy = sp.getString("key_" + keyCode, "");
            return legacy != null ? legacy : "";
        }
        String t = sp.getString("key_" + keyCode + "_" + tapCount, "");
        return t != null ? t : "";
    }

    public static void setMapping(Context c, int keyCode, String target) {
        setTarget(c, keyCode, TAP_SINGLE, target);
    }

    public static void setTarget(Context c, int keyCode, int tapCount, String target) {
        List<Integer> order = getMappedKeys(c);
        SharedPreferences sp = prefs(c);
        SharedPreferences.Editor ed = sp.edit();
        String cleanTarget = target == null ? "" : target.trim();
        if (cleanTarget.isEmpty()) {
            ed.remove("key_" + keyCode + "_" + tapCount);
            if (tapCount == TAP_SINGLE) ed.remove("key_" + keyCode);
        } else {
            ed.putString("key_" + keyCode + "_" + tapCount, cleanTarget);
            if (tapCount == TAP_SINGLE) ed.putString("key_" + keyCode, cleanTarget);
            if (!order.contains(keyCode)) order.add(keyCode);
        }
        ed.apply();

        // Clean up order list if all taps for this key were cleared
        if (!hasAnyMapping(c, keyCode)) {
            order.remove(Integer.valueOf(keyCode));
        }
        saveOrder(c, order);
    }

    public static void removeMapping(Context c, int keyCode) {
        List<Integer> order = getMappedKeys(c);
        order.remove(Integer.valueOf(keyCode));
        SharedPreferences.Editor ed = prefs(c).edit();
        ed.remove("key_" + keyCode);
        ed.remove("key_" + keyCode + "_1");
        ed.remove("key_" + keyCode + "_2");
        ed.remove("key_" + keyCode + "_3");
        ed.apply();
        saveOrder(c, order);
    }

    public static void clearAll(Context c) {
        boolean volFix = isVolumeHoldFixEnabled(c);
        boolean homeFix = isHomeFixEnabled(c);
        prefs(c).edit().clear()
                .putBoolean(KEY_VOLUME_HOLD_FIX, volFix)
                .putBoolean("volume_hold_fix_default_on", true)
                .putBoolean(KEY_HOME_FIX, homeFix)
                .apply();
        cancelPendingTaps();
    }

    /** Drops any half-finished multi-tap detection so no key can stay swallowed. */
    public static void cancelPendingTaps() {
        try {
            for (Runnable r : pendingTapRunnables.values()) MAIN.removeCallbacks(r);
        } catch (Throwable ignored) { }
        pendingTapRunnables.clear();
        pendingTapCounts.clear();
    }

    private static void saveOrder(Context c, List<Integer> order) {
        StringBuilder sb = new StringBuilder();
        for (int code : order) {
            if (sb.length() > 0) sb.append(',');
            sb.append(code);
        }
        prefs(c).edit().putString(KEY_ORDER, sb.toString()).apply();
    }

    public static String tapTypeLabel(Context c, int tapCount) {
        switch (tapCount) {
            case TAP_SINGLE: return I18n.resourceString(c, R.string.text_single_tap_1x);
            case TAP_DOUBLE: return I18n.resourceString(c, R.string.text_double_tap_2x);
            case TAP_TRIPLE: return I18n.resourceString(c, R.string.text_triple_tap_3x);
            default: return tapCount + "x";
        }
    }

    /** Human-readable summary of all configured tap actions on a key (e.g. "1x: Control Panel · 2x: Recent Apps"). */
    public static String keySummaryLabel(Context c, int keyCode) {
        String t1 = getTarget(c, keyCode, TAP_SINGLE);
        String t2 = getTarget(c, keyCode, TAP_DOUBLE);
        String t3 = getTarget(c, keyCode, TAP_TRIPLE);
        List<String> parts = new ArrayList<>();
        if (!t1.isEmpty()) parts.add("1x: " + targetLabel(c, t1));
        if (!t2.isEmpty()) parts.add("2x: " + targetLabel(c, t2));
        if (!t3.isEmpty()) parts.add("3x: " + targetLabel(c, t3));
        if (parts.isEmpty()) return I18n.resourceString(c, R.string.text_none);
        if (parts.size() == 1 && !t1.isEmpty() && t2.isEmpty() && t3.isEmpty()) {
            return "1x: " + targetLabel(c, t1);
        }
        return TextUtils.join("  ·  ", parts);
    }

    static String removedMappingMessage(Context c, String keyName) {
        String label = String.valueOf(keyName);
        if (label.isEmpty()) return I18n.resourceString(c, R.string.button_remap_removed_empty);
        return I18n.resourceString(c, R.string.button_remap_removed, label);
    }

    public static String keyLabel(Context c, int keyId) {
        int keyCode = extractKeyCode(keyId);
        int scanCode = extractScanCode(keyId);
        // Philips TV remote special buttons sharing keyCode 602 with distinct scanCodes
        if (keyCode == 602) {
            if (scanCode == 757) {
                return I18n.resourceString(c, R.string.text_sources_input_602_scan_757);
            }
            if (scanCode == 641) {
                return I18n.resourceString(c, R.string.text_settings_602_scan_641);
            }
        }
        String base;
        switch (keyCode) {
            case KeyEvent.KEYCODE_PROG_RED: base = I18n.resourceString(c, R.string.text_red_button); break;
            case KeyEvent.KEYCODE_PROG_GREEN: base = I18n.resourceString(c, R.string.text_green_button); break;
            case KeyEvent.KEYCODE_PROG_YELLOW: base = I18n.resourceString(c, R.string.text_yellow_button); break;
            case KeyEvent.KEYCODE_PROG_BLUE: base = I18n.resourceString(c, R.string.text_blue_button); break;
            case KeyEvent.KEYCODE_MENU: base = I18n.resourceString(c, R.string.text_menu_button); break;
            case KeyEvent.KEYCODE_GUIDE: base = I18n.resourceString(c, R.string.text_guide_button); break;
            case KeyEvent.KEYCODE_INFO: base = I18n.resourceString(c, R.string.text_info_button); break;
            case KeyEvent.KEYCODE_CAPTIONS: base = I18n.resourceString(c, R.string.text_subtitles_cc); break;
            case KeyEvent.KEYCODE_TV_INPUT: base = I18n.resourceString(c, R.string.text_tv_input_source); break;
            case KeyEvent.KEYCODE_CHANNEL_UP: base = I18n.resourceString(c, R.string.text_channel_up); break;
            case KeyEvent.KEYCODE_CHANNEL_DOWN: base = I18n.resourceString(c, R.string.text_channel_down); break;
            case KeyEvent.KEYCODE_BOOKMARK: base = I18n.resourceString(c, R.string.text_bookmark_favorite); break;
            case KeyEvent.KEYCODE_DVR: base = "DVR"; break;
            case KeyEvent.KEYCODE_LAST_CHANNEL: base = I18n.resourceString(c, R.string.text_last_channel); break;
            case KeyEvent.KEYCODE_SETTINGS: base = I18n.resourceString(c, R.string.text_settings_button); break;
            case KeyEvent.KEYCODE_SEARCH: base = I18n.resourceString(c, R.string.text_search_button); break;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: base = I18n.resourceString(c, R.string.text_play_pause); break;
            case KeyEvent.KEYCODE_MEDIA_PLAY: base = I18n.resourceString(c, R.string.text_play); break;
            case KeyEvent.KEYCODE_MEDIA_PAUSE: base = I18n.resourceString(c, R.string.text_pause); break;
            case KeyEvent.KEYCODE_MEDIA_STOP: base = I18n.resourceString(c, R.string.text_stop); break;
            case KeyEvent.KEYCODE_MEDIA_REWIND: base = I18n.resourceString(c, R.string.text_rewind); break;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: base = I18n.resourceString(c, R.string.text_fast_forward); break;
            case KeyEvent.KEYCODE_MEDIA_NEXT: base = I18n.resourceString(c, R.string.text_next_track); break;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: base = I18n.resourceString(c, R.string.text_previous_track); break;
            case KeyEvent.KEYCODE_MEDIA_RECORD: base = I18n.resourceString(c, R.string.text_record_button); break;
            default: {
                String raw = KeyEvent.keyCodeToString(keyCode);
                if (raw != null && raw.startsWith("KEYCODE_")) {
                    raw = raw.substring(8).replace('_', ' ');
                }
                if (scanCode > 0) {
                    return raw + " (#" + keyCode + " · Scan " + scanCode + ")";
                }
                return raw + " (#" + keyCode + ")";
            }
        }
        if (scanCode > 0 && c != null) {
            for (int mapped : getMappedKeys(c)) {
                if (mapped != keyId && extractKeyCode(mapped) == keyCode) {
                    return base + " (Scan " + scanCode + ")";
                }
            }
        }
        return base;
    }

    public static String targetLabel(Context c, String target) {
        if (target == null || target.isEmpty()) return I18n.resourceString(c, R.string.text_none);
        if (TARGET_CONTROL_PANEL.equals(target)) {
            return I18n.resourceString(c, R.string.text_control_panel);
        }
        if (TARGET_RECENT_APPS.equals(target)) {
            return I18n.resourceString(c, R.string.text_recent_apps_switcher);
        }
        if (TARGET_INPUTS_OVERLAY.equals(target)) {
            return I18n.resourceString(c, R.string.text_bm_inputs_overlay);
        }
        if (TARGET_SEARCH_OVERLAY.equals(target)) {
            return I18n.resourceString(c, R.string.bm_search_overlay);
        }
        if (TARGET_AMBIENT.equals(target) || TARGET_STANDBY.equals(target)) {
            return I18n.resourceString(c, R.string.text_ambient_mode_standby);
        }
        if (TARGET_LOCK_SCREEN.equals(target)) {
            return I18n.resourceString(c, R.string.text_lock_screen);
        }
        if (TARGET_ALL_APPS.equals(target)) {
            return I18n.resourceString(c, R.string.bm_open_all_apps);
        }
        if (TARGET_POWER_OFF.equals(target)) {
            return I18n.resourceString(c, R.string.text_power_off_screen_off);
        }
        if (TARGET_REBOOT.equals(target)) {
            return I18n.resourceString(c, R.string.bm_reboot_device);
        }
        if (TARGET_SHUTDOWN.equals(target)) {
            return I18n.resourceString(c, R.string.bm_power_off_shutdown);
        }
        if (target.startsWith(TARGET_KEYCODE_PREFIX)) {
            try {
                int kc = Integer.parseInt(target.substring(TARGET_KEYCODE_PREFIX.length()).trim());
                return I18n.resourceString(c, R.string.text_key) + sendKeyCodeName(c, kc);
            } catch (Exception ignored) {
                return target;
            }
        }
        if (target.startsWith(TARGET_APP_PREFIX)) {
            String pkg = target.substring(TARGET_APP_PREFIX.length());
            try {
                PackageManager pm = c.getPackageManager();
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                return pm.getApplicationLabel(ai).toString();
            } catch (Exception e) {
                return pkg;
            }
        }
        return target;
    }

    /**
     * Intercepts key events from {@link PowerService#onKeyEvent(KeyEvent)} or {@link MainActivity#dispatchKeyEvent(KeyEvent)}.
     * Supports Single Tap (1x), Double Tap (2x), and Triple Tap (3x) detection per key.
     * Returns true if the key event was consumed.
     */
    public static boolean handleKeyEvent(Context c, KeyEvent ev) {
        // Never let a bug in remapping lock the remote: any failure lets the key through untouched.
        try {
            return handleKeyEventInner(c, ev);
        } catch (Throwable t) {
            cancelPendingTaps();
            return false;
        }
    }

    private static boolean handleKeyEventInner(Context c, KeyEvent ev) {
        if (ev == null || c == null) return false;
        final int code = ev.getKeyCode();
        final int action = ev.getAction();

        // Do not intercept key events synthesized by our own "Send Key Code" action
        if (code == injectedKeyCode && (android.os.SystemClock.uptimeMillis() - injectedKeyTimeMs) < 600L) {
            return false;
        }

        // While StandBy / Ambient Mode or Screen Off Blackout is active:
        // ignore trailing events within 600ms of entry, and after 600ms let any key press wake/exit cleanly.
        if (MainActivity.activeInstance != null
                && MainActivity.activeInstance.resumed
                && MainActivity.activeInstance.ambientShowcase) {
            long elapsed = android.os.SystemClock.uptimeMillis() - MainActivity.activeInstance.ambientEnterTime;
            if (elapsed <= 600L) {
                return true;
            }
            return false;
        }
        if (ControlPanelOverlay.isScreenOffShowing()) {
            long elapsed = android.os.SystemClock.uptimeMillis() - ControlPanelOverlay.getScreenOffEnterTime();
            if (elapsed <= 600L) {
                return true;
            }
            return false;
        }

        // Never intercept standard gamepad controller buttons (A/B/X/Y/L1/R1/L2/R2/Start/Select/Thumb/Mode).
        // Do NOT filter by SOURCE_GAMEPAD/SOURCE_JOYSTICK because many Bluetooth TV remotes advertise those flags.
        if (code >= KeyEvent.KEYCODE_BUTTON_A && code <= KeyEvent.KEYCODE_BUTTON_MODE) {
            return false;
        }
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
                return false;
        }

        // Home button fix (off by default): intercept KEYCODE_HOME via Accessibility to launch tvOS Launcher
        if (code == KeyEvent.KEYCODE_HOME) {
            if (isHomeFixEnabled(c)) {
                if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
                    final Context appCtx = c.getApplicationContext();
                    MAIN.post(() -> launchHome(appCtx));
                }
                return true;
            }
            return false;
        }

        final int scanCode = ev.getScanCode();
        final int compositeKeyId = makeKeyId(code, scanCode);

        KeyCaptureListener cap = captureListener;
        if (cap != null) {
            AlertDialog activeDlg = captureDialogRef != null ? captureDialogRef.get() : null;
            if (activeDlg == null || !activeDlg.isShowing()) {
                captureListener = null;
                captureDialogRef = null;
            } else {
                if (isCapturableKey(code)) {
                    if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
                        MAIN.post(() -> cap.onKeyCaptured(compositeKeyId));
                    }
                    return true;
                }
                return false;
            }
        }

        // Resolve scanCode+keyCode mapping first; fall back to keyCode-only mapping for legacy saved mappings
        final int activeKeyId = hasAnyMapping(c, compositeKeyId) ? compositeKeyId : code;
        String t1 = getTarget(c, activeKeyId, TAP_SINGLE);
        String t2 = getTarget(c, activeKeyId, TAP_DOUBLE);
        String t3 = getTarget(c, activeKeyId, TAP_TRIPLE);
        if (t1.isEmpty() && t2.isEmpty() && t3.isEmpty()) {
            return false;
        }

        if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
            final Context appCtx = c.getApplicationContext();
            int maxTap = !t3.isEmpty() ? TAP_TRIPLE : (!t2.isEmpty() ? TAP_DOUBLE : TAP_SINGLE);

            Runnable existing = pendingTapRunnables.remove(activeKeyId);
            if (existing != null) {
                MAIN.removeCallbacks(existing);
            }

            int prevCount = pendingTapCounts.containsKey(activeKeyId) ? pendingTapCounts.get(activeKeyId) : 0;
            final int newCount = prevCount + 1;

            if (newCount >= maxTap) {
                pendingTapCounts.remove(activeKeyId);
                final String targetToRun = getTargetForTapOrFallback(c, activeKeyId, newCount);
                if (!targetToRun.isEmpty()) {
                    MAIN.post(() -> executeTarget(appCtx, targetToRun));
                }
            } else {
                pendingTapCounts.put(activeKeyId, newCount);
                Runnable dispatch = () -> {
                    pendingTapRunnables.remove(activeKeyId);
                    Integer finalCountObj = pendingTapCounts.remove(activeKeyId);
                    int finalCount = finalCountObj != null ? finalCountObj : newCount;
                    String targetToRun = getTargetForTapOrFallback(appCtx, activeKeyId, finalCount);
                    if (!targetToRun.isEmpty()) {
                        executeTarget(appCtx, targetToRun);
                    }
                };
                pendingTapRunnables.put(activeKeyId, dispatch);
                MAIN.postDelayed(dispatch, MULTI_TAP_WINDOW_MS);
            }
        }
        return true;
    }

    private static String getTargetForTapOrFallback(Context c, int keyCode, int tapCount) {
        String exact = getTarget(c, keyCode, tapCount);
        if (!exact.isEmpty()) return exact;
        if (tapCount == TAP_TRIPLE) {
            String t2 = getTarget(c, keyCode, TAP_DOUBLE);
            if (!t2.isEmpty()) return t2;
        }
        return getTarget(c, keyCode, TAP_SINGLE);
    }

    public static void executeTarget(Context c, String target) {
        if (target == null || target.isEmpty()) return;
        if (TARGET_CONTROL_PANEL.equals(target)) {
            RecentAppsOverlay.dismiss();
            AllAppsOverlay.dismiss();
            ControlPanelOverlay.toggle(c);
            return;
        }
        if (TARGET_RECENT_APPS.equals(target)) {
            ControlPanelOverlay.dismiss();
            AllAppsOverlay.dismiss();
            RecentAppsOverlay.toggle(c);
            return;
        }
        if (TARGET_INPUTS_OVERLAY.equals(target)) {
            RecentAppsOverlay.dismiss();
            AllAppsOverlay.dismiss();
            SearchOverlayActivity.dismissActive();
            ControlPanelOverlay.toggleInputsOverlay(c);
            return;
        }
        if (TARGET_SEARCH_OVERLAY.equals(target)) {
            AllAppsOverlay.dismiss();
            ControlPanelOverlay.toggleSearchOverlay(c);
            return;
        }
        if (TARGET_AMBIENT.equals(target) || TARGET_STANDBY.equals(target)) {
            ControlPanelOverlay.dismiss();
            RecentAppsOverlay.dismiss();
            AllAppsOverlay.dismiss();
            SearchOverlayActivity.dismissActive();
            ControlPanelOverlay.startAmbientMode(c);
            return;
        }
        if (TARGET_LOCK_SCREEN.equals(target)) {
            ControlPanelOverlay.dismiss();
            RecentAppsOverlay.dismiss();
            AllAppsOverlay.dismiss();
            SearchOverlayActivity.dismissActive();
            MainActivity.triggerLockScreen(c);
            return;
        }
        if (TARGET_ALL_APPS.equals(target)) {
            AllAppsOverlay.toggle(c);
            return;
        }
        if (TARGET_POWER_OFF.equals(target)) {
            ControlPanelOverlay.dismiss();
            RecentAppsOverlay.dismiss();
            AllAppsOverlay.dismiss();
            SearchOverlayActivity.dismissActive();
            SleepReceiver.sleepNow(c);
            return;
        }
        if (TARGET_REBOOT.equals(target)) {
            ControlPanelOverlay.rebootDevice(c);
            return;
        }
        if (TARGET_SHUTDOWN.equals(target)) {
            ControlPanelOverlay.powerOffDevice(c);
            return;
        }
        if (target.startsWith(TARGET_KEYCODE_PREFIX)) {
            try {
                int kc = Integer.parseInt(target.substring(TARGET_KEYCODE_PREFIX.length()).trim());
                sendKeyCode(c, kc);
            } catch (Exception ignored) { }
            return;
        }
        if (target.startsWith(TARGET_APP_PREFIX)) {
            ControlPanelOverlay.dismiss();
            RecentAppsOverlay.dismiss();
            AllAppsOverlay.dismiss();
            SearchOverlayActivity.dismissActive();
            final String pkg = target.substring(TARGET_APP_PREFIX.length());
            final PackageManager pm = c.getPackageManager();
            String label = pkg;
            try {
                label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
            } catch (Throwable ignored) { }
            PinLock.guardAppLaunch(c, pkg, label, () -> {
                RecentAppsOverlay.recordAppUsed(c, pkg);
                Intent launch = pm.getLeanbackLaunchIntentForPackage(pkg);
                if (launch == null) launch = pm.getLaunchIntentForPackage(pkg);
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                    try {
                        c.startActivity(launch);
                    } catch (Exception ignored) { }
                }
            });
        }
    }

    // ---------------------------------------------------------------- Shared UI Dialogs (Settings & Setup Assistant)

    private static AlertDialog.Builder themedDialog(Activity a, String title) {
        return new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title);
    }

    /** Shows the "Press any button on your remote" capture dialog, then opens the 1x/2x/3x tap editor. */
    public static void showCaptureAndConfigureDialog(Activity a, Runnable onChanged) {
        final AlertDialog[] dlgRef = new AlertDialog[1];
        captureListener = keyCode -> a.runOnUiThread(() -> {
            captureListener = null;
            if (dlgRef[0] != null && dlgRef[0].isShowing()) {
                try {
                    dlgRef[0].dismiss();
                } catch (Exception ignored) { }
            }
            if (a instanceof SettingsActivity) {
                ((SettingsActivity) a).openButtonKeySubMenu(keyCode);
            } else {
                showConfigureKeyDialog(a, keyCode, onChanged);
            }
        });

        AlertDialog dlg = themedDialog(a, I18n.resourceString(a, R.string.text_add_new_button_to_remap_e322f7))
                .setMessage(I18n.resourceString(a, R.string.text_press_the_button_on_your_remote_that_you))
                .setNegativeButton(I18n.resourceString(a, R.string.text_cancel), (d, w) -> captureListener = null)
                .setOnCancelListener(d -> captureListener = null)
                .setOnDismissListener(d -> {
                    captureListener = null;
                    captureDialogRef = null;
                })
                .create();
        dlgRef[0] = dlg;
        captureDialogRef = new java.lang.ref.WeakReference<>(dlg);
        dlg.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    captureListener = null;
                    d.dismiss();
                }
                return true;
            }
            if (isCapturableKey(keyCode)) {
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    int capturedKeyId = makeKeyId(keyCode, event.getScanCode());
                    captureListener = null;
                    d.dismiss();
                    if (a instanceof SettingsActivity) {
                        ((SettingsActivity) a).openButtonKeySubMenu(capturedKeyId);
                    } else {
                        showConfigureKeyDialog(a, capturedKeyId, onChanged);
                    }
                }
                return true;
            }
            return false;
        });
        dlg.show();
    }

    /** Shows the Single Tap (1x) / Double Tap (2x) / Triple Tap (3x) action configuration dialog for a key. */
    public static void showConfigureKeyDialog(Activity a, int keyCode, Runnable onChanged) {
        String keyName = keyLabel(a, keyCode);
        String t1 = getTarget(a, keyCode, TAP_SINGLE);
        String t2 = getTarget(a, keyCode, TAP_DOUBLE);
        String t3 = getTarget(a, keyCode, TAP_TRIPLE);
        boolean hasAny = !t1.isEmpty() || !t2.isEmpty() || !t3.isEmpty();

        List<String> items = new ArrayList<>();
        items.add(tapTypeLabel(a, TAP_SINGLE) + ":  " + targetLabel(a, t1));
        items.add(tapTypeLabel(a, TAP_DOUBLE) + ":  " + targetLabel(a, t2));
        items.add(tapTypeLabel(a, TAP_TRIPLE) + ":  " + targetLabel(a, t3));
        items.add("✓  " + I18n.resourceString(a, R.string.text_done));
        if (hasAny) {
            items.add("🗑  " + I18n.resourceString(a, R.string.text_remove_button_remap));
        }

        themedDialog(a, keyName)
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    if (which == 0) {
                        showTargetPickerForKeyTap(a, keyCode, TAP_SINGLE, onChanged);
                    } else if (which == 1) {
                        showTargetPickerForKeyTap(a, keyCode, TAP_DOUBLE, onChanged);
                    } else if (which == 2) {
                        showTargetPickerForKeyTap(a, keyCode, TAP_TRIPLE, onChanged);
                    } else if (which == 3) {
                        if (onChanged != null) onChanged.run();
                    } else if (which == 4) {
                        removeMapping(a, keyCode);
                        if (onChanged != null) onChanged.run();
                        Toast.makeText(a,
                                removedMappingMessage(a, keyName),
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(I18n.resourceString(a, R.string.text_close), (d, w) -> {
                    if (onChanged != null) onChanged.run();
                })
                .show();
    }

    /** Shows the target action picker (Control Panel Overlay, Recent Apps Switcher Overlay, Installed Apps, or None) for a specific tap count. */
    public static void showTargetPickerForKeyTap(Activity a, int keyCode, int tapCount, Runnable onChanged) {
        String keyName = keyLabel(a, keyCode);
        String tapName = tapTypeLabel(a, tapCount);
        String current = getTarget(a, keyCode, tapCount);

        List<String> labels = new ArrayList<>();
        List<String> targets = new ArrayList<>();

        // 1. Control Panel (Overlay)
        labels.add("🎛  " + I18n.resourceString(a, R.string.text_control_panel_overlay));
        targets.add(TARGET_CONTROL_PANEL);

        // 2. Recent Apps Switcher (Overlay)
        labels.add("🗂  " + I18n.resourceString(a, R.string.text_recent_apps_switcher_overlay));
        targets.add(TARGET_RECENT_APPS);

        // 2b. Inputs Panel (Overlay)
        labels.add("📺  " + I18n.resourceString(a, R.string.text_bm_inputs_overlay));
        targets.add(TARGET_INPUTS_OVERLAY);

        // 2c. Search (Overlay)
        labels.add("🔍  " + I18n.resourceString(a, R.string.bm_search_overlay));
        targets.add(TARGET_SEARCH_OVERLAY);

        // 2d. Open All Apps
        labels.add("⊞  " + I18n.resourceString(a, R.string.bm_open_all_apps));
        targets.add(TARGET_ALL_APPS);

        // 3. Ambient Mode / StandBy
        labels.add("🌙  " + I18n.resourceString(a, R.string.text_ambient_mode_standby));
        targets.add(TARGET_AMBIENT);

        // 4. Power Off (Screen Off), Reboot, Shutdown
        labels.add("⏻  " + I18n.resourceString(a, R.string.text_power_off_screen_off));
        targets.add(TARGET_POWER_OFF);
        labels.add("↻  " + I18n.resourceString(a, R.string.bm_reboot_device));
        targets.add(TARGET_REBOOT);
        labels.add("⏻  " + I18n.resourceString(a, R.string.bm_power_off_shutdown));
        targets.add(TARGET_SHUTDOWN);

        // 5. Send Key Code (Media, Mute, Input, Subtitles, Custom KeyCode...)
        labels.add("⌨  " + I18n.resourceString(a, R.string.text_send_key_code_566257));
        targets.add(TARGET_PICK_KEYCODE);

        // 6. Clear / None option if already set
        if (!current.isEmpty()) {
            labels.add("🚫  " + I18n.resourceString(a, R.string.text_none_clear_action));
            targets.add("");
        }

        // 7. Installed apps (Leanback + Launcher)
        PackageManager pm = a.getPackageManager();
        Set<String> seenPkgs = new HashSet<>();
        List<String[]> appPairs = new ArrayList<>();
        String[] cats = {Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER};
        for (String cat : cats) {
            Intent q = new Intent(Intent.ACTION_MAIN).addCategory(cat);
            for (ResolveInfo ri : pm.queryIntentActivities(q, 0)) {
                if (ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg.equals(a.getPackageName()) || seenPkgs.contains(pkg)) continue;
                seenPkgs.add(pkg);
                String appLabel = ri.loadLabel(pm).toString();
                appPairs.add(new String[]{appLabel, TARGET_APP_PREFIX + pkg});
            }
        }
        Collections.sort(appPairs, (x, y) -> x[0].compareToIgnoreCase(y[0]));
        for (String[] pair : appPairs) {
            labels.add(pair[0]);
            targets.add(pair[1]);
        }

        themedDialog(a, keyName + " · " + tapName)
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    String chosenTarget = targets.get(which);
                    if (TARGET_PICK_KEYCODE.equals(chosenTarget)) {
                        showSendKeyCodePickerDialog(a, keyCode, tapCount, () -> {
                            if (onChanged != null) onChanged.run();
                            showConfigureKeyDialog(a, keyCode, onChanged);
                        });
                        return;
                    }
                    setTarget(a, keyCode, tapCount, chosenTarget);
                    if (onChanged != null) onChanged.run();
                    // Re-open the key's 1x/2x/3x tap dialog so user can easily configure double/triple tap too
                    showConfigureKeyDialog(a, keyCode, onChanged);
                })
                .setNegativeButton(I18n.resourceString(a, R.string.text_back), (d, w) -> showConfigureKeyDialog(a, keyCode, onChanged))
                .show();
    }

    public static void showSendKeyCodePickerDialog(Activity a, int keyCode, int tapCount, Runnable onDone) {
        List<String> items = new ArrayList<>();
        List<Integer> codes = new ArrayList<>();
        items.add("🔢  " + I18n.resourceString(a, R.string.text_custom_key_code_enter_number));
        codes.add(-1);
        for (int[] row : COMMON_SEND_KEYCODES) {
            int kc = row[0];
            items.add(sendKeyCodeName(a, kc));
            codes.add(kc);
        }
        themedDialog(a, I18n.resourceString(a, R.string.text_send_key_code_fb16e1))
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    int picked = codes.get(which);
                    if (picked == -1) {
                        showCustomKeyCodeInputDialog(a, keyCode, tapCount, onDone);
                    } else {
                        setTarget(a, keyCode, tapCount, TARGET_KEYCODE_PREFIX + picked);
                        if (onDone != null) onDone.run();
                    }
                })
                .setNegativeButton(I18n.resourceString(a, R.string.text_cancel), null)
                .show();
    }

    public static void showCustomKeyCodeInputDialog(Activity a, int keyCode, int tapCount, Runnable onDone) {
        android.widget.EditText in = new android.widget.EditText(a);
        in.setSingleLine(true);
        in.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        in.setHint(I18n.resourceString(a, R.string.text_e_g_85_play_pause_164_mute_178_tv_input));
        android.widget.FrameLayout box = new android.widget.FrameLayout(a);
        int pad = Math.round(16 * Ui.unit(a));
        box.setPaddingRelative(pad, pad / 2, pad, 0);
        box.addView(in);
        AlertDialog dlg = themedDialog(a, I18n.resourceString(a, R.string.text_enter_android_key_code))
                .setView(box)
                .setPositiveButton(I18n.resourceString(a, R.string.text_save), (d, w) -> {
                    try {
                        int customKc = Integer.parseInt(in.getText().toString().trim());
                        if (customKc > 0) {
                            setTarget(a, keyCode, tapCount, TARGET_KEYCODE_PREFIX + customKc);
                            if (onDone != null) onDone.run();
                        }
                    } catch (Exception ignored) { }
                })
                .setNegativeButton(I18n.resourceString(a, R.string.text_cancel), null)
                .show();
        Ui.setupDialogEditText(in, dlg);
        in.requestFocus();
    }

    /**
     * Dispatches any Android KeyEvent keycode across the system:
     * 1. Uses AccessibilityService global actions for Back/Home/Recents/Notifications/Sleep.
     * 2. Uses AudioManager for Volume Up/Down/Mute and Media keys (Play/Pause/Next/Prev/Stop/FF/Rew)
     *    so it works immediately across all apps without needing root or ADB.
     * 3. Uses Instrumentation / Local ADB fallback for arbitrary hardware keycodes.
     */
    public static void sendKeyCode(Context c, int keyCode) {
        if (c == null || keyCode <= 0) return;
        injectedKeyCode = keyCode;
        injectedKeyTimeMs = android.os.SystemClock.uptimeMillis();

        // 1. System / Navigation Global Actions via AccessibilityService
        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK:
                if (PowerService.sendGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)) {
                    return;
                }
                break;
            case KeyEvent.KEYCODE_HOME:
                if (PowerService.sendGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)) {
                    return;
                }
                launchHome(c);
                return;
            case KeyEvent.KEYCODE_APP_SWITCH:
                if (PowerService.sendGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS)) {
                    return;
                }
                RecentAppsOverlay.toggle(c);
                return;
            case KeyEvent.KEYCODE_NOTIFICATION:
                if (PowerService.sendGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)) {
                    return;
                }
                break;
            case KeyEvent.KEYCODE_SLEEP:
                SleepReceiver.sleepNow(c);
                return;
        }

        // 2. Volume & Media Session keys via AudioManager (works over every app with zero ADB requirement!)
        try {
            android.media.AudioManager am = (android.media.AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                    am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                            android.media.AudioManager.ADJUST_RAISE, android.media.AudioManager.FLAG_SHOW_UI);
                    return;
                }
                if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                    am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                            android.media.AudioManager.ADJUST_LOWER, android.media.AudioManager.FLAG_SHOW_UI);
                    return;
                }
                if (keyCode == KeyEvent.KEYCODE_VOLUME_MUTE) {
                    am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                            android.media.AudioManager.ADJUST_TOGGLE_MUTE, android.media.AudioManager.FLAG_SHOW_UI);
                    return;
                }
                switch (keyCode) {
                    case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    case KeyEvent.KEYCODE_MEDIA_PLAY:
                    case KeyEvent.KEYCODE_MEDIA_PAUSE:
                    case KeyEvent.KEYCODE_MEDIA_STOP:
                    case KeyEvent.KEYCODE_MEDIA_NEXT:
                    case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                    case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                    case KeyEvent.KEYCODE_MEDIA_REWIND:
                    case KeyEvent.KEYCODE_MEDIA_RECORD:
                    case KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK:
                    case KeyEvent.KEYCODE_CAPTIONS: {
                        long now = android.os.SystemClock.uptimeMillis();
                        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
                        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
                        if (keyCode != KeyEvent.KEYCODE_CAPTIONS && keyCode != KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK) {
                            return;
                        }
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 3. Inject via Instrumentation (if inside our own process) or Local ADB (if paired & open),
        //    plus intent fallbacks for Settings / TV Input
        final Context appCtx = c.getApplicationContext();
        new Thread(() -> {
            boolean sent = false;
            try {
                new android.app.Instrumentation().sendKeyDownUpSync(keyCode);
                sent = true;
            } catch (Throwable ignored) {
            }
            if (!sent) {
                if (LocalAdb.portReachable && LocalAdb.isPaired(appCtx)) {
                    LocalAdb.sendKeyEventViaAdbAsync(appCtx, keyCode);
                    return;
                }
                // Non-ADB fallback for Settings / TV Input / Search keycodes
                MAIN.post(() -> {
                    try {
                        if (keyCode == KeyEvent.KEYCODE_SETTINGS) {
                            appCtx.startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        } else if (keyCode == KeyEvent.KEYCODE_TV_INPUT) {
                            ControlPanelOverlay.openInputs(appCtx, null);
                        } else if (keyCode == KeyEvent.KEYCODE_SEARCH) {
                            ControlPanelOverlay.showSearchOverlay(appCtx);
                        }
                    } catch (Throwable ignored) { }
                });
            }
        }, "btn-send-keycode").start();
    }
}
