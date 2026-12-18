package com.techgenius.tvoslauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Handles custom app icons (.jpg, .jpeg, .png, .ico), custom wallpapers for Night Scenes & Classic mode,
 * pure-Java .ico decoding, and a remote-friendly TV file selector dialog.
 */
public final class CustomMedia {
    public static final int REQ_SYSTEM_FILE_PICKER = 9401;

    private static final String PREF_NAME = "custom_media";
    private static final String KEY_SCENE_WALL_TS = "scene_wall_ts";
    private static final String KEY_SCENE_FG_TS = "scene_fg_ts";
    private static final String KEY_CLASSIC_WALL_TS = "classic_wall_ts";
    private static final String KEY_MAX_RES_WALLPAPER = "max_res_wallpaper";

    private static volatile File pendingPickedFile;
    private static volatile Uri pendingPickedUri;

    private static final Map<String, Bitmap> ICON_CACHE = new HashMap<>();
    private static final Map<Integer, Bitmap> cachedSceneWalls = new HashMap<>();
    private static final Map<Integer, Long> cachedSceneWallTs = new HashMap<>();
    private static final Map<Integer, Bitmap> cachedSceneFgs = new HashMap<>();
    private static final Map<Integer, Long> cachedSceneFgTs = new HashMap<>();
    private static final Map<Integer, Bitmap> cachedClassicWalls = new HashMap<>();
    private static final Map<Integer, Long> cachedClassicWallTsMap = new HashMap<>();
    private static Bitmap cachedClassicWall;
    private static long cachedClassicWallTs = -1L;

    public static final int CUSTOM_MODE_SINGLE_MULTI = 0;
    public static final int CUSTOM_MODE_FOLDER_SHUFFLE = 1;
    public static final int CUSTOM_MODE_REDDIT = 2;

    public static final String[] DEFAULT_REDDIT_SUBS = {
        "wallpapers", "EarthPorn", "CityPorn", "SkyPorn",
        "amoledbackgrounds", "MinimalWallpaper", "SpacePorn", "ArchitecturePorn"
    };
    public static final int[] REDDIT_INTERVAL_MINS = { 1, 2, 3, 5, 10, 15, 20, 25, 30, 60, 180 };

    private static final Map<String, Bitmap> redditBmpMap = new HashMap<>();
    private static final Map<String, Long> redditLastFetchMap = new HashMap<>();
    private static final Map<String, List<String>> redditUrlDeckMap = new HashMap<>();
    private static final Map<String, Integer> redditDeckIdxMap = new HashMap<>();
    private static final Map<String, String> redditLastUrlMap = new HashMap<>();
    private static final Map<String, Boolean> redditFetchingMap = new HashMap<>();

    private static volatile Boolean sWeakBoxForMaxWallpaper;
    private static PendingSystemPick pendingSystemPick;

    public interface ImagePickedCallback {
        void onImagePicked(Bitmap bitmap);
    }

    public interface FolderPickedCallback {
        void onFolderPicked(File folder, int imageCount);
    }

    public static final String SCOPE_SCENE = "scene";
    public static final String SCOPE_CLASSIC = "classic";
    public static final String SCOPE_LOCK = "lock";

    private static Bitmap cachedLockWall;
    private static long cachedLockWallTs = -1L;

    private static final Map<String, List<File>> folderDeckMap = new HashMap<>();
    private static final Map<String, Integer> folderIndexMap = new HashMap<>();
    private static final Map<String, String> folderPathCacheMap = new HashMap<>();
    private static final Map<String, Bitmap> folderCurrentBmpMap = new HashMap<>();
    private static final Map<String, String> folderCurrentFileMap = new HashMap<>();

    private static final class PendingSystemPick {
        final Activity activity;
        final boolean allowIco;
        final int maxW;
        final int maxH;
        final ImagePickedCallback callback;

        PendingSystemPick(Activity activity, boolean allowIco, int maxW, int maxH, ImagePickedCallback callback) {
            this.activity = activity;
            this.allowIco = allowIco;
            this.maxW = maxW;
            this.maxH = maxH;
            this.callback = callback;
        }
    }

    private CustomMedia() { }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    // ---------------------------------------------------------------- Custom App Icons

    private static String safeKey(String key, String pkg) {
        String raw = (pkg != null && !pkg.isEmpty()) ? pkg : (key != null ? key : "unknown");
        return raw.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private static File iconFile(Context c, String key, String pkg) {
        File dir = new File(c.getFilesDir(), "custom_icons");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, safeKey(key, pkg) + ".png");
    }

    public static boolean hasCustomAppIcon(Context c, String key, String pkg) {
        if (c == null) return false;
        File f = iconFile(c, key, pkg);
        return f.exists() && f.length() > 0;
    }

    public static Bitmap getCustomAppIcon(Context c, String key, String pkg) {
        if (c == null) return null;
        String sk = safeKey(key, pkg);
        synchronized (ICON_CACHE) {
            Bitmap cached = ICON_CACHE.get(sk);
            if (cached != null && !cached.isRecycled()) {
                return cached;
            }
        }
        File f = iconFile(c, key, pkg);
        if (!f.exists() || f.length() == 0) return null;
        try {
            Bitmap b = decodeBitmapFromFile(f, 384, 384);
            if (b != null) {
                synchronized (ICON_CACHE) {
                    ICON_CACHE.put(sk, b);
                }
            }
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean setCustomAppIcon(Context c, String key, String pkg, Bitmap raw) {
        if (c == null || raw == null) return false;
        String sk = safeKey(key, pkg);
        Bitmap scaled = (raw.getWidth() == 512 && raw.getHeight() == 512 && ((raw.getPixel(0, 0) >>> 24) == 255))
                ? raw
                : prepareFullBleedAppIcon(raw, 512, 512);
        File f = iconFile(c, key, pkg);
        try (FileOutputStream fos = new FileOutputStream(f)) {
            scaled.compress(Bitmap.CompressFormat.PNG, 100, fos);
            fos.flush();
            synchronized (ICON_CACHE) {
                ICON_CACHE.put(sk, scaled);
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Renders an edited app icon with the user's chosen background color, zoom, and X/Y pan offsets.
     */
    public static Bitmap renderEditedAppIcon(Bitmap trimmed, int targetW, int targetH,
                                             int bgColor, float baseFillScale, float zoom,
                                             float offsetX, float offsetY) {
        int sw = Math.max(1, trimmed.getWidth());
        int sh = Math.max(1, trimmed.getHeight());
        Bitmap out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

        cv.drawColor(bgColor | 0xFF000000);

        float scale = baseFillScale * zoom;
        float dw = sw * scale;
        float dh = sh * scale;
        float dx = (targetW - dw) * 0.5f + (offsetX * targetW);
        float dy = (targetH - dh) * 0.5f + (offsetY * targetH);
        cv.drawBitmap(trimmed, null, new RectF(dx, dy, dx + dw, dy + dh), p);
        return out;
    }

    /**
     * Interactive App Icon Editor shown after picking an image file:
     * - Live rounded-square preview icon updated on every change
     * - Background color picker (Auto + 13 colors)
     * - Zoom In / Zoom Out / Reset buttons
     * - Move Left / Right / Up / Down buttons
     * - Apply button to save and update the selected app icon
     */
    public static void showAppIconEditor(Activity activity, String appLabel, Bitmap rawBmp,
                                         int appFallbackColor, ImagePickedCallback onApply) {
        if (activity == null || rawBmp == null || rawBmp.isRecycled()) return;

        Bitmap trimmed = trimTransparentPadding(rawBmp);
        int sw = Math.max(1, trimmed.getWidth());
        int sh = Math.max(1, trimmed.getHeight());

        int cornerAlpha = Math.min(
                Math.min((trimmed.getPixel(0, 0) >>> 24), (trimmed.getPixel(sw - 1, 0) >>> 24)),
                Math.min((trimmed.getPixel(0, sh - 1) >>> 24), (trimmed.getPixel(sw - 1, sh - 1) >>> 24)));
        int midEdgeAlpha = Math.min(
                Math.min((trimmed.getPixel(sw / 2, 0) >>> 24), (trimmed.getPixel(sw / 2, sh - 1) >>> 24)),
                Math.min((trimmed.getPixel(0, sh / 2) >>> 24), (trimmed.getPixel(sw - 1, sh / 2) >>> 24)));

        int sampledEdge = sampleDominantEdgeColor(trimmed);
        int autoColor = sampledEdge != 0
                ? sampledEdge
                : (appFallbackColor != 0 ? (0xFF000000 | appFallbackColor) : 0xFF141519);

        final int[] bgColors = {
            autoColor,
            0xFF141519, // Dark
            0xFF000000, // Black
            0xFFFFFFFF, // White
            0xFF3A3A3C, // Gray
            0xFFFF3B30, // Red
            0xFFFF9500, // Orange
            0xFFFFCC00, // Yellow
            0xFF34C759, // Green
            0xFF00C7BE, // Teal
            0xFF007AFF, // Blue
            0xFF5856D6, // Indigo
            0xFFAF52DE, // Purple
            0xFFFF2D55  // Pink
        };
        final String[] bgNames = {
            I18n.resourceString(activity, R.string.text_auto),
            I18n.resourceString(activity, R.string.text_dark),
            I18n.resourceString(activity, R.string.text_black),
            I18n.resourceString(activity, R.string.text_white),
            I18n.resourceString(activity, R.string.text_gray),
            I18n.resourceString(activity, R.string.text_red),
            I18n.resourceString(activity, R.string.text_orange),
            I18n.resourceString(activity, R.string.text_yellow),
            I18n.resourceString(activity, R.string.text_green),
            I18n.resourceString(activity, R.string.text_teal),
            I18n.resourceString(activity, R.string.text_blue),
            I18n.resourceString(activity, R.string.text_indigo),
            I18n.resourceString(activity, R.string.text_purple),
            I18n.resourceString(activity, R.string.text_pink)
        };

        final float bleedBoost = (cornerAlpha < 180 && midEdgeAlpha >= 200) ? 1.06f : 1.0f;
        final int[] bgIdx = {0};
        final float[] zoom = {1.0f};
        final float[] offX = {0.0f};
        final float[] offY = {0.0f};

        int screenW = activity.getResources().getDisplayMetrics().widthPixels;
        int screenH = activity.getResources().getDisplayMetrics().heightPixels;
        float u = Math.min(screenW / 960f, screenH / 540f);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int padH = Math.round(22 * u);
        int padV = Math.round(18 * u);
        root.setPaddingRelative(padH, padV, padH, padV);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setCornerRadius(20 * u);
        cardBg.setColor(0xFF1C1C22);
        cardBg.setStroke(Math.max(1, Math.round(1.2f * u)), 0x26FFFFFF);
        root.setBackground(cardBg);

        // Title
        TextView titleView = new TextView(activity);
        titleView.setText(I18n.resourceString(activity, R.string.text_app_icon_editor)
                + (appLabel != null && !appLabel.isEmpty() ? " — " + appLabel : ""));
        titleView.setTextColor(Color.WHITE);
        titleView.setTypeface(Ui.font(activity, "semibold"));
        Ui.textSize(titleView, 16f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = Math.round(14 * u);
        root.addView(titleView, tlp);

        // 2-Column Body: Left = Live Preview Icon, Right = Controls
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setGravity(Gravity.CENTER_VERTICAL);

        // Left Column: Preview Box
        LinearLayout leftCol = new LinearLayout(activity);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        leftCol.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(
                Math.round(154 * u), ViewGroup.LayoutParams.WRAP_CONTENT);
        leftLp.setMarginEnd(Math.round(20 * u));

        int prevSize = Math.round(112 * u);
        final float prevRad = 24f * u;
        FrameLayout previewFrame = new FrameLayout(activity);
        int framePad = Math.round(4 * u);
        previewFrame.setPaddingRelative(framePad, framePad, framePad, framePad);
        GradientDrawable frameBg = new GradientDrawable();
        frameBg.setCornerRadius(prevRad + framePad);
        frameBg.setColor(0x18FFFFFF);
        frameBg.setStroke(Math.max(1, Math.round(1.5f * u)), 0x44FFFFFF);
        previewFrame.setBackground(frameBg);

        ImageView previewIv = new ImageView(activity);
        previewIv.setScaleType(ImageView.ScaleType.FIT_XY);
        previewIv.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), prevRad);
            }
        });
        previewIv.setClipToOutline(true);
        previewFrame.addView(previewIv, new FrameLayout.LayoutParams(prevSize, prevSize));
        leftCol.addView(previewFrame, new LinearLayout.LayoutParams(
                prevSize + framePad * 2, prevSize + framePad * 2));

        TextView previewCap = new TextView(activity);
        previewCap.setText(I18n.resourceString(activity, R.string.text_preview));
        previewCap.setTextColor(0xCCFFFFFF);
        previewCap.setTypeface(Ui.font(activity, "medium"));
        Ui.textSize(previewCap, 11.5f);
        previewCap.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        capLp.topMargin = Math.round(8 * u);
        leftCol.addView(previewCap, capLp);

        TextView statusText = new TextView(activity);
        statusText.setTextColor(0x99FFFFFF);
        statusText.setTypeface(Ui.font(activity, "regular"));
        Ui.textSize(statusText, 10.5f);
        statusText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.topMargin = Math.round(2 * u);
        leftCol.addView(statusText, stLp);

        body.addView(leftCol, leftLp);

        // Right Column: Controls
        LinearLayout rightCol = new LinearLayout(activity);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);

        // Swatch dot & Color label in Background Color row
        View colorDot = new View(activity);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setStroke(Math.max(1, Math.round(1.2f * u)), 0x88FFFFFF);
        colorDot.setBackground(dotBg);
        TextView colorValueTv = new TextView(activity);
        colorValueTv.setTextColor(Color.WHITE);
        colorValueTv.setTypeface(Ui.font(activity, "semibold"));
        Ui.textSize(colorValueTv, 12.5f);

        Runnable updatePreview = () -> {
            int previewPx = 256;
            float baseScale256 = Math.max(previewPx / (float) sw, previewPx / (float) sh) * bleedBoost;
            Bitmap bmp = renderEditedAppIcon(
                    trimmed, previewPx, previewPx,
                    bgColors[bgIdx[0]], baseScale256, zoom[0], offX[0], offY[0]);
            previewIv.setImageBitmap(bmp);
            dotBg.setColor(bgColors[bgIdx[0]] | 0xFF000000);
            colorValueTv.setText(bgNames[bgIdx[0]]);
            int zPct = Math.round(zoom[0] * 100f);
            int xPct = Math.round(offX[0] * 100f);
            int yPct = Math.round(offY[0] * 100f);
            statusText.setText(zPct + "%  ·  X:" + (xPct >= 0 ? "+" + xPct : xPct)
                    + "  Y:" + (yPct >= 0 ? "+" + yPct : yPct));
        };

        // 1. Background Color Row
        LinearLayout bgRow = createEditorControlRow(activity, rightCol, u,
                I18n.resourceString(activity, R.string.text_background_color));
        TextView prevColorBtn = createEditorButton(activity, u, "◀", () -> {
            bgIdx[0] = (bgIdx[0] - 1 + bgColors.length) % bgColors.length;
            updatePreview.run();
        });
        LinearLayout colorBadge = new LinearLayout(activity);
        colorBadge.setOrientation(LinearLayout.HORIZONTAL);
        colorBadge.setGravity(Gravity.CENTER_VERTICAL);
        colorBadge.setPaddingRelative(Math.round(10 * u), Math.round(5 * u), Math.round(10 * u), Math.round(5 * u));
        int dotSz = Math.round(14 * u);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dotSz, dotSz);
        dlp.setMarginEnd(Math.round(7 * u));
        colorBadge.addView(colorDot, dlp);
        colorBadge.addView(colorValueTv);
        TextView nextColorBtn = createEditorButton(activity, u, "▶", () -> {
            bgIdx[0] = (bgIdx[0] + 1) % bgColors.length;
            updatePreview.run();
        });
        bgRow.addView(prevColorBtn);
        bgRow.addView(colorBadge);
        bgRow.addView(nextColorBtn);

