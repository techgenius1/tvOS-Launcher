package com.techgenius.tvoslauncher;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * System-wide "All Apps" overlay matching the macOS 26 "Applications" 5-column glass card,
 * showing all visible (non-hidden) apps and honoring the Control Panel Transparent/Glass option.
 */
public final class AllAppsOverlay {

    private static final int GRID_COLS = 5;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static WindowManager activeWm;
    private static FrameLayout activeHostView;
    private static FrameLayout activeRoot;
    private static final List<View> activeCells = new ArrayList<>();

    private AllAppsOverlay() { }

    public static boolean isShowing() {
        return activeRoot != null;
    }

    static boolean handleActivityKeyEvent(KeyEvent ev) {
        return activeRoot != null && ev != null && activeRoot.dispatchKeyEvent(ev);
    }

    public static void toggle(Context c) {
        if (isShowing()) {
            dismiss();
            return;
        }
        ControlPanelOverlay.dismiss();
        ControlPanelOverlay.dismissInputsOverlay();
        ControlPanelOverlay.dismissWeatherOverlay();
        RecentAppsOverlay.dismiss();
        SearchOverlayActivity.dismissActive();
        show(c);
    }

    public static void show(Context c) {
        if (c == null) return;
        dismiss();
        ControlPanelOverlay.dismiss();
        ControlPanelOverlay.dismissInputsOverlay();
        ControlPanelOverlay.dismissWeatherOverlay();
        RecentAppsOverlay.dismiss();
        SearchOverlayActivity.dismissActive();

        PowerService svc = PowerService.instance;
        if (svc != null) {
            try {
                showWindowOverlay(svc);
                return;
            } catch (Exception ignored) {
                // Fall back to in-activity / MainActivity launch below
            }
        }
        if (MainActivity.activeInstance != null && MainActivity.activeInstance.resumed) {
            final MainActivity act = MainActivity.activeInstance;
            act.runOnUiThread(() -> showInActivity(act));
            return;
        }
        Intent i = new Intent(c, MainActivity.class)
                .putExtra("panel", "all_apps")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            c.startActivity(LaunchTrust.markInternal(i));
        } catch (Exception ignored) { }
    }

    public static void showInActivity(final MainActivity act) {
        if (act == null || act.root == null) return;
        dismiss();
        ControlPanelOverlay.dismiss();
        ControlPanelOverlay.dismissInputsOverlay();
        ControlPanelOverlay.dismissWeatherOverlay();
        RecentAppsOverlay.dismiss();

        Point screen = Ui.screen(act);
        final int screenW = screen.x, screenH = screen.y;
        final float u = act.unit > 0 ? act.unit : Ui.unit(act);
        final boolean blurryMode = ControlPanelOverlay.isBlurryBgMode(act);

        FrameLayout layer = createLayer(act, false);
        View shade = new View(act);
        shade.setBackgroundColor(blurryMode ? 0x66000000 : 0x36000000);
        layer.addView(shade, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        MainActivity.LiquidGlass.Backdrop glassBackdrop = () -> (blurryMode && act.glassSource != null)
                ? act.glassSource.get()
                : null;

        List<View> cells = new ArrayList<>();
        LinearLayout card = buildCard(act, screenW, screenH, u, blurryMode, glassBackdrop, cells);
        layer.addView(card, card.getLayoutParams());
        I18n.keepLtr(act, layer);

        act.root.addView(layer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        activeHostView = act.root;
        activeWm = null;
        activeRoot = layer;
        activeCells.clear();
        activeCells.addAll(cells);

        animateOpen(layer, card, u, cells, null);
    }

    public static void dismiss() {
        FrameLayout root = activeRoot;
        if (root == null) return;
        WindowManager wm = activeWm;
        FrameLayout hostView = activeHostView;
        activeRoot = null;
        activeWm = null;
        activeHostView = null;
        activeCells.clear();
        try {
            if (wm != null) {
                wm.removeViewImmediate(root);
            } else if (hostView != null) {
                hostView.removeView(root);
            }
        } catch (Exception ignored) { }
        MainActivity.releaseOverlayTreeResources(root);
    }

    private static void showWindowOverlay(final Context svcCtx) {
        WindowManager wm = (WindowManager) svcCtx.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return;

        Point screen = Ui.screen(svcCtx);
        final int screenW = screen.x, screenH = screen.y;
        final float u = Ui.unit(svcCtx);
        final boolean blurryMode = ControlPanelOverlay.isBlurryBgMode(svcCtx);

        FrameLayout layer = createLayer(svcCtx, true);
        final Bitmap[] liveBlurHolder = new Bitmap[]{
                blurryMode ? ControlPanelOverlay.getOverlayGlassBitmap(svcCtx, screenW, screenH) : null
        };
        final boolean videoPlaying = liveBlurHolder[0] == null && ControlPanelOverlay.isMediaPlaying(svcCtx);

        final ImageView blurBg;
        if (blurryMode && !videoPlaying) {
            blurBg = new ImageView(svcCtx);
            blurBg.setScaleType(ImageView.ScaleType.FIT_XY);
            if (liveBlurHolder[0] != null) {
                blurBg.setImageBitmap(liveBlurHolder[0]);
            } else {
                blurBg.setBackgroundColor(0x780B0D14);
            }
            blurBg.setColorFilter(0x74000000, PorterDuff.Mode.SRC_OVER);
            layer.addView(blurBg, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else if (blurryMode) {
            blurBg = null;
            View shade = new View(svcCtx);
            shade.setBackground(new GradientDrawable(
                    GradientDrawable.Orientation.RIGHT_LEFT,
                    new int[]{0x8C000000, 0x4D000000, 0x26000000}));
            layer.addView(shade, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            blurBg = null;
            View shade = new View(svcCtx);
            shade.setBackgroundColor(0x36000000);
            layer.addView(shade, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        MainActivity.LiquidGlass.Backdrop overlayBackdrop = () -> {
            if (!blurryMode) return null;
            if (liveBlurHolder[0] != null && !liveBlurHolder[0].isRecycled()) {
                return liveBlurHolder[0];
            }
            if (MainActivity.activeInstance != null
                    && MainActivity.activeInstance.resumed
                    && MainActivity.activeInstance.glassSource != null) {
                return MainActivity.activeInstance.glassSource.get();
            }
            return null;
        };

        List<View> cells = new ArrayList<>();
        final LinearLayout card = buildCard(svcCtx, screenW, screenH, u, blurryMode, overlayBackdrop, cells);
        layer.addView(card, card.getLayoutParams());
        I18n.keepLtr(svcCtx, layer);

        int flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        if (blurryMode && android.os.Build.VERSION.SDK_INT >= 31) {
            flags |= WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
        }
        WindowManager.LayoutParams wlp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                flags,
                PixelFormat.TRANSLUCENT);
        wlp.gravity = Gravity.CENTER;
        if (blurryMode && android.os.Build.VERSION.SDK_INT >= 31) {
            try {
                wlp.setBlurBehindRadius(dp(u, 48));
            } catch (Throwable ignored) { }
        }

        wm.addView(layer, wlp);
        activeWm = wm;
        activeHostView = null;
        activeRoot = layer;
        activeCells.clear();
        activeCells.addAll(cells);

        layer.setAlpha(0f);
        card.setScaleX(0.95f);
        card.setScaleY(0.95f);
        card.setTranslationY(dp(u, 10));
        if (!cells.isEmpty()) cells.get(0).requestFocus();

        final boolean[] revealed = {false};
        final Runnable revealNow = () -> {
            if (revealed[0] || activeRoot != layer) return;
            revealed[0] = true;
            animateOpen(layer, card, u, cells, null);
        };

        if (blurryMode
                && !videoPlaying
                && liveBlurHolder[0] == null
                && android.os.Build.VERSION.SDK_INT >= 30
                && svcCtx instanceof android.accessibilityservice.AccessibilityService) {
            MAIN.postDelayed(revealNow, 85);
            ControlPanelOverlay.captureLiveScreenBlurAsync(
                    (android.accessibilityservice.AccessibilityService) svcCtx, screenW, screenH, blurred -> {
                        if (activeRoot != layer) {
                            if (blurred != null && !blurred.isRecycled()) blurred.recycle();
                            return;
                        }
                        if (blurred != null && blurBg != null && !ControlPanelOverlay.isMostlyBlack(blurred)) {
                            liveBlurHolder[0] = blurred;
                            blurBg.setBackgroundColor(Color.TRANSPARENT);
                            blurBg.setImageBitmap(blurred);
                            card.invalidate();
                        } else if (blurBg != null) {
                            if (blurred != null) blurred.recycle();
                            blurBg.setImageDrawable(null);
                            blurBg.clearColorFilter();
                            blurBg.setBackground(new GradientDrawable(
                                    GradientDrawable.Orientation.RIGHT_LEFT,
                                    new int[]{0x8C000000, 0x4D000000, 0x26000000}));
                        }
                        revealNow.run();
                    });
        } else {
            revealNow.run();
        }
    }

    private static FrameLayout createLayer(final Context hostCtx, final boolean playNavSound) {
        FrameLayout layer = new FrameLayout(hostCtx) {
            @Override
            public boolean dispatchKeyEvent(KeyEvent ev) {
                if (playNavSound) MainActivity.navSound(hostCtx, ev);
                int k = ev.getKeyCode();
                boolean down = ev.getAction() == KeyEvent.ACTION_DOWN;
                if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) {
                    if (!down) dismiss();
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN
                        || k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (down) moveFocusInGrid(k);
                    return true;
                }
                return super.dispatchKeyEvent(ev);
            }
        };
        layer.setClickable(true);
        layer.setFocusable(true);
        layer.setClipChildren(false);
        layer.setClipToPadding(false);
        layer.setOnClickListener(v -> dismiss());
        return layer;
    }

    private static void animateOpen(
            FrameLayout layer,
            LinearLayout card,
            float u,
            List<View> cells,
            Runnable onDone) {
        layer.setAlpha(0f);
        layer.animate().alpha(1f).setDuration(180).start();
        card.setScaleX(0.95f);
        card.setScaleY(0.95f);
        card.setTranslationY(dp(u, 10));
        card.animate()
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0)
                .setDuration(230)
                .setInterpolator(MainActivity.EASE)
                .withEndAction(onDone)
                .start();
        if (!cells.isEmpty()) {
            cells.get(0).post(() -> {
                if (activeRoot == layer && !cells.isEmpty()) cells.get(0).requestFocus();
            });
        }
    }

    private static LinearLayout buildCard(
            final Context hostCtx,
            int screenW,
            int screenH,
            float u,
            boolean blurryMode,
            MainActivity.LiquidGlass.Backdrop glassBackdrop,
            List<View> outCells) {

        int cardW = Math.min(screenW - dp(u, 48), dp(u, 636));
        int cardH = Math.min(screenH - dp(u, 48), dp(u, 404));
        float cardRad = dp(u, 24);

        LinearLayout card = new LinearLayout(hostCtx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(true);
        card.setElevation(dp(u, 28));
        card.setClipChildren(true);
        card.setClipToOutline(true);
        card.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), cardRad);
            }
        });

        MainActivity.LiquidGlass cardBg = blurryMode
                ? new MainActivity.LiquidGlass(cardRad, 0x26FFFFFF, glassBackdrop, screenW, screenH, u)
                        .adaptive().darker(0x52)
                : new MainActivity.LiquidGlass(cardRad, 0x16FFFFFF, () -> null, screenW, screenH, u)
                        .adaptive().darker(0x3E);
        cardBg.lens = dp(u, 7);
        cardBg.rimStrength = 1.0f;
        card.setBackground(cardBg);

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(cardW, cardH, Gravity.CENTER);
        card.setLayoutParams(clp);

        // Header matching SceneHome.showOtherAppsSheet
        LinearLayout header = new LinearLayout(hostCtx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(u, 22), dp(u, 15), dp(u, 18), dp(u, 13));

        View gridGlyph = new View(hostCtx) {
            final Paint gp = new Paint(Paint.ANTI_ALIAS_FLAG);
            final RectF rf = new RectF();
            @Override
            protected void onDraw(Canvas c) {
                gp.setColor(0xE6FFFFFF);
                float sz = dp(u, 7);
                float g = dp(u, 2.6f);
                float r = dp(u, 2.2f);
                float ox = (getWidth() - (sz * 2 + g)) / 2f;
                float oy = (getHeight() - (sz * 2 + g)) / 2f;
                for (int row = 0; row < 2; row++) {
                    for (int col = 0; col < 2; col++) {
                        float x = ox + col * (sz + g);
                        float y = oy + row * (sz + g);
                        rf.set(x, y, x + sz, y + sz);
                        c.drawRoundRect(rf, r, r, gp);
                    }
                }
            }
        };
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(dp(u, 20), dp(u, 20));
        glp.rightMargin = dp(u, 10);
        header.addView(gridGlyph, glp);

        TextView sheetTitle = new TextView(hostCtx);
        sheetTitle.setText(I18n.resourceString(hostCtx, R.string.text_applications));
        sheetTitle.setTextColor(0xF2FFFFFF);
        sheetTitle.setTypeface(Ui.font(hostCtx, "semibold"));
        Ui.textSize(sheetTitle, 17f);
        sheetTitle.setSingleLine(true);
        header.addView(sheetTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View divider = new View(hostCtx);
        divider.setBackgroundColor(0x1FFFFFFF);
        card.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(0.8f * u))));

        List<MainActivity.AppEntry> apps = MainActivity.loadVisibleAppsForOverlay(hostCtx);
        if (apps.isEmpty()) {
            TextView empty = new TextView(hostCtx);
            empty.setText(I18n.resourceString(hostCtx, R.string.text_applications));
            empty.setTextColor(0x88FFFFFF);
            empty.setGravity(Gravity.CENTER);
            Ui.textSize(empty, 14f);
            card.addView(empty, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            return card;
        }

        final ScrollView sv = new ScrollView(hostCtx);
        sv.setVerticalScrollBarEnabled(false);
        sv.setClipToPadding(false);
        sv.setClipChildren(false);
        sv.setFocusable(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);

        LinearLayout grid = new LinearLayout(hostCtx);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        grid.setPadding(dp(u, 20), dp(u, 16), dp(u, 20), dp(u, 18));

        final int cellW = dp(u, 116);
        final int cellH = dp(u, 102);
        final int iconSz = dp(u, 60);
        final float iconRad = dp(u, 14.5f);

        int rows = (apps.size() + GRID_COLS - 1) / GRID_COLS;
        for (int r = 0; r < rows; r++) {
            final LinearLayout row = new LinearLayout(hostCtx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setClipChildren(false);
            row.setClipToPadding(false);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (r > 0) rlp.topMargin = dp(u, 10);

            for (int c = 0; c < GRID_COLS; c++) {
                int idx = r * GRID_COLS + c;
                if (idx >= apps.size()) {
                    View spacer = new View(hostCtx);
                    row.addView(spacer, new LinearLayout.LayoutParams(cellW, cellH));
                    continue;
                }
                final MainActivity.AppEntry app = apps.get(idx);
                final LinearLayout cell = new LinearLayout(hostCtx);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
                cell.setFocusable(true);
                cell.setFocusableInTouchMode(true);
                cell.setClickable(true);
                cell.setClipChildren(false);
                cell.setClipToPadding(false);

                final FrameLayout iconBox = new FrameLayout(hostCtx);
                iconBox.setClipChildren(false);
                iconBox.setClipToPadding(false);

                ImageView iconIv = new ImageView(hostCtx);
                iconIv.setScaleType(ImageView.ScaleType.FIT_XY);
                Bitmap sq = SceneHome.resolveSquareAppIcon(hostCtx, app);
                boolean hasCustom = CustomMedia.hasCustomAppIcon(hostCtx, app.key, app.pkg);
                boolean whiteBg = "com.android.vending".equals(app.pkg)
                        || "com.google.android.youtube.tv".equals(app.pkg)
                        || "com.google.android.youtube.tvkids".equals(app.pkg)
                        || SceneHome.hasWhiteCorners(sq);
                int baseBg = (hasCustom || SceneHome.loadSquareAppLogoAsset(hostCtx, app.pkg) != null)
                        ? 0x00000000
                        : (whiteBg ? 0xFFFFFFFF : (app.color != 0 ? (app.color | 0xFF000000) : 0xFF1C1E26));
                if (sq != null) {
                    iconIv.setImageDrawable(SceneHome.createSmoothSquircleDrawable(sq, iconRad, 1.0f, baseBg));
                }
                iconBox.addView(iconIv, new FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER));

                final View ring = new View(hostCtx);
                ring.setBackground(SceneHome.createIconFocusRingDrawable(iconRad + dp(u, 2), 2.5f * u, whiteBg));
                ring.setVisibility(View.GONE);
                iconBox.addView(ring, new FrameLayout.LayoutParams(
                        iconSz + dp(u, 4), iconSz + dp(u, 4), Gravity.CENTER));

                LinearLayout.LayoutParams iblp = new LinearLayout.LayoutParams(iconSz, iconSz);
                iblp.topMargin = dp(u, 5);
                cell.addView(iconBox, iblp);

                final TextView lbl = new TextView(hostCtx);
                lbl.setText(app.label);
                lbl.setTextColor(0xB8FFFFFF);
                lbl.setTypeface(Ui.font(hostCtx, "medium"));
                Ui.textSize(lbl, 12f);
                lbl.setSingleLine(true);
                lbl.setMaxLines(1);
                lbl.setEllipsize(TextUtils.TruncateAt.END);
                lbl.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(dp(u, 106), ViewGroup.LayoutParams.WRAP_CONTENT);
                llp.topMargin = dp(u, 7);
                cell.addView(lbl, llp);

                final LinearLayout rowRef = row;
                cell.setOnFocusChangeListener((v, has) -> {
                    ring.setVisibility(has ? View.VISIBLE : View.GONE);
                    iconBox.animate()
                            .scaleX(has ? 1.11f : 1f)
                            .scaleY(has ? 1.11f : 1f)
                            .setDuration(140)
                            .setInterpolator(MainActivity.EASE)
                            .start();
                    lbl.setTextColor(has ? 0xFFFFFFFF : 0xB8FFFFFF);
                    lbl.setTypeface(Ui.font(hostCtx, has ? "semibold" : "medium"));
                    if (has) {
                        v.post(() -> {
                            int yTop = rowRef.getTop() - dp(u, 14);
                            int yBot = rowRef.getBottom() + dp(u, 18);
                            int curY = sv.getScrollY();
                            int h = sv.getHeight();
                            if (h > 0) {
                                if (yTop < curY) sv.smoothScrollTo(0, Math.max(0, yTop));
                                else if (yBot > curY + h) sv.smoothScrollTo(0, yBot - h);
                            }
                        });
                    }
                });
                cell.setOnClickListener(v -> launchEntry(hostCtx, app));
                row.addView(cell, new LinearLayout.LayoutParams(cellW, cellH));
                outCells.add(cell);
            }
            grid.addView(row, rlp);
        }

        sv.addView(grid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return card;
    }

    private static void launchEntry(final Context c, final MainActivity.AppEntry app) {
        dismiss();
        if (app == null || app.launch == null) return;
        PinLock.guardAppLaunch(c, app.pkg, app.label, () -> {
            if (app.pkg != null && !app.pkg.isEmpty()) {
                RecentAppsOverlay.recordAppUsed(c, app.pkg, true);
            }
            Intent launch = new Intent(app.launch)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            try {
                c.startActivity(launch);
            } catch (Exception ignored) { }
        });
    }

    private static void moveFocusInGrid(int keyCode) {
        if (activeCells.isEmpty()) return;
        int cur = -1;
        for (int i = 0; i < activeCells.size(); i++) {
            if (activeCells.get(i).hasFocus()) {
                cur = i;
                break;
            }
        }
        if (cur < 0) {
            activeCells.get(0).requestFocus();
            return;
        }
        int next = cur;
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (cur > 0) next = cur - 1;
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (cur + 1 < activeCells.size()) next = cur + 1;
                break;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (cur - GRID_COLS >= 0) next = cur - GRID_COLS;
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (cur + GRID_COLS < activeCells.size()) next = cur + GRID_COLS;
                else if (cur / GRID_COLS < (activeCells.size() - 1) / GRID_COLS) next = activeCells.size() - 1;
                break;
            default:
                break;
        }
        if (next != cur) {
            activeCells.get(next).requestFocus();
        }
    }

    private static int dp(float unit, float dp) {
        return Math.round(dp * unit);
    }
}
