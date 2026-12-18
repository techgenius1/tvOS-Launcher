package com.techgenius.tvoslauncher;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.PorterDuff;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Shared PIN / password protection system for both App Lock and User Profiles,
 * backed by salted SHA-256 hashes and a tvOS-style 4-digit TV number keypad.
 */
final class PinLock {

    interface PinCallback {
        void onPin(String pin);
    }

    interface PinVerifier {
        boolean verify(String pin);
    }

    private static final String PREFS = "pin_lock";
    private static final String KEY_APP_PIN = "app_lock_pin_hash";
    private static final String KEY_LOCKED_APPS = "app_lock_pkgs";
    private static final String KEY_PROFILE_PREFIX = "profile_pin_hash_";
    private static final String KEY_BOOT_UNLOCKED_COUNT = "boot_unlocked_count";
    private static final String KEY_BOOT_UNLOCKED_EPOCH = "boot_unlocked_epoch";
    private static final int PIN_LEN = 4;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static boolean inMemoryBootUnlocked = false;
    private static Dialog activeDialog;
    private static WindowManager activeWm;
    private static FrameLayout activeOverlayRoot;
    private static Runnable activeCleanup;

    private PinLock() { }

    static boolean isShowing() {
        return activeOverlayRoot != null || (activeDialog != null && activeDialog.isShowing());
    }