        // 2. Zoom Row
        LinearLayout zoomRow = createEditorControlRow(activity, rightCol, u,
                I18n.resourceString(activity, R.string.text_zoom));
        TextView zoomOutBtn = createEditorButton(activity, u,
                "－ " + I18n.resourceString(activity, R.string.text_zoom_out), () -> {
                    zoom[0] = Math.max(0.25f, Math.round((zoom[0] - 0.08f) * 100f) / 100f);
                    updatePreview.run();
                });
        TextView zoomInBtn = createEditorButton(activity, u,
                "＋ " + I18n.resourceString(activity, R.string.text_zoom_in), () -> {
                    zoom[0] = Math.min(3.00f, Math.round((zoom[0] + 0.08f) * 100f) / 100f);
                    updatePreview.run();
                });
        TextView resetBtn = createEditorButton(activity, u,
                "↺ " + I18n.resourceString(activity, R.string.text_reset_a1f27d), () -> {
                    zoom[0] = 1.0f;
                    offX[0] = 0.0f;
                    offY[0] = 0.0f;
                    bgIdx[0] = 0;
                    updatePreview.run();
                });
        zoomRow.addView(zoomOutBtn);
        zoomRow.addView(zoomInBtn);
        zoomRow.addView(resetBtn);

        // 3. Move (Left / Right / Up / Down) Row
        LinearLayout moveRow = createEditorControlRow(activity, rightCol, u,
                I18n.resourceString(activity, R.string.text_move_icon));
        TextView moveLeftBtn = createEditorButton(activity, u,
                "← " + I18n.resourceString(activity, R.string.text_left), () -> {
                    offX[0] = Math.max(-0.80f, Math.round((offX[0] - 0.04f) * 100f) / 100f);
                    updatePreview.run();
                });
        TextView moveRightBtn = createEditorButton(activity, u,
                "→ " + I18n.resourceString(activity, R.string.text_right), () -> {
                    offX[0] = Math.min(0.80f, Math.round((offX[0] + 0.04f) * 100f) / 100f);
                    updatePreview.run();
                });
        TextView moveUpBtn = createEditorButton(activity, u,
                "↑ " + I18n.resourceString(activity, R.string.text_up), () -> {
                    offY[0] = Math.max(-0.80f, Math.round((offY[0] - 0.04f) * 100f) / 100f);
                    updatePreview.run();
                });
        TextView moveDownBtn = createEditorButton(activity, u,
                "↓ " + I18n.resourceString(activity, R.string.text_down), () -> {
                    offY[0] = Math.min(0.80f, Math.round((offY[0] + 0.04f) * 100f) / 100f);
                    updatePreview.run();
                });
        moveRow.addView(moveLeftBtn);
        moveRow.addView(moveRightBtn);
        moveRow.addView(moveUpBtn);
        moveRow.addView(moveDownBtn);

        body.addView(rightCol, rightLp);
        root.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Bottom Action Buttons: Cancel & Apply
        LinearLayout actionRow = new LinearLayout(activity);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actLp.topMargin = Math.round(16 * u);

        final AlertDialog dlg = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setView(root)
                .create();

        TextView cancelBtn = createEditorButton(activity, u,
                I18n.resourceString(activity, R.string.text_cancel), dlg::dismiss);
        TextView applyBtn = createEditorButton(activity, u,
                "✓  " + I18n.resourceString(activity, R.string.text_apply), () -> {
                    int outPx = 512;
                    float baseScale512 = Math.max(outPx / (float) sw, outPx / (float) sh) * bleedBoost;
                    Bitmap finalBmp = renderEditedAppIcon(
                            trimmed, outPx, outPx,
                            bgColors[bgIdx[0]], baseScale512, zoom[0], offX[0], offY[0]);
                    dlg.dismiss();
                    if (onApply != null) {
                        onApply.onImagePicked(finalBmp);
                    }
                });
        actionRow.addView(cancelBtn);
        actionRow.addView(applyBtn);
        root.addView(actionRow, actLp);

        updatePreview.run();
        dlg.show();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dlg.getWindow().setLayout(Math.round(580 * u), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        applyBtn.requestFocus();
    }

    private static LinearLayout createEditorControlRow(Activity activity, LinearLayout parent, float u, String label) {
        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = Math.round(10 * u);

        TextView lbl = new TextView(activity);
        lbl.setText(label);
        lbl.setTextColor(0x99FFFFFF);
        lbl.setTypeface(Ui.font(activity, "medium"));
        Ui.textSize(lbl, 11f);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.bottomMargin = Math.round(4 * u);
        container.addView(lbl, llp);

        LinearLayout buttons = new LinearLayout(activity);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER_VERTICAL);
        container.addView(buttons, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        parent.addView(container, clp);
        return buttons;
    }

    private static TextView createEditorButton(Activity activity, float u, String text, Runnable onClick) {
        TextView btn = new TextView(activity);
        btn.setText(text);
        btn.setTextColor(0xEBF4F4F6);
        btn.setTypeface(Ui.font(activity, "semibold"));
        Ui.textSize(btn, 12f);
        btn.setGravity(Gravity.CENTER);
        btn.setFocusable(true);
        btn.setClickable(true);
        int ph = Math.round(11 * u);
        int pv = Math.round(6 * u);
        btn.setPaddingRelative(ph, pv, ph, pv);

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(10 * u);
        bg.setColor(0x22FFFFFF);
        bg.setStroke(Math.max(1, Math.round(1f * u)), 0x28FFFFFF);
        btn.setBackground(bg);

        btn.setOnFocusChangeListener((v, has) -> {
            bg.setColor(has ? Color.WHITE : 0x22FFFFFF);
            btn.setTextColor(has ? 0xFF111114 : 0xEBF4F4F6);
            v.animate().scaleX(has ? 1.05f : 1f).scaleY(has ? 1.05f : 1f).setDuration(140).start();
        });
        btn.setOnClickListener(v -> onClick.run());

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(Math.round(6 * u));
        btn.setLayoutParams(lp);
        return btn;
    }

    /**
     * Trims transparent padding/drop-shadow margins around PNG/ICO app icons and scales the icon
     * to completely fill the target dimensions so custom PNG icons match the full app icon size.
     */
    public static Bitmap prepareFullBleedAppIcon(Bitmap raw, int targetW, int targetH) {
        if (raw == null || raw.isRecycled()) return raw;
        Bitmap trimmed = trimTransparentPadding(raw);
        int sw = Math.max(1, trimmed.getWidth());
        int sh = Math.max(1, trimmed.getHeight());

        Bitmap out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

        // Check if trimmed icon is a rounded-square/squircle with transparent corners
        int cornerAlpha = Math.min(
                Math.min((trimmed.getPixel(0, 0) >>> 24), (trimmed.getPixel(sw - 1, 0) >>> 24)),
                Math.min((trimmed.getPixel(0, sh - 1) >>> 24), (trimmed.getPixel(sw - 1, sh - 1) >>> 24)));
        int midEdgeAlpha = Math.min(
                Math.min((trimmed.getPixel(sw / 2, 0) >>> 24), (trimmed.getPixel(sw / 2, sh - 1) >>> 24)),
                Math.min((trimmed.getPixel(0, sh / 2) >>> 24), (trimmed.getPixel(sw - 1, sh / 2) >>> 24)));

        // Sample dominant edge color to fill behind any transparent pixels
        int bgColor = sampleDominantEdgeColor(trimmed);
        if (bgColor != 0) {
            cv.drawColor(bgColor);
        }

        // Scale to fill targetW x targetH completely; if the PNG has rounded transparent corners
        // while mid-edges are opaque, add a slight zoom (1.06x) so rounded corners bleed cleanly
        float baseScale = Math.max(targetW / (float) sw, targetH / (float) sh);
        if (cornerAlpha < 180 && midEdgeAlpha >= 200) {
            baseScale *= 1.06f;
        }
        float dw = sw * baseScale;
        float dh = sh * baseScale;
        float dx = (targetW - dw) * 0.5f;
        float dy = (targetH - dh) * 0.5f;
        cv.drawBitmap(trimmed, null, new RectF(dx, dy, dx + dw, dy + dh), p);
        return out;
    }

