package com.techgenius.tvoslauncher;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Couch-TV "Night scenes" Home Screen layout and interactions:
 * - Multi-layer scene background with giant refractive glass clock & foreground depth cutouts
 * - Top-left profile pill switcher ("Person 1 | Person 2")
 * - Top-right frosted glass Moon sleep timer / quick controls button
 * - "Keep watching" horizontal frosted glass notification cards with artwork & progress bars
 * - Bottom frosted glass dock with rounded-square app icons, Settings gear popup, and More (...)
 */
final class SceneHome {

    static final String GEAR_KEY = "scene:gear";
    static final String MORE_KEY = "scene:more";

    final MainActivity host;
    final Scenes.SceneView sceneView;
    final FrameLayout overlay;
    /** Continue-watching / QR-login popups shown above the Nuvio and Stremio dock tiles. */
    final List<WatchPopup> watchPopups = new ArrayList<>();

    LinearLayout whoBar;
    View bibleCard;
    LinearLayout weatherBtn;
    ImageView weatherIcon;
    LinearLayout searchBtn;
    ImageView searchIcon;
    LinearLayout moonBtn;
    ImageView moonIcon;
    TextView moonText;

    private static final String KEY_WEATHER_SHORTCUT = "home_weather_shortcut";
    private static final String KEY_SEARCH_SHORTCUT = "home_search_shortcut";

    static boolean isWeatherShortcutEnabled(android.content.Context c) {
        if (c == null) return true;
        return Profiles.homePrefs(c).getBoolean(KEY_WEATHER_SHORTCUT, true);
    }

    static void setWeatherShortcutEnabled(android.content.Context c, boolean enabled) {
        if (c == null) return;
        Profiles.homePrefs(c).edit().putBoolean(KEY_WEATHER_SHORTCUT, enabled).apply();
    }

    static boolean isSearchShortcutEnabled(android.content.Context c) {
        if (c == null) return true;
        return Profiles.homePrefs(c).getBoolean(KEY_SEARCH_SHORTCUT, true);
    }

    static void setSearchShortcutEnabled(android.content.Context c, boolean enabled) {
        if (c == null) return;
        Profiles.homePrefs(c).edit().putBoolean(KEY_SEARCH_SHORTCUT, enabled).apply();
    }

    LinearLayout shelfBox;
    TextView shelfHeader;
    android.widget.HorizontalScrollView shelfScroll;
    LinearLayout shelfRow;
    final List<View> shelfCards = new ArrayList<>();
    FrameLayout dashboardBox;
    final List<View> dashboardCards = new ArrayList<>();
    private int focusedDashboardIdx = 0;
    private boolean dashboardHiding;
    static final int MAX_SHELF_ITEMS = 5;
    private final Map<String, List<WatchCardData>> pkgWatchCache = new java.util.concurrent.ConcurrentHashMap<>();
    private final android.util.LruCache<String, Bitmap> shelfThumbs = new android.util.LruCache<>(32);
    private View activeShelfTile;
    private String activeShelfPkg;
    private int shelfLoadGen = 0;
    final NuvioCloud nuvioCloud;
    final StremioCloud stremioCloud;

    LinearLayout dockContainer;
    LinearLayout dockBox;
    TextView dockLabel;
    final List<View> dockTiles = new ArrayList<>();
    final List<MainActivity.AppEntry> dockEntries = new ArrayList<>();
    private final List<List<Integer>> dockRowTileIndices = new ArrayList<>();
    private final List<Integer> dockTileRowOf = new ArrayList<>();
    private final List<Integer> dockVisualToBucketRow = new ArrayList<>();
    private int cwSourceDockIdx = -1;
    private int cwSourceDockRow = -1;

    private final Map<String, Bitmap> logoCache = new HashMap<>();
    private Bitmap demoArt1, demoArt2, demoArt3;

    boolean moreExpanded = false;
    boolean backDownInHome = false;
    int focusedDockIdx = 0;
    int focusedShelfIdx = 0;
    int moveDockIdx = -1;
    int currentDockCols = 12;
    int currentMaxSingleRowApps = 10;
    ObjectAnimator moveWiggle;
    FrameLayout sheetLayer;
    View sheetReturnFocus;

    static final class WatchCardData {
        String key;
        String pkg;
        String appName;
        String title;
        String subtitle;
        float progress;
        Bitmap thumb;
        String backdropUrl;
        Suggestions.Item sourceItem;
        boolean removable;
    }

    SceneHome(MainActivity host) {
        this.host = host;
        this.focusedDockIdx = host.prefs.getInt("last_dock_idx", 0);
        this.sceneView = new Scenes.SceneView(host);
        this.sceneView.setOnSceneChangedListener(bg -> {
            if (bg != null && Scenes.isScenesLook(host)) {
                host.io.execute(() -> {
                    Bitmap blurred = Ui.glassBackdrop(bg, 192, 108);
                    host.handler.post(() -> {
                        if (blurred != null && Scenes.isScenesLook(host)) {
                            host.glassBg = blurred;
                            host.invalidateGlass();
                            invalidateSceneGlass();
                        }
                    });
                });
            }
        });

        this.overlay = new FrameLayout(host);
        this.overlay.setClipChildren(false);
        this.overlay.setClipToPadding(false);

        buildTopBar();
        buildKeepWatchingShelf();
        buildDashboardBox();
        buildBottomDock();
        nuvioCloud = new NuvioCloud(host);
        stremioCloud = new StremioCloud(host);
        watchPopups.add(new WatchPopup(this, nuvioCloud));
        watchPopups.add(new WatchPopup(this, stremioCloud));
    }

    /** The continue-watching popup for a dock tile's app, or null when it has none. */
    WatchPopup watchPopupFor(String pkg) {
        for (WatchPopup p : watchPopups) if (p.owns(pkg)) return p;
        return null;
    }

    /** DPAD Up on a dock tile: moves into that tile's popup row, if one is open. */
    private boolean focusWatchPopupRow(View tile) {
        for (WatchPopup p : watchPopups) if (p.focusRow(tile)) return true;
        return false;
    }

    /** @param returnedFrom package of the app the launcher opened before this resume, or null. */
    void onWatchPopupsResume(String returnedFrom) {
        // Home pressed / launcher resumed: rows reappear in place, without the entrance slide.
        suppressCwAnimUntil = android.os.SystemClock.uptimeMillis() + 700L;
        for (WatchPopup p : watchPopups) p.onLauncherResume(returnedFrom != null && p.owns(returnedFrom));
    }

    /** Uptime until which Continue Watching rows show/hide instantly (set on resume). */
    private long suppressCwAnimUntil;

    boolean cwAnimSuppressed() {
        return android.os.SystemClock.uptimeMillis() < suppressCwAnimUntil;
    }

    void onWatchPopupsPause() {
        if (pendingDockFocusSync != null) {
            cancelPendingDockFocusSync();
            host.prefs.edit().putInt("last_dock_idx", focusedDockIdx).apply();
        }
        for (WatchPopup p : watchPopups) p.onLauncherPause();
        // Keep the shelf exactly as it is: on Home / return the focused tile is usually the same,
        // and Android won't re-fire its focus listener, so hiding here made the row slide in again.
        if (shelfBox != null && shelfBox.getVisibility() == View.VISIBLE) {
            shelfBox.animate().cancel();
            if (shelfHiding) {
                hideShelfImmediate();
            } else {
                shelfBox.setAlpha(1f);
                shelfBox.setTranslationY(0f);
            }
        }
    }

    void invalidateSceneGlass() {
        if (bibleCard != null) bibleCard.invalidate();
        if (whoBar != null) whoBar.invalidate();
        if (weatherBtn != null) weatherBtn.invalidate();
        if (searchBtn != null) searchBtn.invalidate();
        if (moonBtn != null) moonBtn.invalidate();
        if (dockBox != null) dockBox.invalidate();
        for (View c : shelfCards) c.invalidate();
        for (View c : dashboardCards) c.invalidate();
        for (WatchPopup p : watchPopups) p.invalidateGlass();
    }

    void clearTransientMemory() {
        shelfThumbs.evictAll();
        for (WatchPopup p : watchPopups) p.clearTransientMemory();
        if (dashboardBox != null && dashboardBox.getVisibility() != View.VISIBLE) {
            dashboardBox.removeAllViews();
            dashboardCards.clear();
        }
    }

    void release() {
        cancelPendingDockFocusSync();
        stopDockWiggle();
        clearTransientMemory();
        for (WatchPopup p : watchPopups) p.release();
    }

    private int dp(float u) {
        return host.dp(u);
    }

    // ---------------------------------------------------------------- Top Bar (Profile pill & Control Panel in top-right)

    private void buildTopBar() {
        LinearLayout topRightRow = new LinearLayout(host);
        topRightRow.setOrientation(LinearLayout.HORIZONTAL);
        topRightRow.setGravity(Gravity.CENTER_VERTICAL);
        topRightRow.setClipChildren(false);
        topRightRow.setClipToPadding(false);
        int grow = dp(6);
        topRightRow.setPadding(grow, grow, grow, grow);

        // Top-right Profile Switcher Pill (next to Control Panel button; hidden if only 1 person)
        whoBar = new LinearLayout(host);
        whoBar.setOrientation(LinearLayout.HORIZONTAL);
        whoBar.setGravity(Gravity.CENTER_VERTICAL);
        int pad = dp(3);
        whoBar.setPadding(pad, pad, pad, pad);
        MainActivity.LiquidGlass whoGlass = new MainActivity.LiquidGlass(
                dp(22), 0x6614161C, host.glassSource, host.screenW, host.screenH, host.unit);
        whoGlass.lens = dp(5);
        whoGlass.rimStrength = 0.45f;
        whoBar.setBackground(whoGlass);
        whoBar.setFocusable(true);
        whoBar.setClickable(true);
        whoBar.setLongClickable(true);

        GradientDrawable whoFocusRing = new GradientDrawable();
        whoFocusRing.setCornerRadius(dp(22));
        whoFocusRing.setColor(Color.TRANSPARENT);
        whoFocusRing.setStroke(dp(2), Color.WHITE);

        whoBar.setOnFocusChangeListener((v, has) -> {
            v.setForeground(has ? whoFocusRing : null);
            v.animate().scaleX(has ? 1.05f : 1f).scaleY(has ? 1.05f : 1f)
                    .setDuration(180).setInterpolator(MainActivity.LIFT).start();
            if (has) {
                hideShelf();
                showDashboard();
            } else {
                overlay.post(this::syncDashboardIfFocusChanged);
            }
        });
        whoBar.setOnClickListener(v -> {
            List<Profiles.Profile> ps = Profiles.list(host);
            if (ps.size() == 2) {
                String cur = Profiles.current(host).id;
                String next = ps.get(0).id.equals(cur) ? ps.get(1).id : ps.get(0).id;
                host.switchProfile(next);
                refreshWhoBar();
                refreshKeepWatching();
                rebuildDock();
                whoBar.requestFocus();
            } else {
                host.showProfilePicker(false);
            }
        });
        whoBar.setOnLongClickListener(v -> {
            host.showProfilePicker(false);
            return true;
        });

        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.rightMargin = dp(10);
        topRightRow.addView(whoBar, wlp);
        refreshWhoBar();

        // Top-right Weather Shortcut Button (icon only; opens 5-day forecast UI like Classic Home)
        int mSize = dp(42);
        weatherBtn = new LinearLayout(host);
        weatherBtn.setOrientation(LinearLayout.HORIZONTAL);
        weatherBtn.setGravity(Gravity.CENTER);
        MainActivity.LiquidGlass weatherGlass = new MainActivity.LiquidGlass(
                mSize / 2f, 0x6614161C, host.glassSource, host.screenW, host.screenH, host.unit);
        weatherGlass.lens = dp(5);
        weatherGlass.rimStrength = 0.45f;
        weatherBtn.setBackground(weatherGlass);
        weatherBtn.setFocusable(true);
        weatherBtn.setClickable(true);
        weatherBtn.setLongClickable(true);

        weatherIcon = new ImageView(host);
        weatherIcon.setImageBitmap(Glyphs.get("cloud", dp(19), 0xFFF4F4F6));
        weatherBtn.addView(weatherIcon, new LinearLayout.LayoutParams(dp(19), dp(19)));

        GradientDrawable weatherFocusRing = new GradientDrawable();
        weatherFocusRing.setCornerRadius(mSize / 2f);
        weatherFocusRing.setColor(Color.TRANSPARENT);
        weatherFocusRing.setStroke(dp(2), Color.WHITE);

        weatherBtn.setOnFocusChangeListener((v, has) -> {
            v.setForeground(has ? weatherFocusRing : null);
            v.animate().scaleX(has ? 1.08f : 1f).scaleY(has ? 1.08f : 1f)
                    .setDuration(180).setInterpolator(MainActivity.LIFT).start();
            if (has) {
                hideShelf();
                showDashboard();
            } else {
                overlay.post(this::syncDashboardIfFocusChanged);
            }
        });
        weatherBtn.setOnClickListener(v -> host.showWeather());
        weatherBtn.setOnLongClickListener(v -> {
            host.showWeather();
            return true;
        });

        LinearLayout.LayoutParams wxlp = new LinearLayout.LayoutParams(mSize, mSize);
        wxlp.rightMargin = dp(10);
        topRightRow.addView(weatherBtn, wxlp);
        refreshWeatherBtn();

        // Top-right Search Shortcut Button (next to Weather, beside Control Panel)
        searchBtn = new LinearLayout(host);
        searchBtn.setOrientation(LinearLayout.HORIZONTAL);
        searchBtn.setGravity(Gravity.CENTER);
        MainActivity.LiquidGlass searchGlass = new MainActivity.LiquidGlass(
                mSize / 2f, 0x6614161C, host.glassSource, host.screenW, host.screenH, host.unit);
        searchGlass.lens = dp(5);
        searchGlass.rimStrength = 0.45f;
        searchBtn.setBackground(searchGlass);
        searchBtn.setFocusable(true);
        searchBtn.setClickable(true);
        searchBtn.setLongClickable(true);

        searchIcon = new ImageView(host);
        searchIcon.setImageBitmap(Glyphs.get("search", dp(19), 0xFFF4F4F6));
        searchBtn.addView(searchIcon, new LinearLayout.LayoutParams(dp(19), dp(19)));

        GradientDrawable searchFocusRing = new GradientDrawable();
        searchFocusRing.setCornerRadius(mSize / 2f);
        searchFocusRing.setColor(Color.TRANSPARENT);
        searchFocusRing.setStroke(dp(2), Color.WHITE);

        searchBtn.setOnFocusChangeListener((v, has) -> {
            v.setForeground(has ? searchFocusRing : null);
            v.animate().scaleX(has ? 1.08f : 1f).scaleY(has ? 1.08f : 1f)
                    .setDuration(180).setInterpolator(MainActivity.LIFT).start();
            if (has) {
                hideShelf();
                showDashboard();
            } else {
                overlay.post(this::syncDashboardIfFocusChanged);
            }
        });
        searchBtn.setOnClickListener(v -> host.showSearch(null));
        searchBtn.setOnLongClickListener(v -> {
            host.showSearch(null);
            return true;
        });

        LinearLayout.LayoutParams sxlp = new LinearLayout.LayoutParams(mSize, mSize);
        sxlp.rightMargin = dp(10);
        topRightRow.addView(searchBtn, sxlp);
        refreshSearchBtn();

        // Top-right Control Panel Button
        moonBtn = new LinearLayout(host);
        moonBtn.setOrientation(LinearLayout.HORIZONTAL);
        moonBtn.setGravity(Gravity.CENTER);
        MainActivity.LiquidGlass moonGlass = new MainActivity.LiquidGlass(
                mSize / 2f, 0x6614161C, host.glassSource, host.screenW, host.screenH, host.unit);
        moonGlass.lens = dp(5);
        moonGlass.rimStrength = 0.45f;
        moonBtn.setBackground(moonGlass);
        moonBtn.setFocusable(true);
        moonBtn.setClickable(true);
        moonBtn.setLongClickable(true);

        moonIcon = new ImageView(host);
        moonIcon.setImageBitmap(Glyphs.get("controls", dp(19), 0xFFF4F4F6));
        moonBtn.addView(moonIcon, new LinearLayout.LayoutParams(dp(19), dp(19)));

        moonText = new TextView(host);
        Ui.textSize(moonText, 11f);
        moonText.setTypeface(Ui.font(host, "semibold"));
        moonText.setTextColor(0xFFF4F4F6);
        moonText.setVisibility(View.GONE);
        LinearLayout.LayoutParams mtlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mtlp.leftMargin = dp(6);
        moonBtn.addView(moonText, mtlp);

        GradientDrawable moonFocusRing = new GradientDrawable();
        moonFocusRing.setCornerRadius(mSize / 2f);
        moonFocusRing.setColor(Color.TRANSPARENT);
        moonFocusRing.setStroke(dp(2), Color.WHITE);

        moonBtn.setOnFocusChangeListener((v, has) -> {
            v.setForeground(has ? moonFocusRing : null);
            v.animate().scaleX(has ? 1.08f : 1f).scaleY(has ? 1.08f : 1f)
                    .setDuration(180).setInterpolator(MainActivity.LIFT).start();
            if (has) {
                hideShelf();
                showDashboard();
            } else {
                overlay.post(this::syncDashboardIfFocusChanged);
            }
        });
        moonBtn.setOnClickListener(v -> host.showControlCenter());
        moonBtn.setOnLongClickListener(v -> {
            host.showControlCenter();
            return true;
        });

        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, mSize);
        topRightRow.addView(moonBtn, mlp);
        refreshMoonBtn();

        FrameLayout.LayoutParams trlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        trlp.rightMargin = dp(40) - grow;
        trlp.topMargin = dp(28) - grow;
        overlay.addView(topRightRow, trlp);