    static void dismissActive() {
        if (activeDialog != null) {
            Dialog d = activeDialog;
            activeDialog = null;
            try {
                if (d.isShowing()) d.dismiss();
            } catch (Throwable ignored) {
            }
        }
        if (activeOverlayRoot != null && activeWm != null) {
            FrameLayout root = activeOverlayRoot;
            WindowManager wm = activeWm;
            activeOverlayRoot = null;
            activeWm = null;
            try {
                wm.removeViewImmediate(root);
            } catch (Throwable ignored) {
            }
        }
        if (activeCleanup != null) {
            Runnable r = activeCleanup;
            activeCleanup = null;
            r.run();
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String hashPin(String scope, String pin) {
        if (pin == null) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(("tvos-pin-v1:" + scope + ":" + pin).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(dig.length * 2);
            for (byte b : dig) {
                sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    // ---------------------------------------------------------------- App Lock API

    static boolean isAppLockPinSet(Context c) {
        if (c == null) return false;
        String h = prefs(c).getString(KEY_APP_PIN, "");
        return h != null && !h.isEmpty();
    }

    static boolean verifyAppLockPin(Context c, String pin) {
        if (c == null || pin == null || pin.isEmpty()) return false;
        String saved = prefs(c).getString(KEY_APP_PIN, "");
        return saved != null && !saved.isEmpty() && saved.equals(hashPin("app_lock", pin));
    }

    static void setAppLockPin(Context c, String pin) {
        if (c == null || pin == null || pin.length() != PIN_LEN) return;
        prefs(c).edit().putString(KEY_APP_PIN, hashPin("app_lock", pin)).apply();
    }

    static void clearAppLockPin(Context c) {
        if (c == null) return;
        prefs(c).edit().remove(KEY_APP_PIN).remove(KEY_LOCKED_APPS).apply();
    }

    static Set<String> getLockedApps(Context c) {
        if (c == null) return new HashSet<>();
        Set<String> s = prefs(c).getStringSet(KEY_LOCKED_APPS, Collections.emptySet());
        return s != null ? new HashSet<>(s) : new HashSet<>();
    }

    static boolean isAppLocked(Context c, String pkg) {
        if (c == null || pkg == null || pkg.isEmpty() || pkg.equals(c.getPackageName())) return false;
        return isAppLockPinSet(c) && getLockedApps(c).contains(pkg);
    }

    static void setAppLocked(Context c, String pkg, boolean locked) {
        if (c == null || pkg == null || pkg.isEmpty()) return;
        Set<String> next = getLockedApps(c);
        if (locked) next.add(pkg);
        else next.remove(pkg);
        prefs(c).edit().putStringSet(KEY_LOCKED_APPS, next).apply();
    }

    // ---------------------------------------------------------------- Profile PIN API

    static boolean hasProfilePin(Context c, String profileId) {
        if (c == null || profileId == null || profileId.isEmpty()) return false;
        String h = prefs(c).getString(KEY_PROFILE_PREFIX + profileId, "");
        return h != null && !h.isEmpty();
    }

    static boolean verifyProfilePin(Context c, String profileId, String pin) {
        if (c == null || profileId == null || profileId.isEmpty() || pin == null || pin.isEmpty()) return false;
        String saved = prefs(c).getString(KEY_PROFILE_PREFIX + profileId, "");
        return saved != null && !saved.isEmpty() && saved.equals(hashPin("profile:" + profileId, pin));
    }

    static void setProfilePin(Context c, String profileId, String pin) {
        if (c == null || profileId == null || profileId.isEmpty() || pin == null || pin.length() != PIN_LEN) return;
        prefs(c).edit().putString(KEY_PROFILE_PREFIX + profileId, hashPin("profile:" + profileId, pin)).apply();
        markBootUnlocked(c);
    }

    static void clearProfilePin(Context c, String profileId) {
        if (c == null || profileId == null || profileId.isEmpty()) return;
        prefs(c).edit().remove(KEY_PROFILE_PREFIX + profileId).apply();
    }

    // ---------------------------------------------------------------- Boot Lock State

    private static int currentBootCount(Context c) {
        if (c == null || Build.VERSION.SDK_INT < 24) return -1;
        try {
            return Settings.Global.getInt(c.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static long currentBootEpochMin() {
        return (System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 60_000L;
    }

    static boolean needsBootUnlock(Context c) {
        if (c == null || inMemoryBootUnlocked) return false;
        Profiles.Profile cur = Profiles.current(c);
        if (cur == null || !hasProfilePin(c, cur.id)) {
            markBootUnlocked(c);
            return false;
        }
        SharedPreferences p = prefs(c);
        int bc = currentBootCount(c);
        if (bc >= 0) {
            int saved = p.getInt(KEY_BOOT_UNLOCKED_COUNT, -1);
            if (saved == bc) {
                inMemoryBootUnlocked = true;
                return false;
            }
            return true;
        }
        long savedEpoch = p.getLong(KEY_BOOT_UNLOCKED_EPOCH, Long.MIN_VALUE);
        long curEpoch = currentBootEpochMin();
        if (savedEpoch != Long.MIN_VALUE && Math.abs(curEpoch - savedEpoch) <= 2L) {
            inMemoryBootUnlocked = true;
            return false;
        }
        return true;
    }

    static void markBootUnlocked(Context c) {
        inMemoryBootUnlocked = true;
        if (c == null) return;
        SharedPreferences.Editor ed = prefs(c).edit();
        int bc = currentBootCount(c);
        if (bc >= 0) {
            ed.putInt(KEY_BOOT_UNLOCKED_COUNT, bc);
        }
        ed.putLong(KEY_BOOT_UNLOCKED_EPOCH, currentBootEpochMin());
        ed.apply();
    }

    // ---------------------------------------------------------------- Guard Helpers

    static void guardAppLaunch(Context c, String pkg, String appLabel, Runnable launchAction) {
        if (launchAction == null) return;
        if (!isAppLocked(c, pkg)) {
            launchAction.run();
            return;
        }
        String label = (appLabel != null && !appLabel.isEmpty()) ? appLabel : pkg;
        String title = I18n.resourceString(c, R.string.applock_unlock_title, label);
        String sub = I18n.resourceString(c, R.string.pin_enter_to_open_app);
        promptVerifyPin(c, title, sub, pin -> verifyAppLockPin(c, pin), launchAction);
    }

    static void guardProfileSwitch(
            Context c,
            Profiles.Profile target,
            boolean requireEvenIfCurrent,
            Runnable switchAction) {
        if (switchAction == null) return;
        if (target == null || !hasProfilePin(c, target.id)) {
            switchAction.run();
            return;
        }
        if (!requireEvenIfCurrent && Profiles.current(c).id.equals(target.id)) {
            switchAction.run();
            return;
        }
        String name = I18n.profileName(c, target.name);
        String title = I18n.resourceString(c, R.string.profile_unlock_title, name);
        String sub = I18n.resourceString(c, R.string.pin_enter_to_switch_profile);
        promptVerifyPin(c, title, sub, pin -> verifyProfilePin(c, target.id, pin), () -> {
            markBootUnlocked(c);
            switchAction.run();
        });
    }

    // ---------------------------------------------------------------- TV Number Keypad UI

    static void promptSetPin(Context c, String title, final PinCallback onSet) {
        if (c == null || onSet == null) return;
        showKeypad(c, true, true, title, I18n.resourceString(c, R.string.pin_enter_new_sub), null, onSet, null, null);
    }

    static void promptVerifyPin(
            Context c,
            String title,
            String subtitle,
            final PinVerifier verifier,
            final Runnable onUnlocked) {
        promptVerifyPin(c, title, subtitle, true, verifier, onUnlocked, null);
    }

    static void promptVerifyPin(
            Context c,
            String title,
            String subtitle,
            boolean cancellable,
            final PinVerifier verifier,
            final Runnable onUnlocked,
            final Runnable onCancel) {
        if (c == null || verifier == null) return;
        showKeypad(c, false, cancellable, title, subtitle, verifier, null, onUnlocked, onCancel);
    }

    private static void showKeypad(
            Context rawCtx,
            final boolean isSetFlow,
            final boolean cancellable,
            final String titleText,
            final String initialSub,
            final PinVerifier verifier,
            final PinCallback onSet,
            final Runnable onUnlocked,
            final Runnable onCancel) {
        dismissActive();

        Activity act = null;
        if (rawCtx instanceof Activity && !((Activity) rawCtx).isFinishing() && !((Activity) rawCtx).isDestroyed()) {
            act = (Activity) rawCtx;
        } else if (PowerService.instance == null
                && MainActivity.activeInstance != null
                && MainActivity.activeInstance.resumed
                && !MainActivity.activeInstance.isFinishing()) {
            act = MainActivity.activeInstance;
        }

        final Context hostCtx = act != null ? act : (PowerService.instance != null ? PowerService.instance : null);
        if (hostCtx == null) return;

        final Point screen = Ui.screen(hostCtx);
        final int screenW = screen.x, screenH = screen.y;
        final float u = Ui.unit(hostCtx);
        final boolean[] ownsBackdrop = {false};
        final Bitmap blurredBackdrop = captureBlurredBackdrop(hostCtx, act, screenW, screenH, ownsBackdrop);
        final MainActivity.LiquidGlass.Backdrop glassBackdrop =
                () -> (blurredBackdrop != null && !blurredBackdrop.isRecycled()) ? blurredBackdrop : null;
        final StringBuilder entry = new StringBuilder(PIN_LEN);
        final String[] firstStepPin = {null};
        final boolean[] busy = {false};

        final TextView[] subRef = new TextView[1];
        final View[] dotViews = new View[PIN_LEN];
        final GradientDrawable[] dotBgs = new GradientDrawable[PIN_LEN];
        final LinearLayout[] dotsRowRef = new LinearLayout[1];
        final Runnable[] dismissRunner = new Runnable[1];
        final Runnable cancelAction = () -> {
            if (!cancellable) return;
            if (dismissRunner[0] != null) dismissRunner[0].run();
            if (onCancel != null) MAIN.post(onCancel);
        };

        final Runnable updateDots = () -> {
            for (int i = 0; i < PIN_LEN; i++) {
                boolean filled = i < entry.length();
                dotBgs[i].setColor(filled ? 0xFFFFFFFF : 0x18FFFFFF);
                dotBgs[i].setStroke(filled ? 0 : Math.max(1, dp(u, 1.4f)), 0x55FFFFFF);
                if (dotViews[i] != null) dotViews[i].invalidate();
            }
        };

        final Runnable flashErrorAndClear = () -> {
            busy[0] = true;
            for (int i = 0; i < PIN_LEN; i++) {
                dotBgs[i].setColor(0xFFFF6B5E);
                dotBgs[i].setStroke(0, Color.TRANSPARENT);
            }
            if (dotsRowRef[0] != null) {
                ObjectAnimator.ofFloat(
                        dotsRowRef[0], "translationX",
                        0f, -dp(u, 8), dp(u, 8), -dp(u, 6), dp(u, 6), 0f)
                        .setDuration(300)
                        .start();
            }
            MAIN.postDelayed(() -> {
                entry.setLength(0);
                updateDots.run();
                busy[0] = false;
            }, 340);
        };

        final Runnable onCompleteFourDigits = () -> {
            final String code = entry.toString();
            busy[0] = true;
            MAIN.postDelayed(() -> {
                if (isSetFlow) {
                    if (firstStepPin[0] == null) {
                        firstStepPin[0] = code;
                        entry.setLength(0);
                        updateDots.run();
                        if (subRef[0] != null) {
                            subRef[0].setTextColor(0xB3FFFFFF);
                            subRef[0].setText(I18n.resourceString(hostCtx, R.string.pin_confirm_new_sub));
                        }
                        busy[0] = false;
                    } else if (firstStepPin[0].equals(code)) {
                        if (dismissRunner[0] != null) dismissRunner[0].run();
                        if (onSet != null) onSet.onPin(code);
                    } else {
                        firstStepPin[0] = null;
                        if (subRef[0] != null) {
                            subRef[0].setTextColor(0xFFFF6B5E);
                            subRef[0].setText(I18n.resourceString(hostCtx, R.string.pin_mismatch_error));
                        }
                        flashErrorAndClear.run();
                    }
                } else {
                    boolean ok = verifier != null && verifier.verify(code);
                    if (ok) {
                        if (dismissRunner[0] != null) dismissRunner[0].run();
                        if (onUnlocked != null) onUnlocked.run();
                    } else {
                        if (subRef[0] != null) {
                            subRef[0].setTextColor(0xFFFF6B5E);
                            subRef[0].setText(I18n.resourceString(hostCtx, R.string.pin_wrong_error));
                        }
                        flashErrorAndClear.run();
                    }
                }
            }, 110);
        };

        final android.util.SparseArray<Runnable> digitActions = new android.util.SparseArray<>();
        final Runnable pushBackspace = () -> {
            if (busy[0] || entry.length() == 0) return;
            entry.deleteCharAt(entry.length() - 1);
            updateDots.run();
        };

        // Root backdrop
        FrameLayout root = new FrameLayout(hostCtx) {
            @Override
            public boolean dispatchKeyEvent(KeyEvent ev) {
                MainActivity.navSound(hostCtx, ev);
                int k = ev.getKeyCode();
                if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) {
                    if (ev.getAction() == KeyEvent.ACTION_UP) {
                        cancelAction.run();
                    }
                    return true;
                }
                if (ev.getAction() == KeyEvent.ACTION_DOWN) {
                    if (k == KeyEvent.KEYCODE_DEL) {
                        pushBackspace.run();
                        return true;
                    }
                    int digit = keyCodeToDigit(k);
                    if (digit >= 0) {
                        Runnable actDigit = digitActions.get(digit);
                        if (actDigit != null) actDigit.run();
                        return true;
                    }
                }
                return super.dispatchKeyEvent(ev);
            }
        };
        root.setClickable(true);
        root.setClipChildren(false);
        root.setOnClickListener(v -> cancelAction.run());
        I18n.keepLtr(hostCtx, root);

        if (blurredBackdrop != null) {
            ImageView blurBg = new ImageView(hostCtx);
            blurBg.setScaleType(ImageView.ScaleType.FIT_XY);
            blurBg.setImageBitmap(blurredBackdrop);
            if (!ownsBackdrop[0]) {
                blurBg.setColorFilter(0x6E000000, PorterDuff.Mode.SRC_OVER);
            }
            root.addView(blurBg, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            root.setBackgroundColor(Color.TRANSPARENT);
        } else {
            root.setBackgroundColor(0x9C000000);
        }

        // Card (Liquid Glass matching AllAppsOverlay / Other Apps sheet)
        final float cardRad = dp(u, 26);
        LinearLayout card = new LinearLayout(hostCtx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setClickable(true);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setClipToOutline(true);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), cardRad);
            }
        });
        card.setPadding(dp(u, 22), dp(u, 22), dp(u, 22), dp(u, 20));
        card.setElevation(dp(u, 28));
        MainActivity.LiquidGlass cardBg = new MainActivity.LiquidGlass(
                cardRad, 0x26FFFFFF, glassBackdrop, screenW, screenH, u)
                .adaptive().darker(0x52);
        cardBg.lens = dp(u, 8);
        cardBg.rimStrength = 1.0f;
        card.setBackground(cardBg);

        // Lock badge
        FrameLayout badge = new FrameLayout(hostCtx);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setShape(GradientDrawable.OVAL);
        badgeBg.setColor(0x22FFFFFF);
        badgeBg.setStroke(Math.max(1, dp(u, 1)), 0x38FFFFFF);
        badge.setBackground(badgeBg);
        ImageView lockIv = new ImageView(hostCtx);
        lockIv.setImageBitmap(Glyphs.get("lock", dp(u, 20), 0xF5FFFFFF));
        badge.addView(lockIv, new FrameLayout.LayoutParams(dp(u, 20), dp(u, 20), Gravity.CENTER));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(u, 42), dp(u, 42));
        blp.bottomMargin = dp(u, 10);
        card.addView(badge, blp);

        TextView titleTv = new TextView(hostCtx);
        titleTv.setText(titleText != null ? titleText : "");
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTypeface(Ui.font(hostCtx, "semibold"));
        Ui.textSize(titleTv, 17f);
        titleTv.setGravity(Gravity.CENTER);
        titleTv.setMaxLines(1);
        card.addView(titleTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView subTv = new TextView(hostCtx);
        subTv.setText(initialSub != null ? initialSub : "");
        subTv.setTextColor(0xB3FFFFFF);
        subTv.setTypeface(Ui.font(hostCtx, "regular"));
        Ui.textSize(subTv, 12f);
        subTv.setGravity(Gravity.CENTER);
        subTv.setMaxLines(2);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(u, 4);
        slp.bottomMargin = dp(u, 14);
        card.addView(subTv, slp);
        subRef[0] = subTv;

        // 4 PIN dots
        LinearLayout dotsRow = new LinearLayout(hostCtx);
        dotsRow.setOrientation(LinearLayout.HORIZONTAL);
        dotsRow.setGravity(Gravity.CENTER);
        int dotSz = dp(u, 13);
        int dotGap = dp(u, 12);
        for (int i = 0; i < PIN_LEN; i++) {
            View dot = new View(hostCtx);
            GradientDrawable dg = new GradientDrawable();
            dg.setShape(GradientDrawable.OVAL);
            dg.setColor(0x18FFFFFF);
            dg.setStroke(Math.max(1, dp(u, 1.4f)), 0x55FFFFFF);
            dot.setBackground(dg);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dotSz, dotSz);
            if (i > 0) dlp.leftMargin = dotGap;
            dotsRow.addView(dot, dlp);
            dotViews[i] = dot;
            dotBgs[i] = dg;
        }
        dotsRowRef[0] = dotsRow;
        LinearLayout.LayoutParams drlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        drlp.bottomMargin = dp(u, 16);
        card.addView(dotsRow, drlp);

        // 3x4 TV Number Keypad
        String[][] labels = {
                {"1", "2", "3"},
                {"4", "5", "6"},
                {"7", "8", "9"},
                {"\u2715", "0", "\u232B"}
        };
        int keyW = dp(u, 72);
        int keyH = dp(u, 48);
        int colGap = dp(u, 10);
        int rowGap = dp(u, 8);
        final TextView[][] btnGrid = new TextView[4][3];
        final int[][] idGrid = new int[4][3];

        for (int r = 0; r < 4; r++) {
            LinearLayout row = new LinearLayout(hostCtx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setClipChildren(false);
            row.setClipToPadding(false);
            for (int col = 0; col < 3; col++) {
                final String sym = labels[r][col];
                final boolean isCancel = (r == 3 && col == 0);
                final boolean isBack = (r == 3 && col == 2);
                final int digitVal = (r < 3) ? (r * 3 + col + 1) : (col == 1 ? 0 : -1);

                final TextView key = new TextView(hostCtx);
                int id = View.generateViewId();
                key.setId(id);
                idGrid[r][col] = id;
                btnGrid[r][col] = key;

                key.setText(sym);
                key.setGravity(Gravity.CENTER);
                key.setTextColor((isCancel || isBack) ? 0xCCFFFFFF : Color.WHITE);
                key.setTypeface(Ui.font(hostCtx, (isCancel || isBack) ? "medium" : "semibold"));
                Ui.textSize(key, (isCancel || isBack) ? 16f : 18f);
                key.setFocusable(true);
                key.setFocusableInTouchMode(true);
                key.setClickable(true);

                final GradientDrawable kbg = new GradientDrawable();
                kbg.setCornerRadius(dp(u, 15));
                kbg.setColor((isCancel || isBack) ? 0x14FFFFFF : 0x22FFFFFF);
                kbg.setStroke(Math.max(1, dp(u, 1)), (isCancel || isBack) ? 0x20FFFFFF : 0x30FFFFFF);
                key.setBackground(kbg);
                key.setOnFocusChangeListener((v, has) -> {
                    kbg.setColor(has ? 0xF7FFFFFF : ((isCancel || isBack) ? 0x14FFFFFF : 0x22FFFFFF));
                    kbg.setStroke(has ? 0 : Math.max(1, dp(u, 1)),
                            has ? Color.TRANSPARENT : ((isCancel || isBack) ? 0x20FFFFFF : 0x30FFFFFF));
                    key.setTextColor(has ? 0xFF111318 : ((isCancel || isBack) ? 0xCCFFFFFF : Color.WHITE));
                    v.setElevation(has ? dp(u, 8) : 0f);
                    v.animate()
                            .scaleX(has ? 1.07f : 1f)
                            .scaleY(has ? 1.07f : 1f)
                            .setDuration(130)
                            .setInterpolator(MainActivity.EASE)
                            .start();
                });

                if (digitVal >= 0) {
                    final Runnable pressDigit = () -> {
                        if (busy[0] || entry.length() >= PIN_LEN) return;
                        entry.append((char) ('0' + digitVal));
                        updateDots.run();
                        if (entry.length() == PIN_LEN) {
                            onCompleteFourDigits.run();
                        }
                    };
                    digitActions.put(digitVal, pressDigit);
                    key.setOnClickListener(v -> pressDigit.run());
                } else if (isCancel) {
                    if (!cancellable) {
                        key.setVisibility(View.INVISIBLE);
                        key.setFocusable(false);
                        key.setFocusableInTouchMode(false);
                        key.setClickable(false);
                    } else {
                        key.setOnClickListener(v -> cancelAction.run());
                    }
                } else {
                    key.setOnClickListener(v -> pushBackspace.run());
                }

                LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(keyW, keyH);
                if (col > 0) klp.leftMargin = colGap;
                row.addView(key, klp);
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (r > 0) rlp.topMargin = rowGap;
            card.addView(row, rlp);
        }

        // Strict grid focus links so DPAD stays inside the keypad
        for (int r = 0; r < 4; r++) {
            for (int col = 0; col < 3; col++) {
                TextView k = btnGrid[r][col];
                k.setNextFocusLeftId(idGrid[r][Math.max(0, col - 1)]);
                k.setNextFocusRightId(idGrid[r][Math.min(2, col + 1)]);
                k.setNextFocusUpId(idGrid[Math.max(0, r - 1)][col]);
                k.setNextFocusDownId(idGrid[Math.min(3, r + 1)][col]);
            }
        }
        if (!cancellable) {
            btnGrid[3][1].setNextFocusLeftId(idGrid[3][1]);
            btnGrid[2][0].setNextFocusDownId(idGrid[2][0]);
        }

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                dp(u, 290), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        root.addView(card, clp);

        card.setScaleX(0.94f);
        card.setScaleY(0.94f);
        card.setAlpha(0f);
        card.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(190).setInterpolator(MainActivity.EASE).start();

        final boolean[] cleanedUp = {false};
        final Runnable cleanupResources = () -> {
            if (cleanedUp[0]) return;
            cleanedUp[0] = true;
            MainActivity.releaseOverlayTreeResources(root);
            if (ownsBackdrop[0] && blurredBackdrop != null && !blurredBackdrop.isRecycled()) {
                blurredBackdrop.recycle();
            }
        };
        activeCleanup = cleanupResources;

        if (act != null) {
            final Dialog dlg = new Dialog(act, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
            dlg.setCancelable(cancellable);
            dlg.setCanceledOnTouchOutside(cancellable);
            dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dlg.setContentView(root, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            Window w = dlg.getWindow();
            if (w != null) {
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                w.setBackgroundDrawableResource(android.R.color.transparent);
                if (Build.VERSION.SDK_INT >= 31) {
                    try {
                        w.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                        w.getAttributes().setBlurBehindRadius(dp(u, 36));
                    } catch (Throwable ignored) {
                    }
                }
            }
            dismissRunner[0] = () -> {
                if (activeDialog == dlg) activeDialog = null;
                if (activeCleanup == cleanupResources) activeCleanup = null;
                try {
                    if (dlg.isShowing()) dlg.dismiss();
                } catch (Throwable ignored) {
                }
                cleanupResources.run();
            };
            dlg.setOnDismissListener(d -> {
                if (activeDialog == dlg) activeDialog = null;
                if (activeCleanup == cleanupResources) activeCleanup = null;
                cleanupResources.run();
            });
            activeDialog = dlg;
            dlg.show();
            btnGrid[0][0].post(() -> btnGrid[0][0].requestFocus());
        } else {
            final WindowManager wm = (WindowManager) hostCtx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) {
                cleanupResources.run();
                return;
            }
            int flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
            if (Build.VERSION.SDK_INT >= 31) {
                flags |= WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
            }
            WindowManager.LayoutParams wlp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    flags,
                    PixelFormat.TRANSLUCENT);
            wlp.gravity = Gravity.CENTER;
            if (Build.VERSION.SDK_INT >= 31) {
                try {
                    wlp.setBlurBehindRadius(dp(u, 36));
                } catch (Throwable ignored) {
                }
            }
            dismissRunner[0] = () -> {
                if (activeOverlayRoot == root) {
                    activeOverlayRoot = null;
                    activeWm = null;
                }
                if (activeCleanup == cleanupResources) activeCleanup = null;
                try {
                    wm.removeViewImmediate(root);
                } catch (Throwable ignored) {
                }
                cleanupResources.run();
            };
            wm.addView(root, wlp);
            activeWm = wm;
            activeOverlayRoot = root;
            btnGrid[0][0].post(() -> btnGrid[0][0].requestFocus());
        }
    }

    private static Bitmap captureBlurredBackdrop(
            Context hostCtx,
            Activity act,
            int screenW,
            int screenH,
            boolean[] outOwnsBitmap) {
        outOwnsBitmap[0] = false;
        if (act != null && screenW > 0 && screenH > 0) {
            View src = null;
            if (act instanceof MainActivity && ((MainActivity) act).root != null && ((MainActivity) act).root.getWidth() > 0) {
                src = ((MainActivity) act).root;
            } else if (act.getWindow() != null) {
                View decor = act.getWindow().getDecorView();
                if (decor != null && decor.getWidth() > 0 && decor.getHeight() > 0) src = decor;
            }
            if (src != null) {
                try {
                    int w = Math.max(1, screenW / 4);
                    int h = Math.max(1, screenH / 4);
                    Bitmap snap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    Canvas c = new Canvas(snap);
                    c.scale(w / (float) screenW, h / (float) screenH);
                    src.draw(c);
                    Bitmap blurred = Ui.blur(snap, w / 2, h / 2, 4, 3);
                    snap.recycle();
                    if (blurred != null) {
                        new Canvas(blurred).drawColor(0x66000000);
                        outOwnsBitmap[0] = true;
                        return blurred;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (act instanceof MainActivity && ((MainActivity) act).glassSource != null) {
                Bitmap bg = ((MainActivity) act).glassSource.get();
                if (bg != null && !bg.isRecycled()) return bg;
            }
            return null;
        }
        try {
            Bitmap overlayBlur = ControlPanelOverlay.getOverlayGlassBitmap(hostCtx, screenW, screenH);
            if (overlayBlur != null && !overlayBlur.isRecycled()) return overlayBlur;
        } catch (Throwable ignored) {
        }
        if (MainActivity.activeInstance != null && MainActivity.activeInstance.glassSource != null) {
            Bitmap bg = MainActivity.activeInstance.glassSource.get();
            if (bg != null && !bg.isRecycled()) return bg;
        }
        return null;
    }

    private static int keyCodeToDigit(int keyCode) {
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            return keyCode - KeyEvent.KEYCODE_0;
        }
        if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
            return keyCode - KeyEvent.KEYCODE_NUMPAD_0;
        }
        return -1;
    }

    private static int dp(float unit, float val) {
        return Math.round(val * unit);
    }
}
