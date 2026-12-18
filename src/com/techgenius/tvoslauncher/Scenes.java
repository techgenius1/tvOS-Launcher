package com.techgenius.tvoslauncher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.text.TextPaint;
import android.view.View;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Couch-TV multi-layer background scenes with giant refractive glass clock,
 * foreground depth cutouts (mountains, volcano, fog hills, rainforest canopy),
 * waterline reflection, date/weather header, and Look & Scenes settings state.
 */
public final class Scenes {

    public static final String LOOK_SCENES = "scenes";
    public static final String LOOK_CLASSIC = "classic";
    public static final String CUSTOM_ID = "custom";
    public static final int MAX_CUSTOM_SCENES = 5;
    public static final String[] CUSTOM_IDS = {"custom", "custom_2", "custom_3", "custom_4", "custom_5"};
    public static final String FOLDER_SHUFFLE_ID = "folder_shuffle";
    public static final String REDDIT_WALLPAPER_ID = "reddit_wall";
    public static final String LOCK_CUSTOM_ID = "lock_custom";
    public static final String LOCK_FOLDER_SHUFFLE_ID = "lock_folder_shuffle";

    public static final String CLOCK_POS_DYNAMIC = "dynamic";
    public static final String CLOCK_POS_LEFT = "left";
    public static final String CLOCK_POS_CENTER = "center";
    public static final String CLOCK_POS_RIGHT = "right";
    public static final String[] CLOCK_POSITIONS = {CLOCK_POS_LEFT, CLOCK_POS_CENTER, CLOCK_POS_RIGHT};
    public static final String[] DEFAULT_CLOCK_POSITIONS = {CLOCK_POS_DYNAMIC, CLOCK_POS_LEFT, CLOCK_POS_CENTER, CLOCK_POS_RIGHT};

    public static final String CLOCK_STYLE_DUO = "duo";
    public static final String CLOCK_STYLE_ROUNDED = "rounded";
    public static final String CLOCK_STYLE_TALL = "tall";
    public static final String[] CLOCK_STYLES = {CLOCK_STYLE_DUO, CLOCK_STYLE_ROUNDED, CLOCK_STYLE_TALL};

    public static final int[] STAY_OPTIONS = {
        10, 15, 20, 30, 45,
        60, 120, 180, 300, 600, 900, 1200, 1500, 1800, 3600
    };
    public static final int[] LOCK_IDLE_OPTIONS = {0, 1, 2, 3, 5, 10, 15, 20, 25, 30, 60};

    public static final class Spec {
        public final String id;
        private final int titleResource;
        public final String bgAsset;
        public final String glassAsset;
        public final String fgAsset; // null for water (uses waterline reflection instead)
        public final boolean waterSplit;
        public final boolean leftAlign;
        public final boolean darkClock;
        public final float clockTopU;
        public final float clockSizeU;
        public final float clockLeftU;
        public final float dateTopU;
        public final float dateLeftU;
        public final boolean darkDate;

        Spec(String id, int titleResource,
             String bgAsset, String glassAsset, String fgAsset,
             boolean waterSplit, boolean leftAlign, boolean darkClock,
             float clockTopU, float clockSizeU, float clockLeftU,
             float dateTopU, float dateLeftU, boolean darkDate) {
            this.id = id;
            this.titleResource = titleResource;
            this.bgAsset = bgAsset;
            this.glassAsset = glassAsset;
            this.fgAsset = fgAsset;
            this.waterSplit = waterSplit;
            this.leftAlign = leftAlign;
            this.darkClock = darkClock;
            this.clockTopU = clockTopU;
            this.clockSizeU = clockSizeU;
            this.clockLeftU = clockLeftU;
            this.dateTopU = dateTopU;
            this.dateLeftU = dateLeftU;
            this.darkDate = darkDate;
        }

        public String title(Context c) {
            int slot = customSlotFromId(id);
            return slot > 1 ? I18n.resourceString(c, titleResource, Integer.toString(slot))
                    : I18n.resourceString(c, titleResource);
        }
    }

    public static final Spec[] ALL = {
        new Spec("night", R.string.scene_night,
                "backgrounds/scene-night.jpg", "backgrounds/scene-night-glass.jpg", "backgrounds/scene-night-fg.webp",
                false, false, false,
                62f, 178f, 0f,
                42f, 0f, false),
        new Spec("golden", R.string.scene_golden_hour,
                "backgrounds/scene-golden.jpg", "backgrounds/scene-golden-glass.jpg", "backgrounds/scene-golden-fg.webp",
                false, false, false,
                76f, 195f, 0f,
                53f, 0f, false),
        new Spec("water", R.string.scene_waterline,
                "backgrounds/scene-water.jpg", "backgrounds/scene-water-glass.jpg", null,
                true, false, false,
                134f, 210f, 0f,
                108f, 0f, false),
        new Spec("fog", R.string.scene_fog,
                "backgrounds/scene-fog.jpg", "backgrounds/scene-fog-glass.jpg", "backgrounds/scene-fog-fg.webp",
                false, true, true,
                86f, 235f, 48f,
                58f, 52f, true),
        new Spec("dawn", R.string.scene_rainforest_dawn,
                "backgrounds/scene-dawn.jpg", "backgrounds/scene-dawn-glass.jpg", "backgrounds/scene-dawn-fg.webp",
                false, false, false,
                115f, 200f, 0f,
                88f, 0f, false)
    };

    public static final Spec CUSTOM_SPEC = new Spec(
            CUSTOM_ID, R.string.text_custom,
            null, null, null,
            false, false, false,
            68f, 190f, 48f,
            45f, 52f, false);

    public static final Spec[] CUSTOM_SPECS = {
        CUSTOM_SPEC,
        new Spec("custom_2", R.string.scene_custom_number, null, null, null, false, false, false, 68f, 190f, 48f, 45f, 52f, false),
        new Spec("custom_3", R.string.scene_custom_number, null, null, null, false, false, false, 68f, 190f, 48f, 45f, 52f, false),
        new Spec("custom_4", R.string.scene_custom_number, null, null, null, false, false, false, 68f, 190f, 48f, 45f, 52f, false),
        new Spec("custom_5", R.string.scene_custom_number, null, null, null, false, false, false, 68f, 190f, 48f, 45f, 52f, false)
    };

    public static final Spec FOLDER_SHUFFLE_SPEC = new Spec(
            FOLDER_SHUFFLE_ID, R.string.scene_folder_shuffle,
            null, null, null,
            false, false, false,
            68f, 190f, 48f,
            45f, 52f, false);

    public static final Spec REDDIT_WALLPAPER_SPEC = new Spec(
            REDDIT_WALLPAPER_ID, R.string.text_reddit_wallpapers,
            null, null, null,
            false, false, false,
            68f, 190f, 48f,
            45f, 52f, false);

    public static final Spec LOCK_CUSTOM_SPEC = new Spec(
            LOCK_CUSTOM_ID, R.string.scene_custom_lock_image,
            null, null, null,
            false, false, false,
            68f, 190f, 48f,
            45f, 52f, false);

    public static final Spec LOCK_FOLDER_SHUFFLE_SPEC = new Spec(
            LOCK_FOLDER_SHUFFLE_ID, R.string.scene_folder_shuffle,
            null, null, null,
            false, false, false,
            68f, 190f, 48f,
            45f, 52f, false);

    public static final class ClassicWallpaper {
        public final String id;
        private final int titleResource;

        ClassicWallpaper(String id, int titleResource) {
            this.id = id;
            this.titleResource = titleResource;
        }

        public String title(Context c) {
            return I18n.resourceString(c, titleResource);
        }
    }

    public static final ClassicWallpaper[] CLASSIC_GRADIENTS = {
        new ClassicWallpaper("grad:aurora", R.string.scene_gradient_aurora),
        new ClassicWallpaper("grad:midnight", R.string.wallpaper_midnight),
        new ClassicWallpaper("grad:ocean", R.string.wallpaper_ocean),
        new ClassicWallpaper("grad:sunset", R.string.wallpaper_sunset),
        new ClassicWallpaper("grad:graphite", R.string.wallpaper_graphite)
    };

    public static String customId(int slot) {
        int s = Math.max(1, slot);
        return s == 1 ? CUSTOM_ID : ("custom_" + s);
    }

    public static String customSlotToId(int slot) {
        return customId(slot);
    }

    public static int customSlotFromId(String id) {
        if (id == null) return 0;
        if (CUSTOM_ID.equals(id)) return 1;
        if (id.startsWith("custom_")) {
            try {
                return Math.max(1, Integer.parseInt(id.substring("custom_".length())));
            } catch (NumberFormatException ignored) {}
        }
        return 0;
    }

    public static boolean isCustomId(String id) {
        if (id == null) return false;
        String base = baseSceneId(id);
        return customSlotFromId(base) > 0
                || FOLDER_SHUFFLE_ID.equals(base)
                || REDDIT_WALLPAPER_ID.equals(base)
                || LOCK_CUSTOM_ID.equals(base)
                || LOCK_FOLDER_SHUFFLE_ID.equals(base)
                || base.startsWith("photo:")
                || base.startsWith("grad:");
    }

    public static boolean isCustomWallpaperSelected(Context c) {
        if (c == null) return false;
        for (String id : getEnabledSceneIdsRaw(c)) {
            if (customSlotFromId(id) > 0) return true;
        }
        return false;
    }

    public static boolean isFolderShuffleSelected(Context c) {
        if (c == null) return false;
        return getEnabledSceneIdsRaw(c).contains(FOLDER_SHUFFLE_ID);
    }

    public static boolean isRedditWallpaperSelected(Context c) {
        if (c == null) return false;
        return getEnabledSceneIdsRaw(c).contains(REDDIT_WALLPAPER_ID);
    }