        // Top-left floating Liquid Glass Bible Verse of the Day card (compact width, variable height)
        bibleCard = BibleVerseWidget.createFloatingTopLeftCard(host);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                dp(258), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        blp.leftMargin = dp(28);
        blp.topMargin = Scenes.isSmallClockEnabled(host) ? dp(86) : dp(28);
        overlay.addView(bibleCard, blp);
        refreshBibleCard();
    }

    void refreshBibleCard() {
        if (bibleCard == null) return;
        boolean show = HomeDashboard.isWidgetBibleEnabled(host);
        if (bibleCard.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) bibleCard.getLayoutParams();
            int targetTop = Scenes.isSmallClockEnabled(host) ? dp(86) : dp(28);
            if (lp.topMargin != targetTop) {
                lp.topMargin = targetTop;
                bibleCard.setLayoutParams(lp);
            }
        }
        bibleCard.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            BibleVerseWidget.refreshFloatingCards();
        }
    }

    void refreshWhoBar() {
        if (whoBar == null) return;
        whoBar.removeAllViews();
        List<Profiles.Profile> ps = Profiles.list(host);
        if (ps.size() <= 1) {
            whoBar.setVisibility(View.GONE);
            return;
        }
        whoBar.setVisibility(View.VISIBLE);
        String curId = Profiles.current(host).id;
        for (Profiles.Profile p : ps) {
            boolean active = p.id.equals(curId);
            TextView pill = new TextView(host);
            Ui.textSize(pill, 11f);
            pill.setTypeface(Ui.font(host, "semibold"));
            pill.setText(I18n.profileName(host, p.name));
            pill.setPadding(dp(13), dp(6), dp(13), dp(6));
            pill.setSingleLine(true);
            if (active) {
                GradientDrawable abg = new GradientDrawable();
                abg.setCornerRadius(dp(18));
                abg.setColor(0xF2FFFFFF);
                pill.setBackground(abg);
                pill.setTextColor(0xFF111114);
            } else {
                pill.setTextColor(0xB8F4F4F6);
            }
            whoBar.addView(pill, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    void refreshWeatherBtn() {
        if (weatherBtn == null) return;
        boolean show = isWeatherShortcutEnabled(host) && Weather.enabled(host);
        weatherBtn.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    void refreshSearchBtn() {
        if (searchBtn == null) return;
        boolean show = isSearchShortcutEnabled(host);
        searchBtn.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    void refreshMoonBtn() {
        if (moonBtn == null) return;
        int left = SleepReceiver.timerLeft(host);
        int mSize = dp(42);
        if (left > 0) {
            moonText.setText(left + I18n.resourceString(host, R.string.text_m));
            moonText.setVisibility(View.VISIBLE);
            moonBtn.setPadding(dp(13), 0, dp(14), 0);
        } else {
            moonText.setVisibility(View.GONE);
            moonBtn.setPadding(dp(11.5f), 0, dp(11.5f), 0);
        }
        moonBtn.setMinimumWidth(mSize);
    }

    // ---------------------------------------------------------------- Keep Watching Glass Shelf

    /** Where the Keep Watching shelf sits. WatchPopup lines its row up with the same spot. */
    static final float SHELF_LEFT_DP = 40, SHELF_TOP_DP = 336, SHELF_HEADER_GAP_DP = 7;
    static final float SHELF_CARD_W_DP = 282, SHELF_CARD_H_DP = 64, SHELF_CARD_GAP_DP = 12;

    private int getDockClearTopPx() {
        int rows = dockRowTileIndices.isEmpty() ? Scenes.getDockRows(host) : dockRowTileIndices.size();
        rows = Math.max(1, Math.min(3, rows));
        float scale = Scenes.getDockScaleFactor(host);
        int tileSize = Math.max(dp(26), Math.round(dp(54) * scale));
        int tileGap = Math.max(dp(4), Math.round(dp(10) * scale));
        int padV = Math.max(dp(6), Math.round(dp(10) * scale));
        int dockBoxH = 2 * padV + rows * tileSize + Math.max(0, rows - 1) * tileGap;
        int tooltipH = Scenes.isDockNamesShown(host) ? (dp(26) + dp(5) + dp(5)) : 0;
        return host.screenH - dp(14) - dockBoxH - tooltipH;
    }

    int getShelfTopPx() {
        int dockClearTop = getDockClearTopPx();
        int cardAreaH = dp(96);
        int dockPadAbove = dp(4);
        return Math.max(dp(176), Math.min(dp(SHELF_TOP_DP), dockClearTop - dockPadAbove - cardAreaH));
    }

    int getDashboardTopPx() {
        int dockClearTop = getDockClearTopPx();
        // Widget cards are taller than CW cards (6dp top pad + 96dp card height = 102dp visual bottom).
        // Reserve 14dp clean breathing space above the dock (and above the app title tooltip when shown).
        int widgetVisualH = dp(102);
        int desiredGap = dp(14);
        int defaultTop = dp(SHELF_TOP_DP) - dp(2);
        return Math.max(dp(166), Math.min(defaultTop, dockClearTop - desiredGap - widgetVisualH));
    }

    void updateShelfAndDashboardTopMargin() {
        int topPx = getShelfTopPx();
        if (shelfBox != null && shelfBox.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams slp = (FrameLayout.LayoutParams) shelfBox.getLayoutParams();
            if (slp.topMargin != topPx) {
                slp.topMargin = topPx;
                shelfBox.setLayoutParams(slp);
            }
        }
        if (dashboardBox != null && dashboardBox.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams dlp = (FrameLayout.LayoutParams) dashboardBox.getLayoutParams();
            int dbTop = getDashboardTopPx();
            if (dlp.topMargin != dbTop) {
                dlp.topMargin = dbTop;
                dashboardBox.setLayoutParams(dlp);
            }
        }
    }

    private void buildKeepWatchingShelf() {
        int pad = dp(SHELF_HEADER_GAP_DP);
        shelfBox = new LinearLayout(host) {
            @Override public boolean hasOverlappingRendering() { return false; }
        };
        shelfBox.setOrientation(LinearLayout.VERTICAL);
        shelfBox.setClipChildren(false);
        shelfBox.setClipToPadding(false);
        shelfBox.setVisibility(View.GONE);

        shelfHeader = new TextView(host);
        Ui.textSize(shelfHeader, 11.5f);
        shelfHeader.setTypeface(Ui.font(host, "semibold"));
        shelfHeader.setTextColor(0xC7F4F4F6);
        shelfHeader.setShadowLayer(dp(6), 0, dp(1), 0x80000000);
        shelfHeader.setText(I18n.resourceString(host, R.string.text_continue_watching_5df929));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = 0;
        hlp.leftMargin = pad + dp(2);
        shelfBox.addView(shelfHeader, hlp);

        shelfRow = new LinearLayout(host) {
            @Override public boolean hasOverlappingRendering() { return false; }
        };
        shelfRow.setOrientation(LinearLayout.HORIZONTAL);
        shelfRow.setClipChildren(false);
        shelfRow.setClipToPadding(false);
        shelfRow.setPadding(pad, pad, pad, pad);

        shelfScroll = new android.widget.HorizontalScrollView(host);
        shelfScroll.setHorizontalScrollBarEnabled(false);
        shelfScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        shelfScroll.setFocusable(false);
        shelfScroll.setClipChildren(false);
        shelfScroll.setClipToPadding(false);
        shelfScroll.addView(shelfRow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        shelfBox.addView(shelfScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        slp.leftMargin = dp(SHELF_LEFT_DP) - pad;
        slp.rightMargin = dp(SHELF_LEFT_DP) - pad;
        slp.topMargin = getShelfTopPx();
        overlay.addView(shelfBox, slp);
    }

    private void buildDashboardBox() {
        dashboardBox = new FrameLayout(host) {
            @Override public boolean hasOverlappingRendering() { return false; }
        };
        dashboardBox.setClipChildren(false);
        dashboardBox.setClipToPadding(false);
        dashboardBox.setVisibility(View.GONE);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        dlp.leftMargin = dp(SHELF_LEFT_DP);
        dlp.rightMargin = dp(SHELF_LEFT_DP);
        dlp.topMargin = getDashboardTopPx();
        overlay.addView(dashboardBox, dlp);
    }

    boolean isDashboardShowing() {
        return dashboardBox != null && dashboardBox.getVisibility() == View.VISIBLE && !dashboardHiding && !dashboardCards.isEmpty();
    }

    private boolean isAnyAppDockTileFocused() {
        View f = host.getCurrentFocus();
        if (f == null) return false;
        int idx = dockTiles.indexOf(f);
        if (idx < 0 || idx >= dockEntries.size()) return false;
        MainActivity.AppEntry a = dockEntries.get(idx);
        return a != null && !GEAR_KEY.equals(a.key) && !MORE_KEY.equals(a.key)
                && a.pkg != null && !a.pkg.isEmpty();
    }

    void syncDashboardIfFocusChanged() {
        if (host.menuLayer != null || pendingDockFocusSync != null) {
            return;
        }
        if (!HomeDashboard.isEnabled(host) || moreExpanded || moveDockIdx >= 0 || sheetLayer != null) {
            hideDashboard();
            return;
        }
        View f = host.getCurrentFocus();
        if (f != null && dashboardCards.contains(f)) {
            return;
        }
        if ((isAnyAppDockTileFocused() && !HomeDashboard.isShowWhenNoCw(host)) || isShelfShowing() || isAnyPopupShowing()) {
            hideDashboard();
        } else {
            showDashboard();
        }
    }

    void refreshDashboard() {
        if (!HomeDashboard.isEnabled(host)) {
            if (dashboardBox != null) dashboardBox.removeAllViews();
            dashboardCards.clear();
            hideDashboardImmediate();
            return;
        }
        if (isDashboardShowing()) {
            populateDashboard(true);
        } else {
            if (dashboardBox != null) dashboardBox.removeAllViews();
            dashboardCards.clear();
            syncDashboardIfFocusChanged();
        }
    }

    void refreshDashboardInPlace() {
        if (!HomeDashboard.isEnabled(host)) {
            if (dashboardBox != null) dashboardBox.removeAllViews();
            dashboardCards.clear();
            hideDashboardImmediate();
            return;
        }
        if (dashboardBox != null && dashboardBox.getChildCount() > 0 && !dashboardCards.isEmpty()) {
            HomeDashboard.refreshCardsInPlace(dashboardCards);
            if (!isDashboardShowing()) {
                syncDashboardIfFocusChanged();
            }
            return;
        }
        syncDashboardIfFocusChanged();
    }

    void showDashboard() {
        if (dashboardBox == null || !HomeDashboard.isEnabled(host) || moreExpanded || moveDockIdx >= 0 || sheetLayer != null) {
            hideDashboard();
            return;
        }
        if (dashboardBox.getVisibility() == View.VISIBLE && !dashboardHiding && !dashboardCards.isEmpty()) {
            return;
        }
        if (dashboardBox.getChildCount() > 0 && !dashboardCards.isEmpty()) {
            boolean wasHiding = dashboardHiding;
            dashboardHiding = false;
            dashboardBox.animate().cancel();
            dashboardBox.setVisibility(View.VISIBLE);
            if (cwAnimSuppressed()) {
                dashboardBox.setAlpha(1f);
                dashboardBox.setTranslationY(0f);
            } else {
                if (!wasHiding) {
                    dashboardBox.setAlpha(0f);
                    dashboardBox.setTranslationY(dp(8));
                }
                dashboardBox.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setDuration(180)
                        .setInterpolator(MainActivity.LIFT)
                        .withEndAction(null)
                        .start();
            }
            return;
        }
        populateDashboard(false);
    }

    private void populateDashboard(boolean keepFocus) {
        if (dashboardBox == null) return;
        int focusedIdx = keepFocus ? dashboardCards.indexOf(host.getCurrentFocus()) : -1;
        dashboardBox.removeAllViews();
        dashboardCards.clear();
        View row = HomeDashboard.buildDashboardView(host, host.glassSource, host.screenW, host.screenH, host.unit, dashboardCards);
        if (row == null || dashboardCards.isEmpty()) {
            hideDashboardImmediate();
            return;
        }
        for (int i = 0; i < dashboardCards.size(); i++) {
            final int cardIdx = i;
            final View card = dashboardCards.get(i);
            final View.OnFocusChangeListener prev = card.getOnFocusChangeListener();
            card.setOnFocusChangeListener((v, has) -> {
                if (has) focusedDashboardIdx = cardIdx;
                if (prev != null) prev.onFocusChange(v, has);
                if (!has) overlay.post(this::syncDashboardIfFocusChanged);
            });
        }
        if (focusedDashboardIdx >= dashboardCards.size()) {
            focusedDashboardIdx = Math.max(0, dashboardCards.size() - 1);
        }
        dashboardBox.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        boolean wasVisible = dashboardBox.getVisibility() == View.VISIBLE && !dashboardHiding;
        dashboardHiding = false;
        dashboardBox.animate().cancel();
        dashboardBox.setVisibility(View.VISIBLE);
        if (wasVisible || cwAnimSuppressed()) {
            dashboardBox.setAlpha(1f);
            dashboardBox.setTranslationY(0f);
        } else {
            dashboardBox.setAlpha(0f);
            dashboardBox.setTranslationY(dp(8));
            dashboardBox.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(180)
                    .setInterpolator(MainActivity.LIFT)
                    .withEndAction(null)
                    .start();
        }
        if (focusedIdx >= 0 && !dashboardCards.isEmpty()) {
            dashboardCards.get(Math.min(focusedIdx, dashboardCards.size() - 1)).requestFocus();
        }
    }

    private void focusRememberedDashboardCard() {
        if (dashboardCards.isEmpty()) return;
        int idx = Math.max(0, Math.min(focusedDashboardIdx, dashboardCards.size() - 1));
        focusedDashboardIdx = idx;
        View target = dashboardCards.get(idx);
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

    void hideDashboardImmediate() {
        dashboardHiding = false;
        if (dashboardBox != null) {
            dashboardBox.animate().cancel();
            dashboardBox.setAlpha(1f);
            dashboardBox.setTranslationY(0f);
            dashboardBox.setVisibility(View.GONE);
        }
    }

    void hideDashboard() {
        if (cwAnimSuppressed()) {
            hideDashboardImmediate();
            return;
        }
        if (dashboardBox == null || dashboardBox.getVisibility() != View.VISIBLE) {
            dashboardHiding = false;
            if (dashboardBox != null) {
                dashboardBox.setVisibility(View.GONE);
            }
            return;
        }
        if (dashboardHiding) return;
        dashboardHiding = true;
        dashboardBox.animate().cancel();
        dashboardBox.animate()
                .alpha(0f)
                .translationY(dp(6))
                .setDuration(130)
                .withEndAction(() -> {
                    if (dashboardHiding) {
                        dashboardHiding = false;
                        dashboardBox.setVisibility(View.GONE);
                        dashboardBox.setTranslationY(0f);
                    }
                })
                .start();
    }

    void refreshKeepWatching() {
        if (shelfRow == null) return;
        shelfHeader.setText(I18n.resourceString(host, R.string.text_continue_watching_5df929));
        if (!host.cwEnabled() || moreExpanded) {
            pkgWatchCache.clear();
            hideShelf();
            return;
        }
        final String curPkg = activeShelfPkg;
        final List<String> dockPkgs = new ArrayList<>();
        for (MainActivity.AppEntry e : dockEntries) {
            if (e != null && e.pkg != null && !e.pkg.isEmpty()
                    && !GEAR_KEY.equals(e.key) && !MORE_KEY.equals(e.key)) {
                WatchPopup p = watchPopupFor(e.pkg);
                if (p == null) {
                    dockPkgs.add(e.pkg);
                }
            }
        }
        final int gen = ++shelfLoadGen;
        host.io.execute(() -> {
            if (curPkg != null && !curPkg.isEmpty()) {
                List<WatchCardData> curCards = loadWatchCardsForPackage(curPkg);
                pkgWatchCache.put(curPkg, curCards);
                host.handler.post(() -> {
                    if (gen != shelfLoadGen || !curPkg.equals(activeShelfPkg)) return;
                    populateWatchRow(curPkg, curCards);
                });
            }
            for (String p : dockPkgs) {
                if (p.equals(curPkg)) continue;
                List<WatchCardData> cards = loadWatchCardsForPackage(p);
                pkgWatchCache.put(p, cards);
                for (WatchCardData cd : cards) {
                    if (cd.thumb == null && cd.backdropUrl != null && !cd.backdropUrl.isEmpty()) {
                        Bitmap b = Suggestions.image(host, cd.backdropUrl, "w300", 240);
                        if (b != null) {
                            shelfThumbs.put(cd.backdropUrl, b);
                            cd.thumb = b;
                        }
                    }
                }
            }
        });
    }

    private Runnable pendingDockFocusSync;

    private void cancelPendingDockFocusSync() {
        if (pendingDockFocusSync != null) {
            overlay.removeCallbacks(pendingDockFocusSync);
            pendingDockFocusSync = null;
        }
    }

    private void flushPendingDockFocusSync() {
        if (pendingDockFocusSync != null) {
            Runnable r = pendingDockFocusSync;
            overlay.removeCallbacks(r);
            pendingDockFocusSync = null;
            r.run();
        }
    }

    private void scheduleDockFocusSync(View tile, MainActivity.AppEntry a, boolean isGear, boolean isMore, WatchPopup popup) {
        cancelPendingDockFocusSync();
        pendingDockFocusSync = () -> {
            pendingDockFocusSync = null;
            if (host.getCurrentFocus() != tile) return;
            host.prefs.edit().putInt("last_dock_idx", focusedDockIdx).apply();
            if (popup != null) popup.onTileFocus(tile, a.pkg, moveDockIdx < 0);
            onDockTileFocusForShelf(tile, a, isGear, isMore, popup, true);
        };
        overlay.postDelayed(pendingDockFocusSync, 150L);
    }

    void onDockTileFocusForShelf(View tile, MainActivity.AppEntry a, boolean isGear, boolean isMore, WatchPopup popup, boolean has) {
        if (has) {
            if (isGear || isMore || a == null || a.pkg == null || a.pkg.isEmpty()) {
                hideShelf();
                showDashboard();
                return;
            }
            if (moveDockIdx >= 0 || moreExpanded || (popup != null && popup.isShowing())) {
                hideDashboard();
                hideShelf();
                return;
            }
            if (!host.cwEnabled()) {
                hideShelf();
                if (HomeDashboard.isShowWhenNoCw(host)) {
                    showDashboard();
                } else {
                    hideDashboard();
                }
                return;
            }
            showShelfForPackage(tile, a.pkg);
        } else {
            overlay.post(this::hideShelfIfFocusLeft);
            overlay.post(this::syncDashboardIfFocusChanged);
        }
    }

    private boolean shelfHiding;

    private void showShelfForPackage(View tile, String pkg) {
        activeShelfTile = tile;
        activeShelfPkg = pkg;
        shelfHeader.setText(I18n.resourceString(host, R.string.text_continue_watching_5df929));
        List<WatchCardData> cached = pkgWatchCache.get(pkg);
        if (cached != null && !cached.isEmpty()) {
            hideDashboard();
            populateWatchRow(pkg, cached);
        } else if (cached != null) {
            animateShelfOut();
            if (HomeDashboard.isShowWhenNoCw(host)) {
                showDashboard();
            } else {
                hideDashboard();
            }
        } else if (!HomeDashboard.isShowWhenNoCw(host)) {
            hideDashboard();
        }
        final int gen = ++shelfLoadGen;
        final String targetPkg = pkg;
        host.io.execute(() -> {
            List<WatchCardData> fresh = loadWatchCardsForPackage(targetPkg);
            pkgWatchCache.put(targetPkg, fresh);
            host.handler.post(() -> {
                if (gen != shelfLoadGen || !targetPkg.equals(activeShelfPkg)) return;
                populateWatchRow(targetPkg, fresh);
            });
        });
    }

    private void hideShelfIfFocusLeft() {
        View f = host.getCurrentFocus();
        if (f != null && (f == activeShelfTile || shelfCards.contains(f)
                || host.menuLayer != null || sheetLayer != null)) {
            return;
        }
        if (f != null && dockTiles.contains(f)) {
            return;
        }
        hideShelf();
    }

    void hideShelf() {
        // A continue-watching popup took over (or the launcher just resumed): swap instantly.
        if (isAnyPopupShowing() || cwAnimSuppressed()) {
            hideShelfImmediate();
            return;
        }
        activeShelfTile = null;
        activeShelfPkg = null;
        animateShelfOut();
    }

    /** Whether the Keep Watching shelf is on screen (and not fading away). */
    boolean isShelfShowing() {
        return shelfBox != null && shelfBox.getVisibility() == View.VISIBLE && !shelfHiding && !shelfCards.isEmpty();
    }

    boolean isAnyPopupShowing() {
        for (WatchPopup p : watchPopups) if (p.isShowing()) return true;
        return false;
    }

    boolean isOtherPopupShowing(WatchPopup self) {
        for (WatchPopup p : watchPopups) if (p != self && p.isShowing()) return true;
        return false;
    }

    void hideShelfImmediate() {
        activeShelfTile = null;
        activeShelfPkg = null;
        lastWatchSig = "";
        shelfHiding = false;
        if (shelfRow != null) shelfRow.removeAllViews();
        shelfCards.clear();
        if (shelfBox != null) {
            shelfBox.animate().cancel();
            shelfBox.setAlpha(1f);
            shelfBox.setTranslationY(0f);
            shelfBox.setVisibility(View.GONE);
        }
    }

    private void animateShelfOut() {
        lastWatchSig = "";
        shelfCards.clear();
        if (shelfBox == null || shelfBox.getVisibility() != View.VISIBLE) {
            shelfHiding = false;
            if (shelfRow != null) shelfRow.removeAllViews();
            if (shelfBox != null) shelfBox.setVisibility(View.GONE);
            return;
        }
        if (shelfHiding) return;
        shelfHiding = true;
        shelfBox.animate().cancel();
        shelfBox.animate()
                .alpha(0f)
                .translationY(dp(8))
                .setDuration(140)
                .withEndAction(() -> {
                    if (shelfHiding) {
                        shelfHiding = false;
                        shelfBox.setVisibility(View.GONE);
                        shelfBox.setTranslationY(0f);
                        if (shelfRow != null) shelfRow.removeAllViews();
                    }
                })
                .start();
    }

    List<WatchCardData> loadWatchCardsForPackage(String pkg) {
        List<WatchCardData> out = new ArrayList<>();
        if (pkg == null || pkg.isEmpty()) return out;
        WatchCloud cloud = null;
        if (nuvioCloud != null && nuvioCloud.ownsPackage(pkg)) cloud = nuvioCloud;
        else if (stremioCloud != null && stremioCloud.ownsPackage(pkg)) cloud = stremioCloud;
        if (cloud != null && cloud.popupEnabled() && cloud.isSignedIn()) {
            try {
                List<WatchCloud.Item> cloudItems = cloud.loadCache(cloud.profile());
                if (cloudItems == null || cloudItems.isEmpty()) {
                    cloudItems = cloud.continueWatching(cloud.profile(), MAX_SHELF_ITEMS);
                }
                if (cloudItems != null) {
                    String appName = host.appLabel(pkg);
                    for (WatchCloud.Item it : cloudItems) {
                        if (out.size() >= MAX_SHELF_ITEMS) break;
                        WatchCardData c = new WatchCardData();
                        c.key = cloud.name().toLowerCase(java.util.Locale.ROOT) + ":" + it.contentId;
                        c.pkg = pkg;
                        c.appName = appName;
                        c.title = (it.title == null || it.title.isEmpty())
                                ? (it.isSeries() ? I18n.resourceString(host, R.string.text_series) : I18n.resourceString(host, R.string.text_movie))
                                : it.title;
                        StringBuilder sub = new StringBuilder();
                        if (it.season >= 0 && it.episode >= 0) sub.append('S').append(it.season).append(" · E").append(it.episode);
                        else if (it.episode >= 0) sub.append('E').append(it.episode);
                        long leftMin = Math.max(0, it.duration - it.position) / 60_000L;
                        if (it.upNext) {
                            if (sub.length() > 0) sub.append(" · ");
                            sub.append(I18n.resourceString(host, R.string.text_up_next));
                        } else if (leftMin > 0) {
                            if (sub.length() > 0) sub.append(" · ");
                            sub.append(leftMin).append(I18n.resourceString(host, R.string.text_min_left));
                        }
                        if (sub.length() == 0) sub.append(I18n.resourceString(host, R.string.text_resume_playback));
                        c.subtitle = sub.toString();
                        c.progress = (float) Math.max(0.05, Math.min(1.0, it.fraction()));
                        String base = it.baseId();
                        c.backdropUrl = (base != null && base.startsWith("tt"))
                                ? "https://images.metahub.space/background/medium/" + base + "/img"
                                : it.poster;
                        if (c.backdropUrl != null && !c.backdropUrl.isEmpty()) {
                            c.thumb = shelfThumbs.get(c.backdropUrl);
                        }
                        out.add(c);
                    }
                    if (!out.isEmpty()) return out;
                }
            } catch (Exception ignored) {
            }
        }
        List<Suggestions.Item> cw = MediaWatchService.Store.listForPackage(host, pkg, MAX_SHELF_ITEMS);
        String appName = host.appLabel(pkg);
        for (Suggestions.Item it : cw) {
            if (out.size() >= MAX_SHELF_ITEMS) break;
            WatchCardData c = new WatchCardData();
            c.key = it.key;
            c.pkg = pkg;
            c.appName = appName;
            c.title = it.title;
            if (it.remainingMin > 0 && it.overview != null && !it.overview.isEmpty() && !it.overview.equals(it.title)) {
                c.subtitle = it.overview + " · " + it.remainingMin + I18n.resourceString(host, R.string.text_min_left);
            } else if (it.remainingMin > 0) {
                c.subtitle = it.remainingMin + I18n.resourceString(host, R.string.text_min_left);
            } else if (it.overview != null && !it.overview.isEmpty()) {
                c.subtitle = it.overview;
            } else {
                c.subtitle = I18n.resourceString(host, R.string.text_resume_playback);
            }
            c.progress = it.progress > 0 ? it.progress : 0.08f;
            c.backdropUrl = it.backdrop;
            c.sourceItem = it;
            c.removable = true;
            if (it.backdrop != null && !it.backdrop.isEmpty()) {
                c.thumb = shelfThumbs.get(it.backdrop);
            }
            out.add(c);
        }
        return out;
    }

    private String lastWatchSig = "";

    private void populateWatchRow(String pkg, List<WatchCardData> cards) {
        populateWatchRow(pkg, cards, -1);
    }

    private void populateWatchRow(String pkg, List<WatchCardData> cards, int forcedFocusSlot) {
        if (cards == null || cards.isEmpty() || !host.cwEnabled() || moreExpanded || moveDockIdx >= 0
                || pkg == null || !pkg.equals(activeShelfPkg)) {
            boolean wasFocusedInShelf = shelfCards.contains(host.getCurrentFocus());
            animateShelfOut();
            if (wasFocusedInShelf) {
                focusDock(focusedDockIdx);
            }
            if (!moreExpanded && moveDockIdx < 0 && !isAnyPopupShowing() && HomeDashboard.isShowWhenNoCw(host)) {
                showDashboard();
            }
            return;
        }
        hideDashboard();
        boolean wasVisible = shelfBox.getVisibility() == View.VISIBLE && !shelfHiding;
        StringBuilder sb = new StringBuilder(pkg).append("::");
        for (int i = 0; i < cards.size() && i < MAX_SHELF_ITEMS; i++) {
            WatchCardData c = cards.get(i);
            sb.append(c.key).append('|').append(c.title).append('|').append(c.subtitle).append('|').append(c.progress).append(';');
        }
        String sig = sb.toString();
        if (sig.equals(lastWatchSig) && !shelfCards.isEmpty() && wasVisible) {
            if (forcedFocusSlot >= 0) {
                shelfCards.get(Math.min(forcedFocusSlot, shelfCards.size() - 1)).requestFocus();
            }
            return;
        }
        int currentSlot = shelfCards.indexOf(host.getCurrentFocus());
        int focusedSlot = forcedFocusSlot >= 0 ? forcedFocusSlot : currentSlot;
        lastWatchSig = sig;
        if (dockBox != null) dockBox.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        shelfRow.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        shelfRow.removeAllViews();
        shelfCards.clear();
        if (shelfScroll != null) shelfScroll.scrollTo(0, 0);
        int cardW = dp(SHELF_CARD_W_DP);
        int cardH = dp(SHELF_CARD_H_DP);
        int gap = dp(SHELF_CARD_GAP_DP);
        for (int i = 0; i < cards.size() && i < MAX_SHELF_ITEMS; i++) {
            final int idx = i;
            WatchCardData data = cards.get(i);
            View card = buildWatchCard(data, idx, cardW, cardH);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cardW, cardH);
            if (i > 0) lp.leftMargin = gap;
            shelfRow.addView(card, lp);
            shelfCards.add(card);
        }
        boolean wasHiding = shelfHiding;
        shelfHiding = false;
        shelfBox.animate().cancel();
        shelfBox.setVisibility(View.VISIBLE);
        if (wasVisible || isAnyPopupShowing() || cwAnimSuppressed()) {
            // Switching between apps that both have a continue-watching row: no re-animation.
            shelfBox.setAlpha(1f);
            shelfBox.setTranslationY(0f);
        } else {
            if (!wasHiding) {
                shelfBox.setAlpha(0f);
                shelfBox.setTranslationY(dp(10));
            }
            shelfBox.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(180)
                    .setInterpolator(MainActivity.LIFT)
                    .withEndAction(null)
                    .start();
        }
        shelfRow.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        if (focusedSlot >= 0 && !shelfCards.isEmpty()) {
            shelfCards.get(Math.min(focusedSlot, shelfCards.size() - 1)).requestFocus();
        }
        if (dockBox != null) dockBox.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
    }

    View buildWatchCard(WatchCardData d, int index, int cardW, int cardH) {
        return buildWatchCard(d, index, cardW, cardH, (v, has) -> {
            if (has) {
                focusedShelfIdx = index;
            } else {
                overlay.post(this::hideShelfIfFocusLeft);
            }
        });
    }

    View buildWatchCard(WatchCardData d, int index, int cardW, int cardH, View.OnFocusChangeListener onFocus) {
        View card = watchCard(d, cardW, cardH, onFocus);
        card.setLongClickable(true);
        card.setOnClickListener(v -> openWatchCard(d));
        card.setOnLongClickListener(v -> {
            showWatchCardMenu(v, d);
            return true;
        });
        if (d.thumb == null && d.backdropUrl != null && !d.backdropUrl.isEmpty()) {
            final ImageView thumbIv = card.findViewWithTag(WATCH_THUMB);
            final String url = d.backdropUrl;
            if (thumbIv != null) {
                host.io.execute(() -> {
                    Bitmap b = shelfThumbs.get(url);
                    if (b == null) {
                        b = Suggestions.image(host, url, "w300", 240);
                        if (b != null) shelfThumbs.put(url, b);
                    }
                    if (b != null) {
                        final Bitmap bmp = b;
                        d.thumb = bmp;
                        host.handler.post(() -> {
                            if (thumbIv.isAttachedToWindow()) {
                                thumbIv.setImageBitmap(bmp);
                            }
                        });
                    }
                });
            }
        }
        return card;
    }

    /** Tag on a watch card's thumbnail ImageView, for art that loads after the card is built. */
    static final String WATCH_THUMB = "watch_thumb";

    /**
     * The Keep Watching glass card: thumbnail, app name, title, subtitle, progress bar.
     * WatchPopup uses it too, so both rows look the same. Callers set click handling.
     */
    View watchCard(WatchCardData d, int cardW, int cardH, View.OnFocusChangeListener onFocus) {
        LinearLayout card = new LinearLayout(host) {
            @Override public boolean hasOverlappingRendering() { return false; }
        };
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        int pad = dp(8);
        card.setPadding(pad, pad, dp(12), pad);
        card.setFocusable(true);
        card.setClickable(true);

        float r = dp(15);
        MainActivity.LiquidGlass glass = new MainActivity.LiquidGlass(
                r, 0x5C1E141C, host.glassSource, host.screenW, host.screenH, host.unit);
        glass.lens = dp(6);
        glass.rimStrength = 0.42f;
        card.setBackground(glass);

        GradientDrawable focusRing = new GradientDrawable();
        focusRing.setCornerRadius(r);
        focusRing.setColor(Color.TRANSPARENT);
        focusRing.setStroke(dp(2), Color.WHITE);

        // Left thumbnail (16:9)
        int tw = dp(84), th = dp(48);
        ImageView thumb = new ImageView(host);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable tbg = new GradientDrawable();
        tbg.setCornerRadius(dp(8.5f));
        tbg.setColor(0xFF1A1C22);
        thumb.setBackground(tbg);
        thumb.setOutlineProvider(host.roundedOutline(new float[]{dp(8.5f)}));
        thumb.setClipToOutline(true);
        thumb.setTag(WATCH_THUMB);
        if (d.thumb != null) thumb.setImageBitmap(d.thumb);
        card.addView(thumb, new LinearLayout.LayoutParams(tw, th));

        // Right text column + progress bar
        LinearLayout body = new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        blp.leftMargin = dp(10);
        card.addView(body, blp);

        // App icon + uppercase app name
        LinearLayout metaRow = new LinearLayout(host);
        metaRow.setOrientation(LinearLayout.HORIZONTAL);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        Bitmap appLogo = getSquareAppLogo(d.pkg);
        if (appLogo != null) {
            ImageView aiv = new ImageView(host);
            aiv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            aiv.setImageBitmap(appLogo);
            aiv.setOutlineProvider(host.roundedOutline(new float[]{dp(2.5f)}));
            aiv.setClipToOutline(true);
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(dp(10), dp(10));
            alp.rightMargin = dp(4.5f);
            metaRow.addView(aiv, alp);
        }
        TextView appTxt = new TextView(host);
        Ui.textSize(appTxt, 8f);
        appTxt.setTypeface(Ui.font(host, "semibold"));
        appTxt.setTextColor(0xB8F4F4F6);
        appTxt.setLetterSpacing(0.06f);
        appTxt.setSingleLine(true);
        appTxt.setEllipsize(TextUtils.TruncateAt.END);
        appTxt.setText(d.appName != null ? d.appName.toUpperCase(I18n.locale(host)) : "");
        metaRow.addView(appTxt);
        body.addView(metaRow);

        // Title
        TextView titleTxt = new TextView(host);
        Ui.textSize(titleTxt, 11.5f);
        titleTxt.setTypeface(Ui.font(host, "semibold"));
        titleTxt.setTextColor(0xFFF4F4F6);
        titleTxt.setSingleLine(true);
        titleTxt.setEllipsize(TextUtils.TruncateAt.END);
        titleTxt.setText(d.title);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(1);
        body.addView(titleTxt, tlp);

        // Subtitle
        TextView subTxt = new TextView(host);
        Ui.textSize(subTxt, 9.2f);
        subTxt.setTypeface(Ui.font(host, "regular"));
        subTxt.setTextColor(0xB8F4F4F6);
        subTxt.setSingleLine(true);
        subTxt.setEllipsize(TextUtils.TruncateAt.END);
        subTxt.setText(d.subtitle);
        body.addView(subTxt);

        // Progress bar
        FrameLayout barTrack = new FrameLayout(host);
        GradientDrawable trBg = new GradientDrawable();
        trBg.setCornerRadius(dp(1.5f));
        trBg.setColor(0x2EFFFFFF);
        barTrack.setBackground(trBg);
        View barFill = new View(host);
        GradientDrawable flBg = new GradientDrawable();
        flBg.setCornerRadius(dp(1.5f));
        flBg.setColor(0xEBFFFFFF);
        barFill.setBackground(flBg);
        int maxBarW = cardW - tw - dp(30);
        int fillW = Math.max(dp(6), Math.round(maxBarW * Math.max(0.05f, Math.min(1f, d.progress))));
        barTrack.addView(barFill, new FrameLayout.LayoutParams(fillW, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams prlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2.5f));
        prlp.topMargin = dp(4.5f);
        body.addView(barTrack, prlp);

        card.setOnFocusChangeListener((v, has) -> {
            v.setForeground(has ? focusRing : null);
            v.animate().scaleX(has ? 1.035f : 1f).scaleY(has ? 1.035f : 1f)
                    .translationY(has ? -dp(2) : 0)
                    .setDuration(180).setInterpolator(MainActivity.LIFT).start();
            if (onFocus != null) onFocus.onFocusChange(v, has);
        });
        return card;
    }

    /**
     * Placeholder version of {@link #watchCard}: same glass card and layout, with soft blocks
     * where the thumbnail, app name, title, subtitle and progress bar go. The blocks pulse
     * gently; {@code index} staggers the pulse so a row of them ripples. Not focusable.
     */
    View ghostWatchCard(int index) {
        LinearLayout card = new LinearLayout(host);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        int pad = dp(8);
        card.setPadding(pad, pad, dp(12), pad);
        MainActivity.LiquidGlass glass = new MainActivity.LiquidGlass(
                dp(15), 0x5C1E141C, host.glassSource, host.screenW, host.screenH, host.unit);
        glass.lens = dp(6);
        glass.rimStrength = 0.42f;
        card.setBackground(glass);

        View thumb = ghostBlock(dp(8.5f));
        card.addView(thumb, new LinearLayout.LayoutParams(dp(84), dp(48)));

        LinearLayout body = new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        blp.leftMargin = dp(10);
        card.addView(body, blp);

        // App name, title, subtitle: widths vary a little per card so the row doesn't look stamped.
        float[][] lines = {{44, 7, 0}, {index % 2 == 0 ? 132 : 108, 11, 5}, {index % 2 == 0 ? 78 : 92, 8, 5}};
        for (float[] l : lines) {
            View b = ghostBlock(dp(3.5f));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(l[0]), dp(l[1]));
            lp.topMargin = dp(l[2]);
            body.addView(b, lp);
        }
        View bar = ghostBlock(dp(1.5f));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2.5f));
        plp.topMargin = dp(7);
        body.addView(bar, plp);

        ValueAnimator pulse = ValueAnimator.ofFloat(0.45f, 1f);
        pulse.setDuration(850);
        pulse.setStartDelay(index * 140L);
        pulse.setRepeatMode(ValueAnimator.REVERSE);
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.addUpdateListener(a -> {
            float alpha = (float) a.getAnimatedValue();
            thumb.setAlpha(alpha);
            body.setAlpha(alpha);
        });
        card.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {
                if (!pulse.isStarted()) pulse.start();
            }

            @Override public void onViewDetachedFromWindow(View v) {
                pulse.cancel();
            }
        });
        return card;
    }

    private View ghostBlock(float radius) {
        View v = new View(host);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(radius);
        bg.setColor(0x2EFFFFFF);
        v.setBackground(bg);
        return v;
    }

    /**
     * Fades the Keep Watching row out while a continue-watching popup sits in front of it.
     * Checks all popups, so moving from one app's tile straight to another's keeps it hidden.
     */
    void updateShelfDim() {
        boolean dim = false;
        for (WatchPopup p : watchPopups) dim |= p.isShowing();
        float a = dim ? 0f : 1f;
        if (shelfHeader != null) {
            shelfHeader.animate().cancel();
            shelfHeader.setAlpha(a);
        }
        if (shelfRow != null) {
            shelfRow.animate().cancel();
            shelfRow.setAlpha(a);
        }
    }

    private void openWatchCard(WatchCardData d) {
        if (d.sourceItem != null) {
            host.openHeroItem(d.sourceItem);
            return;
        }
        if (d.pkg != null && !d.pkg.isEmpty()) {
            for (MainActivity.AppEntry e : host.all.values()) {
                if (d.pkg.equals(e.pkg) && e.launch != null) {
                    host.launchAnimated(null, e);
                    return;
                }
            }
            Intent launch = host.getPackageManager().getLeanbackLaunchIntentForPackage(d.pkg);
            if (launch == null) launch = host.getPackageManager().getLaunchIntentForPackage(d.pkg);
            if (launch != null) {
                host.showLaunchDim();
                if (Suggestions.start(host, launch)) {
                    host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit);
                    final String pkg = d.pkg;
                    host.io.execute(() -> host.noteLaunched(pkg));
                } else {
                    host.clearLaunchDim();
                }
                return;
            }
        }
        // Fallback: open first streaming app or show toast
        if (!host.apps.isEmpty()) {
            host.launchAnimated(shelfCards.get(Math.min(focusedShelfIdx, shelfCards.size() - 1)), host.apps.get(0));
        }
    }

    void showWatchCardMenu(View anchor, WatchCardData d) {
        final int anchorIdx = Math.max(0, shelfCards.indexOf(anchor));
        final int classicIdx = Math.max(0, host.classicCwCards.indexOf(anchor));
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add(I18n.resourceString(host, R.string.text_resume_45e750));
        actions.add(() -> openWatchCard(d));
        int destructive = -1;
        if (d.removable && d.key != null) {
            destructive = labels.size();
            labels.add(I18n.resourceString(host, R.string.text_remove_from_keep_watching));
            actions.add(() -> {
                MediaWatchService.Store.remove(host, d.key, d.pkg, d.title);
                lastWatchSig = "";
                if (d.pkg != null) {
                    List<WatchCardData> cached = pkgWatchCache.get(d.pkg);
                    if (cached != null) {
                        List<WatchCardData> updated = new ArrayList<>();
                        for (WatchCardData item : cached) {
                            if (item == d) continue;
                            if (d.key.equals(item.key)) continue;
                            if (d.title != null && d.title.equals(item.title)) continue;
                            updated.add(item);
                        }
                        pkgWatchCache.put(d.pkg, updated);
                        if (Scenes.isScenesLook(host)) {
                            if (activeShelfPkg == null) activeShelfPkg = d.pkg;
                            if (d.pkg.equals(activeShelfPkg)) {
                                populateWatchRow(d.pkg, updated, anchorIdx);
                            }
                        }
                    } else {
                        pkgWatchCache.remove(d.pkg);
                    }
                }
                if (!Scenes.isScenesLook(host)) {
                    host.refreshClassicCwAfterRemove(d.pkg, classicIdx);
                } else {
                    refreshKeepWatching();
                }
            });
        }
        host.showMenu(anchor, d.title, labels, actions, destructive);
    }

    // ---------------------------------------------------------------- Bottom Frosted Glass Dock

    private void buildBottomDock() {
        dockContainer = new LinearLayout(host);
        dockContainer.setOrientation(LinearLayout.VERTICAL);
        dockContainer.setGravity(Gravity.CENTER_HORIZONTAL);
        dockContainer.setClipChildren(false);
        dockContainer.setClipToPadding(false);
        dockContainer.setElevation(0f);
        dockContainer.setOutlineProvider(null);
        dockContainer.setTranslationZ(dp(24));

        int ptrH = dp(5f);
        dockLabel = new TextView(host);
        Ui.textSize(dockLabel, 11.5f);
        dockLabel.setTypeface(Ui.font(host, "medium"));
        dockLabel.setTextColor(0xF5F5F5F7);
        dockLabel.setGravity(Gravity.CENTER);
        dockLabel.setSingleLine(true);
        dockLabel.setEllipsize(TextUtils.TruncateAt.END);
        dockLabel.setPadding(dp(12), dp(5), dp(12), dp(5) + ptrH);
        dockLabel.setBackground(createMacTooltipDrawable());
        dockLabel.setElevation(0f);
        dockLabel.setOutlineProvider(null);
        dockLabel.setTranslationZ(dp(32));
        dockLabel.setVisibility(View.INVISIBLE);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                dp(340), dp(26) + ptrH);
        llp.bottomMargin = dp(5);
        dockContainer.addView(dockLabel, llp);

        dockBox = new LinearLayout(host);
        dockBox.setOrientation(LinearLayout.VERTICAL);
        dockBox.setGravity(Gravity.CENTER_HORIZONTAL);
        dockBox.setClipChildren(false);
        dockBox.setClipToPadding(false);
        int padH = dp(13), padV = dp(10);
        dockBox.setPadding(padH, padV, padH, padV);

        MainActivity.LiquidGlass dockGlass = new MainActivity.LiquidGlass(
                dp(23), 0x541E141C, host.glassSource, host.screenW, host.screenH, host.unit);
        dockGlass.lens = dp(10);
        dockGlass.rimStrength = 0.38f;
        dockBox.setBackground(dockGlass);

        dockContainer.addView(dockBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dlp.bottomMargin = dp(14);
        overlay.addView(dockContainer, dlp);
    }

    private Drawable createMacTooltipDrawable() {
        final float rad = dp(6.5f);
        final float ptrW = dp(9.5f);
        final float ptrH = dp(5f);
        final float strokeW = Math.max(1f, dp(0.8f));
        final float padX = dp(24f);
        final float minBubbleW = dp(44f);
        final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(0xEB1C1E24);
        final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(strokeW);
        borderPaint.setColor(0x2EFFFFFF);

        return new Drawable() {
            private final android.graphics.Path cachedPath = new android.graphics.Path();
            private float lastLeft = -1f, lastRight = -1f, lastH = -1f;

            @Override
            public void draw(Canvas canvas) {
                android.graphics.Rect b = getBounds();
                float w = b.width();
                float h = b.height() - ptrH;
                if (w <= 0 || h <= 0) return;

                float halfStroke = strokeW / 2f;
                float cx = w / 2f;
                float textW = 0f;
                if (dockLabel != null && dockLabel.getText() != null) {
                    CharSequence cs = dockLabel.getText();
                    textW = dockLabel.getPaint().measureText(cs, 0, cs.length());
                }
                float bubbleW = Math.min(w - strokeW, Math.max(minBubbleW, textW + padX));
                float left = Math.max(halfStroke, cx - bubbleW / 2f);
                float right = Math.min(w - halfStroke, cx + bubbleW / 2f);

                if (Math.abs(left - lastLeft) > 0.5f || Math.abs(right - lastRight) > 0.5f || Math.abs(h - lastH) > 0.5f) {
                    lastLeft = left;
                    lastRight = right;
                    lastH = h;
                    buildTooltipPath(cachedPath, left, halfStroke, right, h, rad, cx, ptrW, ptrH);
                }
                canvas.drawPath(cachedPath, fillPaint);
                canvas.drawPath(cachedPath, borderPaint);
            }

            private void buildTooltipPath(
                    android.graphics.Path p,
                    float l, float t, float r, float b, float radius, float cx, float pw, float ph) {
                p.reset();
                float cr = Math.min(radius, Math.min((r - l) / 2f, (b - t) / 2f));
                float pLeft = Math.max(l + cr, cx - pw / 2f);
                float pRight = Math.min(r - cr, cx + pw / 2f);

                p.moveTo(l + cr, t);
                p.lineTo(r - cr, t);
                p.quadTo(r, t, r, t + cr);
                p.lineTo(r, b - cr);
                p.quadTo(r, b, r - cr, b);
                p.lineTo(pRight, b);
                p.lineTo(cx, b + ph);
                p.lineTo(pLeft, b);
                p.lineTo(l + cr, b);
                p.quadTo(l, b, l, b - cr);
                p.lineTo(l, t + cr);
                p.quadTo(l, t, l + cr, t);
                p.close();
            }

            @Override
            public void setAlpha(int alpha) {
                fillPaint.setAlpha(alpha);
                borderPaint.setAlpha(alpha);
            }

            @Override
            public void setColorFilter(android.graphics.ColorFilter colorFilter) {
                fillPaint.setColorFilter(colorFilter);
                borderPaint.setColorFilter(colorFilter);
            }

            @Override
            public int getOpacity() {
                return android.graphics.PixelFormat.TRANSLUCENT;
            }
        };
    }

    private void updateDockTooltip(View tile, String text) {
        if (dockLabel == null) return;
        if (text == null || text.isEmpty() || tile == null || !Scenes.isDockNamesShown(host)) {
            dockLabel.setVisibility(View.INVISIBLE);
            return;
        }
        dockLabel.setText(text);
        float lblZ = dp(40);
        if (dockLabel.getTranslationZ() != lblZ) dockLabel.setTranslationZ(lblZ);
        if (dockBox != null && dockBox.getTranslationZ() != 0f) dockBox.setTranslationZ(0f);
        if (dockContainer != null) {
            float contZ = dp(24);
            if (dockContainer.getTranslationZ() != contZ) dockContainer.setTranslationZ(contZ);
        }
        if (dockLabel.getVisibility() != View.VISIBLE) {
            dockLabel.setVisibility(View.VISIBLE);
        }
        Runnable align = () -> {
            if (dockBox == null || dockBox.getWidth() <= 0 || tile.getWidth() <= 0) return;
            View parent = (tile.getParent() instanceof View) ? (View) tile.getParent() : null;
            int rowLeft = parent != null ? parent.getLeft() : 0;
            float tileCenterInDock = rowLeft + tile.getLeft() + tile.getWidth() / 2f;
            float dockCenter = dockBox.getWidth() / 2f;
            dockLabel.setTranslationX(tileCenterInDock - dockCenter);

            int idx = dockTiles.indexOf(tile);
            int visualRow = (idx >= 0 && idx < dockTileRowOf.size()) ? dockTileRowOf.get(idx) : 0;
            if (visualRow <= 0 || parent == null) {
                // Row 1: sit cleanly right above the top of the dock
                dockLabel.setTranslationY(0f);
            } else {
                // Row 2 / Row 3: float directly above the focused icon itself, always-on-top over upper row icons
                float focusedTileTopInContainer = dockBox.getTop() + parent.getTop() + tile.getTop()
                        - tile.getHeight() * 0.065f;
                float targetBottom = focusedTileTopInContainer - dp(4);
                dockLabel.setTranslationY(targetBottom - dockLabel.getBottom());
            }
            dockLabel.invalidate();
        };
        if (dockBox != null && dockBox.getWidth() > 0 && tile.getWidth() > 0
                && !dockBox.isLayoutRequested() && !tile.isLayoutRequested()) {
            align.run();
        } else if (dockBox != null) {
            dockBox.post(align);
        } else {
            tile.post(align);
        }
    }

    static Drawable createSmoothSquircleDrawable(final Bitmap bmp, final float cornerRadiusPx, final float zoom, final int bgColor) {
        if (bmp == null || bmp.isRecycled()) return null;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        final android.graphics.BitmapShader shader = new android.graphics.BitmapShader(
                bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        paint.setShader(shader);
        final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bgPaint.setStyle(Paint.Style.FILL);
        bgPaint.setColor(bgColor);
        final android.graphics.Matrix matrix = new android.graphics.Matrix();
        final RectF dstRect = new RectF();
        return new Drawable() {
            @Override
            protected void onBoundsChange(Rect bounds) {
                super.onBoundsChange(bounds);
                dstRect.set(bounds);
                float vw = bounds.width();
                float vh = bounds.height();
                float bw = bmp.getWidth();
                float bh = bmp.getHeight();
                if (vw > 0 && vh > 0 && bw > 0 && bh > 0) {
                    float scale = Math.max(vw / bw, vh / bh) * zoom;
                    float dx = bounds.left + (vw - bw * scale) * 0.5f;
                    float dy = bounds.top + (vh - bh * scale) * 0.5f;
                    matrix.reset();
                    matrix.setScale(scale, scale);
                    matrix.postTranslate(dx, dy);
                    shader.setLocalMatrix(matrix);
                }
            }

            @Override
            public void draw(Canvas canvas) {
                if (dstRect.isEmpty()) return;
                if (bgColor != 0) {
                    canvas.drawRoundRect(dstRect, cornerRadiusPx, cornerRadiusPx, bgPaint);
                }
                canvas.drawRoundRect(dstRect, cornerRadiusPx, cornerRadiusPx, paint);
            }

            @Override
            public void setAlpha(int alpha) {
                paint.setAlpha(alpha);
                bgPaint.setAlpha(alpha);
            }

            @Override
            public void setColorFilter(android.graphics.ColorFilter colorFilter) {
                paint.setColorFilter(colorFilter);
            }

            @Override
            public int getOpacity() {
                return android.graphics.PixelFormat.TRANSLUCENT;
            }
        };
    }

    static boolean hasWhiteCorners(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return false;
        int w = bmp.getWidth(), h = bmp.getHeight();
        if (w <= 4 || h <= 4) return false;
        float[][] pts = {
            {0.14f, 0.14f}, {0.86f, 0.14f},
            {0.14f, 0.86f}, {0.86f, 0.86f},
            {0.50f, 0.08f}, {0.50f, 0.92f},
            {0.08f, 0.50f}, {0.92f, 0.50f}
        };
        float sumLum = 0f;
        int count = 0;
        for (float[] pt : pts) {
            int px = Math.max(0, Math.min(w - 1, Math.round(pt[0] * (w - 1))));
            int py = Math.max(0, Math.min(h - 1, Math.round(pt[1] * (h - 1))));
            int c = bmp.getPixel(px, py);
            if (Color.alpha(c) < 128) continue;
            float r = ((c >> 16) & 0xFF) / 255f;
            float g = ((c >> 8) & 0xFF) / 255f;
            float b = (c & 0xFF) / 255f;
            sumLum += (0.2126f * r + 0.7152f * g + 0.0722f * b);
            count++;
        }
        return count > 0 && (sumLum / count) >= 0.78f;
    }

    static Drawable createIconFocusRingDrawable(final float cornerRadiusPx, final float strokeWidthPx, final boolean useBlackRing) {
        final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(strokeWidthPx);
        ringPaint.setColor(useBlackRing ? 0xFF111114 : Color.WHITE);

        final RectF ringRect = new RectF();
        return new Drawable() {
            @Override
            protected void onBoundsChange(Rect bounds) {
                super.onBoundsChange(bounds);
                float half = strokeWidthPx * 0.5f;
                ringRect.set(bounds.left + half, bounds.top + half, bounds.right - half, bounds.bottom - half);
            }

            @Override
            public void draw(Canvas canvas) {
                if (ringRect.isEmpty()) return;
                float r = Math.max(1f, cornerRadiusPx - strokeWidthPx * 0.5f);
                canvas.drawRoundRect(ringRect, r, r, ringPaint);
            }

            @Override
            public void setAlpha(int alpha) {
                ringPaint.setAlpha(alpha);
            }

            @Override
            public void setColorFilter(android.graphics.ColorFilter colorFilter) {
                ringPaint.setColorFilter(colorFilter);
            }

            @Override
            public int getOpacity() {
                return android.graphics.PixelFormat.TRANSLUCENT;
            }
        };
    }

    void rebuildDock() {
        if (dockBox == null) return;
        int savedFocusIdx = focusedDockIdx;
        stopDockWiggle();
        dockBox.removeAllViews();
        dockTiles.clear();
        dockEntries.clear();
        dockRowTileIndices.clear();
        dockTileRowOf.clear();
        dockVisualToBucketRow.clear();
        moreExpanded = false;

        float scale = Scenes.getDockScaleFactor(host);
        int tileSize = Math.max(dp(26), Math.round(dp(54) * scale));
        int tileGap = Math.max(dp(4), Math.round(dp(10) * scale));
        int padH = Math.max(dp(8), Math.round(dp(13) * scale));
        int padV = Math.max(dp(6), Math.round(dp(10) * scale));
        dockBox.setPadding(padH, padV, padH, padV);

        int maxDockInnerW = Math.max(tileSize * 4, host.screenW - dp(72) - 2 * padH);
        int maxColsFit = Math.max(4, (maxDockInnerW + tileGap) / (tileSize + tileGap));
        int cols = Math.min(12, maxColsFit);
        currentDockCols = cols;
        int dockRows = Scenes.getDockRows(host);
        int totalSlots = cols * dockRows;

        // Collect installed apps for Home and Other Apps
        List<MainActivity.AppEntry> homePool = new ArrayList<>();
        Set<String> seenPkgs = new HashSet<>();
        for (MainActivity.AppEntry e : host.apps) {
            if (MainActivity.SETTINGS_KEY.equals(e.key) || MainActivity.TV_SETTINGS.equals(e.pkg)) {
                continue; // Settings has its own dedicated Gear tile in the dock
            }
            homePool.add(e);
            if (e.pkg != null) seenPkgs.add(e.pkg);
        }

        List<MainActivity.AppEntry> otherPool = new ArrayList<>();
        for (MainActivity.AppEntry o : host.otherApps) {
            if (MainActivity.SETTINGS_KEY.equals(o.key) || MainActivity.TV_SETTINGS.equals(o.pkg)) {
                continue;
            }
            if (o.pkg == null || !seenPkgs.contains(o.pkg)) {
                otherPool.add(o);
                if (o.pkg != null) seenPkgs.add(o.pkg);
            }
        }

        // Determine if Other Apps (...) button is needed:
        // Hidden when otherPool is empty AND all homePool apps + Gear fit in totalSlots.
        boolean hasAnyOtherOrOverflow = !otherPool.isEmpty() || (homePool.size() + 1 > totalSlots);

        int maxDockApps = hasAnyOtherOrOverflow ? Math.max(1, totalSlots - 2) : Math.max(1, totalSlots - 1);
        currentMaxSingleRowApps = maxDockApps;

        List<MainActivity.AppEntry> visibleApps = homePool.subList(0, Math.min(maxDockApps, homePool.size()));

        MainActivity.AppEntry gearEntry = new MainActivity.AppEntry();
        gearEntry.key = GEAR_KEY;
        gearEntry.label = I18n.resourceString(host, R.string.text_settings);

        MainActivity.AppEntry moreEntry = null;
        if (hasAnyOtherOrOverflow) {
            moreEntry = new MainActivity.AppEntry();
            moreEntry.key = MORE_KEY;
            moreEntry.label = I18n.resourceString(host, R.string.text_other_apps_5ccac2);
        }

        // Group apps into explicit dock rows (default row 0 overflows naturally into rows 1/2
        // identical to sequential layout, while apps explicitly moved to Row 2 / Row 3 appear
        // directly on their assigned row even when Row 1 isn't full).
        List<List<MainActivity.AppEntry>> buckets = new ArrayList<>(dockRows);
        for (int r = 0; r < dockRows; r++) {
            buckets.add(new ArrayList<>());
        }
        if (dockRows <= 1) {
            buckets.get(0).addAll(visibleApps);
            buckets.get(0).add(gearEntry);
            if (moreEntry != null) buckets.get(0).add(moreEntry);
        } else {
            for (MainActivity.AppEntry e : visibleApps) {
                int prefRow = Math.min(dockRows - 1, Scenes.getAppDockRow(host, e.key));
                int placed = -1;
                if (buckets.get(prefRow).size() < cols) {
                    placed = prefRow;
                } else {
                    for (int step = 1; step < dockRows; step++) {
                        int cand = (prefRow + step) % dockRows;
                        if (buckets.get(cand).size() < cols) {
                            placed = cand;
                            break;
                        }
                    }
                }
                if (placed >= 0) {
                    buckets.get(placed).add(e);
                }
            }
            // Place Gear (and More) into the first row that fits them together, or spill individually.
            int specialCount = moreEntry != null ? 2 : 1;
            int specialRow = -1;
            for (int r = 0; r < dockRows; r++) {
                if (buckets.get(r).size() + specialCount <= cols) {
                    specialRow = r;
                    break;
                }
            }
            if (specialRow >= 0) {
                buckets.get(specialRow).add(gearEntry);
                if (moreEntry != null) buckets.get(specialRow).add(moreEntry);
            } else {
                for (int r = 0; r < dockRows; r++) {
                    if (buckets.get(r).size() < cols) {
                        buckets.get(r).add(gearEntry);
                        break;
                    }
                }
                if (moreEntry != null) {
                    for (int r = 0; r < dockRows; r++) {
                        if (buckets.get(r).size() < cols) {
                            buckets.get(r).add(moreEntry);
                            break;
                        }
                    }
                }
            }
        }

        for (int r = 0; r < dockRows; r++) {
            List<MainActivity.AppEntry> bucket = buckets.get(r);
            if (bucket.isEmpty()) continue;
            int visualRowIdx = dockRowTileIndices.size();
            List<Integer> rowTileList = new ArrayList<>(bucket.size());
            dockRowTileIndices.add(rowTileList);
            dockVisualToBucketRow.add(r);

            LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setClipChildren(false);
            row.setClipToPadding(false);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (visualRowIdx > 0) rlp.topMargin = tileGap;
            dockBox.addView(row, rlp);

            for (int c = 0; c < bucket.size(); c++) {
                MainActivity.AppEntry entry = bucket.get(c);
                int flatIdx = dockEntries.size();
                dockEntries.add(entry);
                View tile = buildDockTile(entry, flatIdx, tileSize, scale);
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(tileSize, tileSize);
                if (c > 0) tlp.leftMargin = tileGap;
                row.addView(tile, tlp);
                dockTiles.add(tile);
                rowTileList.add(flatIdx);
                dockTileRowOf.add(visualRowIdx);
            }
        }
        updateShelfAndDashboardTopMargin();
        focusedDockIdx = Math.max(0, Math.min(savedFocusIdx, Math.max(0, dockTiles.size() - 1)));
        dockBox.requestLayout();
        dockBox.invalidate();
        if (dockContainer != null) {
            dockContainer.requestLayout();
            dockContainer.invalidate();
        }
    }

    private View buildDockTile(MainActivity.AppEntry a, int index, int size, float scale) {
        FrameLayout tile = new FrameLayout(host);
        tile.setFocusable(true);
        tile.setClickable(true);
        tile.setLongClickable(true);
        tile.setPivotX(size / 2f);
        tile.setPivotY(size / 2f);
        float rad = Math.max(dp(6), Math.round(dp(13) * scale));

        boolean isGear = GEAR_KEY.equals(a.key);
        boolean isMore = MORE_KEY.equals(a.key);
        boolean whiteCorners = isMore;

        if (isGear || isMore) {
            Bitmap assetIcon = getSpecialDockIconBitmap(isGear ? "icons/System Settings.png" : "icons/Apps.png");
            if (assetIcon != null) {
                whiteCorners = hasWhiteCorners(assetIcon);
                tile.setBackground(createSmoothSquircleDrawable(assetIcon, rad, 1.0f, isGear ? 0xFF707075 : 0xFFF2F2F4));
                tile.setClipToOutline(false);
            } else {
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(rad);
                bg.setColor(0x1EFFFFFF);
                bg.setStroke(Math.max(1, dp(0.8f)), 0x24FFFFFF);
                tile.setBackground(bg);
                tile.setOutlineProvider(host.roundedOutline(new float[]{rad}));
                tile.setClipToOutline(true);
            }
        } else {
            boolean hasCustom = CustomMedia.hasCustomAppIcon(host, a.key, a.pkg);
            Bitmap sq = getSquareAppIcon(a);
            int baseBg = (hasCustom || getSquareAppLogo(a.pkg) != null)
                    ? 0xFF141519 : (a.color != 0 ? a.color : 0xFF1A1C22);
            if (sq != null) {
                whiteCorners = hasWhiteCorners(sq);
                float z = hasCustom ? 1.0f : 1.05f;
                tile.setBackground(createSmoothSquircleDrawable(sq, rad, z, baseBg));
                tile.setClipToOutline(false);
            } else {
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(rad);
                bg.setColor(baseBg);
                tile.setBackground(bg);
                tile.setOutlineProvider(host.roundedOutline(new float[]{rad}));
                tile.setClipToOutline(true);
            }
        }
        // Zero elevation on dock tiles avoids Android's dark inner/outer shadow artifact bleeding through translucent Gear/More tiles
        tile.setElevation(0f);

        int glyphSize = Math.max(dp(14), Math.round(dp(26) * scale));
        if (isGear && tile.getBackground() instanceof GradientDrawable) {
            ImageView iv = new ImageView(host);
            iv.setScaleType(ImageView.ScaleType.CENTER);
            iv.setImageBitmap(Glyphs.get("gear", glyphSize, 0xEBF4F4F6));
            tile.addView(iv, host.match());
        } else if (isMore && tile.getBackground() instanceof GradientDrawable) {
            ImageView iv = new ImageView(host);
            iv.setScaleType(ImageView.ScaleType.CENTER);
            iv.setImageBitmap(Glyphs.get("more", glyphSize, 0xEBF4F4F6));
            tile.addView(iv, host.match());
        } else if (!isGear && !isMore && tile.getBackground() instanceof GradientDrawable && a.icon != null) {
            ImageView iv = new ImageView(host);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageDrawable(a.icon);
            iv.setScaleX(1.05f);
            iv.setScaleY(1.05f);
            tile.addView(iv, host.match());
        }

        Drawable focusRing = createIconFocusRingDrawable(rad, dp(2.2f), whiteCorners);

        tile.setOnFocusChangeListener((v, has) -> {
            WatchPopup popup = isGear || isMore ? null : watchPopupFor(a.pkg);
            if (has) {
                scheduleDockFocusSync(v, a, isGear, isMore, popup);
            } else {
                if (popup != null) popup.onTileFocus(v, a.pkg, false);
                onDockTileFocusForShelf(v, a, isGear, isMore, popup, false);
            }
            v.setPivotX(v.getWidth() > 0 ? v.getWidth() / 2f : size / 2f);
            v.setPivotY(v.getHeight() > 0 ? v.getHeight() / 2f : size / 2f);
            v.setForeground(has ? focusRing : null);
            if (has) {
                focusedDockIdx = index;
                if (moveDockIdx >= 0) {
                    boolean multiRow = Scenes.getDockRows(host) > 1;
                    String label = String.valueOf(a.label);
                    if (multiRow) {
                        updateDockTooltip(v, I18n.resourceString(host, R.string.scene_move_dock_arrows, label));
                    } else {
                        updateDockTooltip(v, I18n.resourceString(host, label.isEmpty()
                                ? R.string.dock_move_tooltip_empty : R.string.dock_move_tooltip, label));
                    }
                } else {
                    updateDockTooltip(v, a.label);
                }
                v.animate().cancel();
                v.animate().scaleX(1.13f).scaleY(1.13f)
                        .translationY(0f)
                        .setDuration(190).setInterpolator(MainActivity.LIFT).start();
            } else {
                v.animate().cancel();
                v.animate().scaleX(1f).scaleY(1f)
                        .translationY(0f)
                        .setDuration(150).setInterpolator(MainActivity.EASE).start();
                overlay.post(() -> {
                    if (!isAnyDockTileFocused()) updateDockTooltip(null, "");
                });
            }
        });

        tile.setOnClickListener(v -> {
            if (moveDockIdx >= 0) {
                endDockMove();
                return;
            }
            if (isGear) {
                showGearSheet(v);
            } else if (isMore) {
                showOtherAppsSheet(v);
            } else {
                openDockApp(v, a);
            }
        });

        tile.setOnLongClickListener(v -> {
            if (!isGear && !isMore && moveDockIdx < 0) {
                showDockAppMenu(index, a, v);
                return true;
            }
            return false;
        });

        return tile;
    }

    private boolean isAnyDockTileFocused() {
        View f = host.getCurrentFocus();
        return f != null && dockTiles.contains(f);
    }

    private void openDockApp(View tile, MainActivity.AppEntry a) {
        if (a.key != null && a.key.startsWith("demo_app:")) {
            for (MainActivity.AppEntry e : host.all.values()) {
                if (a.pkg != null && a.pkg.equals(e.pkg) && e.launch != null) {
                    host.launchAnimated(tile, e);
                    return;
                }
            }
            Intent launch = host.getPackageManager().getLeanbackLaunchIntentForPackage(a.pkg);
            if (launch == null) launch = host.getPackageManager().getLaunchIntentForPackage(a.pkg);
            if (launch != null) {
                host.showLaunchDim();
                if (Suggestions.start(host, launch)) {
                    host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit);
                    final String pkg = a.pkg;
                    host.io.execute(() -> host.noteLaunched(pkg));
                } else {
                    host.clearLaunchDim();
                }
                return;
            }
            // Try opening Play Store or Settings if not installed on this device
            if (!Suggestions.start(host, a.launch)) {
                host.toast(I18n.resourceString(host, R.string.message_app_not_installed, a.label));
            }
            return;
        }
        host.launchAnimated(tile, a);
    }

    private void toggleMoreApps() {
        View returnTile = (focusedDockIdx >= 0 && focusedDockIdx < dockTiles.size())
                ? dockTiles.get(focusedDockIdx) : null;
        showOtherAppsSheet(returnTile);
    }

    private void moveVisibleDockAppToOtherApps(MainActivity.AppEntry targetApp) {
        if (targetApp == null) return;
        // Collect any implicit overflow apps in homePool beyond the currently visible dock apps
        // so moving 1 visible dock app to Other Apps immediately reduces the dock length by 1 icon!
        List<MainActivity.AppEntry> homePool = new ArrayList<>();
        for (MainActivity.AppEntry e : host.apps) {
            if (MainActivity.SETTINGS_KEY.equals(e.key) || MainActivity.TV_SETTINGS.equals(e.pkg)) {
                continue;
            }
            homePool.add(e);
        }
        int visibleCount = Math.min(currentMaxSingleRowApps, homePool.size());
        if (homePool.size() > visibleCount) {
            List<MainActivity.AppEntry> overflowToMove = new ArrayList<>(
                    homePool.subList(visibleCount, homePool.size()));
            for (MainActivity.AppEntry ov : overflowToMove) {
                if (ov != targetApp) {
                    host.setOtherApp(ov, true);
                }
            }
        }
        Scenes.setAppDockRow(host, targetApp.key, 0);
        host.setOtherApp(targetApp, true);
    }

    static int computeDockMaxApps(android.content.Context c, int scalePct, int dockRows, boolean hasOtherApps) {
        if (c == null) return 10;
        android.graphics.Point sc = Ui.screen(c);
        float u = Ui.unit(c);
        float scale = Math.max(50, Math.min(150, scalePct)) / 100f;
        int tileSize = Math.max(Math.round(26f * u), Math.round(54f * u * scale));
        int tileGap = Math.max(Math.round(4f * u), Math.round(10f * u * scale));
        int padH = Math.max(Math.round(8f * u), Math.round(13f * u * scale));
        int maxDockInnerW = Math.max(tileSize * 4, sc.x - Math.round(72f * u) - 2 * padH);
        int maxColsFit = Math.max(4, (maxDockInnerW + tileGap) / (tileSize + tileGap));
        int cols = Math.min(12, maxColsFit);
        int rows = Math.max(1, Math.min(3, dockRows));
        int totalSlots = cols * rows;
        return hasOtherApps ? Math.max(1, totalSlots - 2) : Math.max(1, totalSlots - 1);
    }

    private boolean showAppOnHomeDock(MainActivity.AppEntry targetApp) {
        if (targetApp == null) return false;

        float scale = Scenes.getDockScaleFactor(host);
        int tileSize = Math.max(dp(26), Math.round(dp(54) * scale));
        int tileGap = Math.max(dp(4), Math.round(dp(10) * scale));
        int padH = Math.max(dp(8), Math.round(dp(13) * scale));
        int maxDockInnerW = Math.max(tileSize * 4, host.screenW - dp(72) - 2 * padH);
        int maxColsFit = Math.max(4, (maxDockInnerW + tileGap) / (tileSize + tileGap));
        int cols = Math.min(12, maxColsFit);
        int dockRows = Scenes.getDockRows(host);
        int totalSlots = cols * dockRows;

        List<MainActivity.AppEntry> homePool = new ArrayList<>();
        Set<String> seenPkgs = new HashSet<>();
        for (MainActivity.AppEntry e : host.apps) {
            if (MainActivity.SETTINGS_KEY.equals(e.key) || MainActivity.TV_SETTINGS.equals(e.pkg)) {
                continue;
            }
            homePool.add(e);
            if (e.pkg != null) seenPkgs.add(e.pkg);
        }

        int otherRemaining = 0;
        for (MainActivity.AppEntry o : host.otherApps) {
            if (o == targetApp) continue;
            if (MainActivity.SETTINGS_KEY.equals(o.key) || MainActivity.TV_SETTINGS.equals(o.pkg)) continue;
            if (o.pkg == null || !seenPkgs.contains(o.pkg)) {
                otherRemaining++;
            }
        }

        // If targetApp is already in homePool beyond visible slots, check if dock already has max visible apps
        boolean alreadyInHome = homePool.contains(targetApp);
        int visibleSlotsIfOther = Math.max(1, totalSlots - 2);
        int visibleSlotsIfNoOther = Math.max(1, totalSlots - 1);
        int effectiveCountAfter = alreadyInHome ? homePool.size() : (homePool.size() + 1);
        boolean willHaveOtherOrOverflow = otherRemaining > 0 || (effectiveCountAfter + 1 > totalSlots);
        int maxAllowed = willHaveOtherOrOverflow ? visibleSlotsIfOther : visibleSlotsIfNoOther;

        int currentlyVisible = Math.min(homePool.size(), maxAllowed);
        if (alreadyInHome && homePool.indexOf(targetApp) < currentlyVisible) {
            return true;
        }
        if (currentlyVisible >= maxAllowed) {
            host.toast(I18n.resourceString(host, R.string.scene_dock_full, maxAllowed));
            return false;
        }

        // Normalize any stale overflow beyond maxAllowed to Other Apps so no hidden apps accumulate
        if (homePool.size() > currentlyVisible) {
            List<MainActivity.AppEntry> overflowToMove = new ArrayList<>(
                    homePool.subList(currentlyVisible, homePool.size()));
            for (MainActivity.AppEntry ov : overflowToMove) {
                if (ov != targetApp) {
                    host.setOtherApp(ov, true);
                }
            }
        }

        host.setOtherApp(targetApp, false);
        int idx = host.apps.indexOf(targetApp);
        if (idx >= 0 && idx >= maxAllowed) {
            host.apps.remove(idx);
            int insertAt = Math.max(0, Math.min(maxAllowed - 1, host.apps.size()));
            host.apps.add(insertAt, targetApp);
            host.saveOrder();
        }
        return true;
    }

    /**
     * macOS 26 style "Applications" (App Library) popup modal for Other Apps.
     */
    void showOtherAppsSheet(View returnTo) {
        closeSheet();
        sheetReturnFocus = returnTo;
        sheetLayer = new FrameLayout(host);
        sheetLayer.setClickable(true);
        sheetLayer.setClipChildren(false);
        sheetLayer.setClipToPadding(false);
        host.addBlurredBackdrop(sheetLayer, 0x55000000);
        if (shelfBox != null && shelfBox.getVisibility() == View.VISIBLE) {
            shelfBox.animate().alpha(0f).setDuration(150).start();
        }
        if (dashboardBox != null && dashboardBox.getVisibility() == View.VISIBLE) {
            dashboardBox.animate().alpha(0f).setDuration(150).start();
        }

        // Gather overflow apps from homePool + apps in otherApps
        List<MainActivity.AppEntry> homePool = new ArrayList<>();
        Set<String> seenPkgs = new HashSet<>();
        for (MainActivity.AppEntry e : host.apps) {
            if (MainActivity.SETTINGS_KEY.equals(e.key) || MainActivity.TV_SETTINGS.equals(e.pkg)) {
                continue;
            }
            homePool.add(e);
            if (e.pkg != null) seenPkgs.add(e.pkg);
        }
        List<MainActivity.AppEntry> popupApps = new ArrayList<>();
        if (homePool.size() > currentMaxSingleRowApps) {
            popupApps.addAll(homePool.subList(currentMaxSingleRowApps, homePool.size()));
        }
        for (MainActivity.AppEntry o : host.otherApps) {
            if (MainActivity.SETTINGS_KEY.equals(o.key) || MainActivity.TV_SETTINGS.equals(o.pkg)) {
                continue;
            }
            if (o.pkg == null || !seenPkgs.contains(o.pkg)) {
                popupApps.add(o);
                if (o.pkg != null) seenPkgs.add(o.pkg);
            }
        }
        if (popupApps.isEmpty()) {
            popupApps.addAll(homePool);
        }

        int panelW = dp(636);
        int panelH = dp(404);
        LinearLayout card = new LinearLayout(host);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(true);
        card.setClipToPadding(true);
        MainActivity.LiquidGlass glass = new MainActivity.LiquidGlass(
                dp(24), 0xB8181A22, host.glassSource, host.screenW, host.screenH, host.unit);
        glass.lens = dp(10);
        glass.rimStrength = 0.45f;
        card.setBackground(glass);
        card.setOutlineProvider(host.roundedOutline(new float[]{dp(24)}));
        card.setClipToOutline(true);
        card.setElevation(dp(28));

        // Top Header Bar: [2x2 Grid Icon] Applications .................... [(...)]
        LinearLayout header = new LinearLayout(host);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(22), dp(15), dp(18), dp(13));

        View gridGlyph = new View(host) {
            private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final RectF r = new RectF();
            @Override
            protected void onDraw(Canvas c) {
                p.setColor(0xFFF4F4F6);
                float w = getWidth(), h = getHeight();
                float gap = dp(2.2f);
                float sq = (Math.min(w, h) - gap) / 2f;
                float rad = dp(2.2f);
                r.set(0, 0, sq, sq);
                c.drawRoundRect(r, rad, rad, p);
                r.set(sq + gap, 0, sq * 2 + gap, sq);
                c.drawRoundRect(r, rad, rad, p);
                r.set(0, sq + gap, sq, sq * 2 + gap);
                c.drawRoundRect(r, rad, rad, p);
                r.set(sq + gap, sq + gap, sq * 2 + gap, sq * 2 + gap);
                c.drawRoundRect(r, rad, rad, p);
            }
        };
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(dp(16), dp(16));
        glp.rightMargin = dp(9);
        header.addView(gridGlyph, glp);

        TextView titleTv = new TextView(host);
        Ui.textSize(titleTv, 15.5f);
        titleTv.setTypeface(Ui.font(host, "semibold"));
        titleTv.setTextColor(0xFFF4F4F6);
        titleTv.setText(I18n.resourceString(host, R.string.text_applications));
        header.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Options (...) circular button on top-right of Applications header
        FrameLayout optBtn = new FrameLayout(host);
        optBtn.setFocusable(true);
        optBtn.setClickable(true);
        int optSz = dp(28);
        GradientDrawable optBg = new GradientDrawable();
        optBg.setShape(GradientDrawable.OVAL);
        optBg.setColor(0x1EFFFFFF);
        optBg.setStroke(Math.max(1, dp(0.8f)), 0x2EFFFFFF);
        optBtn.setBackground(optBg);
        ImageView optIv = new ImageView(host);
        optIv.setScaleType(ImageView.ScaleType.CENTER);
        optIv.setImageBitmap(Glyphs.get("more", dp(15), 0xEBF4F4F6));
        optBtn.addView(optIv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        optBtn.setOnFocusChangeListener((v, has) -> {
            optBg.setColor(has ? 0xF2FFFFFF : 0x1EFFFFFF);
            optIv.setImageBitmap(Glyphs.get("more", dp(15), has ? 0xFF111114 : 0xEBF4F4F6));
            v.animate().scaleX(has ? 1.08f : 1f).scaleY(has ? 1.08f : 1f).setDuration(140).start();
        });
        optBtn.setOnClickListener(v -> {
            List<String> mLabels = new ArrayList<>();
            List<Runnable> mActions = new ArrayList<>();
            mLabels.add(I18n.resourceString(host, R.string.text_reset_layout));
            mActions.add(() -> {
                closeSheetImmediate();
                host.prefs.edit().remove(MainActivity.PREF_ORDER).remove(MainActivity.PREF_OTHER).apply();
                host.loadApps();
                rebuildDock();
                focusDock(0);
            });
            host.showMenu(v, I18n.resourceString(host, R.string.text_applications), mLabels, mActions, -1);
        });
        header.addView(optBtn, new LinearLayout.LayoutParams(optSz, optSz));
        card.addView(header, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Subtle 1dp horizontal divider
        View div = new View(host);
        div.setBackgroundColor(0x1FFFFFFF);
        card.addView(div, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.8f))));

        // Scrollable 5-column App Grid
        final android.widget.ScrollView scroll = new android.widget.ScrollView(host);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);

        LinearLayout grid = new LinearLayout(host);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        grid.setPadding(dp(20), dp(16), dp(20), dp(18));

        final int cols = 5;
        final int cellW = dp(116);
        final int cellH = dp(102);
        final int iconSz = dp(60);
        final float iconRad = dp(14.5f);
        LinearLayout curRow = null;
        final List<View> cells = new ArrayList<>();

        for (int i = 0; i < popupApps.size(); i++) {
            if (i % cols == 0) {
                curRow = new LinearLayout(host);
                curRow.setOrientation(LinearLayout.HORIZONTAL);
                curRow.setClipChildren(false);
                curRow.setClipToPadding(false);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) rlp.topMargin = dp(10);
                grid.addView(curRow, rlp);
            }
            final MainActivity.AppEntry app = popupApps.get(i);
            final LinearLayout cell = new LinearLayout(host);
            cell.setId(View.generateViewId());
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setClipChildren(false);
            cell.setClipToPadding(false);
            cell.setFocusable(true);
            cell.setClickable(true);
            cell.setLongClickable(true);
            cell.setPadding(dp(4), dp(4), dp(4), dp(4));

            final FrameLayout iconBox = new FrameLayout(host);
            boolean hasCustom = CustomMedia.hasCustomAppIcon(host, app.key, app.pkg);
            Bitmap sq = getSquareAppIcon(app);
            int baseBg = (hasCustom || getSquareAppLogo(app.pkg) != null)
                    ? 0xFF141519 : (app.color != 0 ? app.color : 0xFF1A1C22);
            if (sq != null) {
                float z = hasCustom ? 1.0f : 1.05f;
                iconBox.setBackground(createSmoothSquircleDrawable(sq, iconRad, z, baseBg));
            } else {
                GradientDrawable ibg = new GradientDrawable();
                ibg.setCornerRadius(iconRad);
                ibg.setColor(baseBg);
                iconBox.setBackground(ibg);
                iconBox.setOutlineProvider(host.roundedOutline(new float[]{iconRad}));
                iconBox.setClipToOutline(true);
                if (app.icon != null) {
                    ImageView iv = new ImageView(host);
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    iv.setImageDrawable(app.icon);
                    iv.setScaleX(1.05f);
                    iv.setScaleY(1.05f);
                    iconBox.addView(iv, host.match());
                }
            }
            final Drawable focusRing = createIconFocusRingDrawable(iconRad, dp(2.2f), sq != null && hasWhiteCorners(sq));

            cell.addView(iconBox, new LinearLayout.LayoutParams(iconSz, iconSz));

            final TextView lbl = new TextView(host);
            Ui.textSize(lbl, 10.5f);
            lbl.setTypeface(Ui.font(host, "medium"));
            lbl.setTextColor(0xD9F4F4F6);
            lbl.setGravity(Gravity.CENTER_HORIZONTAL);
            lbl.setMaxLines(2);
            lbl.setEllipsize(TextUtils.TruncateAt.END);
            lbl.setText(app.label);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.topMargin = dp(6);
            cell.addView(lbl, llp);

            final LinearLayout rowRef = curRow;
            cell.setOnFocusChangeListener((v, has) -> {
                iconBox.setForeground(has ? focusRing : null);
                lbl.setTextColor(has ? 0xFFFFFFFF : 0xD9F4F4F6);
                iconBox.animate().scaleX(has ? 1.11f : 1f).scaleY(has ? 1.11f : 1f)
                        .setDuration(170).setInterpolator(MainActivity.LIFT).start();
                if (has && rowRef != null) {
                    int rowTop = rowRef.getTop();
                    int rowBot = rowRef.getBottom();
                    int sy = scroll.getScrollY();
                    int sh = scroll.getHeight();
                    if (sh > 0) {
                        if (rowTop < sy + dp(12)) {
                            scroll.smoothScrollTo(0, Math.max(0, rowTop - dp(16)));
                        } else if (rowBot > sy + sh - dp(12)) {
                            scroll.smoothScrollTo(0, Math.max(0, rowBot - sh + dp(16)));
                        }
                    }
                }
            });

            cell.setOnClickListener(v -> {
                closeSheetImmediate();
                openDockApp(v, app);
            });

            cell.setOnLongClickListener(v -> {
                showOtherAppItemMenu(app, v);
                return true;
            });

            curRow.addView(cell, new LinearLayout.LayoutParams(cellW, cellH));
            cells.add(cell);
        }

        optBtn.setId(View.generateViewId());
        for (int i = 0; i < cells.size(); i++) {
            View c = cells.get(i);
            int r = i / cols;
            int col = i % cols;
            c.setNextFocusLeftId(col > 0 ? cells.get(i - 1).getId() : c.getId());
            c.setNextFocusRightId((col < cols - 1 && i + 1 < cells.size()) ? cells.get(i + 1).getId() : c.getId());
            if (r == 0) {
                c.setNextFocusUpId(optBtn.getId());
            } else {
                c.setNextFocusUpId(cells.get(i - cols).getId());
            }
            if (i + cols < cells.size()) {
                c.setNextFocusDownId(cells.get(i + cols).getId());
            } else if ((r + 1) * cols < cells.size()) {
                c.setNextFocusDownId(cells.get(cells.size() - 1).getId());
            } else {
                c.setNextFocusDownId(c.getId());
            }
        }
        if (!cells.isEmpty()) {
            optBtn.setNextFocusDownId(cells.get(Math.min(cols - 1, cells.size() - 1)).getId());
            optBtn.setNextFocusLeftId(cells.get(0).getId());
        }

        scroll.addView(grid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(panelW, panelH, Gravity.CENTER);
        clp.bottomMargin = dp(18);
        sheetLayer.addView(card, clp);
        host.root.addView(sheetLayer, host.match());
        sheetLayer.setAlpha(0f);
        card.setScaleX(0.94f);
        card.setScaleY(0.94f);
        sheetLayer.animate().alpha(1f).setDuration(180).start();
        card.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(MainActivity.LIFT).start();
        if (!cells.isEmpty()) {
            cells.get(0).requestFocus();
        } else {
            optBtn.requestFocus();
        }
    }

    private void showOtherAppItemMenu(MainActivity.AppEntry a, View anchor) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add(I18n.resourceString(host, R.string.text_open_4f0000));
        actions.add(() -> {
            closeSheetImmediate();
            openDockApp(anchor, a);
        });

        boolean isOverflowHomeApp = host.apps.contains(a);
        if (isOverflowHomeApp && !host.isSettings(a)) {
            labels.add(I18n.resourceString(host, R.string.legacy_error_remove_from_dock_b27d77465c));
            actions.add(() -> {
                host.setOtherApp(a, true);
                rebuildDock();
                if (sheetLayer != null) {
                    View ret = sheetReturnFocus;
                    closeSheetImmediate();
                    showOtherAppsSheet(ret);
                }
            });
        }

        labels.add(I18n.resourceString(host, R.string.text_show_on_home_screen));
        actions.add(() -> {
            if (showAppOnHomeDock(a)) {
                rebuildDock();
                if (sheetLayer != null) {
                    View ret = sheetReturnFocus;
                    closeSheetImmediate();
                    showOtherAppsSheet(ret);
                }
            }
        });

        labels.add(I18n.resourceString(host, R.string.text_rename_f9a6a6));
        actions.add(() -> host.promptRenameApp(a, () -> {
            rebuildDock();
            if (sheetLayer != null) {
                View ret = sheetReturnFocus;
                closeSheetImmediate();
                showOtherAppsSheet(ret);
            }
        }));

        labels.add(I18n.resourceString(host, R.string.text_change_app_icon));
        actions.add(() -> host.promptChangeAppIcon(a, () -> {
            invalidateAppLogoCache(a);
            host.loadApps();
            host.buildGrid();
            rebuildDock();
            if (sheetLayer != null) {
                View ret = sheetReturnFocus;
                closeSheetImmediate();
                showOtherAppsSheet(ret);
            }
        }));

        if (!host.isSettings(a)) {
            labels.add(I18n.resourceString(host, R.string.text_hide));
            actions.add(() -> {
                host.setHidden(a, true);
                rebuildDock();
                if (sheetLayer != null) {
                    View ret = sheetReturnFocus;
                    closeSheetImmediate();
                    showOtherAppsSheet(ret);
                }
            });
        }

        if (a.pkg != null && !a.key.startsWith("demo_app:") && !MainActivity.INPUTS_KEY.equals(a.key)) {
            labels.add(I18n.resourceString(host, R.string.text_app_info_c575c9));
            actions.add(() -> {
                closeSheetImmediate();
                host.startSafe(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + a.pkg)));
            });
            if (!a.system) {
                labels.add(I18n.resourceString(host, R.string.text_uninstall_3fd78c));
                actions.add(() -> {
                    closeSheetImmediate();
                    host.startSafe(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + a.pkg)));
                });
            }
        }

        int uninstIdx = labels.indexOf(I18n.resourceString(host, R.string.text_uninstall_3fd78c));
        host.showMenu(anchor, a.label, labels, actions, uninstIdx);
    }

    private void showDockAppMenu(int index, MainActivity.AppEntry a, View tile) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add(I18n.resourceString(host, R.string.text_open_4f0000));
        actions.add(() -> openDockApp(tile, a));

        int realIdx = host.apps.indexOf(a);
        if (realIdx >= 0) {
            labels.add(I18n.resourceString(host, R.string.text_move));
            actions.add(() -> startDockMove(index));
        }

        int dockRows = Scenes.getDockRows(host);
        if (dockRows > 1 && realIdx >= 0 && !host.otherApps.contains(a)) {
            int curVisualRow = (index >= 0 && index < dockTileRowOf.size()) ? dockTileRowOf.get(index) : 0;
            int curBucketRow = (curVisualRow >= 0 && curVisualRow < dockVisualToBucketRow.size())
                    ? dockVisualToBucketRow.get(curVisualRow)
                    : Math.min(dockRows - 1, Scenes.getAppDockRow(host, a.key));
            for (int r = 0; r < dockRows; r++) {
                if (r == curBucketRow) continue;
                final int targetRow = r;
                labels.add(I18n.resourceString(host, R.string.scene_move_to_row, r + 1));
                actions.add(() -> moveAppToDockRow(a, targetRow, false));
            }
        }

        labels.add(I18n.resourceString(host, R.string.text_rename_f9a6a6));
        actions.add(() -> host.promptRenameApp(a, () -> {
            rebuildDock();
            int targetIdx = Math.min(index, Math.max(0, dockTiles.size() - 1));
            focusDock(targetIdx);
            if (targetIdx >= 0 && targetIdx < dockTiles.size() && targetIdx < dockEntries.size()) {
                updateDockTooltip(dockTiles.get(targetIdx), dockEntries.get(targetIdx).label);
            }
        }));

        labels.add(I18n.resourceString(host, R.string.text_change_app_icon));
        actions.add(() -> host.promptChangeAppIcon(a, () -> {
            invalidateAppLogoCache(a);
            host.loadApps();
            host.buildGrid();
            rebuildDock();
            int targetIdx = Math.min(index, Math.max(0, dockTiles.size() - 1));
            focusDock(targetIdx);
        }));

        boolean inOtherApps = host.otherApps.contains(a);
        if (!host.isSettings(a)) {
            if (inOtherApps) {
                labels.add(I18n.resourceString(host, R.string.text_show_on_home_screen));
                actions.add(() -> {
                    showAppOnHomeDock(a);
                    rebuildDock();
                    focusDock(Math.min(index, Math.max(0, dockTiles.size() - 1)));
                });
            } else {
                labels.add(I18n.resourceString(host, R.string.text_move_to_other_apps));
                actions.add(() -> {
                    moveVisibleDockAppToOtherApps(a);
                    rebuildDock();
                    focusDock(Math.min(index, Math.max(0, dockTiles.size() - 1)));
                });
            }
            labels.add(I18n.resourceString(host, R.string.text_hide));
            actions.add(() -> {
                host.setHidden(a, true);
                rebuildDock();
                focusDock(Math.min(index, Math.max(0, dockTiles.size() - 1)));
            });
        }

        if (a.pkg != null && !a.key.startsWith("demo_app:") && !MainActivity.INPUTS_KEY.equals(a.key)) {
            labels.add(I18n.resourceString(host, R.string.text_app_info_c575c9));
            actions.add(() -> host.startSafe(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + a.pkg))));
            if (!a.system) {
                labels.add(I18n.resourceString(host, R.string.text_uninstall_3fd78c));
                actions.add(() -> host.startSafe(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + a.pkg))));
            }
        }

        labels.add(I18n.resourceString(host, R.string.text_reset_layout));
        actions.add(() -> {
            host.prefs.edit().remove(MainActivity.PREF_ORDER).remove(MainActivity.PREF_OTHER).apply();
            Scenes.clearAllAppDockRows(host);
            host.loadApps();
            rebuildDock();
            focusDock(0);
        });

        int uninstIdx = labels.indexOf(I18n.resourceString(host, R.string.text_uninstall_3fd78c));
        host.showMenu(tile, a.label, labels, actions, uninstIdx);
    }

    private int findDockEntryIndex(MainActivity.AppEntry a) {
        if (a == null) return -1;
        for (int i = 0; i < dockEntries.size(); i++) {
            MainActivity.AppEntry e = dockEntries.get(i);
            if (e == a || (a.key != null && a.key.equals(e.key))) {
                return i;
            }
        }
        return -1;
    }

    private void moveAppToDockRow(MainActivity.AppEntry a, int targetBucketRow, boolean keepMoveMode) {
        if (a == null || a.key == null) return;
        int dockRows = Scenes.getDockRows(host);
        if (dockRows <= 1) return;
        int target = Math.max(0, Math.min(dockRows - 1, targetBucketRow));
        int cols = Math.max(1, currentDockCols);

        int oldIdx = findDockEntryIndex(a);
        int oldVisualRow = (oldIdx >= 0 && oldIdx < dockTileRowOf.size()) ? dockTileRowOf.get(oldIdx) : 0;
        int oldBucketRow = (oldVisualRow >= 0 && oldVisualRow < dockVisualToBucketRow.size())
                ? dockVisualToBucketRow.get(oldVisualRow)
                : Math.min(dockRows - 1, Scenes.getAppDockRow(host, a.key));
        if (oldBucketRow == target) return;

        // If target row is already at full capacity (cols apps), swap its last non-special app into oldBucketRow.
        int targetVisualRow = dockVisualToBucketRow.indexOf(target);
        if (targetVisualRow >= 0 && targetVisualRow < dockRowTileIndices.size()) {
            List<Integer> targetTiles = dockRowTileIndices.get(targetVisualRow);
            int targetAppCount = 0;
            MainActivity.AppEntry lastAppInTarget = null;
            for (int ti : targetTiles) {
                if (ti >= 0 && ti < dockEntries.size()) {
                    MainActivity.AppEntry te = dockEntries.get(ti);
                    if (!GEAR_KEY.equals(te.key) && !MORE_KEY.equals(te.key)) {
                        targetAppCount++;
                        lastAppInTarget = te;
                    }
                }
            }
            if (targetAppCount >= cols && lastAppInTarget != null && lastAppInTarget != a) {
                Scenes.setAppDockRow(host, lastAppInTarget.key, oldBucketRow);
            }
        }

        Scenes.setAppDockRow(host, a.key, target);
        rebuildDock();
        int newIdx = findDockEntryIndex(a);
        if (newIdx < 0) newIdx = Math.max(0, Math.min(focusedDockIdx, dockTiles.size() - 1));
        if (keepMoveMode) {
            moveDockIdx = newIdx;
            focusDock(newIdx);
            if (newIdx >= 0 && newIdx < dockTiles.size()) {
                startDockWiggle(dockTiles.get(newIdx));
            }
        } else {
            focusDock(newIdx);
        }
    }

    private void startDockMove(int index) {
        moveDockIdx = index;
        hideShelf();
        hideDashboard();
        focusDock(index);
        if (index >= 0 && index < dockTiles.size()) {
            startDockWiggle(dockTiles.get(index));
        }
    }

    private void moveDockBy(int delta) {
        if (moveDockIdx < 0 || moveDockIdx >= dockEntries.size()) return;
        MainActivity.AppEntry cur = dockEntries.get(moveDockIdx);
        int fromReal = host.apps.indexOf(cur);
        if (fromReal < 0) return;

        // When multiple dock rows exist, swap with the visual left/right neighbor on the same row
        // so moving an icon left/right always shifts it visibly by 1 slot in its row.
        int visualRow = (moveDockIdx < dockTileRowOf.size()) ? dockTileRowOf.get(moveDockIdx) : 0;
        if (visualRow >= 0 && visualRow < dockRowTileIndices.size() && Math.abs(delta) == 1) {
            List<Integer> rowIndices = dockRowTileIndices.get(visualRow);
            int posInRow = rowIndices.indexOf(moveDockIdx);
            int neighborPos = posInRow + delta;
            if (posInRow >= 0 && neighborPos >= 0 && neighborPos < rowIndices.size()) {
                int neighborDockIdx = rowIndices.get(neighborPos);
                if (neighborDockIdx >= 0 && neighborDockIdx < dockEntries.size()) {
                    MainActivity.AppEntry neighbor = dockEntries.get(neighborDockIdx);
                    if (!GEAR_KEY.equals(neighbor.key) && !MORE_KEY.equals(neighbor.key)) {
                        int toReal = host.apps.indexOf(neighbor);
                        if (toReal >= 0) {
                            host.apps.set(fromReal, neighbor);
                            host.apps.set(toReal, cur);
                            host.saveOrder();
                            rebuildDock();
                            int newIdx = findDockEntryIndex(cur);
                            if (newIdx >= 0) moveDockIdx = newIdx;
                            focusDock(moveDockIdx);
                            if (moveDockIdx >= 0 && moveDockIdx < dockTiles.size()) {
                                startDockWiggle(dockTiles.get(moveDockIdx));
                            }
                            return;
                        }
                    }
                }
            }
            return;
        }

        int toReal = fromReal + delta;
        if (toReal < 0 || toReal >= host.apps.size()) return;
        host.apps.remove(fromReal);
        host.apps.add(toReal, cur);
        host.saveOrder();
        rebuildDock();
        int newIdx = findDockEntryIndex(cur);
        if (newIdx >= 0) moveDockIdx = newIdx;
        focusDock(moveDockIdx);
        if (moveDockIdx >= 0 && moveDockIdx < dockTiles.size()) {
            startDockWiggle(dockTiles.get(moveDockIdx));
        }
    }

    private void moveDockVertical(int dir) {
        if (moveDockIdx < 0 || moveDockIdx >= dockEntries.size()) return;
        int dockRows = Scenes.getDockRows(host);
        if (dockRows <= 1) return;
        MainActivity.AppEntry cur = dockEntries.get(moveDockIdx);
        if (GEAR_KEY.equals(cur.key) || MORE_KEY.equals(cur.key)) return;
        int visualRow = (moveDockIdx < dockTileRowOf.size()) ? dockTileRowOf.get(moveDockIdx) : 0;
        int curBucketRow = (visualRow >= 0 && visualRow < dockVisualToBucketRow.size())
                ? dockVisualToBucketRow.get(visualRow)
                : Math.min(dockRows - 1, Scenes.getAppDockRow(host, cur.key));
        int targetBucket = curBucketRow + dir;
        if (targetBucket < 0 || targetBucket >= dockRows) return;
        moveAppToDockRow(cur, targetBucket, true);
    }

    private float getTileCenterXInDock(View tile) {
        if (tile == null) return 0f;
        View parent = (tile.getParent() instanceof View) ? (View) tile.getParent() : null;
        int rowLeft = parent != null ? parent.getLeft() : 0;
        return rowLeft + tile.getLeft() + tile.getWidth() / 2f;
    }

    /**
     * Finds the dock tile index in {@code targetVisualRow} visually closest horizontally to {@code fromIdx}.
     * Fixes diagonal jumps when rows are centered with different icon counts.
     */
    private int findNearestDockTileInRow(int targetVisualRow, int fromIdx) {
        if (targetVisualRow < 0 || targetVisualRow >= dockRowTileIndices.size()) return -1;
        List<Integer> targetIndices = dockRowTileIndices.get(targetVisualRow);
        if (targetIndices.isEmpty()) return -1;
        if (fromIdx < 0 || fromIdx >= dockTiles.size()) return targetIndices.get(0);

        View fromTile = dockTiles.get(fromIdx);
        if (fromTile.getWidth() > 0 && dockTiles.get(targetIndices.get(0)).getWidth() > 0) {
            float fromCx = getTileCenterXInDock(fromTile);
            int bestIdx = targetIndices.get(0);
            float bestDist = Float.MAX_VALUE;
            for (int candIdx : targetIndices) {
                if (candIdx < 0 || candIdx >= dockTiles.size()) continue;
                float dist = Math.abs(getTileCenterXInDock(dockTiles.get(candIdx)) - fromCx);
                if (dist < bestDist) {
                    bestDist = dist;
                    bestIdx = candIdx;
                }
            }
            return bestIdx;
        }
        int fromRow = fromIdx < dockTileRowOf.size() ? dockTileRowOf.get(fromIdx) : 0;
        List<Integer> fromIndices = (fromRow >= 0 && fromRow < dockRowTileIndices.size())
                ? dockRowTileIndices.get(fromRow) : null;
        if (fromIndices != null && fromIndices.size() > 1) {
            int pos = fromIndices.indexOf(fromIdx);
            if (pos >= 0) {
                float frac = pos / (float) (fromIndices.size() - 1);
                int tPos = Math.round(frac * (targetIndices.size() - 1));
                return targetIndices.get(Math.max(0, Math.min(tPos, targetIndices.size() - 1)));
            }
        }
        return targetIndices.get(0);
    }

    private void endDockMove() {
        stopDockWiggle();
        int idx = moveDockIdx;
        moveDockIdx = -1;
        if (idx >= 0 && idx < dockEntries.size() && idx < dockTiles.size()) {
            updateDockTooltip(dockTiles.get(idx), dockEntries.get(idx).label);
            focusDock(idx);
        }
    }

    private void startDockWiggle(View v) {
        stopDockWiggle();
        moveWiggle = ObjectAnimator.ofFloat(v, View.ROTATION, -2f, 2f);
        moveWiggle.setDuration(120);
        moveWiggle.setRepeatCount(ValueAnimator.INFINITE);
        moveWiggle.setRepeatMode(ValueAnimator.REVERSE);
        moveWiggle.start();
    }

    private void stopDockWiggle() {
        if (moveWiggle != null) {
            moveWiggle.cancel();
            Object t = moveWiggle.getTarget();
            if (t instanceof View) ((View) t).setRotation(0f);
            moveWiggle = null;
        }
    }

    void focusDockPreserveState(int idx) {
        if (dockTiles.isEmpty()) return;
        int clamped = Math.max(0, Math.min(idx, dockTiles.size() - 1));
        focusedDockIdx = clamped;
        View tile = dockTiles.get(clamped);
        if (tile.isFocused()) {
            return;
        }
        tile.requestFocus();
    }

    void focusDock(int idx) {
        if (dockTiles.isEmpty()) return;
        int clamped = Math.max(0, Math.min(idx, dockTiles.size() - 1));
        focusedDockIdx = clamped;
        View tile = dockTiles.get(clamped);
        boolean alreadyFocused = tile.isFocused();
        tile.requestFocus();
        // Coming back to Home with focus still on the same dock tile fires no focus change,
        // so the popup/shelf has to be told directly.
        if (alreadyFocused && moveDockIdx < 0 && clamped < dockEntries.size()) {
            host.prefs.edit().putInt("last_dock_idx", clamped).apply();
            MainActivity.AppEntry entry = dockEntries.get(clamped);
            updateDockTooltip(tile, entry.label);
            String pkg = entry.pkg;
            boolean isGear = GEAR_KEY.equals(entry.key);
            boolean isMore = MORE_KEY.equals(entry.key);
            WatchPopup popup = isGear || isMore ? null : watchPopupFor(pkg);
            if (popup != null) popup.onTileFocus(tile, pkg, true);
            onDockTileFocusForShelf(tile, entry, isGear, isMore, popup, true);
        }
    }

    void invalidateAppLogoCache(MainActivity.AppEntry a) {
        if (a == null) {
            logoCache.clear();
            return;
        }
        if (a.key != null) logoCache.remove(a.key);
        if (a.pkg != null) logoCache.remove(a.pkg);
    }

    Bitmap getSquareAppIcon(MainActivity.AppEntry a) {
        if (a == null) return null;
        String cacheKey = a.key != null ? a.key : a.pkg;
        if (cacheKey != null && logoCache.containsKey(cacheKey)) {
            return logoCache.get(cacheKey);
        }
        if (CustomMedia.hasCustomAppIcon(host, a.key, a.pkg)) {
            Bitmap custom = CustomMedia.getCustomAppIcon(host, a.key, a.pkg);
            if (custom != null && !custom.isRecycled()) {
                Bitmap scaled = ((custom.getPixel(0, 0) >>> 24) == 255)
                        ? Bitmap.createScaledBitmap(custom, 192, 192, true)
                        : CustomMedia.prepareFullBleedAppIcon(custom, 192, 192);
                if (cacheKey != null && scaled != null) {
                    logoCache.put(cacheKey, scaled);
                }
                return scaled;
            }
        }
        Bitmap bmp = getSquareAppLogo(a.pkg);
        if (bmp == null) {
            bmp = buildFullSquareIcon(a);
        }
        if (cacheKey != null) {
            logoCache.put(cacheKey, bmp);
        }
        return bmp;
    }

    private Bitmap buildFullSquareIcon(MainActivity.AppEntry a) {
        int s = 192;
        Bitmap out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);

        if (MainActivity.INPUTS_KEY.equals(a.key)) {
            p.setShader(new LinearGradient(0, 0, 0, s, 0xFF6E6E73, 0xFF2C2C2E, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, s, s, p);
            Bitmap g = Glyphs.get("input", Math.round(s * 0.52f), Color.WHITE);
            c.drawBitmap(g, (s - g.getWidth()) / 2f, (s - g.getHeight()) / 2f, null);
            return out;
        }
        if (MainActivity.PRESENT_KEY.equals(a.key)) {
            p.setShader(new LinearGradient(0, 0, 0, s, 0xFF5682FF, 0xFF2B50CC, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, s, s, p);
            Bitmap g = Glyphs.get("present", Math.round(s * 0.52f), Color.WHITE);
            c.drawBitmap(g, (s - g.getWidth()) / 2f, (s - g.getHeight()) / 2f, null);
            return out;
        }
        boolean isPlayStore = "com.android.vending".equals(a.pkg);
        if (isPlayStore) {
            c.drawColor(0xFFFFFFFF);
        } else {
            int baseCol = a.color != 0 ? a.color : 0xFF24262E;
            float[] hsv = new float[3];
            Color.colorToHSV(baseCol, hsv);
            int topCol = Color.HSVToColor(new float[]{hsv[0], Math.min(1f, hsv[1] * 0.9f), Math.max(0.28f, Math.min(0.85f, hsv[2] * 1.35f))});
            int botCol = Color.HSVToColor(new float[]{hsv[0], Math.min(1f, hsv[1]), Math.max(0.14f, Math.min(0.55f, hsv[2] * 0.85f))});
            p.setShader(new LinearGradient(0, 0, 0, s, topCol, botCol, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, s, s, p);
            p.setShader(null);
        }

        if (android.os.Build.VERSION.SDK_INT >= 26 && a.icon instanceof android.graphics.drawable.AdaptiveIconDrawable) {
            android.graphics.drawable.AdaptiveIconDrawable aid = (android.graphics.drawable.AdaptiveIconDrawable) a.icon;
            Drawable bgD = aid.getBackground();
            Drawable fgD = aid.getForeground();
            // Expand adaptive 108dp layers by 24% around the 72dp safe zone so they bleed edge-to-edge in a square
            int inset = -Math.round(s * 0.24f);
            if (bgD != null && !isPlayStore) {
                Rect old = bgD.copyBounds();
                bgD.setBounds(inset, inset, s - inset, s - inset);
                bgD.draw(c);
                bgD.setBounds(old);
            }
            if (fgD != null) {
                Rect old = fgD.copyBounds();
                fgD.setBounds(inset, inset, s - inset, s - inset);
                fgD.draw(c);
                fgD.setBounds(old);
            }
            return out;
        }

        if (a.icon != null) {
            int rawW = Math.max(128, a.icon.getIntrinsicWidth());
            int rawH = Math.max(128, a.icon.getIntrinsicHeight());
            // Avoid wide 16:9 banner icons being squished; if it's a wide banner, center-crop or extract icon
            if (rawW > rawH * 1.35f) {
                Bitmap tmp = Bitmap.createBitmap(rawW, rawH, Bitmap.Config.ARGB_8888);
                Canvas tc = new Canvas(tmp);
                Rect old = a.icon.copyBounds();
                a.icon.setBounds(0, 0, rawW, rawH);
                a.icon.draw(tc);
                a.icon.setBounds(old);
                int cropSz = rawH;
                int sx = (rawW - cropSz) / 2;
                int zoom = 10;
                c.drawBitmap(tmp, new Rect(sx, 0, sx + cropSz, cropSz), new Rect(-zoom, -zoom, s + zoom, s + zoom), p);
                tmp.recycle();
                return out;
            }
            Bitmap tmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
            Canvas tc = new Canvas(tmp);
            Rect old = a.icon.copyBounds();
            a.icon.setBounds(0, 0, s, s);
            a.icon.draw(tc);
            a.icon.setBounds(old);

            // Trim transparent padding around legacy icons so they fill the square nicely
            int[] px = new int[s * s];
            tmp.getPixels(px, 0, s, 0, 0, s, s);
            int minX = s, minY = s, maxX = 0, maxY = 0;
            for (int y = 0; y < s; y++) {
                for (int x = 0; x < s; x++) {
                    if (Color.alpha(px[y * s + x]) > 32) {
                        if (x < minX) minX = x;
                        if (x > maxX) maxX = x;
                        if (y < minY) minY = y;
                        if (y > maxY) maxY = y;
                    }
                }
            }
            if (maxX > minX && maxY > minY) {
                int bw = maxX - minX + 1;
                int bh = maxY - minY + 1;
                boolean nearlySquare = Math.abs(bw - bh) <= Math.max(bw, bh) * 0.18f;
                // Sample an inner inset (14% in from trimmed bounds) so rounded-square legacy icons (like Kodi, Stremio, Projectivy)
                // are detected as full-bleed icons and zoomed past their rounded corners!
                int insetX = Math.max(6, Math.round(bw * 0.14f));
                int insetY = Math.max(6, Math.round(bh * 0.14f));
                int cx0 = minX + insetX, cy0 = minY + insetY, cx1 = maxX - insetX, cy1 = maxY - insetY;
                boolean filledBody = nearlySquare && cx1 > cx0 && cy1 > cy0
                        && Color.alpha(px[cy0 * s + cx0]) > 200
                        && Color.alpha(px[cy0 * s + cx1]) > 200
                        && Color.alpha(px[cy1 * s + cx0]) > 200
                        && Color.alpha(px[cy1 * s + cx1]) > 200;
                Rect src = new Rect(minX, minY, maxX + 1, maxY + 1);
                if (filledBody) {
                    // Paint background with the icon's own top/bottom edge colors and zoom out any rounded corner border
                    int topEdge = px[(minY + insetY) * s + (minX + bw / 2)];
                    int botEdge = px[(maxY - insetY) * s + (minX + bw / 2)];
                    if (Color.alpha(topEdge) > 180 && Color.alpha(botEdge) > 180) {
                        p.setShader(new LinearGradient(0, 0, 0, s, topEdge | 0xFF000000, botEdge | 0xFF000000, Shader.TileMode.CLAMP));
                        c.drawRect(0, 0, s, s, p);
                        p.setShader(null);
                    }
                    int zoom = Math.round(s * 0.06f); // +15px zoom on 256x256 to eliminate rounded corner gaps
                    c.drawBitmap(tmp, src, new Rect(-zoom, -zoom, s + zoom, s + zoom), p);
                } else {
                    int pad = Math.round(s * 0.10f);
                    c.drawBitmap(tmp, src, new Rect(pad, pad, s - pad, s - pad), p);
                }
            } else {
                c.drawBitmap(tmp, 0, 0, p);
            }
            tmp.recycle();
        }
        return out;
    }

    Bitmap getSquareAppLogo(String pkg) {
        if (pkg == null || pkg.isEmpty()) return null;
        if (logoCache.containsKey(pkg)) return logoCache.get(pkg);
        String assetName = mapPkgToLogoAsset(pkg);
        Bitmap bmp = null;
        if (assetName != null) {
            Bitmap raw = Scenes.loadAssetBitmap(host, "app-logos/" + assetName, 192, 192);
            if (raw != null) {
                int s = 192;
                Bitmap out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
                Canvas cv = new Canvas(out);
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
                if ("com.google.android.youtube.tv.png".equals(assetName)) {
                    // Official YouTube squircle look: crisp white tile with centered red YouTube badge
                    cv.drawColor(0xFFFFFFFF);
                    int padX = Math.round(s * 0.16f);
                    int badgeW = s - padX * 2;
                    int badgeH = Math.round(badgeW * ((float) raw.getHeight() / Math.max(1, raw.getWidth())));
                    int topY = (s - badgeH) / 2;
                    cv.drawBitmap(raw, null, new Rect(padX, topY, padX + badgeW, topY + badgeH), p);
                } else {
                    int zoom = 5;
                    cv.drawBitmap(raw, null, new Rect(-zoom, -zoom, s + zoom, s + zoom), p);
                }
                if (raw != out) raw.recycle();
                bmp = out;
            }
        }
        logoCache.put(pkg, bmp);
        return bmp;
    }

    Bitmap getSpecialDockIconBitmap(String assetPath) {
        if (assetPath == null || assetPath.isEmpty()) return null;
        if (logoCache.containsKey(assetPath)) return logoCache.get(assetPath);
        Bitmap raw = Scenes.loadAssetBitmap(host, assetPath, 192, 192);
        if (raw != null) {
            logoCache.put(assetPath, raw);
        }
        return raw;
    }

    private static String mapPkgToLogoAsset(String pkg) {
        switch (pkg) {
            case "com.google.android.youtube.tv":
            case "com.google.android.youtube.tvkids":
            case "org.smarttube.stable":
            case "com.liskovsoft.smarttubetv.beta":
                return "com.google.android.youtube.tv.png";
            case "com.netflix.ninja":
                return "com.netflix.ninja.png";
            case "com.disney.disneyplus":
            case "in.startv.hotstar":
                return "com.disney.disneyplus.png";
            case "com.amazon.amazonvideo.livingroom":
            case "com.amazon.avod.thirdpartyclient":
                return "com.amazon.amazonvideo.livingroom.png";
            case "com.apple.atve.androidtv.appletv":
                return "com.apple.atve.androidtv.appletv.png";
            case "com.spotify.tv.android":
            case "com.spotify.music":
                return "com.spotify.tv.android.png";
            case "tv.twitch.android.app":
                return "tv.twitch.android.app.png";
            case "com.wbd.stream":
            case "com.hbo.hbonow":
                return "com.wbd.stream.png";
            case "com.cbs.ca":
            case "com.cbs.ott":
                return "com.cbs.ca.png";
            case "au.net.abc.iview":
                return "au.net.abc.iview.png";
            case "com.sbs.ondemand.tv":
                return "com.sbs.ondemand.tv.png";
            case "au.com.ninenow.ctv":
                return "au.com.ninenow.ctv.png";
            case "com.swm.live":
                return "com.swm.live.png";
            case "au.com.tenplay":
                return "au.com.tenplay.png";
            case "au.com.stan.and":
                return "au.com.stan.and.png";
            case "au.com.kayosports.tv":
                return "au.com.kayosports.tv.png";
            case "au.com.streamotion.ares.tv":
                return "au.com.streamotion.ares.tv.png";
            case "au.com.foxtel.atv":
                return "au.com.foxtel.atv.png";
            default:
                return null;
        }
    }

    // ---------------------------------------------------------------- Gear Popup & Sleep Sheet

    void showGearSheet(View returnTo) {
        closeSheet();
        sheetReturnFocus = returnTo;
        sheetLayer = new FrameLayout(host);
        sheetLayer.setClickable(true);
        sheetLayer.setClipChildren(false);
        sheetLayer.setClipToPadding(false);
        if (shelfBox != null && shelfBox.getVisibility() == View.VISIBLE) {
            shelfBox.animate().alpha(0f).setDuration(150).start();
        }
        if (dashboardBox != null && dashboardBox.getVisibility() == View.VISIBLE) {
            dashboardBox.animate().alpha(0f).setDuration(150).start();
        }

        LinearLayout card = new LinearLayout(host);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(true);
        card.setClipToPadding(true);
        int pad = dp(8);
        card.setPadding(pad, pad, pad, pad);
        MainActivity.LiquidGlass glass = new MainActivity.LiquidGlass(
                dp(18), 0xBD1C181E, host.glassSource, host.screenW, host.screenH, host.unit);
        glass.lens = dp(7);
        card.setBackground(glass);

        List<View> rows = new ArrayList<>();
        View btnHomeSettings = makeGearOptionRow(
                "sliders",
                I18n.resourceString(host, R.string.text_home_settings_2f49b8),
                I18n.resourceString(host, R.string.text_language_weather_scenes_apps_and_people),
                () -> {
                    closeSheetImmediate();
                    host.returningFromSettings = true;
                    host.startActivity(new Intent(host, SettingsActivity.class));
                });
        card.addView(btnHomeSettings);
        rows.add(btnHomeSettings);

        View btnTvSettings = makeGearOptionRow(
                "gear",
                I18n.resourceString(host, R.string.text_tv_settings_95b137),
                I18n.resourceString(host, R.string.text_wi_fi_picture_sound_and_the_rest_of_the),
                () -> {
                    closeSheetImmediate();
                    host.startSafe(new Intent(Settings.ACTION_SETTINGS));
                });
        LinearLayout.LayoutParams tvlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tvlp.topMargin = dp(2);
        card.addView(btnTvSettings, tvlp);
        rows.add(btnTvSettings);

        if (CustomMedia.isRedditWallpaperActiveOnCurrentLook(host)) {
            View btnNextWall = makeGearOptionRow(
                    "refresh",
                    I18n.resourceString(host, R.string.text_next_wallpaper_b7a1c2),
                    I18n.resourceString(host, R.string.text_skip_to_the_next_reddit_wallpaper),
                    () -> {
                        closeSheet();
                        host.toast(I18n.resourceString(host, R.string.text_loading_next_reddit_wallpaper));
                        CustomMedia.skipToNextRedditWallpaperOnCurrentLook(host, () -> {
                            if (Scenes.isScenesLook(host)) {
                                sceneView.syncSettings();
                            } else {
                                host.setWallpaper(host.wallStyle);
                            }
                        });
                    });
            LinearLayout.LayoutParams nwlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nwlp.topMargin = dp(2);
            card.addView(btnNextWall, nwlp);
            rows.add(btnNextWall);
        }

        for (View r : rows) r.setId(View.generateViewId());
        for (int i = 0; i < rows.size(); i++) {
            View r = rows.get(i);
            View up = rows.get((i - 1 + rows.size()) % rows.size());
            View dn = rows.get((i + 1) % rows.size());
            r.setNextFocusUpId(up.getId());
            r.setNextFocusDownId(dn.getId());
            r.setNextFocusLeftId(r.getId());
            r.setNextFocusRightId(r.getId());
        }

        int popW = dp(330);
        card.measure(View.MeasureSpec.makeMeasureSpec(popW, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED);
        int popH = card.getMeasuredHeight();

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(popW, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (returnTo != null) {
            int[] loc = new int[2];
            returnTo.getLocationInWindow(loc);
            int left = loc[0] + returnTo.getWidth() / 2 - popW / 2;
            left = Math.max(dp(40), Math.min(host.screenW - popW - dp(40), left));
            int top = loc[1] - popH - dp(18);
            if (top < dp(30)) {
                top = Math.min(host.screenH - popH - dp(30), loc[1] + returnTo.getHeight() + dp(14));
            }
            top = Math.max(dp(30), top);
            clp.leftMargin = left;
            clp.topMargin = top;
        } else {
            clp.gravity = Gravity.CENTER;
        }
        sheetLayer.addView(card, clp);
        host.root.addView(sheetLayer, host.match());
        sheetLayer.setAlpha(0f);
        card.setScaleX(0.94f);
        card.setScaleY(0.94f);
        sheetLayer.animate().alpha(1f).setDuration(180).start();
        card.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(MainActivity.LIFT).start();
        btnHomeSettings.requestFocus();
    }

    private View makeGearOptionRow(String glyphName, String title, String sub, Runnable onClick) {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(7), dp(7), dp(14), dp(7));
        row.setFocusable(true);
        row.setClickable(true);

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(Color.TRANSPARENT);
        row.setBackground(bg);

        FrameLayout iconBox = new FrameLayout(host);
        int iconBoxSz = dp(28);
        final float iconRad = iconBoxSz * 0.26f;
        GradientDrawable ibg = new GradientDrawable();
        ibg.setCornerRadius(iconRad);
        ibg.setColor(0x1FFFFFFF);
        iconBox.setBackground(ibg);
        ImageView iconIv = new ImageView(host);
        iconIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iconIv.setImageBitmap(Glyphs.get(glyphName, dp(16), 0xEBF4F4F6));
        iconBox.addView(iconIv, new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
        LinearLayout.LayoutParams iblp = new LinearLayout.LayoutParams(iconBoxSz, iconBoxSz);
        iblp.rightMargin = dp(10);
        row.addView(iconBox, iblp);

        LinearLayout texts = new LinearLayout(host);
        texts.setOrientation(LinearLayout.VERTICAL);

        TextView t = new TextView(host);
        Ui.textSize(t, 13.5f);
        t.setTypeface(Ui.font(host, "semibold"));
        t.setTextColor(0xEBF4F4F6);
        t.setText(title);
        texts.addView(t);

        TextView s = new TextView(host);
        Ui.textSize(s, 9.5f);
        s.setTypeface(Ui.font(host, "regular"));
        s.setTextColor(0x9EF4F4F6);
        s.setText(sub);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(1);
        texts.addView(s, slp);

        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        row.setOnFocusChangeListener((v, has) -> {
            bg.setColor(has ? Color.WHITE : Color.TRANSPARENT);
            ibg.setColor(has ? 0x12000000 : 0x1FFFFFFF);
            iconIv.setImageBitmap(Glyphs.get(glyphName, dp(16), has ? 0xFF111114 : 0xEBF4F4F6));
            t.setTextColor(has ? 0xFF111114 : 0xEBF4F4F6);
            s.setTextColor(has ? 0x99000000 : 0x9EF4F4F6);
        });
        row.setOnClickListener(v -> onClick.run());
        return row;
    }

    void showSleepSheet() {
        closeSheet();
        sheetReturnFocus = moonBtn;
        sheetLayer = new FrameLayout(host);
        sheetLayer.setClickable(true);
        host.addBlurredBackdrop(sheetLayer, 0x88000000);

        LinearLayout card = new LinearLayout(host);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        card.setPadding(pad, pad, pad, pad);
        MainActivity.LiquidGlass glass = new MainActivity.LiquidGlass(
                dp(22), 0xB8181820, host.glassSource, host.screenW, host.screenH, host.unit);
        glass.lens = dp(8);
        card.setBackground(glass);
        card.setElevation(dp(24));

        TextView hTitle = new TextView(host);
        Ui.textSize(hTitle, 17f);
        hTitle.setTypeface(Ui.font(host, "semibold"));
        hTitle.setTextColor(0xFFF4F4F6);
        hTitle.setText(I18n.resourceString(host, R.string.text_sleep_timer_e034d8));
        card.addView(hTitle);

        TextView hSub = new TextView(host);
        Ui.textSize(hSub, 11f);
        hSub.setTypeface(Ui.font(host, "regular"));
        hSub.setTextColor(0xB3F4F4F6);
        int curLeft = SleepReceiver.timerLeft(host);
        hSub.setText(curLeft > 0
                ? I18n.resourceString(host, R.string.message_sleep_off_in_minutes, curLeft)
                : I18n.resourceString(host, R.string.text_turn_the_tv_off_after));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(2);
        slp.bottomMargin = dp(12);
        card.addView(hSub, slp);

        LinearLayout pillsRow = new LinearLayout(host);
        pillsRow.setOrientation(LinearLayout.HORIZONTAL);
        int[] mins = {0, 15, 30, 45, 60, 90, 120};
        View firstFocus = null;
        for (int i = 0; i < mins.length; i++) {
            final int m = mins[i];
            TextView pill = new TextView(host);
            Ui.textSize(pill, 11.5f);
            pill.setTypeface(Ui.font(host, "semibold"));
            pill.setGravity(Gravity.CENTER);
            pill.setPadding(dp(12), dp(9), dp(12), dp(9));
            pill.setFocusable(true);
            pill.setClickable(true);
            pill.setText(m == 0
                    ? I18n.resourceString(host, R.string.status_off)
                    : m + I18n.resourceString(host, R.string.text_min_0240eb));
            GradientDrawable pbg = new GradientDrawable();
            pbg.setCornerRadius(dp(11));
            pbg.setColor(0x18FFFFFF);
            pill.setBackground(pbg);
            pill.setTextColor(0xFFF4F4F6);
            pill.setOnFocusChangeListener((v, has) -> {
                pbg.setColor(has ? 0xF2FFFFFF : 0x18FFFFFF);
                pill.setTextColor(has ? 0xFF111114 : 0xFFF4F4F6);
                v.animate().scaleX(has ? 1.06f : 1f).scaleY(has ? 1.06f : 1f)
                        .setDuration(150).setInterpolator(MainActivity.LIFT).start();
            });
            pill.setOnClickListener(v -> {
                SleepReceiver.setTimer(host, m);
                refreshMoonBtn();
                closeSheet();
            });
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) plp.leftMargin = dp(6);
            pillsRow.addView(pill, plp);
            if ((curLeft == 0 && m == 0) || (curLeft > 0 && m >= curLeft && firstFocus == null)) {
                firstFocus = pill;
            }
        }
        card.addView(pillsRow);

        // Quick shortcuts row below Sleep Timer pills: Control Center, Search, Weather
        LinearLayout quickRow = new LinearLayout(host);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams qrlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qrlp.topMargin = dp(12);
        card.addView(quickRow, qrlp);

        View ccShortcut = makeQuickChip(I18n.resourceString(host, R.string.text_control_center), () -> {
            closeSheet();
            host.showControlCenter();
        });
        View searchShortcut = makeQuickChip(I18n.resourceString(host, R.string.text_search_946f53), () -> {
            closeSheet();
            host.showSearch(null);
        });
        View weatherShortcut = makeQuickChip(I18n.resourceString(host, R.string.text_weather_forecast_1f637b), () -> {
            closeSheet();
            host.showWeather();
        });
        quickRow.addView(ccShortcut, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams s2lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        s2lp.leftMargin = dp(8);
        quickRow.addView(searchShortcut, s2lp);
        LinearLayout.LayoutParams s3lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        s3lp.leftMargin = dp(8);
        quickRow.addView(weatherShortcut, s3lp);

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        sheetLayer.addView(card, clp);
        host.root.addView(sheetLayer, host.match());
        sheetLayer.setAlpha(0f);
        card.setScaleX(0.94f);
        card.setScaleY(0.94f);
        sheetLayer.animate().alpha(1f).setDuration(180).start();
        card.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(MainActivity.LIFT).start();
        if (firstFocus != null) firstFocus.requestFocus();
        else if (pillsRow.getChildCount() > 0) pillsRow.getChildAt(0).requestFocus();
    }

    private View makeQuickChip(String label, Runnable onClick) {
        TextView chip = new TextView(host);
        Ui.textSize(chip, 11f);
        chip.setTypeface(Ui.font(host, "medium"));
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(dp(10), dp(8), dp(10), dp(8));
        chip.setFocusable(true);
        chip.setClickable(true);
        chip.setText(label);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(0x14FFFFFF);
        chip.setBackground(bg);
        chip.setTextColor(0xD9F4F4F6);
        chip.setOnFocusChangeListener((v, has) -> {
            bg.setColor(has ? 0xF2FFFFFF : 0x14FFFFFF);
            chip.setTextColor(has ? 0xFF111114 : 0xD9F4F4F6);
            v.animate().scaleX(has ? 1.04f : 1f).scaleY(has ? 1.04f : 1f).setDuration(150).start();
        });
        chip.setOnClickListener(v -> onClick.run());
        return chip;
    }

    boolean isSheetOpen() {
        return sheetLayer != null;
    }

    void closeSheetImmediate() {
        if (sheetLayer == null) return;
        FrameLayout l = sheetLayer;
        sheetLayer = null;
        sheetReturnFocus = null;
        if (shelfBox != null && shelfBox.getVisibility() == View.VISIBLE) {
            shelfBox.animate().cancel();
            shelfBox.setAlpha(1f);
        }
        if (dashboardBox != null && dashboardBox.getVisibility() == View.VISIBLE) {
            dashboardBox.animate().cancel();
            dashboardBox.setAlpha(1f);
        }
        l.animate().cancel();
        host.root.removeView(l);
    }

    void closeSheet() {
        if (sheetLayer == null) return;
        FrameLayout l = sheetLayer;
        sheetLayer = null;
        if (shelfBox != null && shelfBox.getVisibility() == View.VISIBLE) {
            shelfBox.animate().alpha(1f).setDuration(150).start();
        }
        if (dashboardBox != null && dashboardBox.getVisibility() == View.VISIBLE) {
            dashboardBox.animate().alpha(1f).setDuration(150).start();
        }
        l.animate().alpha(0f).setDuration(150).withEndAction(() -> host.root.removeView(l)).start();
        if (sheetReturnFocus != null && sheetReturnFocus.isAttachedToWindow()) {
            sheetReturnFocus.requestFocus();
        } else if (Scenes.isScenesLook(host)) {
            focusDock(focusedDockIdx);
        } else {
            host.goTop();
        }
        sheetReturnFocus = null;
    }

    // ---------------------------------------------------------------- D-pad Key Handling in Scenes Mode

    boolean dispatchKey(KeyEvent ev) {
        int k = ev.getKeyCode();
        boolean down = ev.getAction() == KeyEvent.ACTION_DOWN;

        if (sheetLayer != null) {
            if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) {
                if (!down) closeSheet();
                return true;
            }
            if (k == KeyEvent.KEYCODE_MENU && !down) {
                View sf = host.getCurrentFocus();
                if (sf != null && sf.isLongClickable()) {
                    sf.performLongClick();
                    return true;
                }
            }
            return false;
        }

        if (moveDockIdx >= 0) {
            switch (k) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (down) moveDockBy(-1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (down) moveDockBy(1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    if (down) moveDockVertical(-1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (down) moveDockVertical(1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_BACK:
                case KeyEvent.KEYCODE_ESCAPE:
                    if (down) endDockMove();
                    return true;
                default:
                    return true;
            }
        }

        View f = host.getCurrentFocus();

        if (k == KeyEvent.KEYCODE_MENU && !down) {
            int dIdx = dockTiles.indexOf(f);
            if (dIdx >= 0 && dIdx < dockEntries.size()) {
                MainActivity.AppEntry a = dockEntries.get(dIdx);
                if (!GEAR_KEY.equals(a.key) && !MORE_KEY.equals(a.key)) {
                    showDockAppMenu(dIdx, a, f);
                    return true;
                }
            }
            host.showControlCenter();
            return true;
        }

        if (k == KeyEvent.KEYCODE_BACK) {
            if (down) {
                backDownInHome = true;
            } else if (backDownInHome) {
                backDownInHome = false;
                if (moreExpanded) {
                    toggleMoreApps();
                } else if (!isAnyDockTileFocused()) {
                    focusDock(focusedDockIdx);
                }
            }
            return true;
        }

        // Top Bar navigation
        boolean bibleVisible = bibleCard != null && bibleCard.getVisibility() == View.VISIBLE;
        boolean whoVisible = whoBar != null && whoBar.getVisibility() == View.VISIBLE;
        boolean wxVisible = weatherBtn != null && weatherBtn.getVisibility() == View.VISIBLE;
        boolean searchVisible = searchBtn != null && searchBtn.getVisibility() == View.VISIBLE;
        if (f == bibleCard || f == whoBar || f == weatherBtn || f == searchBtn || f == moonBtn) {
            if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down) {
                    if (f == bibleCard) {
                        if (whoVisible) whoBar.requestFocus();
                        else if (wxVisible) weatherBtn.requestFocus();
                        else if (searchVisible) searchBtn.requestFocus();
                        else moonBtn.requestFocus();
                    } else if (f == whoBar) {
                        if (wxVisible) weatherBtn.requestFocus();
                        else if (searchVisible) searchBtn.requestFocus();
                        else moonBtn.requestFocus();
                    } else if (f == weatherBtn) {
                        if (searchVisible) searchBtn.requestFocus();
                        else moonBtn.requestFocus();
                    } else if (f == searchBtn) {
                        moonBtn.requestFocus();
                    }
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down) {
                    if (f == moonBtn) {
                        if (searchVisible) searchBtn.requestFocus();
                        else if (wxVisible) weatherBtn.requestFocus();
                        else if (whoVisible) whoBar.requestFocus();
                        else if (bibleVisible) bibleCard.requestFocus();
                    } else if (f == searchBtn) {
                        if (wxVisible) weatherBtn.requestFocus();
                        else if (whoVisible) whoBar.requestFocus();
                        else if (bibleVisible) bibleCard.requestFocus();
                    } else if (f == weatherBtn) {
                        if (whoVisible) whoBar.requestFocus();
                        else if (bibleVisible) bibleCard.requestFocus();
                    } else if (f == whoBar && bibleVisible) {
                        bibleCard.requestFocus();
                    }
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) {
                    if (isDashboardShowing() && !dashboardCards.isEmpty()) {
                        focusRememberedDashboardCard();
                    } else if (shelfBox.getVisibility() == View.VISIBLE && !shelfCards.isEmpty()) {
                        cwSourceDockIdx = -1;
                        cwSourceDockRow = -1;
                        shelfCards.get(shelfCards.size() - 1).requestFocus();
                    } else {
                        focusDock(focusedDockIdx);
                    }
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_UP) return true;
        }

        // Home Dashboard navigation
        int dbIdx = dashboardCards.indexOf(f);
        if (dbIdx >= 0) {
            if (HomeDashboard.isMovingWidget()) {
                if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (down) HomeDashboard.moveActiveWidget(host, -1);
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (down) HomeDashboard.moveActiveWidget(host, 1);
                    return true;
                }
                if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (down) HomeDashboard.endMovingWidget(host);
                    return true;
                }
            }
            if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down && dbIdx > 0) dashboardCards.get(dbIdx - 1).requestFocus();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down && dbIdx + 1 < dashboardCards.size()) dashboardCards.get(dbIdx + 1).requestFocus();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_UP) {
                if (down) {
                    if (dbIdx == 0 && bibleVisible) bibleCard.requestFocus();
                    else moonBtn.requestFocus();
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) focusDock(focusedDockIdx);
                return true;
            }
        }

        // WatchPopup top-row UP: if entered from a lower dock row (Row 2 / Row 3), climb to the dock row above!
        if (k == KeyEvent.KEYCODE_DPAD_UP && cwSourceDockRow > 0) {
            for (WatchPopup p : watchPopups) {
                if (p.isTopRowFocus(f)) {
                    if (down) {
                        int aboveIdx = findNearestDockTileInRow(cwSourceDockRow - 1, cwSourceDockIdx);
                        cwSourceDockRow = -1;
                        cwSourceDockIdx = -1;
                        if (aboveIdx >= 0) {
                            focusDock(aboveIdx);
                        } else {
                            moonBtn.requestFocus();
                        }
                    }
                    return true;
                }
            }
        }

        // Keep Watching Shelf navigation
        int sIdx = shelfCards.indexOf(f);
        if (sIdx >= 0) {
            if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down && sIdx > 0) shelfCards.get(sIdx - 1).requestFocus();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down && sIdx + 1 < shelfCards.size()) shelfCards.get(sIdx + 1).requestFocus();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_UP) {
                if (down) {
                    if (cwSourceDockRow > 0) {
                        int aboveIdx = findNearestDockTileInRow(cwSourceDockRow - 1, cwSourceDockIdx);
                        cwSourceDockRow = -1;
                        cwSourceDockIdx = -1;
                        if (aboveIdx >= 0) {
                            focusDock(aboveIdx);
                        } else {
                            moonBtn.requestFocus();
                        }
                    } else {
                        cwSourceDockRow = -1;
                        cwSourceDockIdx = -1;
                        moonBtn.requestFocus();
                    }
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) {
                    int retIdx = (cwSourceDockIdx >= 0 && cwSourceDockIdx < dockTiles.size())
                            ? cwSourceDockIdx : focusedDockIdx;
                    cwSourceDockRow = -1;
                    cwSourceDockIdx = -1;
                    focusDock(retIdx);
                }
                return true;
            }
        }

        // Bottom Dock navigation
        int dIdx = dockTiles.indexOf(f);
        if (dIdx >= 0) {
            int n = dockTiles.size();
            int curRow = dIdx < dockTileRowOf.size() ? dockTileRowOf.get(dIdx) : 0;
            if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down && n > 1) focusDock((dIdx - 1 + n) % n);
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down && n > 1) focusDock((dIdx + 1) % n);
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_UP) {
                if (down) {
                    flushPendingDockFocusSync();
                    if (focusWatchPopupRow(f)) {
                        // Moved into the continue-watching popup above the tile.
                        cwSourceDockIdx = dIdx;
                        cwSourceDockRow = curRow;
                    } else if (shelfBox.getVisibility() == View.VISIBLE && !shelfCards.isEmpty() && !shelfHiding) {
                        // Option B: 1st UP enters this app's Continue Watching; 2nd UP from CW climbs to row above (or Top Bar on Row 1).
                        cwSourceDockIdx = dIdx;
                        cwSourceDockRow = curRow;
                        shelfCards.get(0).requestFocus();
                    } else if (curRow > 0) {
                        int aboveIdx = findNearestDockTileInRow(curRow - 1, dIdx);
                        if (aboveIdx >= 0) focusDock(aboveIdx);
                    } else if (isDashboardShowing() && !dashboardCards.isEmpty()) {
                        focusRememberedDashboardCard();
                    } else {
                        moonBtn.requestFocus();
                    }
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down && curRow + 1 < dockRowTileIndices.size()) {
                    int downIdx = findNearestDockTileInRow(curRow + 1, dIdx);
                    if (downIdx >= 0) focusDock(downIdx);
                }
                return true;
            }
        }

        return false;
    }
}