    /**
     * Crops away transparent outer padding (and soft drop-shadow fringes on PNG icons)
     * so the actual icon artwork fills the bounding box edge-to-edge.
     */
    public static Bitmap trimTransparentPadding(Bitmap src) {
        if (src == null || src.isRecycled()) return src;
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= 4 || h <= 4) return src;
        try {
            int[] pixels = new int[w * h];
            src.getPixels(pixels, 0, w, 0, 0, w, h);

            // First pass: trim soft drop shadows too (alpha >= 200)
            int[] box = findAlphaBounds(pixels, w, h, 200);
            if (box == null) {
                // Fallback pass for semi-transparent icons (alpha >= 32)
                box = findAlphaBounds(pixels, w, h, 32);
            }
            if (box == null) return src;
            int bw = box[2] - box[0] + 1;
            int bh = box[3] - box[1] + 1;
            if (bw <= 0 || bh <= 0 || (bw == w && bh == h)) return src;
            return Bitmap.createBitmap(src, box[0], box[1], bw, bh);
        } catch (Throwable t) {
            return src;
        }
    }

    private static int[] findAlphaBounds(int[] pixels, int w, int h, int minAlpha) {
        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y++) {
            int rowOff = y * w;
            for (int x = 0; x < w; x++) {
                int a = (pixels[rowOff + x] >>> 24) & 0xFF;
                if (a >= minAlpha) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < minX || maxY < minY) return null;
        return new int[]{minX, minY, maxX, maxY};
    }

    private static int sampleDominantEdgeColor(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= 0 || h <= 0) return 0;
        long rSum = 0, gSum = 0, bSum = 0, count = 0;
        int insetX = Math.max(1, Math.round(w * 0.08f));
        int insetY = Math.max(1, Math.round(h * 0.08f));
        int stepX = Math.max(1, w / 16);
        int stepY = Math.max(1, h / 16);
        for (int x = insetX; x < w - insetX; x += stepX) {
            int pTop = bmp.getPixel(x, insetY);
            if (((pTop >>> 24) & 0xFF) >= 200) {
                rSum += (pTop >> 16) & 0xFF;
                gSum += (pTop >> 8) & 0xFF;
                bSum += pTop & 0xFF;
                count++;
            }
            int pBot = bmp.getPixel(x, h - 1 - insetY);
            if (((pBot >>> 24) & 0xFF) >= 200) {
                rSum += (pBot >> 16) & 0xFF;
                gSum += (pBot >> 8) & 0xFF;
                bSum += pBot & 0xFF;
                count++;
            }
        }
        for (int y = insetY; y < h - insetY; y += stepY) {
            int pLeft = bmp.getPixel(insetX, y);
            if (((pLeft >>> 24) & 0xFF) >= 200) {
                rSum += (pLeft >> 16) & 0xFF;
                gSum += (pLeft >> 8) & 0xFF;
                bSum += pLeft & 0xFF;
                count++;
            }
            int pRight = bmp.getPixel(w - 1 - insetX, y);
            if (((pRight >>> 24) & 0xFF) >= 200) {
                rSum += (pRight >> 16) & 0xFF;
                gSum += (pRight >> 8) & 0xFF;
                bSum += pRight & 0xFF;
                count++;
            }
        }
        if (count == 0) return 0;
        return 0xFF000000
                | ((int) (rSum / count) << 16)
                | ((int) (gSum / count) << 8)
                | (int) (bSum / count);
    }

    public static void clearCustomAppIcon(Context c, String key, String pkg) {
        if (c == null) return;
        String sk = safeKey(key, pkg);
        synchronized (ICON_CACHE) {
            ICON_CACHE.remove(sk);
        }
        File f = iconFile(c, key, pkg);
        if (f.exists()) f.delete();
    }

    /** Creates a 360x216 banner Bitmap for Classic mode from a custom app icon bitmap. */
    public static Bitmap buildClassicBannerFromCustomIcon(Bitmap rawIcon, int fallbackColor) {
        Bitmap icon = trimTransparentPadding(rawIcon);
        int w = 360, h = 216;
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        // Scale to fill the entire 360x216 icon area edge-to-edge
        int bgColor = sampleDominantEdgeColor(icon);
        canvas.drawColor(bgColor != 0 ? bgColor : (fallbackColor != 0 ? fallbackColor : 0xFF1C1C1E));
        float scale = Math.max(w / (float) Math.max(1, icon.getWidth()), h / (float) Math.max(1, icon.getHeight()));
        float sw = icon.getWidth() * scale;
        float sh = icon.getHeight() * scale;
        float dx = (w - sw) * 0.5f;
        float dy = (h - sh) * 0.5f;
        canvas.drawBitmap(icon, null, new RectF(dx, dy, dx + sw, dy + sh), p);
        return out;
    }

    // ---------------------------------------------------------------- Custom Wallpapers (Unlimited Slots + 3 Modes)

    public static boolean isWeakBox(Context c) {
        if (sWeakBoxForMaxWallpaper != null) return sWeakBoxForMaxWallpaper;
        boolean weak = false;
        try {
            if (c != null) {
                android.app.ActivityManager am =
                        (android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    weak = am.isLowRamDevice();
                    android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                    am.getMemoryInfo(mi);
                    if (mi.totalMem > 0 && mi.totalMem <= 2_200_000_000L) weak = true;
                    if (am.getMemoryClass() > 0 && am.getMemoryClass() <= 128) weak = true;
                }
            }
        } catch (Throwable ignored) {
        }
        sWeakBoxForMaxWallpaper = weak;
        return weak;
    }

    static boolean isWeakBoxForMaxWallpaper(Context c) {
        return isWeakBox(c);
    }

    public static boolean isMaxResolutionWallpaperEnabled(Context c) {
        return c != null && !isWeakBoxForMaxWallpaper(c)
                && prefs(c).getBoolean(KEY_MAX_RES_WALLPAPER, false);
    }

    public static void setMaxResolutionWallpaperEnabled(Context c, boolean enabled) {
        if (c == null) return;
        prefs(c).edit().putBoolean(KEY_MAX_RES_WALLPAPER,
                enabled && !isWeakBoxForMaxWallpaper(c)).apply();
        clearAllWallpaperCaches();
    }

    public static String getWallpaperQualityLabel(Context c) {
        return I18n.resourceString(c, isMaxResolutionWallpaperEnabled(c)
                ? R.string.text_wallpaper_quality_max
                : R.string.text_wallpaper_quality_compressed);
    }

    public static int[] getPreferredWallpaperBounds(Context c) {
        if (!isMaxResolutionWallpaperEnabled(c) || c == null) {
            return isWeakBox(c) ? new int[]{1280, 720} : new int[]{1920, 1080};
        }
        android.graphics.Point p = Ui.screen(c);
        int w = Math.min(4096, Math.max(3840, p.x));
        int h = Math.min(4096, Math.max(2160, p.y));
        return new int[]{w, h};
    }

    public static void clearAllWallpaperCaches() {
        synchronized (cachedSceneWalls) {
            cachedSceneWalls.clear();
            cachedSceneWallTs.clear();
        }
        synchronized (cachedSceneFgs) {
            cachedSceneFgs.clear();
            cachedSceneFgTs.clear();
        }
        synchronized (cachedClassicWalls) {
            cachedClassicWalls.clear();
            cachedClassicWallTsMap.clear();
        }
        cachedClassicWall = null;
        cachedClassicWallTs = -1L;
        cachedLockWall = null;
        cachedLockWallTs = -1L;
        synchronized (folderDeckMap) {
            folderCurrentBmpMap.clear();
        }
        synchronized (redditBmpMap) {
            redditBmpMap.clear();
            redditLastFetchMap.clear();
        }
    }

    private static void savePickedOriginalIfPresent(Context c, File dest) {
        if (c == null || dest == null) return;
        File srcFile = pendingPickedFile;
        Uri srcUri = pendingPickedUri;
        if (srcFile != null && srcFile.exists() && srcFile.isFile()) {
            try (FileInputStream fis = new FileInputStream(srcFile);
                 FileOutputStream fos = new FileOutputStream(dest)) {
                copyStream(fis, fos, 32 * 1024 * 1024);
                fos.flush();
            } catch (Throwable ignored) {
                if (dest.exists()) dest.delete();
            }
        } else if (srcUri != null) {
            try (InputStream is = c.getContentResolver().openInputStream(srcUri);
                 FileOutputStream fos = new FileOutputStream(dest)) {
                if (is != null) {
                    copyStream(is, fos, 32 * 1024 * 1024);
                    fos.flush();
                } else if (dest.exists()) {
                    dest.delete();
                }
            } catch (Throwable ignored) {
                if (dest.exists()) dest.delete();
            }
        } else if (dest.exists()) {
            dest.delete();
        }
    }

    private static void copyStream(InputStream is, FileOutputStream fos, int maxBytes) throws Exception {
        byte[] buf = new byte[16384];
        int total = 0;
        int r;
        while ((r = is.read(buf)) > 0) {
            total += r;
            if (total > maxBytes) throw new IllegalStateException("File exceeds limit");
            fos.write(buf, 0, r);
        }
    }

    public static boolean isCustomWallpaperEnabled(Context c, String scope) {
        if (c == null || scope == null) return false;
        SharedPreferences sp = prefs(c);
        String key = "custom_wall_enabled_" + scope;
        if (sp.contains(key)) {
            return sp.getBoolean(key, false);
        }
        // Migrate existing custom wallpaper state automatically
        if (SCOPE_SCENE.equals(scope)) {
            return Scenes.isCustomWallpaperSelected(c) || Scenes.isFolderShuffleSelected(c);
        } else if (SCOPE_CLASSIC.equals(scope)) {
            int cw = c.getSharedPreferences("classic_prefs", Context.MODE_PRIVATE).getInt("classic_wall", 0);
            return cw == -1 || cw == -2;
        }
        return false;
    }

    public static void setCustomWallpaperEnabled(Context c, String scope, boolean enabled) {
        if (c == null || scope == null) return;
        prefs(c).edit().putBoolean("custom_wall_enabled_" + scope, enabled).apply();
        if (SCOPE_SCENE.equals(scope)) {
            if (enabled) {
                int sub = getCustomWallpaperSubMode(c, scope);
                if (sub == CUSTOM_MODE_FOLDER_SHUFFLE) {
                    Scenes.setSelected(c, Scenes.FOLDER_SHUFFLE_ID);
                } else if (sub == CUSTOM_MODE_REDDIT) {
                    Scenes.setSelected(c, Scenes.REDDIT_WALLPAPER_ID);
                } else {
                    int activeSlot = getActiveCustomSlot(c, scope);
                    Scenes.setSelected(c, Scenes.customSlotToId(activeSlot));
                }
            } else if (Scenes.isCustomWallpaperSelected(c)
                    || Scenes.isFolderShuffleSelected(c)
                    || Scenes.isRedditWallpaperSelected(c)) {
                Scenes.setSelected(c, 0);
            }
        } else if (SCOPE_CLASSIC.equals(scope)) {
            SharedPreferences cp = c.getSharedPreferences("classic_prefs", Context.MODE_PRIVATE);
            if (enabled) {
                int sub = getCustomWallpaperSubMode(c, scope);
                if (sub == CUSTOM_MODE_FOLDER_SHUFFLE) {
                    cp.edit().putInt("classic_wall", -2).apply();
                } else if (sub == CUSTOM_MODE_REDDIT) {
                    cp.edit().putInt("classic_wall", -3).apply();
                } else {
                    cp.edit().putInt("classic_wall", -1).apply();
                }
            } else {
                int cur = cp.getInt("classic_wall", 0);
                if (cur < 0) cp.edit().putInt("classic_wall", 0).apply();
            }
        }
    }

    public static int getCustomWallpaperSubMode(Context c, String scope) {
        if (c == null || scope == null) return CUSTOM_MODE_SINGLE_MULTI;
        SharedPreferences sp = prefs(c);
        String key = "custom_wall_submode_" + scope;
        if (sp.contains(key)) {
            return sp.getInt(key, CUSTOM_MODE_SINGLE_MULTI);
        }
        if (SCOPE_SCENE.equals(scope) && Scenes.isFolderShuffleSelected(c)) {
            return CUSTOM_MODE_FOLDER_SHUFFLE;
        }
        if (SCOPE_CLASSIC.equals(scope)) {
            int cw = c.getSharedPreferences("classic_prefs", Context.MODE_PRIVATE).getInt("classic_wall", 0);
            if (cw == -2) return CUSTOM_MODE_FOLDER_SHUFFLE;
            if (cw == -3) return CUSTOM_MODE_REDDIT;
        }
        return CUSTOM_MODE_SINGLE_MULTI;
    }

    public static void setCustomWallpaperSubMode(Context c, String scope, int mode) {
        if (c == null || scope == null) return;
        int m = Math.max(0, Math.min(2, mode));
        prefs(c).edit().putInt("custom_wall_submode_" + scope, m).apply();
        if (isCustomWallpaperEnabled(c, scope)) {
            setCustomWallpaperEnabled(c, scope, true);
        }
    }

    public static String getCustomWallpaperModeLabel(Context c, String scope) {
        int m = getCustomWallpaperSubMode(c, scope);
        if (m == CUSTOM_MODE_FOLDER_SHUFFLE) {
            return I18n.resourceString(c, R.string.text_shuffle_folder_dc8ec3);
        } else if (m == CUSTOM_MODE_REDDIT) {
            return I18n.resourceString(c, R.string.text_reddit_wallpapers);
        }
        return I18n.resourceString(c, R.string.text_single_multi_wallpapers);
    }

    public static int getActiveCustomSlot(Context c, String scope) {
        if (c == null || scope == null) return 1;
        return Math.max(1, prefs(c).getInt("custom_active_slot_" + scope, 1));
    }

    public static void setActiveCustomSlot(Context c, String scope, int slot) {
        if (c == null || scope == null) return;
        int s = Math.max(1, slot);
        prefs(c).edit().putInt("custom_active_slot_" + scope, s).apply();
        if (SCOPE_SCENE.equals(scope) && isCustomWallpaperEnabled(c, scope)
                && getCustomWallpaperSubMode(c, scope) == CUSTOM_MODE_SINGLE_MULTI) {
            Scenes.setSelected(c, Scenes.customSlotToId(s));
        }
    }

    public static int getCustomSlotCount(Context c, String scope) {
        if (c == null || scope == null) return 0;
        int stored = prefs(c).getInt("custom_slot_count_" + scope, -1);
        if (stored >= 0) return stored;
        // Migrate existing slots on disk
        int maxFound = 0;
        if (SCOPE_SCENE.equals(scope)) {
            for (int i = 1; i <= 20; i++) {
                if (hasCustomSceneWallpaper(c, i)) maxFound = i;
            }
        } else if (SCOPE_CLASSIC.equals(scope)) {
            if (hasCustomClassicWallpaper(c, 1)) maxFound = 1;
        }
        prefs(c).edit().putInt("custom_slot_count_" + scope, maxFound).apply();
        return maxFound;
    }

    private static File sceneWallFile(Context c, int slot) {
        int s = Math.max(1, slot);
        String name = (s == 1) ? "custom_scene_wallpaper.jpg" : ("custom_scene_wallpaper_" + s + ".jpg");
        return new File(c.getFilesDir(), name);
    }

    private static File sceneWallOrigFile(Context c, int slot) {
        int s = Math.max(1, slot);
        String name = (s == 1) ? "custom_scene_wallpaper_orig.img" : ("custom_scene_wallpaper_orig_" + s + ".img");
        return new File(c.getFilesDir(), name);
    }

    private static String sceneWallTsKey(int slot) {
        int s = Math.max(1, slot);
        return (s == 1) ? KEY_SCENE_WALL_TS : (KEY_SCENE_WALL_TS + "_" + s);
    }

    private static File sceneFgFile(Context c, int slot) {
        int s = Math.max(1, slot);
        String name = (s == 1) ? "custom_scene_fg.png" : ("custom_scene_fg_" + s + ".png");
        return new File(c.getFilesDir(), name);
    }

    private static String sceneFgTsKey(int slot) {
        int s = Math.max(1, slot);
        return (s == 1) ? KEY_SCENE_FG_TS : (KEY_SCENE_FG_TS + "_" + s);
    }

    private static File classicWallFile(Context c) {
        return classicWallFile(c, 1);
    }

    private static File classicWallFile(Context c, int slot) {
        int s = Math.max(1, slot);
        String name = (s == 1) ? "custom_classic_wallpaper.jpg" : ("custom_classic_wallpaper_" + s + ".jpg");
        return new File(c.getFilesDir(), name);
    }

    private static File classicWallOrigFile(Context c, int slot) {
        int s = Math.max(1, slot);
        String name = (s == 1) ? "custom_classic_wallpaper_orig.img" : ("custom_classic_wallpaper_orig_" + s + ".img");
        return new File(c.getFilesDir(), name);
    }

    private static String classicWallTsKey(int slot) {
        int s = Math.max(1, slot);
        return (s == 1) ? KEY_CLASSIC_WALL_TS : (KEY_CLASSIC_WALL_TS + "_" + s);
    }

    public static boolean hasCustomSceneWallpaper(Context c) {
        return hasCustomSceneWallpaper(c, 1);
    }

    public static boolean hasCustomSceneWallpaper(Context c, int slot) {
        if (c == null) return false;
        File f = sceneWallFile(c, slot);
        return f.exists() && f.length() > 0;
    }

    public static long getCustomSceneTimestamp(Context c) {
        return getCustomSceneTimestamp(c, 1);
    }

    public static long getCustomSceneTimestamp(Context c, int slot) {
        return prefs(c).getLong(sceneWallTsKey(slot), 0L);
    }

    public static boolean setCustomSceneWallpaper(Context c, Bitmap raw) {
        return setCustomSceneWallpaper(c, 1, raw);
    }

    public static boolean setCustomSceneWallpaper(Context c, int slot, Bitmap raw) {
        if (c == null || raw == null) return false;
        int s = Math.max(1, slot);
        boolean maxRes = isMaxResolutionWallpaperEnabled(c);
        File origFile = sceneWallOrigFile(c, s);
        savePickedOriginalIfPresent(c, origFile);
        Bitmap cropped = scaleCenterCropOrFit(raw, 1920, 1080, true);
        File f = sceneWallFile(c, s);
        try (FileOutputStream fos = new FileOutputStream(f)) {
            cropped.compress(Bitmap.CompressFormat.JPEG, 92, fos);
            fos.flush();
            Bitmap activeBmp = cropped;
            if (maxRes) {
                int[] bounds = getPreferredWallpaperBounds(c);
                if (origFile.exists() && origFile.length() > 0) {
                    Bitmap decodedOrig = decodeBitmapFromFile(origFile, bounds[0], bounds[1]);
                    if (decodedOrig != null) activeBmp = decodedOrig;
                } else if (raw.getWidth() > cropped.getWidth() || raw.getHeight() > cropped.getHeight()) {
                    activeBmp = raw;
                }
            }
            long ts = System.currentTimeMillis();
            int curCount = getCustomSlotCount(c, SCOPE_SCENE);
            SharedPreferences.Editor ed = prefs(c).edit().putLong(sceneWallTsKey(s), ts);
            if (s > curCount) ed.putInt("custom_slot_count_" + SCOPE_SCENE, s);
            ed.apply();
            synchronized (cachedSceneWalls) {
                cachedSceneWalls.put(s, activeBmp);
                cachedSceneWallTs.put(s, ts);
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static int addCustomWallpaperSlot(Context c, String scope, Bitmap raw) {
        if (c == null || raw == null) return 1;
        int nextSlot = getCustomSlotCount(c, scope) + 1;
        // Reuse any empty slot first
        for (int i = 1; i < nextSlot; i++) {
            boolean exists = SCOPE_SCENE.equals(scope)
                    ? hasCustomSceneWallpaper(c, i)
                    : hasCustomClassicWallpaper(c, i);
            if (!exists) {
                nextSlot = i;
                break;
            }
        }
        if (SCOPE_SCENE.equals(scope)) {
            setCustomSceneWallpaper(c, nextSlot, raw);
        } else {
            setCustomClassicWallpaper(c, nextSlot, raw);
        }
        setActiveCustomSlot(c, scope, nextSlot);
        return nextSlot;
    }

    public static void removeCustomWallpaperSlot(Context c, String scope, int slot) {
        if (c == null || slot < 1) return;
        File f = SCOPE_SCENE.equals(scope) ? sceneWallFile(c, slot) : classicWallFile(c, slot);
        if (f.exists()) f.delete();
        File origF = SCOPE_SCENE.equals(scope) ? sceneWallOrigFile(c, slot) : classicWallOrigFile(c, slot);
        if (origF.exists()) origF.delete();
        if (SCOPE_SCENE.equals(scope)) {
            synchronized (cachedSceneWalls) {
                cachedSceneWalls.remove(slot);
                cachedSceneWallTs.remove(slot);
            }
            clearCustomSceneForeground(c, slot);
        } else {
            synchronized (cachedClassicWalls) {
                cachedClassicWalls.remove(slot);
                cachedClassicWallTsMap.remove(slot);
            }
            if (slot == 1) {
                cachedClassicWall = null;
                cachedClassicWallTs = -1L;
            }
        }
        // Recalculate highest existing slot
        int count = getCustomSlotCount(c, scope);
        int highest = 0;
        for (int i = 1; i <= count; i++) {
            boolean ex = SCOPE_SCENE.equals(scope)
                    ? hasCustomSceneWallpaper(c, i)
                    : hasCustomClassicWallpaper(c, i);
            if (ex) highest = i;
        }
        prefs(c).edit().putInt("custom_slot_count_" + scope, highest).apply();
        if (getActiveCustomSlot(c, scope) == slot && highest > 0) {
            for (int i = 1; i <= highest; i++) {
                boolean ex = SCOPE_SCENE.equals(scope)
                        ? hasCustomSceneWallpaper(c, i)
                        : hasCustomClassicWallpaper(c, i);
                if (ex) {
                    setActiveCustomSlot(c, scope, i);
                    break;
                }
            }
        }
    }

    public static Bitmap getCustomSceneWallpaper(Context c, int reqW, int reqH) {
        return getCustomSceneWallpaper(c, 1, reqW, reqH);
    }

    public static Bitmap getCustomSceneWallpaper(Context c, int slot, int reqW, int reqH) {
        if (c == null) return null;
        int s = Math.max(1, slot);
        long ts = getCustomSceneTimestamp(c, s);
        synchronized (cachedSceneWalls) {
            Bitmap cached = cachedSceneWalls.get(s);
            Long cTs = cachedSceneWallTs.get(s);
            if (cached != null && !cached.isRecycled() && cTs != null && cTs == ts) {
                return cached;
            }
        }
        boolean maxRes = isMaxResolutionWallpaperEnabled(c);
        File f = sceneWallFile(c, s);
        File orig = sceneWallOrigFile(c, s);
        File source = (maxRes && orig.exists() && orig.length() > 0) ? orig : f;
        if (!source.exists() || source.length() == 0) return null;
        try {
            int[] bounds = getPreferredWallpaperBounds(c);
            int targetW = maxRes ? Math.max(bounds[0], reqW) : Math.max(1280, reqW);
            int targetH = maxRes ? Math.max(bounds[1], reqH) : Math.max(720, reqH);
            Bitmap b = decodeBitmapFromFile(source, targetW, targetH);
            if (b != null) {
                synchronized (cachedSceneWalls) {
                    cachedSceneWalls.put(s, b);
                    cachedSceneWallTs.put(s, ts);
                }
            }
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean hasCustomSceneForeground(Context c, int slot) {
        if (c == null) return false;
        File f = sceneFgFile(c, slot);
        return f.exists() && f.length() > 0;
    }

    public static long getCustomSceneForegroundTimestamp(Context c, int slot) {
        return prefs(c).getLong(sceneFgTsKey(slot), 0L);
    }

    public static boolean setCustomSceneForeground(Context c, int slot, Bitmap raw) {
        if (c == null || raw == null) return false;
        int s = Math.max(1, slot);
        Bitmap cropped = scaleCenterCropOrFit(raw, 1920, 1080, true);
        File f = sceneFgFile(c, s);
        try (FileOutputStream fos = new FileOutputStream(f)) {
            cropped.compress(Bitmap.CompressFormat.PNG, 100, fos);
            fos.flush();
            long ts = System.currentTimeMillis();
            prefs(c).edit().putLong(sceneFgTsKey(s), ts).apply();
            synchronized (cachedSceneFgs) {
                cachedSceneFgs.put(s, cropped);
                cachedSceneFgTs.put(s, ts);
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void clearCustomSceneForeground(Context c, int slot) {
        if (c == null) return;
        int s = Math.max(1, slot);
        File f = sceneFgFile(c, s);
        if (f.exists()) f.delete();
        prefs(c).edit().putLong(sceneFgTsKey(s), System.currentTimeMillis()).apply();
        synchronized (cachedSceneFgs) {
            cachedSceneFgs.remove(s);
            cachedSceneFgTs.remove(s);
        }
    }

    public static Bitmap getCustomSceneForeground(Context c, int slot, int reqW, int reqH) {
        if (c == null) return null;
        int s = Math.max(1, slot);
        File f = sceneFgFile(c, s);
        if (!f.exists() || f.length() == 0) return null;
        long ts = getCustomSceneForegroundTimestamp(c, s);
        synchronized (cachedSceneFgs) {
            Bitmap cached = cachedSceneFgs.get(s);
            Long cTs = cachedSceneFgTs.get(s);
            if (cached != null && !cached.isRecycled() && cTs != null && cTs == ts) {
                return cached;
            }
        }
        try {
            boolean maxRes = isMaxResolutionWallpaperEnabled(c);
            int[] bounds = getPreferredWallpaperBounds(c);
            int targetW = maxRes ? Math.max(bounds[0], reqW) : Math.max(1280, reqW);
            int targetH = maxRes ? Math.max(bounds[1], reqH) : Math.max(720, reqH);
            Bitmap b = decodeBitmapFromFile(f, targetW, targetH);
            if (b != null) {
                synchronized (cachedSceneFgs) {
                    cachedSceneFgs.put(s, b);
                    cachedSceneFgTs.put(s, ts);
                }
            }
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean hasCustomClassicWallpaper(Context c) {
        return hasCustomClassicWallpaper(c, getActiveCustomSlot(c, SCOPE_CLASSIC));
    }

    public static boolean hasCustomClassicWallpaper(Context c, int slot) {
        if (c == null) return false;
        File f = classicWallFile(c, slot);
        return f.exists() && f.length() > 0;
    }

    public static boolean setCustomClassicWallpaper(Context c, Bitmap raw) {
        return setCustomClassicWallpaper(c, getActiveCustomSlot(c, SCOPE_CLASSIC), raw);
    }

    public static boolean setCustomClassicWallpaper(Context c, int slot, Bitmap raw) {
        if (c == null || raw == null) return false;
        int s = Math.max(1, slot);
        boolean maxRes = isMaxResolutionWallpaperEnabled(c);
        File origFile = classicWallOrigFile(c, s);
        savePickedOriginalIfPresent(c, origFile);
        Bitmap cropped = scaleCenterCropOrFit(raw, 1920, 1080, true);
        File f = classicWallFile(c, s);
        try (FileOutputStream fos = new FileOutputStream(f)) {
            cropped.compress(Bitmap.CompressFormat.JPEG, 92, fos);
            fos.flush();
            Bitmap activeBmp = cropped;
            if (maxRes) {
                int[] bounds = getPreferredWallpaperBounds(c);
                if (origFile.exists() && origFile.length() > 0) {
                    Bitmap decodedOrig = decodeBitmapFromFile(origFile, bounds[0], bounds[1]);
                    if (decodedOrig != null) activeBmp = decodedOrig;
                } else if (raw.getWidth() > cropped.getWidth() || raw.getHeight() > cropped.getHeight()) {
                    activeBmp = raw;
                }
            }
            long ts = System.currentTimeMillis();
            int curCount = getCustomSlotCount(c, SCOPE_CLASSIC);
            SharedPreferences.Editor ed = prefs(c).edit().putLong(classicWallTsKey(s), ts);
            if (s > curCount) ed.putInt("custom_slot_count_" + SCOPE_CLASSIC, s);
            ed.apply();
            synchronized (cachedClassicWalls) {
                cachedClassicWalls.put(s, activeBmp);
                cachedClassicWallTsMap.put(s, ts);
            }
            if (s == 1) {
                cachedClassicWall = activeBmp;
                cachedClassicWallTs = ts;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static Bitmap getCustomClassicWallpaper(Context c) {
        return getCustomClassicWallpaper(c, getActiveCustomSlot(c, SCOPE_CLASSIC));
    }

    public static Bitmap getCustomClassicWallpaper(Context c, int slot) {
        if (c == null) return null;
        int s = Math.max(1, slot);
        long ts = prefs(c).getLong(classicWallTsKey(s), 0L);
        synchronized (cachedClassicWalls) {
            Bitmap cached = cachedClassicWalls.get(s);
            Long cTs = cachedClassicWallTsMap.get(s);
            if (cached != null && !cached.isRecycled() && cTs != null && cTs == ts) {
                return cached;
            }
        }
        boolean maxRes = isMaxResolutionWallpaperEnabled(c);
        File f = classicWallFile(c, s);
        File orig = classicWallOrigFile(c, s);
        if (!f.exists() || f.length() == 0) {
            if (s != 1) {
                f = classicWallFile(c, 1);
                orig = classicWallOrigFile(c, 1);
            }
            if (!f.exists() || f.length() == 0) return null;
        }
        File source = (maxRes && orig.exists() && orig.length() > 0) ? orig : f;
        try {
            int[] bounds = getPreferredWallpaperBounds(c);
            Bitmap b = maxRes
                    ? decodeBitmapFromFile(source, bounds[0], bounds[1])
                    : decodeBitmapFromFile(source, 1280, 720);
            if (b != null) {
                synchronized (cachedClassicWalls) {
                    cachedClassicWalls.put(s, b);
                    cachedClassicWallTsMap.put(s, ts);
                }
            }
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------------------------------------------------------- Lock Screen Custom Wallpaper & Folder Shuffle

    private static File lockWallFile(Context c) {
        File dir = new File(c.getFilesDir(), "custom_wallpapers");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "lock_wallpaper.jpg");
    }

    private static File lockWallOrigFile(Context c) {
        File dir = new File(c.getFilesDir(), "custom_wallpapers");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "lock_wallpaper_orig.img");
    }

    public static boolean hasCustomLockWallpaper(Context c) {
        if (c == null) return false;
        File f = lockWallFile(c);
        return f.exists() && f.length() > 0;
    }

    public static boolean setCustomLockWallpaper(Context c, Bitmap raw) {
        if (c == null || raw == null) return false;
        boolean maxRes = isMaxResolutionWallpaperEnabled(c);
        File origFile = lockWallOrigFile(c);
        savePickedOriginalIfPresent(c, origFile);
        Bitmap cropped = scaleCenterCropOrFit(raw, 1920, 1080, true);
        File f = lockWallFile(c);
        try (FileOutputStream fos = new FileOutputStream(f)) {
            cropped.compress(Bitmap.CompressFormat.JPEG, 92, fos);
            fos.flush();
            Bitmap activeBmp = cropped;
            if (maxRes) {
                int[] bounds = getPreferredWallpaperBounds(c);
                if (origFile.exists() && origFile.length() > 0) {
                    Bitmap decodedOrig = decodeBitmapFromFile(origFile, bounds[0], bounds[1]);
                    if (decodedOrig != null) activeBmp = decodedOrig;
                } else if (raw.getWidth() > cropped.getWidth() || raw.getHeight() > cropped.getHeight()) {
                    activeBmp = raw;
                }
            }
            long ts = System.currentTimeMillis();
            prefs(c).edit().putLong("lock_wall_ts", ts).apply();
            cachedLockWall = activeBmp;
            cachedLockWallTs = ts;
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static long getCustomLockTimestamp(Context c) {
        if (c == null) return 0L;
        return prefs(c).getLong("lock_wall_ts", 0L);
    }

    public static Bitmap getCustomLockWallpaper(Context c, int reqW, int reqH) {
        if (c == null) return null;
        if (!isMaxResolutionWallpaperEnabled(c)) {
            return getCustomLockWallpaper(c);
        }
        long ts = prefs(c).getLong("lock_wall_ts", 0L);
        if (cachedLockWall != null && !cachedLockWall.isRecycled() && cachedLockWallTs == ts) {
            return cachedLockWall;
        }
        File orig = lockWallOrigFile(c);
        File f = lockWallFile(c);
        File source = (orig.exists() && orig.length() > 0) ? orig : f;
        if (!source.exists() || source.length() == 0) return null;
        try {
            int[] bounds = getPreferredWallpaperBounds(c);
            Bitmap b = decodeBitmapFromFile(source, Math.max(bounds[0], reqW), Math.max(bounds[1], reqH));
            if (b != null) {
                cachedLockWall = b;
                cachedLockWallTs = ts;
            }
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    public static Bitmap getCustomLockWallpaper(Context c) {
        if (c == null) return null;
        if (isMaxResolutionWallpaperEnabled(c)) {
            int[] bounds = getPreferredWallpaperBounds(c);
            return getCustomLockWallpaper(c, bounds[0], bounds[1]);
        }
        long ts = prefs(c).getLong("lock_wall_ts", 0L);
        if (cachedLockWall != null && !cachedLockWall.isRecycled() && cachedLockWallTs == ts) {
            return cachedLockWall;
        }
        File f = lockWallFile(c);
        if (!f.exists() || f.length() == 0) return null;
        try {
            Bitmap b = decodeBitmapFromFile(f, 1280, 720);
            if (b != null) {
                cachedLockWall = b;
                cachedLockWallTs = ts;
            }
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    public static void setWallpaperShuffleFolder(Context c, String scope, String folderPath) {
        if (c == null || scope == null) return;
        String clean = folderPath == null ? "" : folderPath.trim();
        prefs(c).edit()
                .putString("shuffle_folder_" + scope, clean)
                .putLong("shuffle_folder_ts_" + scope, System.currentTimeMillis())
                .apply();
        synchronized (folderDeckMap) {
            folderDeckMap.remove(scope);
            folderIndexMap.remove(scope);
            folderPathCacheMap.remove(scope);
            folderCurrentBmpMap.remove(scope);
            folderCurrentFileMap.remove(scope);
        }
    }

    public static String getWallpaperShuffleFolder(Context c, String scope) {
        if (c == null || scope == null) return "";
        String p = prefs(c).getString("shuffle_folder_" + scope, "");
        return p != null ? p : "";
    }

    public static boolean hasWallpaperShuffleFolder(Context c, String scope) {
        String path = getWallpaperShuffleFolder(c, scope);
        if (path.isEmpty()) return false;
        File dir = new File(path);
        return dir.exists() && dir.isDirectory() && countImagesInFolder(dir) > 0;
    }

    public static int countImagesInFolder(File dir) {
        return listFolderImages(dir).size();
    }

    public static boolean isFolderImageDisabled(Context c, String scope, String absPath) {
        if (c == null || scope == null || absPath == null) return false;
        java.util.Set<String> set = prefs(c).getStringSet("disabled_folder_imgs_" + scope, null);
        return set != null && set.contains(absPath);
    }

    public static void setFolderImageDisabled(Context c, String scope, String absPath, boolean disabled) {
        if (c == null || scope == null || absPath == null) return;
        SharedPreferences sp = prefs(c);
        String key = "disabled_folder_imgs_" + scope;
        java.util.Set<String> cur = sp.getStringSet(key, null);
        java.util.Set<String> next = cur != null ? new java.util.HashSet<>(cur) : new java.util.HashSet<>();
        if (disabled) next.add(absPath);
        else next.remove(absPath);
        sp.edit()
                .putStringSet(key, next)
                .putLong("shuffle_folder_ts_" + scope, System.currentTimeMillis())
                .apply();
        synchronized (folderDeckMap) {
            folderDeckMap.remove(scope);
            folderIndexMap.remove(scope);
            folderCurrentBmpMap.remove(scope);
        }
    }

    public static List<File> listEnabledFolderImages(Context c, String scope, File dir) {
        List<File> all = listFolderImages(dir);
        if (c == null || scope == null || all.isEmpty()) return all;
        java.util.Set<String> disabled = prefs(c).getStringSet("disabled_folder_imgs_" + scope, null);
        if (disabled == null || disabled.isEmpty()) return all;
        List<File> enabled = new ArrayList<>();
        for (File f : all) {
            if (!disabled.contains(f.getAbsolutePath())) {
                enabled.add(f);
            }
        }
        return enabled.isEmpty() ? all : enabled;
    }

    public static List<File> listFolderImages(File dir) {
        List<File> out = new ArrayList<>();
        if (dir == null || !dir.exists() || !dir.isDirectory()) return out;
        File[] children = dir.listFiles();
        if (children == null) return out;
        for (File f : children) {
            if (f == null || f.getName().startsWith(".")) continue;
            if (f.isFile() && matchesImageExtension(f.getName(), false)) {
                out.add(f);
            } else if (f.isDirectory()) {
                // Also include images 1 level deep inside the selected folder
                File[] sub = f.listFiles();
                if (sub != null) {
                    for (File sf : sub) {
                        if (sf != null && !sf.getName().startsWith(".")
                                && sf.isFile() && matchesImageExtension(sf.getName(), false)) {
                            out.add(sf);
                        }
                    }
                }
            }
            if (out.size() >= 500) break;
        }
        return out;
    }

    public static String getWallpaperShuffleFolderSummary(Context c, String scope) {
        String path = getWallpaperShuffleFolder(c, scope);
        if (path.isEmpty()) {
            return I18n.resourceString(c, R.string.text_not_selected);
        }
        File dir = new File(path);
        List<File> all = listFolderImages(dir);
        int count = all.size();
        if (count <= 0) {
            return dir.getName();
        }
        List<File> enabled = listEnabledFolderImages(c, scope, dir);
        if (enabled.size() < count) {
            return dir.getName() + " (" + enabled.size() + "/" + count + " " + I18n.resourceString(c, R.string.text_images) + ")";
        }
        return dir.getName() + " (" + count + " " + I18n.resourceString(c, R.string.text_images) + ")";
    }

    public static Bitmap getNextShuffledFolderBitmap(Context c, String scope, int reqW, int reqH, boolean advance) {
        if (c == null || scope == null) return null;
        String path = getWallpaperShuffleFolder(c, scope);
        if (path.isEmpty()) return null;
        File targetFile = null;
        synchronized (folderDeckMap) {
            if (!advance) {
                Bitmap cur = folderCurrentBmpMap.get(scope);
                if (cur != null && !cur.isRecycled()) {
                    return cur;
                }
            }
            List<File> deck = folderDeckMap.get(scope);
            String cachedPath = folderPathCacheMap.get(scope);
            if (deck == null || deck.isEmpty() || !path.equals(cachedPath)) {
                deck = listEnabledFolderImages(c, scope, new File(path));
                if (deck.isEmpty()) return null;
                Collections.shuffle(deck);
                folderDeckMap.put(scope, deck);
                folderPathCacheMap.put(scope, path);
                folderIndexMap.put(scope, 0);
            }
            int idx = folderIndexMap.containsKey(scope) ? folderIndexMap.get(scope) : 0;
            if (advance) {
                idx++;
                if (idx >= deck.size()) {
                    String lastFile = folderCurrentFileMap.get(scope);
                    Collections.shuffle(deck);
                    if (deck.size() > 1 && lastFile != null && deck.get(0).getAbsolutePath().equals(lastFile)) {
                        Collections.swap(deck, 0, deck.size() - 1);
                    }
                    idx = 0;
                }
                folderIndexMap.put(scope, idx);
            }
            if (idx >= 0 && idx < deck.size()) {
                targetFile = deck.get(idx);
            }
        }
        if (targetFile == null || !targetFile.exists()) return null;
        boolean maxRes = isMaxResolutionWallpaperEnabled(c);
        int[] bounds = getPreferredWallpaperBounds(c);
        int decW = maxRes ? Math.max(bounds[0], reqW) : Math.max(1280, reqW);
        int decH = maxRes ? Math.max(bounds[1], reqH) : Math.max(720, reqH);
        Bitmap raw = decodeBitmapFromFile(targetFile, decW, decH);
        if (raw == null) return null;
        Bitmap result;
        if (maxRes) {
            result = raw;
        } else {
            result = scaleCenterCropOrFit(raw, decW, decH, true);
            if (result != raw) raw.recycle();
        }
        synchronized (folderDeckMap) {
            folderCurrentBmpMap.put(scope, result);
            folderCurrentFileMap.put(scope, targetFile.getAbsolutePath());
        }
        return result;
    }

    // ---------------------------------------------------------------- Reddit Wallpapers Engine

    public static java.util.Set<String> getRedditSubreddits(Context c, String scope) {
        if (c == null || scope == null) return Collections.singleton("wallpapers");
        java.util.Set<String> raw = prefs(c).getStringSet("reddit_subs_" + scope, null);
        if (raw == null || raw.isEmpty()) {
            java.util.Set<String> def = new java.util.HashSet<>();
            def.add("wallpapers");
            def.add("EarthPorn");
            return def;
        }
        return new java.util.HashSet<>(raw);
    }

    public static List<String> getAllKnownRedditSubreddits(Context c, String scope) {
        List<String> out = new ArrayList<>(Arrays.asList(DEFAULT_REDDIT_SUBS));
        java.util.Set<String> selected = getRedditSubreddits(c, scope);
        for (String s : selected) {
            boolean exists = false;
            for (String d : out) {
                if (d.equalsIgnoreCase(s)) { exists = true; break; }
            }
            if (!exists) out.add(s);
        }
        return out;
    }

    private static void invalidateRedditDeckAndCache(Context c, String scope) {
        if (c != null && scope != null) {
            prefs(c).edit().putLong("reddit_wall_ts_" + scope, 0L).apply();
        }
        synchronized (redditUrlDeckMap) {
            redditUrlDeckMap.remove(scope);
            redditDeckIdxMap.remove(scope);
            redditLastUrlMap.remove(scope);
        }
        synchronized (redditBmpMap) {
            redditBmpMap.remove(scope);
            redditLastFetchMap.remove(scope);
        }
    }

    public static void toggleRedditSubreddit(Context c, String scope, String sub) {
        if (c == null || scope == null || sub == null) return;
        String clean = sub.trim().replaceFirst("^/?r/", "");
        if (clean.isEmpty()) return;
        java.util.Set<String> cur = getRedditSubreddits(c, scope);
        String match = null;
        for (String s : cur) {
            if (s.equalsIgnoreCase(clean)) { match = s; break; }
        }
        if (match != null) {
            if (cur.size() > 1) cur.remove(match);
        } else {
            cur.add(clean);
        }
        prefs(c).edit().putStringSet("reddit_subs_" + scope, cur).apply();
        invalidateRedditDeckAndCache(c, scope);
    }

    public static void addCustomRedditSubreddit(Context c, String scope, String sub) {
        if (c == null || scope == null || sub == null) return;
        String clean = sub.trim().replaceFirst("^/?r/", "").replaceAll("[^a-zA-Z0-9_]", "");
        if (clean.isEmpty()) return;
        java.util.Set<String> cur = getRedditSubreddits(c, scope);
        cur.add(clean);
        prefs(c).edit().putStringSet("reddit_subs_" + scope, cur).apply();
        invalidateRedditDeckAndCache(c, scope);
    }

    public static String getRedditSubredditsSummary(Context c, String scope) {
        java.util.Set<String> subs = getRedditSubreddits(c, scope);
        StringBuilder sb = new StringBuilder();
        int i = 0;
        for (String s : subs) {
            if (i > 0) sb.append(", ");
            sb.append("r/").append(s);
            i++;
            if (i >= 3 && subs.size() > 3) {
                sb.append(" +").append(subs.size() - 3);
                break;
            }
        }
        return sb.toString();
    }

    public static int getRedditIntervalMinutes(Context c, String scope) {
        if (c == null || scope == null) return 15;
        return prefs(c).getInt("reddit_interval_min_" + scope, 15);
    }

    public static void setRedditIntervalMinutes(Context c, String scope, int mins) {
        if (c == null || scope == null) return;
        prefs(c).edit().putInt("reddit_interval_min_" + scope, mins).apply();
    }

    public static void cycleRedditIntervalMinutes(Context c, String scope) {
        int cur = getRedditIntervalMinutes(c, scope);
        int next = REDDIT_INTERVAL_MINS[0];
        for (int i = 0; i < REDDIT_INTERVAL_MINS.length; i++) {
            if (REDDIT_INTERVAL_MINS[i] == cur) {
                next = REDDIT_INTERVAL_MINS[(i + 1) % REDDIT_INTERVAL_MINS.length];
                break;
            }
        }
        setRedditIntervalMinutes(c, scope, next);
    }

    public static String getRedditIntervalLabel(Context c, String scope) {
        int mins = getRedditIntervalMinutes(c, scope);
        if (mins >= 60 && mins % 60 == 0) {
            int hrs = mins / 60;
            return hrs + " " + I18n.resourceString(c, hrs == 1 ? R.string.unit_hour_one : R.string.unit_hour_other);
        }
        return mins + " " + I18n.resourceString(c, mins == 1 ? R.string.unit_minute_one : R.string.unit_minute_other);
    }

    public static boolean isRedditChangeDue(Context c, String scope) {
        if (c == null || scope == null) return false;
        long last = prefs(c).getLong("reddit_wall_ts_" + scope, 0L);
        long intervalMs = Math.max(1, getRedditIntervalMinutes(c, scope)) * 60_000L;
        return (System.currentTimeMillis() - last) >= intervalMs;
    }

    public static long getRedditWallpaperTimestamp(Context c, String scope) {
        if (c == null || scope == null) return 0L;
        return prefs(c).getLong("reddit_wall_ts_" + scope, 0L);
    }

    private static File redditCacheFile(Context c, String scope) {
        File dir = new File(c.getFilesDir(), "reddit_wallpapers");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "reddit_wall_" + scope + ".jpg");
    }

    private static File redditOrigCacheFile(Context c, String scope) {
        File dir = new File(c.getFilesDir(), "reddit_wallpapers");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "reddit_wall_" + scope + "_orig.img");
    }

    private static final java.util.Map<String, List<Runnable>> redditCallbacksMap = new java.util.HashMap<>();

    public static Bitmap getRedditWallpaperBitmap(Context c, String scope, int reqW, int reqH) {
        if (c == null || scope == null) return null;
        long now = System.currentTimeMillis();
        int intervalMin = getRedditIntervalMinutes(c, scope);
        long intervalMs = Math.max(1, intervalMin) * 60_000L;
        Long lastFetch;
        Bitmap mem;
        synchronized (redditBmpMap) {
            mem = redditBmpMap.get(scope);
            lastFetch = redditLastFetchMap.get(scope);
        }
        if (mem == null || mem.isRecycled()) {
            boolean maxRes = isMaxResolutionWallpaperEnabled(c);
            File orig = redditOrigCacheFile(c, scope);
            File f = redditCacheFile(c, scope);
            File source = (maxRes && orig.exists() && orig.length() > 0) ? orig : f;
            if (source.exists() && source.length() > 0) {
                int[] bounds = getPreferredWallpaperBounds(c);
                int targetW = maxRes ? Math.max(bounds[0], reqW) : Math.max(1280, reqW);
                int targetH = maxRes ? Math.max(bounds[1], reqH) : Math.max(720, reqH);
                Bitmap disk = decodeBitmapFromFile(source, targetW, targetH);
                if (disk != null) {
                    long diskTs = prefs(c).getLong("reddit_wall_ts_" + scope, source.lastModified());
                    synchronized (redditBmpMap) {
                        redditBmpMap.put(scope, disk);
                        if (lastFetch == null) redditLastFetchMap.put(scope, diskTs);
                    }
                    mem = disk;
                    lastFetch = diskTs;
                }
            }
        }
        if (mem == null || lastFetch == null || (now - lastFetch >= intervalMs)) {
            fetchNextRedditWallpaperAsync(c, scope, null);
        }
        return mem;
    }

    public static void fetchNextRedditWallpaperAsync(final Context c, final String scope, final Runnable onLoaded) {
        if (c == null || scope == null) return;
        synchronized (redditFetchingMap) {
            if (onLoaded != null) {
                List<Runnable> q = redditCallbacksMap.get(scope);
                if (q == null) {
                    q = new ArrayList<>();
                    redditCallbacksMap.put(scope, q);
                }
                q.add(onLoaded);
            }
            if (Boolean.TRUE.equals(redditFetchingMap.get(scope))) return;
            redditFetchingMap.put(scope, true);
        }
        final Context appCtx = c.getApplicationContext();
        new Thread(() -> {
            try {
                List<String> deck;
                int idx;
                synchronized (redditUrlDeckMap) {
                    deck = redditUrlDeckMap.get(scope);
                    idx = redditDeckIdxMap.containsKey(scope) ? redditDeckIdxMap.get(scope) : 0;
                }
                if (deck == null || deck.isEmpty() || idx >= deck.size()) {
                    deck = fetchRedditImageUrls(appCtx, scope);
                    Collections.shuffle(deck);
                    idx = 0;
                    synchronized (redditUrlDeckMap) {
                        redditUrlDeckMap.put(scope, deck);
                        redditDeckIdxMap.put(scope, 0);
                    }
                }
                byte[] rawBytes = null;
                Bitmap downloaded = null;
                String winningUrl = null;
                int attempts = 0;
                while (deck != null && idx < deck.size() && attempts < 10) {
                    String imgUrl = deck.get(idx);
                    idx++;
                    attempts++;
                    synchronized (redditUrlDeckMap) {
                        redditDeckIdxMap.put(scope, idx);
                    }
                    rawBytes = downloadWallpaperBytes(imgUrl);
                    Bitmap candidateBmp = decodeDownloadedWallpaperBytes(appCtx, rawBytes);
                    if (candidateBmp != null) {
                        if (candidateBmp.getWidth() < candidateBmp.getHeight()) {
                            candidateBmp.recycle();
                            continue;
                        }
                        downloaded = candidateBmp;
                        winningUrl = imgUrl;
                        break;
                    }
                }
                if (winningUrl != null) {
                    synchronized (redditUrlDeckMap) {
                        redditLastUrlMap.put(scope, winningUrl);
                    }
                }
                if (downloaded == null) {
                    // Fallback to curated landscape wallpapers if deck URLs failed
                    List<String> fallbackUrls = getFallbackRedditWallpaperUrls(isMaxResolutionWallpaperEnabled(appCtx));
                    Collections.shuffle(fallbackUrls);
                    for (int i = 0; i < Math.min(4, fallbackUrls.size()); i++) {
                        rawBytes = downloadWallpaperBytes(fallbackUrls.get(i));
                        downloaded = decodeDownloadedWallpaperBytes(appCtx, rawBytes);
                        if (downloaded != null) break;
                    }
                }
                if (downloaded != null) {
                    boolean maxRes = isMaxResolutionWallpaperEnabled(appCtx);
                    File origOut = redditOrigCacheFile(appCtx, scope);
                    if (rawBytes != null && rawBytes.length > 0) {
                        try (FileOutputStream fos = new FileOutputStream(origOut)) {
                            fos.write(rawBytes);
                            fos.flush();
                        } catch (Throwable ignored) {
                            if (origOut.exists()) origOut.delete();
                        }
                    } else if (origOut.exists()) {
                        origOut.delete();
                    }
                    Bitmap cropped = scaleCenterCropOrFit(downloaded, 1920, 1080, true);
                    File out = redditCacheFile(appCtx, scope);
                    try (FileOutputStream fos = new FileOutputStream(out)) {
                        cropped.compress(Bitmap.CompressFormat.JPEG, 92, fos);
                        fos.flush();
                    }
                    Bitmap activeBmp;
                    if (maxRes) {
                        activeBmp = downloaded;
                        if (cropped != downloaded) cropped.recycle();
                    } else {
                        activeBmp = cropped;
                        if (cropped != downloaded) downloaded.recycle();
                    }
                    long ts = System.currentTimeMillis();
                    prefs(appCtx).edit().putLong("reddit_wall_ts_" + scope, ts).apply();
                    synchronized (redditBmpMap) {
                        redditBmpMap.put(scope, activeBmp);
                        redditLastFetchMap.put(scope, ts);
                    }
                    final List<Runnable> toRun;
                    synchronized (redditFetchingMap) {
                        List<Runnable> q = redditCallbacksMap.remove(scope);
                        toRun = q != null ? new ArrayList<>(q) : Collections.emptyList();
                    }
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                        for (Runnable r : toRun) {
                            try { r.run(); } catch (Throwable ignored) {}
                        }
                        MainActivity act = MainActivity.activeInstance;
                        if (act != null) {
                            if (SCOPE_SCENE.equals(scope) && Scenes.isScenesLook(act) && act.sceneHome != null) {
                                act.sceneHome.sceneView.onRedditWallpaperUpdated();
                            } else if (SCOPE_CLASSIC.equals(scope) && !Scenes.isScenesLook(act)) {
                                act.setWallpaper(act.wallStyle);
                            }
                        }
                    });
                }
            } catch (Throwable ignored) {
            } finally {
                synchronized (redditFetchingMap) {
                    redditFetchingMap.put(scope, false);
                }
            }
        }, "reddit-wallpaper-fetch").start();
    }

    private static String extractRedditPostImageUrl(Context c, org.json.JSONObject post) {
        if (post == null || post.optBoolean("over_18", false) || post.optBoolean("nsfw", false)) {
            return null;
        }
        String candidate = null;
        boolean landscapeOk = true;
        org.json.JSONObject preview = post.optJSONObject("preview");
        if (preview != null) {
            org.json.JSONArray imgs = preview.optJSONArray("images");
            if (imgs != null && imgs.length() > 0) {
                org.json.JSONObject firstImg = imgs.optJSONObject(0);
                if (firstImg != null) {
                    org.json.JSONObject source = firstImg.optJSONObject("source");
                    if (source != null) {
                        int w = source.optInt("width", 0);
                        int h = source.optInt("height", 0);
                        if (w >= 1000 && w >= h) {
                            candidate = source.optString("url", "");
                        } else if (w > 0 && h > 0) {
                            landscapeOk = false;
                        }
                    }
                }
            }
        }
        if (!landscapeOk) return null;
        String directUrl = post.optString("url_overridden_by_dest", post.optString("url", ""));
        String lower = directUrl.toLowerCase(java.util.Locale.US);
        boolean isDirectImage = lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                || lower.endsWith(".png") || lower.endsWith(".webp")
                || lower.contains("i.redd.it/") || lower.contains("i.imgur.com/");
        if (isDirectImage && !directUrl.isEmpty()) {
            candidate = directUrl;
        }
        return (candidate != null && !candidate.isEmpty()) ? candidate.replace("&amp;", "&") : null;
    }

    private static List<String> fetchRedditImageUrls(Context c, String scope) {
        java.util.LinkedHashSet<String> dedup = new java.util.LinkedHashSet<>();
        List<String> cleanSubs = new ArrayList<>();
        for (String rawSub : getRedditSubreddits(c, scope)) {
            if (rawSub == null) continue;
            String s = rawSub.trim().replaceFirst("^/?r/", "").replaceAll("[^a-zA-Z0-9_]", "");
            if (!s.isEmpty() && !cleanSubs.contains(s)) cleanSubs.add(s);
        }
        if (cleanSubs.isEmpty()) {
            cleanSubs.add("wallpapers");
            cleanSubs.add("EarthPorn");
        }
        Collections.shuffle(cleanSubs);
        int subLimit = Math.min(4, cleanSubs.size());
        for (int sIdx = 0; sIdx < subLimit; sIdx++) {
            String sub = cleanSubs.get(sIdx);
            String encSub;
            try {
                encSub = java.net.URLEncoder.encode(sub, "UTF-8");
            } catch (Exception e) {
                encSub = sub;
            }
            String[] endpoints = {
                "https://arctic-shift.photon-reddit.com/api/posts/search?subreddit=" + sub.toLowerCase(java.util.Locale.US) + "&limit=40",
                "https://api.pullpush.io/reddit/search/submission/?subreddit=" + encSub + "&size=40&sort=desc",
                "https://meme-api.com/gimme/" + encSub + "/25",
                "https://www.reddit.com/r/" + encSub + "/hot.json?raw_json=1&limit=40"
            };
            for (String apiUrl : endpoints) {
                int beforeCount = dedup.size();
                java.net.HttpURLConnection conn = null;
                try {
                    conn = (java.net.HttpURLConnection) new java.net.URL(apiUrl).openConnection();
                    conn.setInstanceFollowRedirects(true);
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(8000);
                    conn.setRequestProperty("User-Agent",
                            "android:com.techgenius.tvoslauncher:v2.3.0 (by /u/tvoslauncher)");
                    conn.setRequestProperty("Accept", "application/json,text/plain,*/*");
                    if (conn.getResponseCode() != 200) continue;
                    byte[] bytes;
                    try (InputStream in = conn.getInputStream()) {
                        bytes = Suggestions.readAll(in);
                    }
                    String raw = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
                    if (raw.trim().startsWith("<")) continue;
                    org.json.JSONObject root = new org.json.JSONObject(raw);
                    org.json.JSONArray dataArr = root.optJSONArray("data");
                    org.json.JSONArray memesArr = root.optJSONArray("memes");
                    org.json.JSONObject dataObj = root.optJSONObject("data");
                    org.json.JSONArray childrenArr = dataObj != null ? dataObj.optJSONArray("children") : null;
                    if (dataArr != null) {
                        for (int i = 0; i < dataArr.length(); i++) {
                            String u = extractRedditPostImageUrl(c, dataArr.optJSONObject(i));
                            if (u != null) dedup.add(u);
                        }
                    } else if (memesArr != null) {
                        for (int i = 0; i < memesArr.length(); i++) {
                            String u = extractRedditPostImageUrl(c, memesArr.optJSONObject(i));
                            if (u != null) dedup.add(u);
                        }
                    } else if (childrenArr != null) {
                        for (int i = 0; i < childrenArr.length(); i++) {
                            org.json.JSONObject wrap = childrenArr.optJSONObject(i);
                            String u = extractRedditPostImageUrl(c, wrap != null ? wrap.optJSONObject("data") : null);
                            if (u != null) dedup.add(u);
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (conn != null) conn.disconnect();
                }
                if (dedup.size() > beforeCount) break;
            }
        }
        String lastUrl;
        synchronized (redditUrlDeckMap) {
            lastUrl = redditLastUrlMap.get(scope);
        }
        if (lastUrl != null && dedup.size() > 1) {
            dedup.remove(lastUrl);
        }
        List<String> urls = new ArrayList<>(dedup);
        if (urls.isEmpty()) {
            urls.addAll(getFallbackRedditWallpaperUrls(isMaxResolutionWallpaperEnabled(c)));
        }
        return urls;
    }

    private static List<String> getFallbackRedditWallpaperUrls(boolean maxRes) {
        String q = maxRes ? "?w=3840&q=95&fit=crop" : "?w=1920&q=85&fit=crop";
        return new ArrayList<>(Arrays.asList(
            "https://images.unsplash.com/photo-1506744038136-46273834b3fb" + q,
            "https://images.unsplash.com/photo-1470071459604-3b5ec3a7fe05" + q,
            "https://images.unsplash.com/photo-1464822759023-fed622ff2c3b" + q,
            "https://images.unsplash.com/photo-1519681393784-d120267933ba" + q,
            "https://images.unsplash.com/photo-1477959858617-67f85cf4f1df" + q,
            "https://images.unsplash.com/photo-1451187580459-43490279c0fa" + q,
            "https://images.unsplash.com/photo-1493246507139-91e8fad9978e" + q,
            "https://images.unsplash.com/photo-1507525428034-b723cf961d3e" + q
        ));
    }

    private static byte[] downloadWallpaperBytes(String urlStr) {
        java.net.HttpURLConnection conn = null;
        try {
            conn = (java.net.HttpURLConnection) new java.net.URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");
            byte[] data;
            try (InputStream in = conn.getInputStream()) {
                data = Suggestions.readAll(in);
            }
            return (data != null && data.length >= 1024) ? data : null;
        } catch (Throwable t) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static Bitmap decodeDownloadedWallpaperBytes(Context c, byte[] data) {
        if (data == null || data.length < 1024) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            boolean maxRes = isMaxResolutionWallpaperEnabled(c);
            int[] maxDim = maxRes ? getPreferredWallpaperBounds(c)
                    : isWeakBox(c) ? new int[]{1280, 720} : new int[]{2560, 1440};
            int sample = 1;
            if (maxRes) {
                while (bounds.outWidth / (sample * 2) >= maxDim[0]
                        && bounds.outHeight / (sample * 2) >= maxDim[1]) {
                    sample *= 2;
                }
                while (bounds.outWidth / sample > 4096 || bounds.outHeight / sample > 4096) {
                    sample *= 2;
                }
            } else {
                while (bounds.outWidth / sample > maxDim[0] || bounds.outHeight / sample > maxDim[1]) {
                    sample *= 2;
                }
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean isRedditWallpaperActiveOnCurrentLook(Context c) {
        if (c == null) return false;
        String scope = Scenes.isScenesLook(c) ? SCOPE_SCENE : SCOPE_CLASSIC;
        return isCustomWallpaperEnabled(c, scope)
                && getCustomWallpaperSubMode(c, scope) == CUSTOM_MODE_REDDIT;
    }

    public static void skipToNextRedditWallpaperOnCurrentLook(Context c, Runnable onUpdated) {
        if (c == null) return;
        String scope = Scenes.isScenesLook(c) ? SCOPE_SCENE : SCOPE_CLASSIC;
        fetchNextRedditWallpaperAsync(c, scope, onUpdated);
    }

    private static Bitmap scaleCenterCropOrFit(Bitmap src, int targetW, int targetH, boolean centerCrop) {
        int sw = src.getWidth();
        int sh = src.getHeight();
        if (sw <= 0 || sh <= 0) return src;
        if (centerCrop) {
            float scale = Math.max(targetW / (float) sw, targetH / (float) sh);
            float dw = sw * scale;
            float dh = sh * scale;
            Bitmap out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            float dx = (targetW - dw) * 0.5f;
            float dy = (targetH - dh) * 0.5f;
            c.drawBitmap(src, null, new RectF(dx, dy, dx + dw, dy + dh), p);
            return out;
        } else {
            if (sw <= targetW && sh <= targetH) {
                return src.copy(Bitmap.Config.ARGB_8888, false);
            }
            float scale = Math.min(targetW / (float) sw, targetH / (float) sh);
            int nw = Math.max(1, Math.round(sw * scale));
            int nh = Math.max(1, Math.round(sh * scale));
            return Bitmap.createScaledBitmap(src, nw, nh, true);
        }
    }

    // ---------------------------------------------------------------- Image & .ICO Decoding

    public static Bitmap decodeImageOrIco(File file, int maxW, int maxH) {
        if (file == null || !file.exists() || !file.isFile()) return null;
        String name = file.getName().toLowerCase(Locale.US);
        if (name.endsWith(".ico")) {
            try {
                byte[] bytes = readFileBytes(file, 16 * 1024 * 1024);
                Bitmap ico = decodeIcoBytes(bytes);
                if (ico != null) return ico;
            } catch (Throwable ignored) {
            }
        }
        Bitmap b = decodeBitmapFromFile(file, maxW, maxH);
        if (b != null) return b;
        // Fallback: try ICO parser in case extension was wrong or BitmapFactory failed on .ico
        try {
            byte[] bytes = readFileBytes(file, 16 * 1024 * 1024);
            return decodeIcoBytes(bytes);
        } catch (Throwable t) {
            return null;
        }
    }

    public static Bitmap decodeImageOrIcoFromUri(Context c, Uri uri, int maxW, int maxH) {
        if (c == null || uri == null) return null;
        try (InputStream is = c.getContentResolver().openInputStream(uri)) {
            if (is == null) return null;
            byte[] bytes = readStreamBytes(is, 20 * 1024 * 1024);
            if (bytes == null || bytes.length == 0) return null;
            Bitmap ico = decodeIcoBytes(bytes);
            if (ico != null) return ico;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= maxW && bounds.outHeight / (sample * 2) >= maxH) {
                sample *= 2;
            }
            while (bounds.outWidth / sample > 4096 || bounds.outHeight / sample > 4096) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Bitmap decodeBitmapFromFile(File f, int maxW, int maxH) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= maxW && bounds.outHeight / (sample * 2) >= maxH) {
                sample *= 2;
            }
            while (bounds.outWidth / sample > 4096 || bounds.outHeight / sample > 4096) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] readFileBytes(File f, int maxBytes) throws Exception {
        long len = f.length();
        if (len <= 0 || len > maxBytes) return null;
        byte[] data = new byte[(int) len];
        try (FileInputStream fis = new FileInputStream(f)) {
            int off = 0;
            while (off < data.length) {
                int r = fis.read(data, off, data.length - off);
                if (r <= 0) break;
                off += r;
            }
        }
        return data;
    }

    private static byte[] readStreamBytes(InputStream is, int maxBytes) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int total = 0;
        int r;
        while ((r = is.read(buf)) > 0) {
            total += r;
            if (total > maxBytes) break;
            bos.write(buf, 0, r);
        }
        return bos.toByteArray();
    }

    /**
     * Pure-Java Windows .ICO decoder: picks the highest-resolution directory entry and decodes
     * either embedded PNG data or BMP DIB (32-bit BGRA, 24-bit BGR, 8-bit / 4-bit / 1-bit paletted).
     */
    public static Bitmap decodeIcoBytes(byte[] data) {
        if (data == null || data.length < 22) return null;
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int reserved = buf.getShort(0) & 0xFFFF;
        int type = buf.getShort(2) & 0xFFFF;
        int count = buf.getShort(4) & 0xFFFF;
        if (reserved != 0 || (type != 1 && type != 2) || count <= 0 || count > 256) {
            return null;
        }
        int bestOffset = -1;
        int bestSize = -1;
        int bestScore = -1;
        for (int i = 0; i < count; i++) {
            int dirPos = 6 + i * 16;
            if (dirPos + 16 > data.length) break;
            int w = data[dirPos] & 0xFF;
            if (w == 0) w = 256;
            int h = data[dirPos + 1] & 0xFF;
            if (h == 0) h = 256;
            int bpp = buf.getShort(dirPos + 6) & 0xFFFF;
            int bytesInRes = buf.getInt(dirPos + 8);
            int imgOffset = buf.getInt(dirPos + 12);
            if (imgOffset < 0 || bytesInRes <= 0 || imgOffset + bytesInRes > data.length) continue;
            int score = w * h * Math.max(1, bpp);
            if (score > bestScore) {
                bestScore = score;
                bestOffset = imgOffset;
                bestSize = bytesInRes;
            }
        }
        if (bestOffset < 0 || bestSize <= 0) return null;

        // 1. Check if payload is a PNG (89 50 4E 47) or standard image BitmapFactory can decode
        Bitmap direct = BitmapFactory.decodeByteArray(data, bestOffset, bestSize);
        if (direct != null) return direct;

        // 2. Parse BMP BITMAPINFOHEADER inside ICO
        if (bestSize < 40) return null;
        int hdrSize = buf.getInt(bestOffset);
        if (hdrSize < 40 || bestOffset + hdrSize > data.length) return null;
        int width = buf.getInt(bestOffset + 4);
        int heightTotal = buf.getInt(bestOffset + 8);
        int height = Math.abs(heightTotal) / 2; // ICO height is doubled (XOR + AND masks)
        if (height <= 0 || width <= 0 || width > 2048 || height > 2048) return null;
        int bpp = buf.getShort(bestOffset + 14) & 0xFFFF;
        int compression = buf.getInt(bestOffset + 16);
        int colorsUsed = buf.getInt(bestOffset + 32);
        if (compression != 0) return null;

        int paletteEntries = 0;
        if (bpp <= 8) {
            paletteEntries = colorsUsed > 0 ? colorsUsed : (1 << bpp);
        }
        int paletteOffset = bestOffset + hdrSize;
        int pixelOffset = paletteOffset + paletteEntries * 4;
        if (pixelOffset > bestOffset + bestSize) return null;

        int[] palette = null;
        if (paletteEntries > 0) {
            palette = new int[paletteEntries];
            for (int i = 0; i < paletteEntries && paletteOffset + i * 4 + 3 < data.length; i++) {
                int b = data[paletteOffset + i * 4] & 0xFF;
                int g = data[paletteOffset + i * 4 + 1] & 0xFF;
                int r = data[paletteOffset + i * 4 + 2] & 0xFF;
                palette[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }

        int rowStride = ((width * bpp + 31) / 32) * 4;
        int xorBytes = rowStride * height;
        int andRowStride = ((width + 31) / 32) * 4;
        int andOffset = pixelOffset + xorBytes;

        int[] pixels = new int[width * height];
        boolean hasAnyAlpha = false;

        for (int y = 0; y < height; y++) {
            int srcY = heightTotal > 0 ? (height - 1 - y) : y;
            int rowPos = pixelOffset + srcY * rowStride;
            if (rowPos + rowStride > data.length) break;
            for (int x = 0; x < width; x++) {
                int argb = 0xFF000000;
                if (bpp == 32) {
                    int p = rowPos + x * 4;
                    int b = data[p] & 0xFF;
                    int g = data[p + 1] & 0xFF;
                    int r = data[p + 2] & 0xFF;
                    int a = data[p + 3] & 0xFF;
                    if (a > 0) hasAnyAlpha = true;
                    argb = (a << 24) | (r << 16) | (g << 8) | b;
                } else if (bpp == 24) {
                    int p = rowPos + x * 3;
                    int b = data[p] & 0xFF;
                    int g = data[p + 1] & 0xFF;
                    int r = data[p + 2] & 0xFF;
                    argb = 0xFF000000 | (r << 16) | (g << 8) | b;
                } else if (bpp == 8 && palette != null) {
                    int idx = data[rowPos + x] & 0xFF;
                    if (idx < palette.length) argb = palette[idx];
                } else if (bpp == 4 && palette != null) {
                    int byteVal = data[rowPos + (x >> 1)] & 0xFF;
                    int idx = (x & 1) == 0 ? (byteVal >> 4) : (byteVal & 0x0F);
                    if (idx < palette.length) argb = palette[idx];
                } else if (bpp == 1 && palette != null) {
                    int byteVal = data[rowPos + (x >> 3)] & 0xFF;
                    int idx = (byteVal >> (7 - (x & 7))) & 1;
                    if (idx < palette.length) argb = palette[idx];
                }

                // Apply 1-bit AND transparency mask if not 32-bit with alpha
                if (bpp < 32 && andOffset + (srcY * andRowStride) + (x >> 3) < data.length) {
                    int maskByte = data[andOffset + (srcY * andRowStride) + (x >> 3)] & 0xFF;
                    int maskBit = (maskByte >> (7 - (x & 7))) & 1;
                    if (maskBit == 1) {
                        argb = 0x00000000;
                    }
                }
                pixels[y * width + x] = argb;
            }
        }

        if (bpp == 32 && !hasAnyAlpha) {
            for (int i = 0; i < pixels.length; i++) {
                pixels[i] |= 0xFF000000;
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888);
    }

    // ---------------------------------------------------------------- File Selector Dialog

    public static void ensureStoragePermissions(Activity a) {
        if (a == null) return;
        // Also grant silently via LocalAdb if paired and in Persistent ADB Mode or ADB WiFi Mode
        if (LocalAdb.isPaired(a)
                && (LocalAdb.getAdbMode(a) == LocalAdb.ADB_MODE_PERSISTENT
                    || LocalAdb.getAdbMode(a) == LocalAdb.ADB_MODE_WIFI)) {
            new Thread(() -> {
                try {
                    String pkg = a.getPackageName();
                    LocalAdb.execShellOutput(a,
                            "pm grant " + pkg + " android.permission.READ_EXTERNAL_STORAGE 2>/dev/null; "
                            + "pm grant " + pkg + " android.permission.WRITE_EXTERNAL_STORAGE 2>/dev/null; "
                            + "pm grant " + pkg + " android.permission.READ_MEDIA_IMAGES 2>/dev/null; "
                            + "appops set " + pkg + " MANAGE_EXTERNAL_STORAGE allow 2>/dev/null; "
                            + "appops set " + pkg + " READ_EXTERNAL_STORAGE allow 2>/dev/null; "
                            + "appops set " + pkg + " READ_MEDIA_IMAGES allow 2>/dev/null");
                } catch (Throwable ignored) {
                }
            }).start();
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                if (a.checkSelfPermission("android.permission.READ_MEDIA_IMAGES") != PackageManager.PERMISSION_GRANTED) {
                    a.requestPermissions(new String[]{"android.permission.READ_MEDIA_IMAGES", "android.permission.READ_EXTERNAL_STORAGE"}, 9402);
                }
            } else {
                if (a.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
                        || a.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                    a.requestPermissions(new String[]{
                            android.Manifest.permission.READ_EXTERNAL_STORAGE,
                            android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                    }, 9402);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean onActivityResult(int reqCode, int resCode, Intent data) {
        if (reqCode != REQ_SYSTEM_FILE_PICKER) return false;
        PendingSystemPick pick = pendingSystemPick;
        pendingSystemPick = null;
        if (pick == null || resCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            return true;
        }
        Uri uri = data.getData();
        new Thread(() -> {
            Bitmap b = decodeImageOrIcoFromUri(pick.activity, uri, pick.maxW, pick.maxH);
            pick.activity.runOnUiThread(() -> {
                if (b != null) {
                    pendingPickedFile = null;
                    pendingPickedUri = uri;
                    try {
                        pick.callback.onImagePicked(b);
                    } finally {
                        pendingPickedFile = null;
                        pendingPickedUri = null;
                    }
                } else {
                    android.widget.Toast.makeText(pick.activity,
                            I18n.resourceString(pick.activity, R.string.text_could_not_load_selected_image),
                            android.widget.Toast.LENGTH_SHORT).show();
                }
            });
        }, "decode-uri").start();
        return true;
    }

    public static void showImageFilePicker(
            Activity activity,
            String title,
            boolean allowIco,
            int maxW,
            int maxH,
            String resetLabel,
            Runnable onReset,
            ImagePickedCallback callback) {
        if (activity == null || activity.isFinishing()) return;
        ensureStoragePermissions(activity);
        showDirectoryBrowser(activity, title, null, allowIco, maxW, maxH, resetLabel, onReset, callback);
    }

    private static Map<String, File> getStorageRoots(Context c) {
        Map<String, File> roots = new LinkedHashMap<>();
        File ext = Environment.getExternalStorageDirectory();
        if (ext == null || !ext.exists()) {
            ext = new File("/storage/emulated/0");
        }
        if (!ext.exists()) {
            ext = new File("/sdcard");
        }
        if (ext.exists()) {
            File dl = new File(ext, "Download");
            if (dl.exists() && dl.isDirectory()) roots.put("\ud83d\udce5  " + I18n.resourceString(c, R.string.text_download) + " (" + dl.getAbsolutePath() + ")", dl);
            File pics = new File(ext, "Pictures");
            if (pics.exists() && pics.isDirectory()) roots.put("\ud83d\uddbc\ufe0f  " + I18n.resourceString(c, R.string.text_pictures) + " (" + pics.getAbsolutePath() + ")", pics);
            File dcim = new File(ext, "DCIM");
            if (dcim.exists() && dcim.isDirectory()) roots.put("📷  DCIM (" + dcim.getAbsolutePath() + ")", dcim);
            roots.put("\ud83d\udcbe  " + I18n.resourceString(c, R.string.text_internal_storage) + " (" + ext.getAbsolutePath() + ")", ext);
        }
        // Check USB drives in /storage and /mnt/media_rw
        String[] mountParents = {"/storage", "/mnt/media_rw", "/mnt/usb", "/mnt/usb_storage"};
        for (String mp : mountParents) {
            File parent = new File(mp);
            File[] children = parent.listFiles();
            if (children == null) continue;
            for (File ch : children) {
                String n = ch.getName();
                if ("emulated".equals(n) || "self".equals(n) || "enc_emulated".equals(n)) continue;
                if (ch.isDirectory() && ch.canRead()) {
                    roots.put("\ud83d\udd0c  " + I18n.resourceString(c, R.string.text_usb_storage) + " (" + ch.getAbsolutePath() + ")", ch);
                }
            }
        }
        return roots;
    }

    private static boolean matchesImageExtension(String name, boolean allowIco) {
        String low = name.toLowerCase(Locale.US);
        if (low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".png")) return true;
        return allowIco && low.endsWith(".ico");
    }

    private static void showDirectoryBrowser(
            Activity activity,
            String title,
            File currentDir,
            boolean allowIco,
            int maxW,
            int maxH,
            String resetLabel,
            Runnable onReset,
            ImagePickedCallback callback) {
        if (activity == null || activity.isFinishing()) return;

        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();

        if (currentDir == null) {
            if (resetLabel != null && onReset != null) {
                labels.add("↺  " + resetLabel);
                actions.add(onReset);
            }
            Map<String, File> roots = getStorageRoots(activity);
            for (Map.Entry<String, File> entry : roots.entrySet()) {
                final File dir = entry.getValue();
                labels.add(entry.getKey());
                actions.add(() -> showDirectoryBrowser(activity, title, dir, allowIco, maxW, maxH, resetLabel, onReset, callback));
            }
            labels.add("📂  " + I18n.resourceString(activity, R.string.text_open_system_file_picker));
            actions.add(() -> {
                try {
                    pendingSystemPick = new PendingSystemPick(activity, allowIco, maxW, maxH, callback);
                    Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                    intent.setType("image/*");
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    activity.startActivityForResult(
                            Intent.createChooser(intent, title),
                            REQ_SYSTEM_FILE_PICKER);
                } catch (Throwable t) {
                    pendingSystemPick = null;
                    android.widget.Toast.makeText(activity,
                            I18n.resourceString(activity, R.string.text_no_system_file_picker_available_on_this),
                            android.widget.Toast.LENGTH_SHORT).show();
                }
            });
            if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                labels.add("🔓  " + I18n.resourceString(activity, R.string.text_grant_all_files_access));
                actions.add(() -> {
                    try {
                        Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + activity.getPackageName()));
                        activity.startActivity(i);
                    } catch (Throwable t) {
                        try {
                            activity.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        } else {
            labels.add("⬆️  .. (" + I18n.resourceString(activity, R.string.text_back_to_folders) + ")");
            actions.add(() -> {
                File parent = currentDir.getParentFile();
                if (parent != null && parent.canRead() && !currentDir.getAbsolutePath().equals("/storage/emulated/0")
                        && !currentDir.getAbsolutePath().equals("/sdcard")) {
                    showDirectoryBrowser(activity, title, parent, allowIco, maxW, maxH, resetLabel, onReset, callback);
                } else {
                    showDirectoryBrowser(activity, title, null, allowIco, maxW, maxH, resetLabel, onReset, callback);
                }
            });

            File[] files = currentDir.listFiles();
            if (files != null && files.length > 0) {
                List<File> dirs = new ArrayList<>();
                List<File> imgs = new ArrayList<>();
                for (File f : files) {
                    if (f.getName().startsWith(".")) continue;
                    if (f.isDirectory()) {
                        dirs.add(f);
                    } else if (f.isFile() && matchesImageExtension(f.getName(), allowIco)) {
                        imgs.add(f);
                    }
                }
                Collections.sort(dirs, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
                Collections.sort(imgs, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));

                for (File d : dirs) {
                    labels.add("📁  " + d.getName());
                    actions.add(() -> showDirectoryBrowser(activity, title, d, allowIco, maxW, maxH, resetLabel, onReset, callback));
                }
                for (File img : imgs) {
                    long kb = Math.max(1L, img.length() / 1024L);
                    labels.add("🖼️  " + img.getName() + "  (" + kb + " KB)");
                    actions.add(() -> {
                        new Thread(() -> {
                            Bitmap decoded = decodeImageOrIco(img, maxW, maxH);
                            activity.runOnUiThread(() -> {
                                if (decoded != null) {
                                    pendingPickedUri = null;
                                    pendingPickedFile = img;
                                    try {
                                        callback.onImagePicked(decoded);
                                    } finally {
                                        pendingPickedFile = null;
                                        pendingPickedUri = null;
                                    }
                                } else {
                                    android.widget.Toast.makeText(activity,
                                            I18n.resourceString(activity, R.string.text_could_not_decode_image_file),
                                            android.widget.Toast.LENGTH_SHORT).show();
                                }
                            });
                        }, "decode-file").start();
                    });
                }
            }
            if (labels.size() == 1) {
                String exts = allowIco ? ".jpg, .jpeg, .png, .ico" : ".jpg, .jpeg, .png";
                labels.add("ℹ️  " + I18n.resourceString(activity, R.string.folder_no_image_files, exts));
                actions.add(() -> showDirectoryBrowser(activity, title, currentDir, allowIco, maxW, maxH, resetLabel, onReset, callback));
            }
        }

        String dlgTitle = currentDir == null
                ? title + " (" + (allowIco ? "JPG, PNG, ICO" : "JPG, PNG") + ")"
                : currentDir.getAbsolutePath();

        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(dlgTitle)
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which >= 0 && which < actions.size()) {
                        actions.get(which).run();
                    }
                })
                .setNegativeButton(I18n.resourceString(activity, R.string.text_cancel), null)
                .show();
    }

    public interface SimpleFolderPickedCallback {
        void onFolderSelected(File folder);
    }

    public static void showFolderPicker(
            Activity activity,
            String scope,
            String title,
            SimpleFolderPickedCallback callback) {
        showFolderPicker(activity, title, (folder, count) -> {
            if (folder != null) {
                setWallpaperShuffleFolder(activity, scope, folder.getAbsolutePath());
                if (callback != null) callback.onFolderSelected(folder);
            }
        });
    }

    public static void showFolderPicker(
            Activity activity,
            String title,
            FolderPickedCallback callback) {
        if (activity == null || activity.isFinishing()) return;
        ensureStoragePermissions(activity);
        showFolderBrowser(activity, title, null, callback);
    }

    private static void showFolderBrowser(
            Activity activity,
            String title,
            File currentDir,
            FolderPickedCallback callback) {
        if (activity == null || activity.isFinishing()) return;

        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();

        if (currentDir == null) {
            Map<String, File> roots = getStorageRoots(activity);
            for (Map.Entry<String, File> entry : roots.entrySet()) {
                final File dir = entry.getValue();
                labels.add(entry.getKey());
                actions.add(() -> showFolderBrowser(activity, title, dir, callback));
            }
            if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                labels.add("🔓  " + I18n.resourceString(activity, R.string.text_grant_all_files_access));
                actions.add(() -> {
                    try {
                        Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + activity.getPackageName()));
                        activity.startActivity(i);
                    } catch (Throwable t) {
                        try {
                            activity.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        } else {
            int imgCount = countImagesInFolder(currentDir);
            if (imgCount > 0) {
                labels.add("✓  " + I18n.resourceString(activity, R.string.folder_select_shuffle_count, imgCount));
                actions.add(() -> {
                    if (callback != null) callback.onFolderPicked(currentDir, imgCount);
                });
            } else {
                labels.add("ℹ️  " + I18n.resourceString(activity, R.string.text_no_images_in_this_folder_open_a_subfolde));
                actions.add(() -> showFolderBrowser(activity, title, currentDir, callback));
            }

            labels.add("⬆️  .. (" + I18n.resourceString(activity, R.string.text_back_to_parent_folder) + ")");
            actions.add(() -> {
                File parent = currentDir.getParentFile();
                if (parent != null && parent.canRead() && !currentDir.getAbsolutePath().equals("/storage/emulated/0")
                        && !currentDir.getAbsolutePath().equals("/sdcard")) {
                    showFolderBrowser(activity, title, parent, callback);
                } else {
                    showFolderBrowser(activity, title, null, callback);
                }
            });

            File[] files = currentDir.listFiles();
            if (files != null && files.length > 0) {
                List<File> dirs = new ArrayList<>();
                for (File f : files) {
                    if (f != null && !f.getName().startsWith(".") && f.isDirectory()) {
                        dirs.add(f);
                    }
                }
                Collections.sort(dirs, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
                for (File d : dirs) {
                    int subCount = countImagesInFolder(d);
                    String badge = subCount > 0
                            ? "  (" + subCount + " " + I18n.resourceString(activity, R.string.text_images) + ")"
                            : "";
                    labels.add("📁  " + d.getName() + badge);
                    actions.add(() -> showFolderBrowser(activity, title, d, callback));
                }
            }
        }

        String dlgTitle = currentDir == null
                ? title
                : currentDir.getAbsolutePath();

        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(dlgTitle)
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which >= 0 && which < actions.size()) {
                        actions.get(which).run();
                    }
                })
                .setNegativeButton(I18n.resourceString(activity, R.string.text_cancel), null)
                .show();
    }

    // ---------------------------------------------------------------- Settings Backup & Restore (Download/tvos-launcher-settings.json)

    public static final String SETTINGS_BACKUP_FILENAME = "tvos-launcher-settings.json";

    private static final String[] KNOWN_PREF_NAMES = {
        "settings", "setup", "profiles", "home", "home_default",
        "app_custom_names", "button_mapper", "control_panel",
        "weather", "suggestions", "inputs", "clicks",
        "media_watch", "cleanyourtv", "cleanyourtv_prefs", "local_adb", "present",
        "custom_media", "app_updater", "screensaver"
    };

    private static File resolveDownloadFolder() {
        File dl = null;
        try {
            dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        } catch (Throwable ignored) {
        }
        if (dl == null) {
            File ext = Environment.getExternalStorageDirectory();
            if (ext == null || !ext.exists()) {
                ext = new File("/storage/emulated/0");
            }
            if (!ext.exists()) {
                ext = new File("/sdcard");
            }
            dl = new File(ext, "Download");
        }
        if (!dl.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dl.mkdirs();
        }
        return dl;
    }

    public static String buildSettingsBackupJson(Context c) throws Exception {
        org.json.JSONObject root = new org.json.JSONObject();
        root.put("format", "tvos-launcher-backup");
        root.put("version", 1);
        root.put("timestamp", System.currentTimeMillis());

        java.util.Set<String> prefNames = new java.util.LinkedHashSet<>(java.util.Arrays.asList(KNOWN_PREF_NAMES));
        try {
            File spDir = new File(c.getApplicationInfo().dataDir, "shared_prefs");
            File[] files = spDir.listFiles();
            if (files != null) {
                for (File f : files) {
                    String n = f.getName();
                    if (n.endsWith(".xml")) {
                        prefNames.add(n.substring(0, n.length() - 4));
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        org.json.JSONObject prefsObj = new org.json.JSONObject();
        for (String pName : prefNames) {
            if (pName == null || pName.isEmpty()) continue;
            SharedPreferences sp = c.getSharedPreferences(pName, Context.MODE_PRIVATE);
            Map<String, ?> all = sp.getAll();
            if (all == null || all.isEmpty()) continue;

            org.json.JSONObject entriesObj = new org.json.JSONObject();
            for (Map.Entry<String, ?> entry : all.entrySet()) {
                String k = entry.getKey();
                Object v = entry.getValue();
                if (k == null || v == null) continue;
                org.json.JSONObject item = new org.json.JSONObject();
                if (v instanceof Boolean) {
                    item.put("t", "bool");
                    item.put("v", (Boolean) v);
                } else if (v instanceof Integer) {
                    item.put("t", "int");
                    item.put("v", (Integer) v);
                } else if (v instanceof Long) {
                    item.put("t", "long");
                    item.put("v", (Long) v);
                } else if (v instanceof Float) {
                    item.put("t", "float");
                    item.put("v", ((Float) v).doubleValue());
                } else if (v instanceof String) {
                    item.put("t", "string");
                    item.put("v", (String) v);
                } else if (v instanceof java.util.Set) {
                    item.put("t", "set");
                    org.json.JSONArray arr = new org.json.JSONArray();
                    for (Object elem : (java.util.Set<?>) v) {
                        if (elem != null) arr.put(elem.toString());
                    }
                    item.put("v", arr);
                } else {
                    continue;
                }
                entriesObj.put(k, item);
            }
            if (entriesObj.length() > 0) {
                prefsObj.put(pName, entriesObj);
            }
        }
        root.put("prefs", prefsObj);
        return root.toString(2);
    }

    public static boolean applySettingsBackupJson(Context c, String jsonText) throws Exception {
        if (jsonText == null || jsonText.trim().isEmpty()) return false;
        org.json.JSONObject root = new org.json.JSONObject(jsonText);
        org.json.JSONObject prefsObj = root.optJSONObject("prefs");
        if (prefsObj == null) return false;

        java.util.Iterator<String> prefKeys = prefsObj.keys();
        int restoredFiles = 0;
        while (prefKeys.hasNext()) {
            String pName = prefKeys.next();
            org.json.JSONObject entriesObj = prefsObj.optJSONObject(pName);
            if (entriesObj == null) continue;

            SharedPreferences.Editor ed = c.getSharedPreferences(pName, Context.MODE_PRIVATE).edit();
            ed.clear();
            java.util.Iterator<String> entryKeys = entriesObj.keys();
            while (entryKeys.hasNext()) {
                String k = entryKeys.next();
                org.json.JSONObject item = entriesObj.optJSONObject(k);
                if (item == null) continue;
                String t = item.optString("t", "");
                if ("bool".equals(t)) {
                    ed.putBoolean(k, item.optBoolean("v", false));
                } else if ("int".equals(t)) {
                    ed.putInt(k, item.optInt("v", 0));
                } else if ("long".equals(t)) {
                    ed.putLong(k, item.optLong("v", 0L));
                } else if ("float".equals(t)) {
                    ed.putFloat(k, (float) item.optDouble("v", 0.0));
                } else if ("string".equals(t)) {
                    ed.putString(k, item.optString("v", ""));
                } else if ("set".equals(t)) {
                    org.json.JSONArray arr = item.optJSONArray("v");
                    java.util.Set<String> set = new java.util.LinkedHashSet<>();
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            set.add(arr.optString(i, ""));
                        }
                    }
                    ed.putStringSet(k, set);
                }
            }
            ed.commit();
            restoredFiles++;
        }
        I18n.resetCache();
        if (PowerService.instance != null) {
            PowerService.instance.syncVolumeHoldFix();
        }
        return restoredFiles > 0;
    }

    public static void backupSettingsToDownload(Activity activity, Runnable onDone) {
        if (activity == null || activity.isFinishing()) return;
        ensureStoragePermissions(activity);
        new Thread(() -> {
            File dlDir = resolveDownloadFolder();
            File outFile = new File(dlDir, SETTINGS_BACKUP_FILENAME);
            boolean ok = false;
            String errMsg = null;
            try {
                String json = buildSettingsBackupJson(activity);
                byte[] bytes = json.getBytes( java.nio.charset.StandardCharsets.UTF_8);
                try {
                    if (!dlDir.exists()) dlDir.mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(outFile, false)) {
                        fos.write(bytes);
                        fos.flush();
                    }
                    ok = outFile.exists() && outFile.length() > 0;
                } catch (Throwable writeErr) {
                    errMsg = writeErr.getMessage();
                    // Fallback on Android 10+ Scoped Storage if direct file write to existing file was blocked
                    if (Build.VERSION.SDK_INT >= 29) {
                        try {
                            android.content.ContentResolver cr = activity.getContentResolver();
                            try {
                                cr.delete(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                                        android.provider.MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                                        new String[]{SETTINGS_BACKUP_FILENAME});
                            } catch (Throwable ignored) {
                            }
                            android.content.ContentValues cv = new android.content.ContentValues();
                            cv.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, SETTINGS_BACKUP_FILENAME);
                            cv.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/json");
                            cv.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                            Uri uri = cr.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                            if (uri != null) {
                                try (java.io.OutputStream os = cr.openOutputStream(uri, "w")) {
                                    if (os != null) {
                                        os.write(bytes);
                                        os.flush();
                                        ok = true;
                                    }
                                }
                            }
                        } catch (Throwable msErr) {
                            errMsg = msErr.getMessage();
                        }
                    }
                }
            } catch (Throwable e) {
                errMsg = e.getMessage();
            }

            final boolean success = ok;
            final String finalPath = "Download/" + SETTINGS_BACKUP_FILENAME + "\n(" + outFile.getAbsolutePath() + ")";
            final String finalErr = errMsg;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing()) return;
                if (onDone != null) onDone.run();
                if (success) {
                    new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle(I18n.resourceString(activity, R.string.text_settings_backed_up))
                            .setMessage(I18n.resourceString(activity, R.string.message_your_current_tvos_launcher_settings_have_been_sa, finalPath))
                            .setPositiveButton(I18n.resourceString(activity, R.string.text_ok), null)
                            .show();
                } else {
                    new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle(I18n.resourceString(activity, R.string.text_backup_failed))
                            .setMessage(I18n.resourceString(activity, R.string.settings_backup_write_failed,
                                    finalErr != null ? "\n\n" + finalErr : "", SETTINGS_BACKUP_FILENAME))
                            .setPositiveButton(I18n.resourceString(activity, R.string.text_grant_storage_access), (d, w) -> {
                                if (Build.VERSION.SDK_INT >= 30) {
                                    try {
                                        activity.startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                                Uri.parse("package:" + activity.getPackageName())));
                                        return;
                                    } catch (Throwable ignored) {
                                    }
                                }
                                ensureStoragePermissions(activity);
                            })
                            .setNegativeButton(I18n.resourceString(activity, R.string.text_cancel), null)
                            .show();
                }
            });
        }, "settings-backup").start();
    }

    public static void showRestoreSettingsPicker(Activity activity, Runnable onRestored) {
        if (activity == null || activity.isFinishing()) return;
        ensureStoragePermissions(activity);
        showRestoreFolderBrowser(activity, null, onRestored);
    }

    private static void showRestoreFolderBrowser(Activity activity, File currentDir, Runnable onRestored) {
        if (activity == null || activity.isFinishing()) return;

        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();

        if (currentDir == null) {
            File dl = resolveDownloadFolder();
            File defaultBackup = new File(dl, SETTINGS_BACKUP_FILENAME);
            if (defaultBackup.exists() && defaultBackup.isFile()) {
                labels.add("⚡  " + I18n.resourceString(activity, R.string.settings_restore_from_download, SETTINGS_BACKUP_FILENAME));
                actions.add(() -> restoreSettingsFromFile(activity, defaultBackup, onRestored));
            }
            Map<String, File> roots = getStorageRoots(activity);
            for (Map.Entry<String, File> entry : roots.entrySet()) {
                final File dir = entry.getValue();
                labels.add(entry.getKey());
                actions.add(() -> showRestoreFolderBrowser(activity, dir, onRestored));
            }
            if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                labels.add("🔓  " + I18n.resourceString(activity, R.string.text_grant_all_files_access));
                actions.add(() -> {
                    try {
                        Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + activity.getPackageName()));
                        activity.startActivity(i);
                    } catch (Throwable t) {
                        try {
                            activity.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        } else {
            File defaultInFolder = new File(currentDir, SETTINGS_BACKUP_FILENAME);
            if (defaultInFolder.exists() && defaultInFolder.isFile()) {
                labels.add("✓  " + I18n.resourceString(activity, R.string.settings_restore_from_folder, SETTINGS_BACKUP_FILENAME));
                actions.add(() -> restoreSettingsFromFile(activity, defaultInFolder, onRestored));
            }

            labels.add("⬆️  .. (" + I18n.resourceString(activity, R.string.text_back_to_parent_folder) + ")");
            actions.add(() -> {
                File parent = currentDir.getParentFile();
                if (parent != null && parent.canRead() && !currentDir.getAbsolutePath().equals("/storage/emulated/0")
                        && !currentDir.getAbsolutePath().equals("/sdcard")) {
                    showRestoreFolderBrowser(activity, parent, onRestored);
                } else {
                    showRestoreFolderBrowser(activity, null, onRestored);
                }
            });

            File[] files = currentDir.listFiles();
            if (files != null && files.length > 0) {
                List<File> dirs = new ArrayList<>();
                List<File> jsons = new ArrayList<>();
                for (File f : files) {
                    if (f == null || f.getName().startsWith(".")) continue;
                    if (f.isDirectory()) {
                        dirs.add(f);
                    } else if (f.isFile() && f.getName().toLowerCase(Locale.US).endsWith(".json")) {
                        jsons.add(f);
                    }
                }
                Collections.sort(dirs, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
                Collections.sort(jsons, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));

                for (File jf : jsons) {
                    long kb = Math.max(1L, jf.length() / 1024L);
                    labels.add("📄  " + jf.getName() + "  (" + kb + " KB)");
                    actions.add(() -> restoreSettingsFromFile(activity, jf, onRestored));
                }
                for (File d : dirs) {
                    File subBackup = new File(d, SETTINGS_BACKUP_FILENAME);
                    String badge = (subBackup.exists() && subBackup.isFile())
                            ? "  (" + SETTINGS_BACKUP_FILENAME + ")"
                            : "";
                    labels.add("📁  " + d.getName() + badge);
                    actions.add(() -> showRestoreFolderBrowser(activity, d, onRestored));
                }
            }
            if (labels.size() == 1) {
                labels.add("ℹ️  " + I18n.resourceString(activity, R.string.text_no_settings_backup_json_found_in_this_fo));
                actions.add(() -> showRestoreFolderBrowser(activity, currentDir, onRestored));
            }
        }

        String dlgTitle = currentDir == null
                ? I18n.resourceString(activity, R.string.text_choose_folder_to_restore_settings)
                : currentDir.getAbsolutePath();

        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(dlgTitle)
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which >= 0 && which < actions.size()) {
                        actions.get(which).run();
                    }
                })
                .setNegativeButton(I18n.resourceString(activity, R.string.text_cancel), null)
                .show();
    }

    private static void restoreSettingsFromFile(Activity activity, File file, Runnable onRestored) {
        if (activity == null || file == null) return;
        new Thread(() -> {
            boolean ok = false;
            String errMsg = null;
            try {
                byte[] bytes;
                try (java.io.FileInputStream fis = new java.io.FileInputStream(file)) {
                    bytes = Suggestions.readAll(fis);
                }
                String json = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
                ok = applySettingsBackupJson(activity, json);
            } catch (Throwable e) {
                errMsg = e.getMessage();
            }
            final boolean success = ok;
            final String finalErr = errMsg;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing()) return;
                if (success) {
                    if (onRestored != null) onRestored.run();
                    new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle(I18n.resourceString(activity, R.string.text_settings_restored))
                            .setMessage(I18n.resourceString(activity, R.string.settings_restored_from_path,
                                    file.getAbsolutePath()))
                            .setPositiveButton(I18n.resourceString(activity, R.string.text_ok), (d, w) -> activity.recreate())
                            .setOnCancelListener(d -> activity.recreate())
                            .show();
                } else {
                    new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle(I18n.resourceString(activity, R.string.text_restore_failed))
                            .setMessage(I18n.resourceString(activity, R.string.settings_restore_failed_from_path,
                                    file.getAbsolutePath() + (finalErr != null ? "\n\n" + finalErr : "")))
                            .setPositiveButton(I18n.resourceString(activity, R.string.text_ok), null)
                            .show();
                }
            });
        }, "settings-restore").start();
    }

    /** Drops cached static bitmap references on memory trim so GC can reclaim them when backgrounded. */
    public static void clearTransientCaches() {
        synchronized (ICON_CACHE) { ICON_CACHE.clear(); }
        synchronized (cachedSceneWalls) { cachedSceneWalls.clear(); cachedSceneWallTs.clear(); }
        synchronized (cachedSceneFgs) { cachedSceneFgs.clear(); cachedSceneFgTs.clear(); }
        synchronized (cachedClassicWalls) { cachedClassicWalls.clear(); cachedClassicWallTsMap.clear(); }
        cachedClassicWall = null;
        cachedClassicWallTs = -1L;
        cachedLockWall = null;
        cachedLockWallTs = -1L;
        synchronized (redditBmpMap) { redditBmpMap.clear(); }
        synchronized (folderCurrentBmpMap) { folderCurrentBmpMap.clear(); }
    }
}