    public static void setSelected(Context c, Object idOrIdx) {
        if (c == null || idOrIdx == null) return;
        if (idOrIdx instanceof Integer) {
            int idx = (Integer) idOrIdx;
            if (idx >= 0 && idx < ALL.length) {
                prefs(c).edit().putString("prefer_scene_id", ALL[idx].id).apply();
            }
        } else {
            String id = String.valueOf(idOrIdx);
            List<String> enabled = new ArrayList<>(getEnabledSceneIdsRaw(c));
            if (!enabled.contains(id)) enabled.add(id);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < enabled.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(enabled.get(i));
            }
            prefs(c).edit()
                    .putString("scene_enabled", sb.toString())
                    .putString("prefer_scene_id", id)
                    .apply();
        }
    }

    public static String baseSceneId(String id) {
        if (id == null) return "";
        int hash = id.indexOf('#');
        return hash >= 0 ? id.substring(0, hash) : id;
    }

    public static final ClassicWallpaper[] CLASSIC_PHOTOS = {
        new ClassicWallpaper("tessellated-pavement.jpg", R.string.scene_photo_tessellated),
        new ClassicWallpaper("grose-valley.jpg", R.string.wallpaper_grose_valley),
        new ClassicWallpaper("albury-storm.jpg", R.string.wallpaper_albury_storm),
        new ClassicWallpaper("aresquiers-beach.jpg", R.string.wallpaper_aresquiers_beach),
        new ClassicWallpaper("vang-vieng-sunset.jpg", R.string.wallpaper_vang_vieng_sunset)
    };

    private Scenes() { }

    public static Spec byId(String rawId) {
        String id = baseSceneId(rawId);
        int cSlot = customSlotFromId(id);
        if (cSlot > 0) {
            if (cSlot <= CUSTOM_SPECS.length) return CUSTOM_SPECS[cSlot - 1];
            return new Spec(customId(cSlot), R.string.scene_custom_number_fallback,
                    null, null, null, false, false, false, 68f, 190f, 48f, 45f, 52f, false);
        }
        if (FOLDER_SHUFFLE_ID.equals(id)) return FOLDER_SHUFFLE_SPEC;
        if (REDDIT_WALLPAPER_ID.equals(id)) return REDDIT_WALLPAPER_SPEC;
        if (LOCK_CUSTOM_ID.equals(id)) return LOCK_CUSTOM_SPEC;
        if (LOCK_FOLDER_SHUFFLE_ID.equals(id)) return LOCK_FOLDER_SHUFFLE_SPEC;
        if (id.startsWith("photo:")) {
            String file = id.substring("photo:".length());
            for (ClassicWallpaper row : CLASSIC_PHOTOS) {
                if (row.id.equals(file)) {
                    return new Spec(id, row.titleResource, "backgrounds/" + file, null, null,
                            false, false, false, 68f, 190f, 48f, 45f, 52f, false);
                }
            }
        }
        if (id.startsWith("grad:")) {
            for (ClassicWallpaper row : CLASSIC_GRADIENTS) {
                if (row.id.equals(id)) {
                    return new Spec(id, row.titleResource, null, null, null,
                            false, false, false, 68f, 190f, 48f, 45f, 52f, false);
                }
            }
        }
        for (Spec s : ALL) {
            if (s.id.equals(id)) return s;
        }
        return ALL[0];
    }

    public static Bitmap createGradientBitmap(String gradId, int w, int h) {
        int[] cols;
        if ("grad:midnight".equals(gradId)) {
            cols = new int[]{0xFF07080F, 0xFF0E1326, 0xFF06070B};
        } else if ("grad:ocean".equals(gradId)) {
            cols = new int[]{0xFF051824, 0xFF0B354D, 0xFF071B2B};
        } else if ("grad:sunset".equals(gradId)) {
            cols = new int[]{0xFF230E24, 0xFF3E1828, 0xFF150E1E};
        } else if ("grad:graphite".equals(gradId)) {
            cols = new int[]{0xFF141519, 0xFF22242B, 0xFF0D0E11};
        } else {
            cols = new int[]{0xFF0E1629, 0xFF1E1535, 0xFF0B1C28};
        }
        Bitmap bmp = Bitmap.createBitmap(Math.max(64, w), Math.max(64, h), Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, w, h, cols, new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, w, h, p);
        return bmp;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    public static String getLook(Context c) {
        return prefs(c).getString("look_mode", LOOK_SCENES);
    }

    public static boolean isScenesLook(Context c) {
        return !CrashGuard.isMinimalMode(c) && LOOK_SCENES.equals(getLook(c));
    }

    public static void setLook(Context c, String look) {
        boolean scenes = !LOOK_CLASSIC.equals(look);
        prefs(c).edit().putString("look_mode", scenes ? LOOK_SCENES : LOOK_CLASSIC).apply();
        if (scenes) {
            CrashGuard.clearMinimalMode(c);
            MainActivity.LiquidGlass.lowRamMode = MainActivity.isLowRam1Gb(c);
            MainActivity.LiquidGlass.plainMode = CustomMedia.isWeakBox(c);
        }
    }

    public static int getDockScalePercent(Context c) {
        if (c == null) return 100;
        int pct = prefs(c).getInt("dock_scale_pct", 100);
        return Math.max(50, Math.min(150, pct));
    }

    public static void setDockScalePercent(Context c, int pct) {
        if (c == null) return;
        int clamped = Math.max(50, Math.min(150, pct));
        prefs(c).edit().putInt("dock_scale_pct", clamped).apply();
    }

    public static int getDockRows(Context c) {
        if (c == null) return 1;
        int rows = prefs(c).getInt("dock_rows", 1);
        return Math.max(1, Math.min(3, rows));
    }

    public static void setDockRows(Context c, int rows) {
        if (c == null) return;
        int clamped = Math.max(1, Math.min(3, rows));
        prefs(c).edit().putInt("dock_rows", clamped).apply();
    }

    public static int cycleDockRows(Context c) {
        int cur = getDockRows(c);
        int next = (cur % 3) + 1;
        setDockRows(c, next);
        return next;
    }

    public static String dockRowsLabel(Context c) {
        int r = getDockRows(c);
        return r + " " + I18n.resourceString(c, r == 1 ? R.string.unit_row_one : R.string.unit_row_other);
    }

    private static final String PREFIX_APP_DOCK_ROW = "dock_app_row_";

    public static int getAppDockRow(Context c, String appKey) {
        if (c == null || appKey == null || appKey.isEmpty()) return 0;
        int r = Profiles.homePrefs(c).getInt(PREFIX_APP_DOCK_ROW + appKey, 0);
        return Math.max(0, Math.min(2, r));
    }

    public static void setAppDockRow(Context c, String appKey, int row) {
        if (c == null || appKey == null || appKey.isEmpty()) return;
        int clamped = Math.max(0, Math.min(2, row));
        SharedPreferences.Editor ed = Profiles.homePrefs(c).edit();
        if (clamped == 0) {
            ed.remove(PREFIX_APP_DOCK_ROW + appKey);
        } else {
            ed.putInt(PREFIX_APP_DOCK_ROW + appKey, clamped);
        }
        ed.apply();
    }

    public static void clearAllAppDockRows(Context c) {
        if (c == null) return;
        SharedPreferences sp = Profiles.homePrefs(c);
        SharedPreferences.Editor ed = sp.edit();
        boolean any = false;
        for (String k : sp.getAll().keySet()) {
            if (k != null && k.startsWith(PREFIX_APP_DOCK_ROW)) {
                ed.remove(k);
                any = true;
            }
        }
        if (any) ed.apply();
    }

    public static boolean isSmallClockEnabled(Context c) {
        if (c == null) return false;
        return prefs(c).getBoolean("scene_small_clock", false);
    }

    public static void setSmallClockEnabled(Context c, boolean enabled) {
        if (c == null) return;
        SharedPreferences.Editor ed = prefs(c).edit().putBoolean("scene_small_clock", enabled);
        if (enabled && CLOCK_POS_DYNAMIC.equals(prefs(c).getString("default_clock_pos", CLOCK_POS_DYNAMIC))) {
            ed.putString("default_clock_pos", CLOCK_POS_CENTER);
        }
        ed.apply();
    }

    public static boolean isShowGreetingEnabled(Context c) {
        if (c == null) return true;
        return prefs(c).getBoolean("show_greeting_line", true);
    }

    public static void setShowGreetingEnabled(Context c, boolean enabled) {
        if (c == null) return;
        prefs(c).edit().putBoolean("show_greeting_line", enabled).apply();
    }

    public static float getDockScaleFactor(Context c) {
        return getDockScalePercent(c) / 100f;
    }

    public static String dockScaleLabel(Context c) {
        int pct = getDockScalePercent(c);
        int diff = pct - 100;
        if (diff == 0) {
            return "100% (" + I18n.resourceString(c, R.string.text_default) + ")";
        } else if (diff > 0) {
            return pct + "% (+" + diff + "%)";
        } else {
            return pct + "% (" + diff + "%)";
        }
    }

    public static List<String> getSceneOrder(Context c) {
        String raw = prefs(c).getString("scene_order", "night,golden,water,fog,dawn,custom,custom_2,custom_3,custom_4,custom_5,folder_shuffle,reddit_wall");
        List<String> out = new ArrayList<>();
        for (String part : raw.split(",")) {
            String p = part.trim();
            if (!p.isEmpty() && byId(p).id.equals(p) && !out.contains(p)) {
                out.add(p);
            }
        }
        for (Spec s : ALL) {
            if (!out.contains(s.id)) out.add(s.id);
        }
        int slotCount = Math.max(MAX_CUSTOM_SCENES, CustomMedia.getCustomSlotCount(c, CustomMedia.SCOPE_SCENE));
        for (int i = 1; i <= slotCount; i++) {
            String cid = customId(i);
            if (!out.contains(cid)) out.add(cid);
        }
        if (!out.contains(FOLDER_SHUFFLE_ID)) {
            out.add(FOLDER_SHUFFLE_ID);
        }
        if (!out.contains(REDDIT_WALLPAPER_ID)) {
            out.add(REDDIT_WALLPAPER_ID);
        }
        return out;
    }

    public static void setSceneOrder(Context c, List<String> order) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < order.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(order.get(i));
        }
        prefs(c).edit().putString("scene_order", sb.toString()).apply();
    }

    private static List<String> getEnabledSceneIdsRaw(Context c) {
        String raw = prefs(c).getString("scene_enabled", "night,golden,water,fog,dawn");
        List<String> enabled = new ArrayList<>();
        for (String part : raw.split(",")) {
            String p = part.trim();
            if (!p.isEmpty() && !enabled.contains(p)) enabled.add(p);
        }
        return enabled;
    }

    public static List<String> getEnabledSceneIds(Context c) {
        boolean customModeOn = CustomMedia.isCustomWallpaperEnabled(c, CustomMedia.SCOPE_SCENE);
        int customSubMode = CustomMedia.getCustomWallpaperSubMode(c, CustomMedia.SCOPE_SCENE);
        if (customModeOn) {
            if (customSubMode == CustomMedia.CUSTOM_MODE_REDDIT) {
                return Collections.singletonList(REDDIT_WALLPAPER_ID);
            }
            if (customSubMode == CustomMedia.CUSTOM_MODE_FOLDER_SHUFFLE
                    && CustomMedia.hasWallpaperShuffleFolder(c, CustomMedia.SCOPE_SCENE)) {
                return Collections.singletonList(FOLDER_SHUFFLE_ID);
            }
        }

        String raw = prefs(c).getString("scene_enabled", "night,golden,water,fog,dawn");
        List<String> enabled = new ArrayList<>();
        for (String part : raw.split(",")) {
            String p = part.trim();
            int cSlot = customSlotFromId(p);
            if (cSlot > 0) {
                if (!customModeOn || customSubMode != CustomMedia.CUSTOM_MODE_SINGLE_MULTI
                        || !CustomMedia.hasCustomSceneWallpaper(c, cSlot)) {
                    continue;
                }
            }
            if (FOLDER_SHUFFLE_ID.equals(p)) {
                if (!customModeOn || !CustomMedia.hasWallpaperShuffleFolder(c, CustomMedia.SCOPE_SCENE)) {
                    continue;
                }
            }
            if (REDDIT_WALLPAPER_ID.equals(p)) {
                if (!customModeOn || customSubMode != CustomMedia.CUSTOM_MODE_REDDIT) {
                    continue;
                }
            }
            if (!p.isEmpty() && byId(p).id.equals(p) && !enabled.contains(p)) {
                enabled.add(p);
            }
        }
        if (customModeOn && customSubMode == CustomMedia.CUSTOM_MODE_SINGLE_MULTI) {
            List<String> customOnly = new ArrayList<>();
            for (String id : enabled) {
                if (customSlotFromId(id) > 0) customOnly.add(id);
            }
            if (customOnly.isEmpty()) {
                int act = CustomMedia.getActiveCustomSlot(c, CustomMedia.SCOPE_SCENE);
                if (CustomMedia.hasCustomSceneWallpaper(c, act)) {
                    customOnly.add(customId(act));
                }
            }
            if (!customOnly.isEmpty()) {
                return customOnly;
            }
        }
        if (enabled.isEmpty()) enabled.add("night");
        // Order according to scene_order
        List<String> ordered = new ArrayList<>();
        for (String id : getSceneOrder(c)) {
            if (enabled.contains(id)) ordered.add(id);
        }
        if (ordered.isEmpty()) ordered.add("night");
        return ordered;
    }

    public static boolean isSceneEnabled(Context c, String id) {
        int cSlot = customSlotFromId(id);
        if (cSlot > 0 && !CustomMedia.hasCustomSceneWallpaper(c, cSlot)) return false;
        if (FOLDER_SHUFFLE_ID.equals(id) && !CustomMedia.hasWallpaperShuffleFolder(c, CustomMedia.SCOPE_SCENE)) return false;
        return getEnabledSceneIds(c).contains(id) || getEnabledSceneIdsRaw(c).contains(id);
    }

    public static boolean isAnyCustomSceneEnabled(Context c) {
        if (CustomMedia.isCustomWallpaperEnabled(c, CustomMedia.SCOPE_SCENE)) return true;
        List<String> enabled = getEnabledSceneIds(c);
        for (String id : enabled) {
            if (customSlotFromId(id) > 0 || FOLDER_SHUFFLE_ID.equals(id) || REDDIT_WALLPAPER_ID.equals(id)) {
                return true;
            }
        }
        return false;
    }

    public static void enableFolderShuffleScene(Context c, boolean enable) {
        List<String> enabled = new ArrayList<>(getEnabledSceneIdsRaw(c));
        if (enable) {
            if (!enabled.contains(FOLDER_SHUFFLE_ID)) enabled.add(FOLDER_SHUFFLE_ID);
            prefs(c).edit().putString("prefer_scene_id", FOLDER_SHUFFLE_ID).apply();
        } else {
            if (enabled.size() <= 1 && enabled.contains(FOLDER_SHUFFLE_ID)) return;
            enabled.remove(FOLDER_SHUFFLE_ID);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < enabled.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(enabled.get(i));
        }
        prefs(c).edit().putString("scene_enabled", sb.toString()).apply();
    }

    public static void enableCustomScene(Context c, boolean enable) {
        enableCustomScene(c, 1, enable);
    }

    public static void enableCustomScene(Context c, int slot, boolean enable) {
        String cid = customId(slot);
        List<String> enabled = new ArrayList<>(getEnabledSceneIdsRaw(c));
        if (enable) {
            if (!enabled.contains(cid)) enabled.add(cid);
            prefs(c).edit().putString("prefer_scene_id", cid).apply();
        } else {
            if (enabled.size() <= 1 && enabled.contains(cid)) return;
            enabled.remove(cid);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < enabled.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(enabled.get(i));
        }
        prefs(c).edit().putString("scene_enabled", sb.toString()).apply();
    }

    // ─── Default Night Scenes Clock Alignment (Dynamic / Left / Center / Right) ───

    public static String getDefaultClockPos(Context c) {
        String pos = prefs(c).getString("default_clock_pos", CLOCK_POS_DYNAMIC);
        if (CLOCK_POS_LEFT.equals(pos) || CLOCK_POS_CENTER.equals(pos) || CLOCK_POS_RIGHT.equals(pos)) {
            return pos;
        }
        if (isSmallClockEnabled(c)) {
            return CLOCK_POS_CENTER;
        }
        return CLOCK_POS_DYNAMIC;
    }

    public static void setDefaultClockPos(Context c, String pos) {
        prefs(c).edit().putString("default_clock_pos", pos).apply();
    }

    public static String cycleDefaultClockPos(Context c) {
        String[] opts = isSmallClockEnabled(c) ? CLOCK_POSITIONS : DEFAULT_CLOCK_POSITIONS;
        String cur = getDefaultClockPos(c);
        String next = opts[0];
        for (int i = 0; i < opts.length; i++) {
            if (opts[i].equals(cur)) {
                next = opts[(i + 1) % opts.length];
                break;
            }
        }
        setDefaultClockPos(c, next);
        return next;
    }

    public static String defaultClockPosLabel(Context c) {
        String pos = getDefaultClockPos(c);
        if (CLOCK_POS_LEFT.equals(pos)) return I18n.resourceString(c, R.string.text_align_left);
        if (CLOCK_POS_CENTER.equals(pos)) return I18n.resourceString(c, R.string.text_align_center);
        if (CLOCK_POS_RIGHT.equals(pos)) return I18n.resourceString(c, R.string.text_align_right);
        return I18n.resourceString(c, R.string.text_align_dynamic);
    }

    // ─── Custom Night Scenes Clock Alignment (Left / Center / Right) ───

    public static String getCustomClockPos(Context c) {
        String pos = prefs(c).getString("custom_clock_pos", CLOCK_POS_CENTER);
        if (CLOCK_POS_LEFT.equals(pos) || CLOCK_POS_RIGHT.equals(pos)) return pos;
        return CLOCK_POS_CENTER;
    }

    public static void setCustomClockPos(Context c, String pos) {
        prefs(c).edit().putString("custom_clock_pos", pos).apply();
    }

    public static String cycleCustomClockPos(Context c) {
        String cur = getCustomClockPos(c);
        String next = CLOCK_POS_LEFT;
        for (int i = 0; i < CLOCK_POSITIONS.length; i++) {
            if (CLOCK_POSITIONS[i].equals(cur)) {
                next = CLOCK_POSITIONS[(i + 1) % CLOCK_POSITIONS.length];
                break;
            }
        }
        setCustomClockPos(c, next);
        return next;
    }

    public static String customClockPosLabel(Context c) {
        String pos = getCustomClockPos(c);
        if (CLOCK_POS_LEFT.equals(pos)) return I18n.resourceString(c, R.string.text_align_left);
        if (CLOCK_POS_RIGHT.equals(pos)) return I18n.resourceString(c, R.string.text_align_right);
        return I18n.resourceString(c, R.string.text_align_center);
    }

    // ─── Classic Appearance Big Clock & Clock Alignment ───

    public static boolean isClassicBigClockEnabled(Context c) {
        return prefs(c).getBoolean("classic_big_clock", true);
    }

    public static void setClassicBigClockEnabled(Context c, boolean enabled) {
        prefs(c).edit().putBoolean("classic_big_clock", enabled).apply();
    }

    public static boolean isClassicCompactDockEnabled(Context c) {
        return c != null && prefs(c).getBoolean("classic_compact_dock", false);
    }

    public static void setClassicCompactDockEnabled(Context c, boolean enabled) {
        if (c == null) return;
        prefs(c).edit().putBoolean("classic_compact_dock", enabled).apply();
    }

    // ─── Clock Color Presets ───────────────────────────────────────────────

    public static final String CLOCK_COLOR_GLASS = "glass";
    public static final String CLOCK_COLOR_WHITE = "white";
    public static final String CLOCK_COLOR_GOLD = "gold";
    public static final String CLOCK_COLOR_BLUE = "blue";
    public static final String CLOCK_COLOR_MINT = "mint";
    public static final String CLOCK_COLOR_ROSE = "rose";
    public static final String CLOCK_COLOR_VIOLET = "violet";

    private static final String[] CLOCK_COLORS = {
        CLOCK_COLOR_GLASS, CLOCK_COLOR_WHITE, CLOCK_COLOR_GOLD,
        CLOCK_COLOR_BLUE, CLOCK_COLOR_MINT, CLOCK_COLOR_ROSE, CLOCK_COLOR_VIOLET
    };

    public static String getClockColor(Context c) {
        if (c == null) return CLOCK_COLOR_GLASS;
        String v = prefs(c).getString("clock_color", CLOCK_COLOR_GLASS);
        for (String col : CLOCK_COLORS) {
            if (col.equals(v)) return col;
        }
        return CLOCK_COLOR_GLASS;
    }

    public static void setClockColor(Context c, String col) {
        if (c == null) return;
        prefs(c).edit().putString("clock_color", col != null ? col : CLOCK_COLOR_GLASS).apply();
    }

    public static String cycleClockColor(Context c) {
        String cur = getClockColor(c);
        String next = CLOCK_COLORS[0];
        for (int i = 0; i < CLOCK_COLORS.length; i++) {
            if (CLOCK_COLORS[i].equals(cur)) {
                next = CLOCK_COLORS[(i + 1) % CLOCK_COLORS.length];
                break;
            }
        }
        setClockColor(c, next);
        return next;
    }

    public static String clockColorLabel(Context c) {
        String col = getClockColor(c);
        if (CLOCK_COLOR_WHITE.equals(col)) return I18n.resourceString(c, R.string.clock_color_white);
        if (CLOCK_COLOR_GOLD.equals(col)) return I18n.resourceString(c, R.string.clock_color_gold);
        if (CLOCK_COLOR_BLUE.equals(col)) return I18n.resourceString(c, R.string.clock_color_blue);
        if (CLOCK_COLOR_MINT.equals(col)) return I18n.resourceString(c, R.string.clock_color_mint);
        if (CLOCK_COLOR_ROSE.equals(col)) return I18n.resourceString(c, R.string.clock_color_rose);
        if (CLOCK_COLOR_VIOLET.equals(col)) return I18n.resourceString(c, R.string.clock_color_violet);
        return I18n.resourceString(c, R.string.clock_color_glass);
    }

    private static int clockColorTopArgb(String col) {
        if (CLOCK_COLOR_GOLD.equals(col)) return 0xFFFFF8DC;
        if (CLOCK_COLOR_BLUE.equals(col)) return 0xFFEAF7FF;
        if (CLOCK_COLOR_MINT.equals(col)) return 0xFFE8FFF6;
        if (CLOCK_COLOR_ROSE.equals(col)) return 0xFFFFEEF4;
        if (CLOCK_COLOR_VIOLET.equals(col)) return 0xFFF5ECFF;
        return 0xFFFFFFFF;
    }

    private static int clockColorBotArgb(String col) {
        if (CLOCK_COLOR_GOLD.equals(col)) return 0xFFFFCA58;
        if (CLOCK_COLOR_BLUE.equals(col)) return 0xFF74C0FC;
        if (CLOCK_COLOR_MINT.equals(col)) return 0xFF63E6BE;
        if (CLOCK_COLOR_ROSE.equals(col)) return 0xFFFF96B7;
        if (CLOCK_COLOR_VIOLET.equals(col)) return 0xFFB197FC;
        return 0xFFE8EEF7;
    }

    public static String getClassicClockPos(Context c) {
        String pos = prefs(c).getString("classic_clock_pos", CLOCK_POS_CENTER);
        if (CLOCK_POS_LEFT.equals(pos) || CLOCK_POS_RIGHT.equals(pos)) return pos;
        return CLOCK_POS_CENTER;
    }

    public static void setClassicClockPos(Context c, String pos) {
        prefs(c).edit().putString("classic_clock_pos", pos).apply();
    }

    public static String cycleClassicClockPos(Context c) {
        String cur = getClassicClockPos(c);
        String next = CLOCK_POS_LEFT;
        for (int i = 0; i < CLOCK_POSITIONS.length; i++) {
            if (CLOCK_POSITIONS[i].equals(cur)) {
                next = CLOCK_POSITIONS[(i + 1) % CLOCK_POSITIONS.length];
                break;
            }
        }
        setClassicClockPos(c, next);
        return next;
    }

    public static String classicClockPosLabel(Context c) {
        String pos = getClassicClockPos(c);
        if (CLOCK_POS_LEFT.equals(pos)) return I18n.resourceString(c, R.string.text_align_left);
        if (CLOCK_POS_RIGHT.equals(pos)) return I18n.resourceString(c, R.string.text_align_right);
        return I18n.resourceString(c, R.string.text_align_center);
    }

    /** Returns false if trying to disable the last remaining active scene. */
    public static boolean toggleScene(Context c, String id) {
        List<String> enabled = new ArrayList<>(getEnabledSceneIds(c));
        if (enabled.contains(id)) {
            if (enabled.size() <= 1) return false;
            enabled.remove(id);
        } else {
            enabled.add(id);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < enabled.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(enabled.get(i));
        }
        prefs(c).edit().putString("scene_enabled", sb.toString()).apply();
        return true;
    }

    // ─── Lock Screen Settings (Wallpapers, Clock Position, Idle Timer) ──────

    public static List<String> getAllLockSceneCandidates() {
        List<String> all = new ArrayList<>();
        for (Spec s : ALL) all.add(s.id);
        for (ClassicWallpaper row : CLASSIC_PHOTOS) all.add("photo:" + row.id);
        for (ClassicWallpaper row : CLASSIC_GRADIENTS) all.add(row.id);
        for (String cid : CUSTOM_IDS) all.add(cid);
        all.add(LOCK_CUSTOM_ID);
        all.add(LOCK_FOLDER_SHUFFLE_ID);
        return all;
    }

    public static List<String> getEnabledLockSceneIds(Context c) {
        String defaultLock = "night,golden,water,fog,dawn,photo:tessellated-pavement.jpg,photo:grose-valley.jpg,photo:albury-storm.jpg,photo:aresquiers-beach.jpg,photo:vang-vieng-sunset.jpg";
        String raw = prefs(c).getString("lock_scene_enabled", defaultLock);
        List<String> enabled = new ArrayList<>();
        for (String part : raw.split(",")) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            int cSlot = customSlotFromId(p);
            if (cSlot > 0 && !CustomMedia.hasCustomSceneWallpaper(c, cSlot)) continue;
            if (LOCK_CUSTOM_ID.equals(p) && !CustomMedia.hasCustomLockWallpaper(c)) continue;
            if (LOCK_FOLDER_SHUFFLE_ID.equals(p)
                    && !CustomMedia.hasWallpaperShuffleFolder(c, CustomMedia.SCOPE_LOCK)) continue;
            if (!enabled.contains(p)) {
                enabled.add(p);
            }
        }
        if (enabled.isEmpty()) enabled.add("night");
        return enabled;
    }

    public static boolean isLockSceneEnabled(Context c, String id) {
        int cSlot = customSlotFromId(id);
        if (cSlot > 0 && !CustomMedia.hasCustomSceneWallpaper(c, cSlot)) return false;
        if (LOCK_CUSTOM_ID.equals(id) && !CustomMedia.hasCustomLockWallpaper(c)) return false;
        if (LOCK_FOLDER_SHUFFLE_ID.equals(id)
                && !CustomMedia.hasWallpaperShuffleFolder(c, CustomMedia.SCOPE_LOCK)) return false;
        return getEnabledLockSceneIds(c).contains(id);
    }

    public static boolean toggleLockScene(Context c, String id) {
        List<String> enabled = new ArrayList<>(getEnabledLockSceneIds(c));
        if (enabled.contains(id)) {
            if (enabled.size() <= 1) return false;
            enabled.remove(id);
        } else {
            enabled.add(id);
        }
        saveLockScenes(c, enabled);
        return true;
    }

    public static void enableLockScene(Context c, String id, boolean enable) {
        List<String> enabled = new ArrayList<>(getEnabledLockSceneIds(c));
        if (enable) {
            if (!enabled.contains(id)) enabled.add(id);
            prefs(c).edit().putString("prefer_lock_scene_id", id).apply();
        } else {
            if (enabled.size() <= 1 && enabled.contains(id)) return;
            enabled.remove(id);
        }
        saveLockScenes(c, enabled);
    }

    private static void saveLockScenes(Context c, List<String> enabled) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < enabled.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(enabled.get(i));
        }
        prefs(c).edit().putString("lock_scene_enabled", sb.toString()).apply();
    }

    public static String getLockClockPos(Context c) {
        String pos = prefs(c).getString("lock_clock_pos", CLOCK_POS_CENTER);
        if (CLOCK_POS_LEFT.equals(pos) || CLOCK_POS_RIGHT.equals(pos)) return pos;
        return CLOCK_POS_CENTER;
    }

    public static void setLockClockPos(Context c, String pos) {
        prefs(c).edit().putString("lock_clock_pos", pos).apply();
    }

    public static String cycleLockClockPos(Context c) {
        String cur = getLockClockPos(c);
        String next = CLOCK_POS_LEFT;
        for (int i = 0; i < CLOCK_POSITIONS.length; i++) {
            if (CLOCK_POSITIONS[i].equals(cur)) {
                next = CLOCK_POSITIONS[(i + 1) % CLOCK_POSITIONS.length];
                break;
            }
        }
        setLockClockPos(c, next);
        return next;
    }

    public static String lockClockPosLabel(Context c) {
        String pos = getLockClockPos(c);
        if (CLOCK_POS_LEFT.equals(pos)) return I18n.resourceString(c, R.string.text_left);
        if (CLOCK_POS_RIGHT.equals(pos)) return I18n.resourceString(c, R.string.text_right);
        return I18n.resourceString(c, R.string.text_center);
    }

    public static int getLockIdleMinutes(Context c) {
        return Math.max(0, prefs(c).getInt("lock_idle_minutes", 0));
    }

    public static void setLockIdleMinutes(Context c, int minutes) {
        prefs(c).edit().putInt("lock_idle_minutes", Math.max(0, minutes)).apply();
    }

    public static int cycleLockIdleMinutes(Context c) {
        int cur = getLockIdleMinutes(c);
        int next = LOCK_IDLE_OPTIONS[0];
        for (int i = 0; i < LOCK_IDLE_OPTIONS.length; i++) {
            if (LOCK_IDLE_OPTIONS[i] == cur) {
                next = LOCK_IDLE_OPTIONS[(i + 1) % LOCK_IDLE_OPTIONS.length];
                break;
            }
        }
        setLockIdleMinutes(c, next);
        return next;
    }

    public static String lockIdleLabel(Context c) {
        int m = getLockIdleMinutes(c);
        if (m <= 0) return I18n.resourceString(c, R.string.status_off);
        return m + " " + I18n.resourceString(c, R.string.text_min_938b57);
    }

    public static int getStaySeconds(Context c) {
        SharedPreferences p = prefs(c);
        if (!p.getBoolean("scene_seconds_default_60", false)) {
            SharedPreferences.Editor ed = p.edit().putBoolean("scene_seconds_default_60", true);
            if (!p.contains("scene_seconds") || p.getInt("scene_seconds", 20) == 20) {
                ed.putInt("scene_seconds", 60);
            }
            ed.apply();
        }
        int s = p.getInt("scene_seconds", 60);
        return s >= 5 ? s : 60;
    }

    public static int cycleStaySeconds(Context c) {
        int cur = getStaySeconds(c);
        int next = STAY_OPTIONS[0];
        for (int i = 0; i < STAY_OPTIONS.length; i++) {
            if (STAY_OPTIONS[i] == cur) {
                next = STAY_OPTIONS[(i + 1) % STAY_OPTIONS.length];
                break;
            }
        }
        prefs(c).edit().putInt("scene_seconds", next).apply();
        return next;
    }

    public static String getStayIntervalLabel(Context c) {
        int sec = getStaySeconds(c);
        if (sec >= 60 && sec % 60 == 0) {
            int mins = sec / 60;
            return mins + " " + I18n.resourceString(c, mins == 1 ? R.string.unit_minute_one : R.string.unit_minute_other);
        }
        return sec + " " + I18n.resourceString(c, R.string.text_seconds_344f8a);
    }

    /** The small app-name bubble above the focused Night Scenes dock icon. On by default. */
    public static boolean isDockNamesShown(Context c) {
        return prefs(c).getBoolean("dock_names", true);
    }

    public static void setDockNamesShown(Context c, boolean shown) {
        prefs(c).edit().putBoolean("dock_names", shown).apply();
    }

    public static boolean isClock24h(Context c) {
        return prefs(c).getBoolean("clock_24h", false);
    }

    public static void setClock24h(Context c, boolean is24h) {
        prefs(c).edit().putBoolean("clock_24h", is24h).apply();
    }

    public static String getClockStyle(Context c) {
        return prefs(c).getString("clock_style", CLOCK_STYLE_DUO);
    }

    public static void setClockStyle(Context c, String style) {
        prefs(c).edit().putString("clock_style", style).apply();
    }

    public static String cycleClockStyle(Context c) {
        String cur = getClockStyle(c);
        String next = CLOCK_STYLES[0];
        for (int i = 0; i < CLOCK_STYLES.length; i++) {
            if (CLOCK_STYLES[i].equals(cur)) {
                next = CLOCK_STYLES[(i + 1) % CLOCK_STYLES.length];
                break;
            }
        }
        setClockStyle(c, next);
        return next;
    }

    public static String clockStyleLabel(Context c) {
        String st = getClockStyle(c);
        if (CLOCK_STYLE_ROUNDED.equals(st)) return I18n.resourceString(c, R.string.text_iphone_rounded);
        if (CLOCK_STYLE_TALL.equals(st)) return I18n.resourceString(c, R.string.text_tall_glass);
        return I18n.resourceString(c, R.string.text_iphone_duo);
    }

    private static InputStream openAssetStream(Context c, String assetPath) throws java.io.IOException {
        try {
            return c.getAssets().open(assetPath);
        } catch (java.io.IOException e) {
            if (assetPath.toLowerCase(Locale.US).endsWith(".jpg")) {
                String webpPath = assetPath.substring(0, assetPath.length() - 4) + ".webp";
                try {
                    return c.getAssets().open(webpPath);
                } catch (java.io.IOException ignored) {
                }
            }
            return c.getAssets().open(assetPath.replace('/', '\\'));
        }
    }

    private static boolean lowMemorySceneMode(Context c) {
        return CrashGuard.isMinimalMode(c) || CustomMedia.isWeakBox(c);
    }

    private static int[] sceneBitmapBounds(Context c) {
        int[] bounds = CustomMedia.getPreferredWallpaperBounds(c);
        if (lowMemorySceneMode(c)) {
            bounds[0] = Math.min(bounds[0], 1280);
            bounds[1] = Math.min(bounds[1], 720);
        }
        return bounds;
    }

    public static Bitmap loadAssetBitmap(Context c, String assetPath, int reqW, int reqH) {
        if (assetPath == null) return null;
        try (InputStream isBounds = openAssetStream(c, assetPath)) {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(isBounds, null, opts);
            opts.inSampleSize = 1;
            while (opts.outWidth / (opts.inSampleSize * 2) >= reqW
                    && opts.outHeight / (opts.inSampleSize * 2) >= reqH) {
                opts.inSampleSize *= 2;
            }
            opts.inJustDecodeBounds = false;
            String lower = assetPath.toLowerCase(Locale.US);
            boolean isOpaqueBg = lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                    || (lower.endsWith(".webp") && !lower.contains("-fg."));
            boolean maxRes = CustomMedia.isMaxResolutionWallpaperEnabled(c);
            opts.inPreferredConfig = (isOpaqueBg && !maxRes) ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888;
            try (InputStream is = openAssetStream(c, assetPath)) {
                return BitmapFactory.decodeStream(is, null, opts);
            }
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * Multi-layer Scene View that renders the active scene (and crossfades to the next scene),
     * including background, shade gradients, refractive glass clock, waterline reflection,
     * foreground mountain/tree cutouts, and the date + weather line.
     */
    public static final class SceneView extends View {
        public interface OnSceneChangedListener {
            void onSceneChanged(Bitmap currentBgBitmap);
        }

        private static final java.util.concurrent.ExecutorService SCENE_IO =
                Ui.newIdlePool(1, 20L, "scene-io");
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Map<String, LoadedScene> cache = new HashMap<>();
        private List<String> activeIds = new ArrayList<>();
        private int activeIdx = 0;
        private String currentId = "night";
        private String prevId = null;
        private float crossfade = 1f;
        private ValueAnimator fadeAnim;
        private OnSceneChangedListener listener;
        private int advanceGen = 0;

        private String weatherTemp;
        private String weatherDesc;
        private int weatherCode = -1;
        private boolean lockScreenMode = false;
        private boolean classicClockOnlyMode = false;
        private boolean lastMaxResSetting = false;
        private int folderFlipCounter = 0;

        private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint crossfadePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint shadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint clockFillPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint clockWetPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint clockFrostPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint clockStrokePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint clockShadowPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint datePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint greetPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Rect srcRect = new Rect();
        private final Rect fullDstRect = new Rect();
        private final Rect digitBounds = new Rect();
        private final RectF dstRect = new RectF();
        private final Matrix shaderMatrix = new Matrix();

        private Bitmap lastNotifiedBg;
        private Bitmap cachedFrameBmp;
        private String cachedFrameKey;
        private Bitmap nextFrameBmp;
        private String nextFrameKey;
        private String lastTickSignature;

        private final Runnable rotateTick = new Runnable() {
            @Override
            public void run() {
                advanceScene();
            }
        };

        private final Runnable clockTick = new Runnable() {
            @Override
            public void run() {
                Context ctx = getContext();
                String sig = formatTime(ctx) + "|" + buildGreeting(ctx);
                if (!sig.equals(lastTickSignature)) {
                    lastTickSignature = sig;
                    invalidate();
                }
                long now = System.currentTimeMillis();
                long delay = 15000L - (now % 15000L);
                handler.postDelayed(this, Math.max(1000L, delay));
            }
        };

        private static final class LoadedScene {
            final Spec spec;
            long customTs;
            long customFgTs;
            boolean ownsBg = true;
            boolean ownsFg = true;
            Bitmap bg;
            Bitmap fg;
            Bitmap glassBaked;
            Bitmap glassWetBaked;
            BitmapShader glassShader;
            BitmapShader glassWetShader;
            /** Clock uses the same Liquid Glass look as the dock / cards (custom, classic, reddit, folder walls). */
            boolean dockGlass;
            /** Average luminance behind the clock region (0..1). */
            float clockLum = 0.35f;

            LoadedScene(Spec spec) {
                this.spec = spec;
            }

            void recycle() {
                if (ownsBg && bg != null && !bg.isRecycled()) bg.recycle();
                if (ownsFg && fg != null && !fg.isRecycled()) fg.recycle();
                if (glassBaked != null && !glassBaked.isRecycled()) glassBaked.recycle();
                if (glassWetBaked != null && !glassWetBaked.isRecycled()) glassWetBaked.recycle();
                bg = null;
                fg = null;
                glassBaked = null;
                glassWetBaked = null;
                glassShader = null;
                glassWetShader = null;
            }
        }

        public SceneView(Context c) {
            super(c);
            bmpPaint.setDither(true);
            shadePaint.setDither(true);
            lastMaxResSetting = CustomMedia.isMaxResolutionWallpaperEnabled(c);
            clockFillPaint.setStyle(Paint.Style.FILL);
            clockWetPaint.setStyle(Paint.Style.FILL);
            clockFrostPaint.setStyle(Paint.Style.FILL);

            clockStrokePaint.setStyle(Paint.Style.STROKE);
            clockStrokePaint.setStrokeCap(Paint.Cap.ROUND);
            clockStrokePaint.setStrokeJoin(Paint.Join.ROUND);

            clockShadowPaint.setStyle(Paint.Style.FILL);

            int textExtraFlags = Paint.SUBPIXEL_TEXT_FLAG | Paint.DITHER_FLAG;
            for (TextPaint tp : new TextPaint[]{
                    clockFillPaint, clockWetPaint, clockFrostPaint,
                    clockStrokePaint, clockShadowPaint, datePaint, greetPaint}) {
                tp.setFlags(tp.getFlags() | textExtraFlags);
            }

            datePaint.setTypeface(Ui.font(c, "semibold"));
            greetPaint.setTypeface(Ui.font(c, "semibold"));
        }

        public void setOnSceneChangedListener(OnSceneChangedListener l) {
            this.listener = l;
        }

        public void setWeather(String temp, String desc, int code) {
            boolean changed = !java.util.Objects.equals(this.weatherTemp, temp)
                    || !java.util.Objects.equals(this.weatherDesc, desc)
                    || this.weatherCode != code;
            this.weatherTemp = temp;
            this.weatherDesc = desc;
            this.weatherCode = code;
            if (changed) invalidate();
        }

        public void setLockScreenMode(boolean lockMode) {
            if (this.lockScreenMode != lockMode) {
                this.lockScreenMode = lockMode;
                this.cachedFrameKey = null;
                syncSettings();
            }
        }

        public boolean isLockScreenMode() {
            return lockScreenMode;
        }

        public void setClassicClockOnlyMode(boolean clockOnly) {
            if (this.classicClockOnlyMode != clockOnly) {
                this.classicClockOnlyMode = clockOnly;
                this.cachedFrameKey = null;
                invalidate();
            }
        }

        public boolean isClassicClockOnlyMode() {
            return classicClockOnlyMode;
        }

        private Bitmap classicWallBmp;

        public void setClassicWallpaperBitmap(Bitmap bmp) {
            if (this.classicWallBmp != bmp) {
                this.classicWallBmp = bmp;
                LoadedScene old = cache.remove("__classic_wall__");
                if (old != null) old.recycle();
                this.cachedFrameKey = null;
                invalidate();
            }
        }

        public void onRedditWallpaperUpdated() {
            java.util.Iterator<Map.Entry<String, LoadedScene>> it = cache.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, LoadedScene> e = it.next();
                if (REDDIT_WALLPAPER_ID.equals(baseSceneId(e.getKey()))) {
                    LoadedScene ls = e.getValue();
                    if (ls != null) ls.recycle();
                    it.remove();
                }
            }
            ensureLoaded(currentId);
            notifySceneBackdrop();
            cachedFrameKey = null;
            invalidate();
        }

        public void syncSettings() {
            advanceGen++;
            Context c = getContext();
            boolean maxRes = CustomMedia.isMaxResolutionWallpaperEnabled(c);
            if (this.lastMaxResSetting != maxRes) {
                this.lastMaxResSetting = maxRes;
                for (LoadedScene ls : cache.values()) {
                    if (ls != null) ls.recycle();
                }
                cache.clear();
                this.cachedFrameKey = null;
            }
            List<String> enabled = lockScreenMode ? getEnabledLockSceneIds(c) : getEnabledSceneIds(c);
            activeIds = enabled;
            String preferKey = lockScreenMode ? "prefer_lock_scene_id" : "prefer_scene_id";
            String prefer = prefs(c).getString(preferKey, null);
            if (prefer != null) {
                prefs(c).edit().remove(preferKey).apply();
                if (activeIds.contains(prefer)) {
                    currentId = prefer;
                    prevId = null;
                    crossfade = 1f;
                }
            }
            String curBase = baseSceneId(currentId);
            if (!activeIds.contains(curBase)) {
                currentId = activeIds.get(0);
                activeIdx = 0;
                prevId = null;
                crossfade = 1f;
            } else {
                activeIdx = activeIds.indexOf(curBase);
            }
            if (FOLDER_SHUFFLE_ID.equals(baseSceneId(currentId))
                    || LOCK_FOLDER_SHUFFLE_ID.equals(baseSceneId(currentId))
                    || REDDIT_WALLPAPER_ID.equals(baseSceneId(currentId))) {
                LoadedScene old = cache.remove(currentId);
                if (old != null) old.recycle();
            }
            ensureLoaded(currentId);
            evictUnusedScenes();
            notifySceneBackdrop();
            scheduleNextRotation();
            invalidate();
        }

        private void evictUnusedScenes() {
            java.util.Iterator<Map.Entry<String, LoadedScene>> it = cache.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, LoadedScene> e = it.next();
                String k = e.getKey();
                if (!k.equals(currentId) && !k.equals(prevId)) {
                    LoadedScene ls = e.getValue();
                    if (ls != null) ls.recycle();
                    it.remove();
                }
            }
        }

        public void releaseCache() {
            stop();
            for (LoadedScene ls : cache.values()) {
                if (ls != null) ls.recycle();
            }
            cache.clear();
            if (cachedFrameBmp != null && !cachedFrameBmp.isRecycled()) {
                cachedFrameBmp.recycle();
            }
            cachedFrameBmp = null;
            cachedFrameKey = null;
            if (nextFrameBmp != null && !nextFrameBmp.isRecycled()) {
                nextFrameBmp.recycle();
            }
            nextFrameBmp = null;
            nextFrameKey = null;
            lastNotifiedBg = null;
        }

        public Bitmap getCurrentBgBitmap() {
            LoadedScene ls = ensureLoaded(currentId);
            return ls != null ? ls.bg : null;
        }

        private void notifySceneBackdrop() {
            if (listener != null) {
                LoadedScene ls = ensureLoaded(currentId);
                if (ls != null && ls.bg != null && ls.bg != lastNotifiedBg) {
                    lastNotifiedBg = ls.bg;
                    listener.onSceneChanged(ls.bg);
                }
            }
        }

        public void start() {
            handler.removeCallbacks(clockTick);
            handler.post(clockTick);
            scheduleNextRotation();
        }

        public void stop() {
            advanceGen++;
            handler.removeCallbacks(clockTick);
            handler.removeCallbacks(rotateTick);
            if (fadeAnim != null) fadeAnim.cancel();
            if (nextFrameBmp != null && !nextFrameBmp.isRecycled()) {
                nextFrameBmp.recycle();
            }
            nextFrameBmp = null;
            nextFrameKey = null;
            if (prevId != null) {
                prevId = null;
                crossfade = 1f;
                evictUnusedScenes();
            }
        }

        private boolean canRotate() {
            if (classicClockOnlyMode) return false;
            if (activeIds.size() > 1) return true;
            for (String id : activeIds) {
                String b = baseSceneId(id);
                if (FOLDER_SHUFFLE_ID.equals(b) || LOCK_FOLDER_SHUFFLE_ID.equals(b) || REDDIT_WALLPAPER_ID.equals(b)) {
                    return true;
                }
            }
            return false;
        }

        private void scheduleNextRotation() {
            handler.removeCallbacks(rotateTick);
            if (canRotate()) {
                long delayMs = getStaySeconds(getContext()) * 1000L;
                if (REDDIT_WALLPAPER_ID.equals(baseSceneId(currentId))) {
                    int mins = CustomMedia.getRedditIntervalMinutes(getContext(), CustomMedia.SCOPE_SCENE);
                    delayMs = Math.max(60_000L, mins * 60_000L);
                }
                handler.postDelayed(rotateTick, delayMs);
            }
        }

        public void advanceScene() {
            if (!canRotate()) return;
            final int gen = ++advanceGen;
            activeIdx = (activeIdx + 1) % activeIds.size();
            String nextBase = activeIds.get(activeIdx);
            if (REDDIT_WALLPAPER_ID.equals(nextBase)) {
                CustomMedia.fetchNextRedditWallpaperAsync(getContext(), CustomMedia.SCOPE_SCENE, () -> {
                    if (gen != advanceGen || !isAttachedToWindow()) return;
                    folderFlipCounter = (folderFlipCounter + 1) % 2;
                    prepareAndCrossfade(REDDIT_WALLPAPER_ID + "#" + folderFlipCounter, gen);
                });
                scheduleNextRotation();
                return;
            }
            final String nextId;
            if (FOLDER_SHUFFLE_ID.equals(nextBase) || LOCK_FOLDER_SHUFFLE_ID.equals(nextBase)) {
                folderFlipCounter = (folderFlipCounter + 1) % 2;
                nextId = nextBase + "#" + folderFlipCounter;
                LoadedScene stale = cache.remove(nextId);
                if (stale != null) stale.recycle();
            } else {
                nextId = nextBase;
            }
            prepareAndCrossfade(nextId, gen);
            scheduleNextRotation();
        }

        private void prepareAndCrossfade(final String targetId, final int gen) {
            final int w = getWidth(), h = getHeight();
            final Context ctx = getContext().getApplicationContext();
            final boolean maxRes = CustomMedia.isMaxResolutionWallpaperEnabled(ctx);
            final boolean lowMemory = lowMemorySceneMode(ctx);
            final int maxDimW = maxRes ? (lowMemory ? 1280 : 4096) : (lowMemory ? 1280 : 1920);
            final int maxDimH = maxRes ? (lowMemory ? 720 : 4096) : (lowMemory ? 720 : 1080);
            final int fw = Math.max(1, Math.min(w > 0 ? w : 1920, maxDimW));
            final int fh = Math.max(1, Math.min(h > 0 ? h : 1080, maxDimH));
            SCENE_IO.execute(() -> {
                if (gen != advanceGen) return;
                final LoadedScene nextLs = loadSceneForId(ctx, targetId);
                if (gen != advanceGen || nextLs == null || nextLs.bg == null) return;
                if (lowMemory) {
                    handler.post(() -> {
                        if (gen != advanceGen || !isAttachedToWindow()) {
                            if (!cache.containsValue(nextLs)) nextLs.recycle();
                            return;
                        }
                        if (fadeAnim != null) fadeAnim.cancel();
                        cache.put(targetId, nextLs);
                        prevId = null;
                        currentId = targetId;
                        crossfade = 1f;
                        if (cachedFrameBmp != null && !cachedFrameBmp.isRecycled()) cachedFrameBmp.recycle();
                        cachedFrameBmp = null;
                        cachedFrameKey = null;
                        if (nextFrameBmp != null && !nextFrameBmp.isRecycled()) nextFrameBmp.recycle();
                        nextFrameBmp = null;
                        nextFrameKey = null;
                        evictUnusedScenes();
                        notifySceneBackdrop();
                        invalidate();
                    });
                    return;
                }
                final String targetKey = buildFrameKey(ctx, targetId, fw, fh);
                final Bitmap.Config cfg = frameBitmapConfig();
                final Bitmap rendered = createFrameBitmap(fw, fh, cfg);
                if (rendered == null) {
                    if (!cache.containsValue(nextLs)) nextLs.recycle();
                    return;
                }
                try {
                    drawScene(new Canvas(rendered), nextLs, fw, fh, 1f);
                } catch (Throwable t) {
                    if (!rendered.isRecycled()) rendered.recycle();
                    if (!cache.containsValue(nextLs)) nextLs.recycle();
                    return;
                }
                handler.post(() -> {
                    if (gen != advanceGen || !isAttachedToWindow()) {
                        if (!rendered.isRecycled()) rendered.recycle();
                        if (!cache.containsValue(nextLs)) nextLs.recycle();
                        return;
                    }
                    cache.put(targetId, nextLs);
                    prevId = currentId;
                    currentId = targetId;
                    if (nextFrameBmp != null && !nextFrameBmp.isRecycled()) {
                        nextFrameBmp.recycle();
                    }
                    nextFrameBmp = rendered;
                    nextFrameKey = targetKey;
                    notifySceneBackdrop();

                    if (cachedFrameBmp == null || cachedFrameBmp.isRecycled()) {
                        cachedFrameBmp = nextFrameBmp;
                        cachedFrameKey = nextFrameKey;
                        nextFrameBmp = null;
                        nextFrameKey = null;
                        prevId = null;
                        crossfade = 1f;
                        evictUnusedScenes();
                        invalidate();
                        return;
                    }

                    if (fadeAnim != null) fadeAnim.cancel();
                    crossfade = 0f;
                    fadeAnim = ValueAnimator.ofFloat(0f, 1f);
                    fadeAnim.setDuration(1200L);
                    fadeAnim.addUpdateListener(a -> {
                        crossfade = (Float) a.getAnimatedValue();
                        if (crossfade >= 1f) {
                            if (cachedFrameBmp != null && !cachedFrameBmp.isRecycled()) {
                                cachedFrameBmp.recycle();
                            }
                            cachedFrameBmp = nextFrameBmp;
                            cachedFrameKey = nextFrameKey;
                            nextFrameBmp = null;
                            nextFrameKey = null;
                            prevId = null;
                            evictUnusedScenes();
                        }
                        invalidate();
                    });
                    fadeAnim.start();
                });
            });
        }

        private LoadedScene loadSceneForId(Context c, String id) {
            String base = baseSceneId(id);
            int[] wb = sceneBitmapBounds(c);
            int reqW = wb[0], reqH = wb[1];
            int cSlot = customSlotFromId(base);
            if (cSlot > 0) {
                long ts = CustomMedia.getCustomSceneTimestamp(c, cSlot);
                long fgTs = CustomMedia.getCustomSceneForegroundTimestamp(c, cSlot);
                LoadedScene ls = new LoadedScene(byId(base));
                ls.customTs = ts;
                ls.customFgTs = fgTs;
                ls.ownsBg = false;
                ls.ownsFg = false;
                ls.bg = CustomMedia.getCustomSceneWallpaper(c, cSlot, reqW, reqH);
                if (ls.bg == null) {
                    ls.ownsBg = true;
                    ls.bg = loadAssetBitmap(c, ALL[0].bgAsset, reqW, reqH);
                }
                ls.fg = CustomMedia.getCustomSceneForeground(c, cSlot, reqW, reqH);
                bakeLoadedGlassFromBg(ls, false);
                return ls;
            }
            if (REDDIT_WALLPAPER_ID.equals(base)) {
                Bitmap rBmp = CustomMedia.getRedditWallpaperBitmap(c, CustomMedia.SCOPE_SCENE, reqW, reqH);
                long rTs = CustomMedia.getRedditWallpaperTimestamp(c, CustomMedia.SCOPE_SCENE);
                LoadedScene ls = new LoadedScene(REDDIT_WALLPAPER_SPEC);
                if (rBmp != null && !rBmp.isRecycled()) {
                    ls.customTs = rTs;
                    ls.ownsBg = false;
                    ls.bg = rBmp;
                } else {
                    ls.customTs = -1L;
                    ls.ownsBg = true;
                    ls.bg = loadAssetBitmap(c, ALL[0].bgAsset, reqW, reqH);
                }
                bakeLoadedGlassFromBg(ls, false);
                return ls;
            }
            if (LOCK_CUSTOM_ID.equals(base)) {
                long ts = CustomMedia.getCustomLockTimestamp(c);
                LoadedScene ls = new LoadedScene(LOCK_CUSTOM_SPEC);
                ls.customTs = ts;
                ls.ownsBg = false;
                ls.bg = CustomMedia.getCustomLockWallpaper(c, reqW, reqH);
                if (ls.bg == null) {
                    ls.ownsBg = true;
                    ls.bg = loadAssetBitmap(c, ALL[0].bgAsset, reqW, reqH);
                }
                bakeLoadedGlassFromBg(ls, false);
                return ls;
            }
            if (FOLDER_SHUFFLE_ID.equals(base) || LOCK_FOLDER_SHUFFLE_ID.equals(base)) {
                String scope = LOCK_FOLDER_SHUFFLE_ID.equals(base)
                        ? CustomMedia.SCOPE_LOCK
                        : CustomMedia.SCOPE_SCENE;
                Spec spec = LOCK_FOLDER_SHUFFLE_ID.equals(base) ? LOCK_FOLDER_SHUFFLE_SPEC : FOLDER_SHUFFLE_SPEC;
                LoadedScene ls = new LoadedScene(spec);
                ls.customTs = System.currentTimeMillis();
                ls.ownsBg = true;
                ls.bg = CustomMedia.getNextShuffledFolderBitmap(c, scope, reqW, reqH, true);
                if (ls.bg == null) {
                    ls.bg = loadAssetBitmap(c, ALL[0].bgAsset, reqW, reqH);
                }
                bakeLoadedGlassFromBg(ls, false);
                return ls;
            }
            Spec spec = byId(base);
            LoadedScene ls = new LoadedScene(spec);
            if (base.startsWith("grad:")) {
                ls.bg = createGradientBitmap(base, reqW, reqH);
            } else {
                ls.bg = loadAssetBitmap(c, spec.bgAsset, reqW, reqH);
            }
            if (spec.fgAsset != null) {
                ls.fg = loadAssetBitmap(c, spec.fgAsset, reqW, reqH);
            }
            if (spec.glassAsset != null) {
                Bitmap rawGlass = loadAssetBitmap(c, spec.glassAsset, 480, 270);
                if (rawGlass != null) {
                    ls.glassBaked = bakeGlassTexture(rawGlass, spec.darkClock, false);
                    ls.glassShader = new BitmapShader(ls.glassBaked, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                    if (spec.waterSplit) {
                        ls.glassWetBaked = bakeGlassTexture(rawGlass, false, true);
                        ls.glassWetShader = new BitmapShader(ls.glassWetBaked, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                    }
                    rawGlass.recycle();
                }
            } else {
                bakeLoadedGlassFromBg(ls, spec.darkClock);
            }
            return ls;
        }

        private LoadedScene ensureLoaded(String id) {
            Context c = getContext();
            if (classicClockOnlyMode && classicWallBmp != null && !classicWallBmp.isRecycled()) {
                LoadedScene cls = cache.get("__classic_wall__");
                int genId = classicWallBmp.getGenerationId();
                if (cls != null && cls.bg == classicWallBmp && cls.customTs == genId && cls.glassBaked != null) {
                    return cls;
                }
                if (cls != null) cls.recycle();
                cls = new LoadedScene(ALL[0]);
                cls.customTs = genId;
                cls.ownsBg = false;
                cls.bg = classicWallBmp;
                bakeLoadedGlassFromBg(cls, false);
                cache.put("__classic_wall__", cls);
                return cls;
            }
            LoadedScene ls = cache.get(id);
            String base = baseSceneId(id);
            int cSlot = customSlotFromId(base);
            if (cSlot > 0) {
                long ts = CustomMedia.getCustomSceneTimestamp(c, cSlot);
                long fgTs = CustomMedia.getCustomSceneForegroundTimestamp(c, cSlot);
                if (ls != null && ls.bg != null && !ls.bg.isRecycled()
                        && ls.customTs == ts && ls.customFgTs == fgTs
                        && (ls.fg == null || !ls.fg.isRecycled())) {
                    return ls;
                }
                if (ls != null) ls.recycle();
                ls = loadSceneForId(c, id);
                cache.put(id, ls);
                return ls;
            }
            if (REDDIT_WALLPAPER_ID.equals(base)) {
                int[] rb = sceneBitmapBounds(c);
                Bitmap rBmp = CustomMedia.getRedditWallpaperBitmap(c, CustomMedia.SCOPE_SCENE, rb[0], rb[1]);
                long rTs = CustomMedia.getRedditWallpaperTimestamp(c, CustomMedia.SCOPE_SCENE);
                if (ls != null && ls.bg != null && !ls.bg.isRecycled()
                        && ((rBmp != null && ls.bg == rBmp && ls.customTs == rTs)
                        || (rBmp == null && ls.customTs == -1L))) {
                    return ls;
                }
                if (ls != null) ls.recycle();
                ls = new LoadedScene(REDDIT_WALLPAPER_SPEC);
                if (rBmp != null && !rBmp.isRecycled()) {
                    ls.customTs = rTs;
                    ls.ownsBg = false;
                    ls.bg = rBmp;
                } else {
                    ls.customTs = -1L;
                    ls.ownsBg = true;
                    ls.bg = loadAssetBitmap(c, ALL[0].bgAsset, rb[0], rb[1]);
                    CustomMedia.fetchNextRedditWallpaperAsync(c, CustomMedia.SCOPE_SCENE, () -> {
                        cache.remove(id);
                        cachedFrameKey = null;
                        notifySceneBackdrop();
                        invalidate();
                    });
                }
                bakeLoadedGlassFromBg(ls, false);
                cache.put(id, ls);
                return ls;
            }
            if (LOCK_CUSTOM_ID.equals(base)) {
                long ts = CustomMedia.getCustomLockTimestamp(c);
                if (ls != null && ls.bg != null && !ls.bg.isRecycled() && ls.customTs == ts) {
                    return ls;
                }
                if (ls != null) ls.recycle();
                ls = loadSceneForId(c, id);
                cache.put(id, ls);
                return ls;
            }
            if (FOLDER_SHUFFLE_ID.equals(base) || LOCK_FOLDER_SHUFFLE_ID.equals(base)) {
                if (ls != null && ls.bg != null && !ls.bg.isRecycled()) {
                    return ls;
                }
                ls = loadSceneForId(c, id);
                cache.put(id, ls);
                return ls;
            }
            if (ls != null && ls.bg != null && !ls.bg.isRecycled()) return ls;
            ls = loadSceneForId(c, id);
            cache.put(id, ls);
            return ls;
        }

        private static void bakeLoadedGlassFromBg(LoadedScene ls, boolean darkClock) {
            if (ls.bg != null && !ls.bg.isRecycled()) {
                int w = 480, h = 270;
                Bitmap cropped = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                Canvas cropCv = new Canvas(cropped);
                int bw = ls.bg.getWidth(), bh = ls.bg.getHeight();
                float scale = Math.max((float) w / Math.max(1, bw), (float) h / Math.max(1, bh));
                float sw = w / scale, sh = h / scale;
                int sx = Math.max(0, Math.round((bw - sw) * 0.5f));
                int sy = Math.max(0, Math.round((bh - sh) * 0.5f));
                cropCv.drawBitmap(ls.bg,
                        new Rect(sx, sy, Math.min(bw, Math.round(sx + sw)), Math.min(bh, Math.round(sy + sh))),
                        new Rect(0, 0, w, h),
                        new Paint(Paint.FILTER_BITMAP_FLAG));

                // Sample average luminance of the clock region (upper-middle 10%..55%)
                float sumLum = 0f;
                int count = 0;
                for (int py = h / 10; py < (h * 55) / 100; py += 6) {
                    for (int px = w / 8; px < (w * 7) / 8; px += 8) {
                        int c = cropped.getPixel(px, py);
                        float r = ((c >> 16) & 0xFF) / 255f;
                        float g = ((c >> 8) & 0xFF) / 255f;
                        float b = (c & 0xFF) / 255f;
                        sumLum += (0.2126f * r + 0.7152f * g + 0.0722f * b);
                        count++;
                    }
                }
                float avgLum = count > 0 ? (sumLum / count) : 0.35f;

                // Deep refractive blur so background colors blend smoothly into the clock digits
                Bitmap smallBlur = Ui.blur(cropped, 160, 90, 8, 3);
                Bitmap base = Bitmap.createScaledBitmap(smallBlur != null ? smallBlur : cropped, w, h, true);
                if (smallBlur != null && smallBlur != base && smallBlur != cropped) smallBlur.recycle();
                cropped.recycle();

                Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                Canvas cv = new Canvas(out);
                ColorMatrix cm = new ColorMatrix();
                if (darkClock) {
                    cm.setSaturation(0.95f);
                    ColorMatrix sc = new ColorMatrix(new float[]{
                        0.48f, 0, 0, 0, 0,
                        0, 0.48f, 0, 0, 0,
                        0, 0, 0.48f, 0, 0,
                        0, 0, 0, 1f, 0
                    });
                    cm.postConcat(sc);
                } else {
                    // Dock / card Liquid Glass body: the blurred wallpaper itself with gentle saturation,
                    // then an adaptive tint exactly like MainActivity.LiquidGlass.tintFor(): darker glass
                    // over bright artwork, light frost over dark artwork, so digits always stand out.
                    cm.setSaturation(1.6f);
                    // Same colour lift as Ui.glassBackdrop() used by the dock and cards
                    cm.postConcat(new ColorMatrix(new float[]{
                        1.05f, 0, 0, 0, 14,
                        0, 1.05f, 0, 0, 14,
                        0, 0, 1.05f, 0, 14,
                        0, 0, 0, 1f, 0
                    }));
                }
                Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
                p.setColorFilter(new ColorMatrixColorFilter(cm));
                cv.drawBitmap(base, 0, 0, p);
                if (base != out) base.recycle();

                if (!darkClock) {
                    // Exactly MainActivity.LiquidGlass.tintFor(): up to 36% black over bright art,
                    // a light white frost (max ~14%) over dark art.
                    int tint;
                    if (avgLum >= 0.45f) {
                        int a = Math.round(0x1F + (Math.min(avgLum, 0.85f) - 0.45f) / 0.4f * (0x5C - 0x1F));
                        tint = Color.argb(a, 0, 0, 0);
                    } else {
                        int a = Math.round((0.45f - Math.max(avgLum, 0.05f)) / 0.4f * 0x24);
                        tint = Color.argb(a, 255, 255, 255);
                    }
                    cv.drawColor(tint);
                    ls.dockGlass = true;
                    ls.clockLum = avgLum;
                } else {
                    // Luminous specular glass sheen while keeping background colors vivid
                    Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
                    int[] colors = {
                        Color.argb(46, 255, 255, 255),
                        Color.argb(22, 255, 255, 255),
                        Color.argb(10, 255, 255, 255),
                        Color.argb(26, 255, 255, 255)
                    };
                    sheen.setShader(new LinearGradient(
                            0, 0, w * 0.45f, h,
                            colors, new float[]{0f, 0.35f, 0.65f, 1f},
                            Shader.TileMode.CLAMP));
                    cv.drawRect(0, 0, w, h, sheen);
                }

                ls.glassBaked = out;
                ls.glassShader = new BitmapShader(ls.glassBaked, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            }
        }

        private static Bitmap bakeGlassTexture(Bitmap src, boolean darkClock, boolean wetBlur) {
            int w = 480, h = 270;
            Bitmap base = Ui.blur(src, w, h, wetBlur ? 4 : 2, 2);
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(out);

            ColorMatrix cm = new ColorMatrix();
            if (darkClock) {
                // Fog scene: brightness(0.46) saturate(0.9)
                cm.setSaturation(0.9f);
                ColorMatrix scale = new ColorMatrix(new float[]{
                    0.46f, 0, 0, 0, 0,
                    0, 0.46f, 0, 0, 0,
                    0, 0, 0.46f, 0, 0,
                    0, 0, 0, 1f, 0
                });
                cm.postConcat(scale);
            } else {
                // Standard glass clock: brightness(1.08) saturate(1.25)
                cm.setSaturation(1.25f);
                ColorMatrix scale = new ColorMatrix(new float[]{
                    1.08f, 0, 0, 0, 10,
                    0, 1.08f, 0, 0, 8,
                    0, 0, 1.08f, 0, 10,
                    0, 0, 0, 1f, 0
                });
                cm.postConcat(scale);
            }
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
            p.setColorFilter(new ColorMatrixColorFilter(cm));
            cv.drawBitmap(base, 0, 0, p);
            if (base != src) base.recycle();

            // Specular diagonal glass sheen (160deg)
            Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
            int[] colors = darkClock ? new int[]{
                Color.argb(65, 255, 255, 255),
                Color.argb(28, 255, 255, 255),
                Color.argb(10, 255, 255, 255),
                Color.argb(25, 255, 255, 255)
            } : new int[]{
                Color.argb(68, 255, 255, 255),
                Color.argb(28, 255, 255, 255),
                Color.argb(10, 255, 255, 255),
                Color.argb(26, 255, 255, 255)
            };
            sheen.setShader(new LinearGradient(
                    0, 0, w * 0.45f, h,
                    colors, new float[]{0f, 0.35f, 0.65f, 1f},
                    Shader.TileMode.CLAMP));
            cv.drawRect(0, 0, w, h, sheen);
            return out;
        }

        private Bitmap.Config frameBitmapConfig() {
            if (classicClockOnlyMode) return Bitmap.Config.ARGB_8888;
            return (lowMemorySceneMode(getContext()) || !CustomMedia.isMaxResolutionWallpaperEnabled(getContext()))
                    ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888;
        }

        private static Bitmap createFrameBitmap(int w, int h, Bitmap.Config cfg) {
            try {
                return Bitmap.createBitmap(w, h, cfg);
            } catch (Throwable t) {
                return null;
            }
        }

        private String buildFrameKey(Context ctx, String sceneId, int fw, int fh) {
            int cSlot = Math.max(1, customSlotFromId(baseSceneId(sceneId)));
            return sceneId + "|" + lockScreenMode + "|" + classicClockOnlyMode + "|"
                    + CustomMedia.isMaxResolutionWallpaperEnabled(ctx) + "|"
                    + isSmallClockEnabled(ctx) + "|"
                    + formatTime(ctx) + "|"
                    + I18n.formatSceneDate(ctx, new Date()) + "|"
                    + (lockScreenMode ? "" : (weatherTemp != null ? weatherTemp : "")) + "|"
                    + (lockScreenMode ? "" : (weatherDesc != null ? weatherDesc : "")) + "|"
                    + (lockScreenMode ? -1 : weatherCode) + "|" + getClockStyle(ctx) + "|"
                    + getClockColor(ctx) + "|"
                    + getDefaultClockPos(ctx) + "|" + getCustomClockPos(ctx) + "|"
                    + getClassicClockPos(ctx) + "|" + getLockClockPos(ctx) + "|"
                    + CustomMedia.getCustomSceneTimestamp(ctx, cSlot) + "|"
                    + CustomMedia.getCustomSceneForegroundTimestamp(ctx, cSlot) + "|"
                    + CustomMedia.getRedditWallpaperTimestamp(ctx, CustomMedia.SCOPE_SCENE) + "|"
                    + (classicWallBmp != null && !classicWallBmp.isRecycled() ? classicWallBmp.getGenerationId() : 0) + "|"
                    + CustomMedia.getCustomLockTimestamp(ctx) + "|"
                    + isShowGreetingEnabled(ctx) + "|"
                    + buildGreeting(ctx) + "|" + fw + "x" + fh;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            fullDstRect.set(0, 0, w, h);

            if (prevId != null && crossfade < 1f && !classicClockOnlyMode
                    && cachedFrameBmp != null && !cachedFrameBmp.isRecycled()
                    && nextFrameBmp != null && !nextFrameBmp.isRecycled()) {
                bmpPaint.setAlpha(255);
                canvas.drawBitmap(cachedFrameBmp, null, fullDstRect, bmpPaint);
                crossfadePaint.setAlpha(Math.round(255 * crossfade));
                canvas.drawBitmap(nextFrameBmp, null, fullDstRect, crossfadePaint);
                return;
            }

            LoadedScene cur = ensureLoaded(currentId);
            if (cur != null) {
                if (classicClockOnlyMode) {
                    drawScene(canvas, cur, w, h, 1f);
                    return;
                }
                boolean maxRes = CustomMedia.isMaxResolutionWallpaperEnabled(getContext());
                boolean lowMemory = lowMemorySceneMode(getContext());
                int fw = maxRes ? Math.min(w, lowMemory ? 1280 : 4096) : Math.min(w, lowMemory ? 1280 : 1920);
                int fh = maxRes ? Math.min(h, lowMemory ? 720 : 4096) : Math.min(h, lowMemory ? 720 : 1080);
                Bitmap.Config cfg = frameBitmapConfig();
                String frameKey = buildFrameKey(getContext(), currentId, fw, fh);
                if (!frameKey.equals(cachedFrameKey) || cachedFrameBmp == null
                        || cachedFrameBmp.isRecycled()
                        || cachedFrameBmp.getWidth() != fw || cachedFrameBmp.getHeight() != fh
                        || cachedFrameBmp.getConfig() != cfg) {
                    if (cachedFrameBmp == null || cachedFrameBmp.isRecycled()
                            || cachedFrameBmp.getWidth() != fw || cachedFrameBmp.getHeight() != fh
                            || cachedFrameBmp.getConfig() != cfg) {
                        if (cachedFrameBmp != null && !cachedFrameBmp.isRecycled()) cachedFrameBmp.recycle();
                        cachedFrameBmp = createFrameBitmap(fw, fh, cfg);
                        if (cachedFrameBmp == null) {
                            cachedFrameKey = null;
                            drawScene(canvas, cur, w, h, 1f);
                            return;
                        }
                    } else if (cfg == Bitmap.Config.ARGB_8888) {
                        cachedFrameBmp.eraseColor(Color.TRANSPARENT);
                    }
                    Canvas off = new Canvas(cachedFrameBmp);
                    drawScene(off, cur, fw, fh, 1f);
                    cachedFrameKey = frameKey;
                }
                bmpPaint.setAlpha(255);
                canvas.drawBitmap(cachedFrameBmp, null, fullDstRect, bmpPaint);
            }
        }

        private void drawScene(Canvas canvas, LoadedScene ls, int w, int h, float alpha) {
            if (ls.bg == null) return;
            int alphaInt = Math.round(255 * Math.max(0f, Math.min(1f, alpha)));
            boolean layerSave = alphaInt < 255;
            if (layerSave) {
                canvas.saveLayerAlpha(0, 0, w, h, alphaInt);
            }

            Spec sp = ls.spec;
            if (!classicClockOnlyMode) {
                // 1. Background image (center-crop)
                drawCenterCrop(canvas, ls.bg, w, h);

                // 2. Scene shade gradient
                if ("water".equals(sp.id)) {
                    shadePaint.setShader(new LinearGradient(0, 0, 0, h,
                            new int[]{Color.argb(56, 14, 22, 40), Color.argb(15, 14, 22, 40), Color.argb(128, 0, 0, 0)},
                            new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                } else if ("dawn".equals(sp.id)) {
                    shadePaint.setShader(new LinearGradient(0, 0, 0, h,
                            new int[]{Color.argb(66, 30, 18, 12), Color.argb(20, 30, 18, 12), Color.argb(128, 0, 0, 0)},
                            new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP));
                } else {
                    shadePaint.setShader(new LinearGradient(0, 0, 0, h,
                            new int[]{Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(128, 0, 0, 0)},
                            new float[]{0f, 0.60f, 1f}, Shader.TileMode.CLAMP));
                }
                canvas.drawRect(0, 0, w, h, shadePaint);
            }

            // 3. Giant Glass Clock (iPhone Duo / Rounded / Tall Glass)
            float u = Math.min(w / 960f, h / 540f);
            Context ctx = getContext();
            String style = getClockStyle(ctx);
            boolean isDuo = CLOCK_STYLE_DUO.equals(style);
            boolean isRounded = CLOCK_STYLE_ROUNDED.equals(style);

            android.graphics.Typeface tf = isDuo
                    ? Ui.font(ctx, "clock_duo")
                    : isRounded
                    ? Ui.font(ctx, "clock_rounded")
                    : Ui.font(ctx, "clock");
            clockFillPaint.setTypeface(tf);
            clockWetPaint.setTypeface(tf);
            clockFrostPaint.setTypeface(tf);
            clockStrokePaint.setTypeface(tf);
            clockShadowPaint.setTypeface(tf);

            if (android.os.Build.VERSION.SDK_INT >= 26) {
                String varSettings = isDuo ? "'wght' 345, 'wdth' 75" : null;
                clockFillPaint.setFontVariationSettings(varSettings);
                clockWetPaint.setFontVariationSettings(varSettings);
                clockFrostPaint.setFontVariationSettings(varSettings);
                clockStrokePaint.setFontVariationSettings(varSettings);
                clockShadowPaint.setFontVariationSettings(varSettings);
            }

            android.graphics.PathEffect cornerFx = isDuo
                    ? new android.graphics.CornerPathEffect(3.8f * u)
                    : null;
            clockFillPaint.setPathEffect(cornerFx);
            clockWetPaint.setPathEffect(cornerFx);
            clockFrostPaint.setPathEffect(cornerFx);
            clockStrokePaint.setPathEffect(cornerFx);
            clockShadowPaint.setPathEffect(cornerFx);

            String timeStr = formatTime(ctx);
            float baseClockSizeU = classicClockOnlyMode ? 186f : sp.clockSizeU;
            float clockPx = (isRounded ? baseClockSizeU * 0.78f : isDuo ? baseClockSizeU * 0.84f : baseClockSizeU) * u;
            float scaleY = isRounded ? 1.24f : isDuo ? 1.24f : 1.0f;
            float letterSp = isDuo ? 0.01f : isRounded ? -0.01f : -0.02f;

            clockFillPaint.setTextSize(clockPx);
            clockFillPaint.setLetterSpacing(letterSp);
            clockWetPaint.setTextSize(clockPx);
            clockWetPaint.setLetterSpacing(letterSp);
            clockFrostPaint.setTextSize(clockPx);
            clockFrostPaint.setLetterSpacing(letterSp);
            clockStrokePaint.setTextSize(clockPx);
            clockStrokePaint.setLetterSpacing(letterSp);
            clockShadowPaint.setTextSize(clockPx);
            clockShadowPaint.setLetterSpacing(letterSp);

            float greetPx = 12.5f * u;
            float datePx = 13.5f * u;
            String defClockPos = getDefaultClockPos(ctx);
            boolean useUserClockPos;
            String activeClockPos;
            if (lockScreenMode) {
                useUserClockPos = true;
                activeClockPos = getLockClockPos(ctx);
            } else if (classicClockOnlyMode) {
                useUserClockPos = true;
                activeClockPos = getClassicClockPos(ctx);
            } else if (isCustomId(sp.id)) {
                useUserClockPos = true;
                activeClockPos = getCustomClockPos(ctx);
            } else if (!CLOCK_POS_DYNAMIC.equals(defClockPos)) {
                useUserClockPos = true;
                activeClockPos = defClockPos;
            } else {
                useUserClockPos = false;
                activeClockPos = CLOCK_POS_CENTER;
            }

            boolean smallClockMode = !classicClockOnlyMode && !lockScreenMode && isSmallClockEnabled(ctx);
            boolean isRightAligned = !lockScreenMode && useUserClockPos && CLOCK_POS_RIGHT.equals(activeClockPos);
            float topOffsetU = isRightAligned ? 62f : 19f;
            float baseDateTopU = (classicClockOnlyMode || smallClockMode) ? 45f : sp.dateTopU;
            float baseClockTopU = classicClockOnlyMode ? 68f : sp.clockTopU;
            float dateBaselineY = Math.max((46f + topOffsetU) * u, (baseDateTopU + topOffsetU) * u);
            float greetBaselineY = dateBaselineY - (18.5f * u);

            clockFillPaint.getTextBounds("0847", 0, 4, digitBounds);
            float rawCapH = Math.max(clockPx * 0.68f, -digitBounds.top);
            float visualCapH = rawCapH * scaleY;
            float minClockTopY = dateBaselineY + (14f * u);
            float clockVisualTopY = Math.max((baseClockTopU + topOffsetU) * u, minClockTopY);
            float baselineY = clockVisualTopY + visualCapH;

            float textW = measureClockWidth(timeStr, clockFillPaint, u, isDuo || isRounded);
            float clockX;
            if (useUserClockPos) {
                if (CLOCK_POS_LEFT.equals(activeClockPos)) {
                    clockX = 48f * u;
                } else if (CLOCK_POS_RIGHT.equals(activeClockPos)) {
                    clockX = w - textW - (48f * u);
                } else {
                    clockX = (w - textW) * 0.5f;
                }
            } else {
                clockX = sp.leftAlign ? (sp.clockLeftU * u) : ((w - textW) * 0.5f);
            }

            String clockColor = getClockColor(ctx);
            boolean customColor = !CLOCK_COLOR_GLASS.equals(clockColor);
            float topGradY = baselineY - visualCapH;
            boolean darkClk = !classicClockOnlyMode && sp.darkClock;

            if (customColor) {
                LinearGradient colorGrad = new LinearGradient(
                        0, topGradY, 0, baselineY,
                        clockColorTopArgb(clockColor),
                        clockColorBotArgb(clockColor),
                        Shader.TileMode.CLAMP);
                clockFillPaint.setShader(colorGrad);
                clockWetPaint.setShader(colorGrad);
                clockFrostPaint.setShader(new LinearGradient(
                        0, topGradY, 0, topGradY + visualCapH * 0.45f,
                        Color.argb(0x2E, 255, 255, 255), Color.argb(0, 255, 255, 255),
                        Shader.TileMode.CLAMP));
                clockStrokePaint.setStrokeWidth(Math.max(1.8f, (isDuo ? 2.2f : 1.5f) * u));
                clockStrokePaint.setShader(new LinearGradient(
                        0, topGradY, 0, baselineY,
                        new int[]{Color.argb(245, 255, 255, 255), Color.argb(190, 255, 255, 255)},
                        new float[]{0f, 1f},
                        Shader.TileMode.CLAMP));
                clockShadowPaint.setColor(Color.argb(88, 0, 0, 0));
            } else {
                if (ls.glassShader != null && ls.glassBaked != null) {
                    shaderMatrix.reset();
                    shaderMatrix.setScale((float) w / ls.glassBaked.getWidth(), (float) h / ls.glassBaked.getHeight());
                    ls.glassShader.setLocalMatrix(shaderMatrix);
                    clockFillPaint.setShader(ls.glassShader);
                } else {
                    clockFillPaint.setShader(null);
                }
                clockWetPaint.setShader(null);

                clockFrostPaint.setShader(new LinearGradient(
                        0, topGradY, 0, baselineY,
                        darkClk
                                ? new int[]{Color.argb(38, 255, 255, 255), Color.argb(68, 255, 255, 255), Color.argb(118, 255, 255, 255)}
                                : new int[]{Color.argb(52, 218, 224, 255), Color.argb(86, 236, 232, 255), Color.argb(138, 255, 242, 252)},
                        new float[]{0f, 0.52f, 1f},
                        Shader.TileMode.CLAMP));

                clockStrokePaint.setStrokeWidth(Math.max(1.7f, (isDuo ? 2.1f : 1.2f) * u));
                clockStrokePaint.setShader(new LinearGradient(
                        0, topGradY, 0, baselineY,
                        darkClk
                                ? new int[]{Color.argb(210, 255, 255, 255), Color.argb(160, 255, 255, 255), Color.argb(230, 255, 255, 255)}
                                : new int[]{Color.argb(228, 244, 248, 255), Color.argb(185, 232, 236, 255), Color.argb(250, 255, 255, 255)},
                        new float[]{0f, 0.5f, 1f},
                        Shader.TileMode.CLAMP));
                clockShadowPaint.setColor(Color.argb(42, 0, 0, 0));

                if (ls.dockGlass && (classicClockOnlyMode || ls.fg == null)) {
                    // Dock / card Liquid Glass: soft top glow + diagonal specular rim that catches light on
                    // the top-left edge and fades down the sides (same as MainActivity.LiquidGlass).
                    clockFrostPaint.setShader(new LinearGradient(
                            0, topGradY, 0, topGradY + visualCapH * 0.55f,
                            Color.argb(0x1F, 255, 255, 255), Color.argb(0, 255, 255, 255),
                            Shader.TileMode.CLAMP));
                    boolean brightBehind = ls.clockLum >= 0.45f;
                    int k = brightBehind ? 255 : 235;
                    clockStrokePaint.setStrokeWidth(Math.max(1.6f, (isDuo ? 2.0f : 1.6f) * u));
                    clockStrokePaint.setShader(new LinearGradient(
                            clockX, topGradY, clockX + textW, baselineY,
                            new int[]{
                                    Color.argb(k, 255, 255, 255),
                                    Color.argb(Math.round(k * 0.55f), 255, 255, 255),
                                    Color.argb(Math.round(k * 0.32f), 255, 255, 255),
                                    Color.argb(Math.round(k * 0.42f), 255, 255, 255),
                                    Color.argb(Math.round(k * 0.85f), 255, 255, 255)},
                            new float[]{0f, 0.22f, 0.5f, 0.78f, 1f},
                            Shader.TileMode.CLAMP));
                    clockShadowPaint.setColor(Color.argb(brightBehind ? 34 : 46, 0, 0, 0));
                }
            }

            if (!smallClockMode) {
                if (!classicClockOnlyMode && sp.waterSplit) {
                    float waterY = h * 0.55f;
                    canvas.save();
                    canvas.clipRect(0, 0, w, waterY);
                    drawStylizedClock(canvas, timeStr, clockX, baselineY, scaleY, rawCapH, clockPx, u,
                            isDuo, isRounded, false, ls, darkClk, customColor);
                    canvas.restore();

                    canvas.save();
                    canvas.clipRect(0, waterY, w, h);
                    if (!customColor && ls.glassWetShader != null && ls.glassWetBaked != null) {
                        shaderMatrix.reset();
                        shaderMatrix.setScale((float) w / ls.glassWetBaked.getWidth(), (float) h / ls.glassWetBaked.getHeight());
                        ls.glassWetShader.setLocalMatrix(shaderMatrix);
                        clockWetPaint.setShader(ls.glassWetShader);
                    }
                    drawStylizedClock(canvas, timeStr, clockX, baselineY, scaleY, rawCapH, clockPx, u,
                            isDuo, isRounded, true, ls, darkClk, customColor);
                    canvas.restore();
                } else {
                    drawStylizedClock(canvas, timeStr, clockX, baselineY, scaleY, rawCapH, clockPx, u,
                            isDuo, isRounded, false, ls, darkClk, customColor);
                }
            }

            // 4. Foreground cutout (mountain ridge / volcano / fog hills / rainforest canopy)
            if (!classicClockOnlyMode && ls.fg != null) {
                drawCenterCrop(canvas, ls.fg, w, h);
            }

            // 5. Line 1 (Greeting with person name) + Line 2 (Date & Weather) above the clock
            boolean darkDt = !classicClockOnlyMode && sp.darkDate;
            if (isShowGreetingEnabled(ctx)) {
                String greeting = buildGreeting(ctx);
                greetPaint.setTextSize(greetPx);
                greetPaint.setLetterSpacing(0.015f);
                if (darkDt) {
                    greetPaint.setColor(Color.argb(185, 22, 32, 29));
                    greetPaint.clearShadowLayer();
                } else {
                    greetPaint.setColor(Color.argb(215, 240, 242, 248));
                    greetPaint.setShadowLayer(7f * u, 0f, 1.5f * u, Color.argb(135, 0, 0, 0));
                }
                float greetW = greetPaint.measureText(greeting);
                float greetX;
                if (useUserClockPos || smallClockMode) {
                    if (CLOCK_POS_LEFT.equals(activeClockPos)) {
                        greetX = 52f * u;
                    } else if (CLOCK_POS_RIGHT.equals(activeClockPos)) {
                        greetX = w - greetW - (52f * u);
                    } else {
                        greetX = (w - greetW) * 0.5f;
                    }
                } else {
                    greetX = sp.leftAlign ? (sp.dateLeftU * u) : ((w - greetW) * 0.5f);
                }
                canvas.drawText(greeting, greetX, greetBaselineY, greetPaint);
            }

            String dateStr = I18n.formatSceneDate(ctx, new Date());
            String fullHeader = dateStr;
            if (weatherTemp != null && !weatherTemp.isEmpty()) {
                String wxDesc = weatherDesc != null && !weatherDesc.isEmpty()
                        ? " " + weatherDesc : "";
                fullHeader = dateStr + "   ·   " + weatherTemp + wxDesc;
            }
            datePaint.setTextSize(datePx);
            datePaint.setLetterSpacing(0.01f);
            if (darkDt) {
                datePaint.setColor(Color.argb(225, 22, 32, 29));
                datePaint.clearShadowLayer();
            } else {
                datePaint.setColor(Color.argb(246, 248, 248, 252));
                datePaint.setShadowLayer(8f * u, 0f, 1.5f * u, Color.argb(145, 0, 0, 0));
            }
            float dateW = datePaint.measureText(fullHeader);
            float dateX;
            if (useUserClockPos || smallClockMode) {
                if (CLOCK_POS_LEFT.equals(activeClockPos)) {
                    dateX = 52f * u;
                } else if (CLOCK_POS_RIGHT.equals(activeClockPos)) {
                    dateX = w - dateW - (52f * u);
                } else {
                    dateX = (w - dateW) * 0.5f;
                }
            } else {
                dateX = sp.leftAlign ? (sp.dateLeftU * u) : ((w - dateW) * 0.5f);
            }
            canvas.drawText(fullHeader, dateX, dateBaselineY, datePaint);

            if (smallClockMode) {
                float smallClockPx = datePx + (2f * u);
                datePaint.setTextSize(smallClockPx);
                datePaint.setLetterSpacing(0.02f);
                float smallW = datePaint.measureText(timeStr);
                float smallX;
                if (CLOCK_POS_LEFT.equals(activeClockPos)) {
                    smallX = 52f * u;
                } else if (CLOCK_POS_RIGHT.equals(activeClockPos)) {
                    smallX = w - smallW - (52f * u);
                } else {
                    smallX = (w - smallW) * 0.5f;
                }
                float smallY = dateBaselineY + (21f * u);
                canvas.drawText(timeStr, smallX, smallY, datePaint);
                datePaint.setTextSize(datePx);
                datePaint.setLetterSpacing(0.01f);
            }

            if (layerSave) {
                canvas.restore();
            }
        }

        private static String buildGreeting(Context c) {
            int hr = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
            String greet;
            if (hr >= 5 && hr < 12) {
                greet = I18n.resourceString(c, R.string.text_good_morning);
            } else if (hr >= 12 && hr < 18) {
                greet = I18n.resourceString(c, R.string.text_good_afternoon);
            } else if (hr >= 18 && hr < 22) {
                greet = I18n.resourceString(c, R.string.text_good_evening);
            } else {
                greet = I18n.resourceString(c, R.string.text_good_night);
            }
            try {
                Profiles.Profile cur = Profiles.current(c);
                if (cur != null && cur.name != null) {
                    String name = I18n.profileName(c, cur.name).trim();
                    if (!name.isEmpty()) {
                        return greet + ", " + name;
                    }
                }
            } catch (Exception ignored) { }
            return greet;
        }

        private final android.graphics.Path duoClockPath = new android.graphics.Path();
        private final android.graphics.Path duoSubPath = new android.graphics.Path();
        private final android.graphics.Path duoCharPath = new android.graphics.Path();
        private final Matrix duoScaleMatrix = new Matrix();

        private static final float DUO_SCALE_X = 0.86f;

        private void appendDuoTextPath(TextPaint paint, String str, float destX, float baselineY,
                                       float scaleY, android.graphics.Path outPath) {
            duoSubPath.reset();
            int len = str.length();
            RectF cBounds = new RectF();
            for (int i = 0; i < len; i++) {
                float advX = i == 0 ? 0f : paint.measureText(str, 0, i);
                char ch = str.charAt(i);
                duoCharPath.reset();
                paint.getTextPath(str, i, i + 1, advX, baselineY, duoCharPath);
                if (ch != '0' && ch != '8') {
                    try {
                        android.graphics.PathMeasure pm = new android.graphics.PathMeasure(duoCharPath, false);
                        List<android.graphics.Path> contours = new ArrayList<>();
                        int smallestIdx = -1;
                        float smallestArea = Float.MAX_VALUE;
                        do {
                            android.graphics.Path cp = new android.graphics.Path();
                            if (pm.getSegment(0f, pm.getLength(), cp, true)) {
                                cp.close();
                                cp.computeBounds(cBounds, true);
                                float area = cBounds.width() * cBounds.height();
                                if (area > 0f && area < smallestArea) {
                                    smallestArea = area;
                                    smallestIdx = contours.size();
                                }
                                contours.add(cp);
                            }
                        } while (pm.nextContour());

                        if (contours.size() > 1) {
                            boolean hasHole = (ch == '6' || ch == '9');
                            android.graphics.Path merged = new android.graphics.Path();
                            boolean first = true;
                            for (int c = 0; c < contours.size(); c++) {
                                if (hasHole && c == smallestIdx) continue;
                                if (first) {
                                    merged.set(contours.get(c));
                                    first = false;
                                } else {
                                    merged.op(contours.get(c), android.graphics.Path.Op.UNION);
                                }
                            }
                            if (hasHole && smallestIdx >= 0) {
                                merged.op(contours.get(smallestIdx), android.graphics.Path.Op.DIFFERENCE);
                            }
                            if (!first) {
                                duoCharPath.set(merged);
                            }
                        }
                    } catch (Exception ignored) { }
                }
                duoSubPath.addPath(duoCharPath);
            }
            duoScaleMatrix.reset();
            duoScaleMatrix.setScale(DUO_SCALE_X, scaleY, 0f, baselineY);
            duoScaleMatrix.postTranslate(destX, 0f);
            duoSubPath.transform(duoScaleMatrix);
            outPath.addPath(duoSubPath);
        }

        private float measureClockWidth(String timeStr, TextPaint paint, float u, boolean customColon) {
            if (!customColon) return paint.measureText(timeStr);
            int colonIdx = timeStr.indexOf(':');
            if (colonIdx < 0) return paint.measureText(timeStr);
            String hrs = timeStr.substring(0, colonIdx);
            String mins = timeStr.substring(colonIdx + 1);
            boolean isDuo = paint.getPathEffect() != null;
            float sx = isDuo ? DUO_SCALE_X : 1f;
            float colonSpace = (isDuo ? 20f : 22f) * u;
            return (paint.measureText(hrs) + paint.measureText(mins)) * sx + colonSpace;
        }

        /**
         * Renders the clock in iPhone Duo (frosted translucent glass slab + crisp specular rim matching duo.png),
         * iPhone Rounded, or Tall Glass style, with solid circular frosted-glass colon dots.
         */
        private void drawStylizedClock(Canvas canvas, String timeStr, float startX, float baselineY,
                                       float scaleY, float rawCapH, float clockPx, float u,
                                       boolean isDuo, boolean isRounded, boolean wet,
                                       LoadedScene ls, boolean darkClock, boolean customColor) {
            TextPaint fillP = wet ? clockWetPaint : clockFillPaint;
            int colonIdx = (isDuo || isRounded) ? timeStr.indexOf(':') : -1;
            boolean isUncoveredBg = classicClockOnlyMode || ls == null || ls.fg == null;

            if (!customColor && !wet && isUncoveredBg && ls != null && ls.dockGlass) {
                drawDockGlassClock(canvas, timeStr, startX, baselineY, scaleY, rawCapH, clockPx, u,
                        isDuo, colonIdx, fillP);
                return;
            }

            if (isDuo && colonIdx >= 0) {
                // iPhone Duo Lock Screen Clock (matching duo.png 12:08):
                // Bahnschrift Condensed ('wght' 345, 'wdth' 75) unified via Path.Op.UNION, scaled to tall narrow
                // iOS Duo proportions, with rounded corners and true-circle colon dots.
                String hrs = timeStr.substring(0, colonIdx);
                String mins = timeStr.substring(colonIdx + 1);
                float hrsW = fillP.measureText(hrs) * DUO_SCALE_X;
                float colonSpace = 20f * u;
                float colonCx = startX + hrsW + colonSpace * 0.5f;
                float minsX = startX + hrsW + colonSpace;

                duoClockPath.reset();
                appendDuoTextPath(fillP, hrs, startX, baselineY, scaleY, duoClockPath);
                appendDuoTextPath(fillP, mins, minsX, baselineY, scaleY, duoClockPath);

                float visualCapH = rawCapH * scaleY;
                float dotR = visualCapH * 0.048f;
                float dotY1 = baselineY - visualCapH * 0.65f;
                float dotY2 = baselineY - visualCapH * 0.36f;
                duoClockPath.addCircle(colonCx, dotY1, dotR, android.graphics.Path.Direction.CW);
                duoClockPath.addCircle(colonCx, dotY2, dotR, android.graphics.Path.Direction.CW);

                if (!wet) {
                    clockShadowPaint.setAlpha(isUncoveredBg ? 74 : 38);
                    canvas.save();
                    canvas.translate(0f, 3f * u);
                    canvas.drawPath(duoClockPath, clockShadowPaint);
                    canvas.restore();
                }

                // 1. Refractive blurred background glass fill inside the numerals & colon dots
                fillP.setAlpha(wet ? 155 : (isUncoveredBg ? 242 : 215));
                canvas.drawPath(duoClockPath, fillP);

                // 2. Balanced frosted translucent gradient fill: bright enough to read clearly over any
                //    custom or classic wallpaper while letting the blurred background colors shine through.
                clockFrostPaint.setAlpha(wet ? 120 : (isUncoveredBg ? 152 : 235));
                canvas.drawPath(duoClockPath, clockFrostPaint);
                if (isUncoveredBg && !wet) {
                    clockStrokePaint.setStrokeWidth(Math.max(1.4f, 1.55f * u));
                    clockStrokePaint.setAlpha(150);
                    canvas.drawPath(duoClockPath, clockStrokePaint);
                }
                return;
            }

            canvas.save();
            if (scaleY != 1f) {
                canvas.scale(1f, scaleY, startX, baselineY);
            }

            if (colonIdx < 0) {
                // Tall Glass mode
                if (!wet) {
                    clockShadowPaint.setAlpha(isUncoveredBg ? 68 : 42);
                    canvas.drawText(timeStr, startX, baselineY + 4f * u, clockShadowPaint);
                }
                fillP.setAlpha(wet ? 158 : 255);
                canvas.drawText(timeStr, startX, baselineY, fillP);
                if (isUncoveredBg && !wet) {
                    clockFrostPaint.setAlpha(120);
                    canvas.drawText(timeStr, startX, baselineY, clockFrostPaint);
                }
                clockStrokePaint.setAlpha(wet ? 60 : (isUncoveredBg ? 145 : 140));
                canvas.drawText(timeStr, startX, baselineY, clockStrokePaint);
                canvas.restore();
                return;
            }

            String hrs = timeStr.substring(0, colonIdx);
            String mins = timeStr.substring(colonIdx + 1);
            float hrsW = fillP.measureText(hrs);
            float colonSpace = 24f * u;
            float colonCx = startX + hrsW + colonSpace * 0.5f;
            float minsX = startX + hrsW + colonSpace;

            float dotR = clockPx * 0.048f;
            float dotY1 = baselineY - rawCapH * 0.68f;
            float dotY2 = baselineY - rawCapH * 0.42f;

            // iPhone Rounded Lock Screen Clock
            if (!wet) {
                clockShadowPaint.setAlpha(isUncoveredBg ? 70 : 46);
                canvas.drawText(hrs, startX, baselineY + 3.5f * u, clockShadowPaint);
                canvas.drawText(mins, minsX, baselineY + 3.5f * u, clockShadowPaint);
            }
            fillP.setAlpha(wet ? 158 : 255);
            canvas.drawText(hrs, startX, baselineY, fillP);
            canvas.drawText(mins, minsX, baselineY, fillP);
            canvas.drawCircle(colonCx, dotY1, dotR, fillP);
            canvas.drawCircle(colonCx, dotY2, dotR, fillP);

            if (isUncoveredBg && !wet) {
                clockFrostPaint.setAlpha(120);
                canvas.drawText(hrs, startX, baselineY, clockFrostPaint);
                canvas.drawText(mins, minsX, baselineY, clockFrostPaint);
                canvas.drawCircle(colonCx, dotY1, dotR, clockFrostPaint);
                canvas.drawCircle(colonCx, dotY2, dotR, clockFrostPaint);
            }

            clockStrokePaint.setStrokeWidth(Math.max(1.5f, 1.5f * u));
            clockStrokePaint.setAlpha(wet ? 65 : (isUncoveredBg ? 155 : 165));
            canvas.drawText(hrs, startX, baselineY, clockStrokePaint);
            canvas.drawText(mins, minsX, baselineY, clockStrokePaint);
            canvas.drawCircle(colonCx, dotY1, dotR, clockStrokePaint);
            canvas.drawCircle(colonCx, dotY2, dotR, clockStrokePaint);

            canvas.restore();
        }

        /**
         * Clock digits rendered as the same Liquid Glass material used by the dock and the
         * Continue Watching / widget cards: blurred wallpaper body with an adaptive tint, a soft
         * top glow, a diagonal specular rim and a gentle drop shadow for separation.
         */
        private void drawDockGlassClock(Canvas canvas, String timeStr, float startX, float baselineY,
                                        float scaleY, float rawCapH, float clockPx, float u,
                                        boolean isDuo, int colonIdx, TextPaint fillP) {
            android.graphics.Path path = new android.graphics.Path();
            if (isDuo && colonIdx >= 0) {
                String hrs = timeStr.substring(0, colonIdx);
                String mins = timeStr.substring(colonIdx + 1);
                float hrsW = fillP.measureText(hrs) * DUO_SCALE_X;
                float colonSpace = 20f * u;
                float colonCx = startX + hrsW + colonSpace * 0.5f;
                float minsX = startX + hrsW + colonSpace;
                appendDuoTextPath(fillP, hrs, startX, baselineY, scaleY, path);
                appendDuoTextPath(fillP, mins, minsX, baselineY, scaleY, path);
                float visualCapH = rawCapH * scaleY;
                float dotR = visualCapH * 0.048f;
                path.addCircle(colonCx, baselineY - visualCapH * 0.65f, dotR, android.graphics.Path.Direction.CW);
                path.addCircle(colonCx, baselineY - visualCapH * 0.36f, dotR, android.graphics.Path.Direction.CW);
            } else if (colonIdx >= 0) {
                String hrs = timeStr.substring(0, colonIdx);
                String mins = timeStr.substring(colonIdx + 1);
                float hrsW = fillP.measureText(hrs);
                float colonSpace = 24f * u;
                float colonCx = startX + hrsW + colonSpace * 0.5f;
                float minsX = startX + hrsW + colonSpace;
                android.graphics.Path tmp = new android.graphics.Path();
                fillP.getTextPath(hrs, 0, hrs.length(), startX, baselineY, tmp);
                path.addPath(tmp);
                tmp.reset();
                fillP.getTextPath(mins, 0, mins.length(), minsX, baselineY, tmp);
                path.addPath(tmp);
                float dotR = clockPx * 0.048f;
                path.addCircle(colonCx, baselineY - rawCapH * 0.68f, dotR, android.graphics.Path.Direction.CW);
                path.addCircle(colonCx, baselineY - rawCapH * 0.42f, dotR, android.graphics.Path.Direction.CW);
                if (scaleY != 1f) {
                    android.graphics.Matrix sm = new android.graphics.Matrix();
                    sm.setScale(1f, scaleY, startX, baselineY);
                    path.transform(sm);
                }
            } else {
                fillP.getTextPath(timeStr, 0, timeStr.length(), startX, baselineY, path);
                if (scaleY != 1f) {
                    android.graphics.Matrix sm = new android.graphics.Matrix();
                    sm.setScale(1f, scaleY, startX, baselineY);
                    path.transform(sm);
                }
            }

            // 1. Soft drop shadow for separation from the wallpaper
            int shA = clockShadowPaint.getColor() >>> 24;
            clockShadowPaint.setAlpha(Math.max(24, shA));
            canvas.save();
            canvas.translate(0f, 3f * u);
            canvas.drawPath(path, clockShadowPaint);
            canvas.restore();

            // 2. Glass body: blurred wallpaper + adaptive tint (baked into the shader)
            fillP.setAlpha(255);
            canvas.drawPath(path, fillP);

            // 3. Top glow
            clockFrostPaint.setAlpha(255);
            canvas.drawPath(path, clockFrostPaint);

            // 4. Specular rim
            clockStrokePaint.setAlpha(255);
            canvas.drawPath(path, clockStrokePaint);
        }

        private void drawCenterCrop(Canvas canvas, Bitmap bmp, int viewW, int viewH) {
            int bw = bmp.getWidth(), bh = bmp.getHeight();
            float scale = Math.max((float) viewW / bw, (float) viewH / bh);
            float sw = viewW / scale, sh = viewH / scale;
            int sx = Math.max(0, Math.round((bw - sw) * 0.5f));
            int sy = Math.max(0, Math.round((bh - sh) * 0.5f));
            srcRect.set(sx, sy, Math.min(bw, Math.round(sx + sw)), Math.min(bh, Math.round(sy + sh)));
            dstRect.set(0, 0, viewW, viewH);
            bmpPaint.setAlpha(255);
            canvas.drawBitmap(bmp, srcRect, dstRect, bmpPaint);
        }

        private static String formatTime(Context c) {
            String pattern = isClock24h(c) ? "HH:mm" : "h:mm";
            return new SimpleDateFormat(pattern, Locale.US).format(new Date());
        }
    }
}
