package com.techgenius.tvoslauncher;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Search, as on tvOS: the Home Screen blurred behind, a clickable native Android keyboard search bar
 * at the top, dynamic per-app tab rows (All, Movies & TV, YouTube/SmartTube, and any enabled app
 * exposing a search API), plus a built-in Search Sources filter to enable/disable searchable apps.
 */
final class SearchPanel {

    static final int REQ_VOICE = 7301, REQ_MIC = 7302;
    static final long DEBOUNCE_MS = 350;

    static final String TAB_ALL = "all";
    static final String TAB_TITLES = "titles";

    /** Allows SearchPanel to run inside MainActivity OR inside SearchOverlayActivity over any app. */
    interface Host {
        Handler handler();
        int screenW();
        int screenH();
        float unit();
        MainActivity.LiquidGlass.Backdrop glassSource();
        void addBackdrop(FrameLayout layer);
        Map<String, MainActivity.AppEntry> apps();
        List<Inputs.Input> inputs();
        List<Suggestions.Item> heroItems();
        void launchApp(View from, MainActivity.AppEntry e);
        void noteLaunched(String pkg);
        void onExternalLaunched();
        void closeSearch();
        void toast(String msg);
        void openControlCenter();
        void openWeather();
        void openProfilePicker();
        void openHomeSettings();
        void refreshHome();
    }

    static final class MainActivityHost implements Host {
        final MainActivity a;
        MainActivityHost(MainActivity a) { this.a = a; }
        @Override public Handler handler() { return a.handler; }
        @Override public int screenW() { return a.screenW; }
        @Override public int screenH() { return a.screenH; }
        @Override public float unit() { return a.unit; }
        @Override public MainActivity.LiquidGlass.Backdrop glassSource() { return a.glassSource; }
        @Override public void addBackdrop(FrameLayout layer) { a.addBlurredBackdrop(layer, 0x55000000); }
        @Override public Map<String, MainActivity.AppEntry> apps() { return a.all; }
        @Override public List<Inputs.Input> inputs() { return a.inputs; }
        @Override public List<Suggestions.Item> heroItems() { return a.heroItems; }
        @Override public void launchApp(View from, MainActivity.AppEntry e) { a.launchAnimated(from, e); }
        @Override public void noteLaunched(String pkg) { a.noteLaunched(pkg); }
        @Override public void onExternalLaunched() { }
        @Override public void closeSearch() { a.closeSearch(); }
        @Override public void toast(String msg) { a.toast(msg); }
        @Override public void openControlCenter() { a.showControlCenter(); }
        @Override public void openWeather() { a.showWeather(); }
        @Override public void openProfilePicker() { a.showProfilePicker(false); }
        @Override public void openHomeSettings() {
            a.returningFromSettings = true;
            a.startActivity(new Intent(a, SettingsActivity.class));
        }
        @Override public void refreshHome() { a.refreshAll(); }
    }

    final Activity a;
    final Host host;
    final FrameLayout layer;
    final LinearLayout queryPill;
    final GradientDrawable queryPillBg;
    final EditText queryEdit;
    final HorizontalScrollView tabScroll;
    final LinearLayout tabRow;
    final View tabDivider;
    final ScrollView results;
    final LinearLayout list;
    final StringBuilder query = new StringBuilder();
    final Search.Apps apps;
    final ExecutorService net = Executors.newFixedThreadPool(2), img = Executors.newSingleThreadExecutor();

    /** Recent searches' results, so deleting a letter shows the earlier results at once. */
    final Map<String, List<Search.Title>> cache = new LinkedHashMap<String, List<Search.Title>>(24, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, List<Search.Title>> e) {
            return size() > 20;
        }
    };
    final Map<String, List<Search.Title>> stremioCache = new LinkedHashMap<String, List<Search.Title>>(24, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, List<Search.Title>> e) {
            return size() > 20;
        }
    };
    final Map<String, List<Search.InAppResult>> inAppCache = new LinkedHashMap<String, List<Search.InAppResult>>(24, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, List<Search.InAppResult>> e) {
            return size() > 20;
        }
    };
    /** Decoded posters and logos, capped at 1/12 of the heap (the 1 GB TV gets ~16 MB). */
    final LruCache<String, Bitmap> bitmaps = new LruCache<String, Bitmap>((int) (Runtime.getRuntime().maxMemory() / 12)) {
        @Override protected int sizeOf(String k, Bitmap b) {
            return b.getByteCount();
        }
    };

    final Runnable fetch = this::fetchTitles;
    /** The TV has voice input (a prompt app); live dictates in place when it also has a speech service. */
    final boolean voice, live;
    List<Search.AppSearchEntry> searchableApps;
    TextView clearBtn;
    GradientDrawable clearBg;
    ImageView mic;
    GradientDrawable micBg;
    ImageView sourcesBtn;
    GradientDrawable sourcesBg;
    SpeechRecognizer recognizer;
    boolean listening, heard;
    boolean suppressTextWatch;
    int gen;
    String failed;
    String activeTab = TAB_ALL;
    FrameLayout sheet;
    View sheetReturn;
    LinearLayout titleRow, stremioRow;
    TextView titleStatus;
    boolean closed;

    SearchPanel(MainActivity a) {
        this(a, new MainActivityHost(a));
    }

    SearchPanel(Activity a, Host host) {
        this.a = a;
        this.host = host;
        apps = Search.apps(a, host.apps());
        searchableApps = Search.discoverSearchableApps(a);
        voice = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).resolveActivity(a.getPackageManager()) != null;
        live = SpeechRecognizer.isRecognitionAvailable(a);

        layer = new FrameLayout(a);
        layer.setClickable(true);
        layer.setFocusable(false);
        layer.setClipChildren(false);
        layer.setClipToPadding(false);
        host.addBackdrop(layer);
        layer.setOnClickListener(v -> {
            if (sheet != null) closeSheet();
            else host.closeSearch();
        });
        layer.setFocusable(false);

        int panelW = Math.min(dp(800), Math.max(dp(540), host.screenW() - dp(64)));
        int panelH = Math.min(dp(460), Math.max(dp(340), host.screenH() - dp(54)));
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(true);
        card.setFocusable(false);
        card.setClipChildren(true);
        card.setClipToPadding(true);
        boolean hasGlassBlur = host.glassSource() != null && host.glassSource().get() != null;
        MainActivity.LiquidGlass cardGlass = new MainActivity.LiquidGlass(
                dp(24), hasGlassBlur ? 0xB8181A22 : 0xE2161820, host.glassSource(), host.screenW(), host.screenH(), host.unit());
        cardGlass.lens = dp(10);
        cardGlass.rimStrength = 0.45f;
        card.setBackground(cardGlass);
        card.setOutlineProvider(roundedOutline(new float[]{dp(24)}));
        card.setClipToOutline(true);
        card.setElevation(dp(28));

        // Top Header Bar: [Search Icon] Search   [Clickable EditText Pill]   [Clear] [Mic] [Sources]
        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setClipChildren(false);
        head.setClipToPadding(false);
        head.setPadding(dp(22), dp(14), dp(20), dp(13));

        ImageView headerGlyph = new ImageView(a);
        headerGlyph.setScaleType(ImageView.ScaleType.FIT_CENTER);
        headerGlyph.setImageBitmap(Glyphs.get("search", dp(17), 0xFFF4F4F6));
        LinearLayout.LayoutParams hglp = new LinearLayout.LayoutParams(dp(17), dp(17));
        hglp.setMarginEnd(dp(9));
        head.addView(headerGlyph, hglp);

        TextView headerTitle = text(15.5f, Ui.font(a, "semibold"), 1f);
        headerTitle.setTextColor(0xFFF4F4F6);
        headerTitle.setText(I18n.resourceString(a, R.string.text_search_946f53));
        headerTitle.setShadowLayer(0, 0, 0, 0);
        LinearLayout.LayoutParams htlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        htlp.setMarginEnd(dp(14));
        head.addView(headerTitle, htlp);

        queryPill = new LinearLayout(a);
        queryPill.setId(View.generateViewId());
        queryPill.setOrientation(LinearLayout.HORIZONTAL);
        queryPill.setGravity(Gravity.CENTER_VERTICAL);
        queryPill.setClickable(true);
        queryPill.setFocusable(true);
        queryPill.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        queryPillBg = new GradientDrawable();
        queryPillBg.setCornerRadius(dp(14));
        queryPillBg.setColor(0x1CFFFFFF);
        queryPillBg.setStroke(Math.max(1, dp(1.2f)), 0x33FFFFFF);
        queryPill.setBackground(queryPillBg);
        queryPill.setPadding(dp(14), dp(6), dp(12), dp(6));
        queryPill.setOnClickListener(v -> openSoftKeyboard());

        queryEdit = new EditText(a) {
            @Override
            public boolean onKeyPreIme(int keyCode, KeyEvent event) {
                if ((keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE)
                        && event != null && event.getAction() == KeyEvent.ACTION_UP) {
                    hideSoftKeyboard();
                    queryPill.requestFocus();
                    return true;
                }
                return super.onKeyPreIme(keyCode, event);
            }
        };
        queryEdit.setId(View.generateViewId());
        queryPill.setOnFocusChangeListener((v, has) -> updateQueryPillStyle(has || queryEdit.isFocused()));
        Ui.textSize(queryEdit, 15.5f);
        queryEdit.setTypeface(Ui.font(a, "medium"));
        queryEdit.setTextColor(0xFFFFFFFF);
        queryEdit.setHintTextColor(0x7AFFFFFF);
        queryEdit.setHint(I18n.resourceString(a, R.string.search_hint_click_to_type));
        queryEdit.setBackground(null);
        queryEdit.setSingleLine(true);
        queryEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        queryEdit.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        queryEdit.setPadding(0, dp(2), 0, dp(2));
        // Keep EditText non-focusable & non-clickable until user clicks queryPill,
        // avoiding Android API 26+ FOCUSABLE_AUTO re-enabling focus via setClickable(true).
        queryEdit.setClickable(false);
        queryEdit.setFocusable(false);
        queryEdit.setFocusableInTouchMode(false);
        queryEdit.setOnFocusChangeListener((v, has) -> {
            updateQueryPillStyle(has || queryPill.isFocused());
            if (!has) {
                queryEdit.setClickable(false);
                queryEdit.setFocusable(false);
                queryEdit.setFocusableInTouchMode(false);
                queryPill.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            }
        });
        queryEdit.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_GO) {
                hideSoftKeyboard();
                View target = firstTabOrResult();
                if (target != null) target.requestFocus();
                else queryPill.requestFocus();
                return true;
            }
            return false;
        });
        queryEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                if (suppressTextWatch || closed) return;
                query.setLength(0);
                if (s != null) query.append(s.toString());
                changed();
            }
        });
        queryPill.addView(queryEdit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Clear button inside/next to pill
        clearBtn = text(14f, Ui.font(a, "semibold"), 1f);
        clearBtn.setId(View.generateViewId());
        clearBtn.setText("\u2715");
        clearBtn.setGravity(Gravity.CENTER);
        clearBtn.setShadowLayer(0, 0, 0, 0);
        clearBtn.setFocusable(true);
        clearBtn.setClickable(true);
        clearBg = new GradientDrawable();
        clearBg.setShape(GradientDrawable.OVAL);
        clearBg.setColor(0x1EFFFFFF);
        clearBtn.setBackground(clearBg);
        clearBtn.setOnFocusChangeListener((v, has) -> {
            clearBg.setColor(has ? 0xF2FFFFFF : 0x1EFFFFFF);
            clearBtn.setTextColor(has ? 0xFF111114 : 0xFFF4F4F6);
            v.animate().scaleX(has ? 1.1f : 1f).scaleY(has ? 1.1f : 1f).setDuration(140).start();
        });
        clearBtn.setOnClickListener(v -> {
            clear();
            queryPill.requestFocus();
        });
        clearBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams clpClear = new LinearLayout.LayoutParams(dp(26), dp(26));
        clpClear.setMarginStart(dp(8));
        head.addView(queryPill, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(clearBtn, clpClear);

        if (voice || live) {
            mic = new ImageView(a);
            mic.setId(View.generateViewId());
            mic.setScaleType(ImageView.ScaleType.FIT_CENTER);
            mic.setCropToPadding(false);
            int pad = dp(8);
            mic.setPadding(pad, pad, pad, pad);
            mic.setFocusable(true);
            mic.setClickable(true);
            micBg = new GradientDrawable();
            micBg.setShape(GradientDrawable.OVAL);
            mic.setBackground(micBg);
            mic.setOnFocusChangeListener((v, has) -> {
                paintMic();
                v.animate().scaleX(has ? 1.1f : 1f).scaleY(has ? 1.1f : 1f).setDuration(150).setInterpolator(MainActivity.LIFT).start();
            });
            mic.setOnClickListener(v -> {
                hideSoftKeyboard();
                listen();
            });
            paintMic();
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(dp(36), dp(36));
            mlp.gravity = Gravity.CENTER_VERTICAL;
            mlp.setMarginStart(dp(10));
            head.addView(mic, mlp);
        }

        // Searchable Apps filter button (lets users toggle MX Player, Play Store, Calendar, App Manager, etc.)
        sourcesBtn = new ImageView(a);
        sourcesBtn.setId(View.generateViewId());
        sourcesBtn.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int sPad = dp(8);
        sourcesBtn.setPadding(sPad, sPad, sPad, sPad);
        sourcesBtn.setFocusable(true);
        sourcesBtn.setClickable(true);
        sourcesBg = new GradientDrawable();
        sourcesBg.setShape(GradientDrawable.OVAL);
        sourcesBtn.setBackground(sourcesBg);
        sourcesBtn.setOnFocusChangeListener((v, has) -> {
            paintSourcesBtn();
            v.animate().scaleX(has ? 1.1f : 1f).scaleY(has ? 1.1f : 1f).setDuration(150).setInterpolator(MainActivity.LIFT).start();
        });
        sourcesBtn.setOnClickListener(v -> {
            hideSoftKeyboard();
            showSourcesSheet(v);
        });
        paintSourcesBtn();
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(36), dp(36));
        slp.gravity = Gravity.CENTER_VERTICAL;
        slp.setMarginStart(dp(8));
        head.addView(sourcesBtn, slp);

        card.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Subtle 1dp horizontal divider
        View div1 = new View(a);
        div1.setBackgroundColor(0x1FFFFFFF);
        card.addView(div1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.8f))));

        // Per-App Search Tabs Row (shown whenever a query >= 2 chars is active)
        tabScroll = new HorizontalScrollView(a);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        tabScroll.setClipToPadding(false);
        tabScroll.setClipChildren(false);
        tabScroll.setBackgroundColor(0x0BFFFFFF);
        tabScroll.setPadding(dp(20), dp(7), dp(20), dp(7));
        tabRow = new LinearLayout(a);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setGravity(Gravity.CENTER_VERTICAL);
        tabRow.setClipChildren(false);
        tabRow.setClipToPadding(false);
        tabScroll.addView(tabRow);
        tabScroll.setVisibility(View.GONE);
        card.addView(tabScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

        tabDivider = new View(a);
        tabDivider.setBackgroundColor(0x14FFFFFF);
        tabDivider.setVisibility(View.GONE);
        card.addView(tabDivider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.8f))));

        results = new ScrollView(a);
        results.setVerticalScrollBarEnabled(false);
        results.setOverScrollMode(View.OVER_SCROLL_NEVER);
        results.setClipChildren(false);
        results.setClipToPadding(false);
        results.setPadding(0, dp(4), 0, dp(18));
        list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        results.addView(list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(results, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(panelW, panelH, Gravity.CENTER);
        layer.addView(card, clp);
        card.setScaleX(0.95f);
        card.setScaleY(0.95f);
        card.animate().scaleX(1f).scaleY(1f).setDuration(210).setInterpolator(MainActivity.LIFT).start();

        wireHeaderFocus();
        showQuery();
        render();
    }

    // ---------------------------------------------------------------- keyboard & header

    int dp(float v) {
        return Math.round(v * host.unit());
    }

    TextView text(float sp, Typeface tf, float alpha) {
        TextView t = new TextView(a);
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

    ViewOutlineProvider roundedOutline(float[] r) {
        return new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r[0]);
            }
        };
    }

    private android.content.res.Resources[] keywordResources;
    private final Map<Integer, String> keywordCache = new java.util.HashMap<>();

    private String keywords(int resourceId) {
        if (keywordResources == null) keywordResources = I18n.languageResources(a);
        String value = keywordCache.get(resourceId);
        if (value == null) {
            value = mergeKeywords(keywordResources, resourceId);
            keywordCache.put(resourceId, value);
        }
        return value;
    }

    static String mergeKeywords(android.content.res.Resources[] resources, int resourceId) {
        Set<String> values = new java.util.LinkedHashSet<>();
        for (android.content.res.Resources resource : resources) {
            String value = resource.getString(resourceId);
            if (!value.isEmpty()) values.add(value);
        }
        return android.text.TextUtils.join(" ", values);
    }

    void updateQueryPillStyle(boolean active) {
        queryPillBg.setColor(active ? 0x2EFFFFFF : 0x1CFFFFFF);
        queryPillBg.setStroke(Math.max(1, dp(active ? 2f : 1.2f)), active ? 0xF2FFFFFF : 0x33FFFFFF);
        queryPill.animate().scaleX(active ? 1.015f : 1f).scaleY(active ? 1.015f : 1f)
                .setDuration(150).setInterpolator(MainActivity.LIFT).start();
    }

    void wireHeaderFocus() {
        boolean hasClear = clearBtn.getVisibility() == View.VISIBLE;
        View afterPill = hasClear ? clearBtn : (mic != null ? mic : sourcesBtn);
        queryPill.setNextFocusLeftId(queryPill.getId());
        queryPill.setNextFocusUpId(queryPill.getId());
        queryPill.setNextFocusRightId(afterPill.getId());

        if (hasClear) {
            clearBtn.setNextFocusLeftId(queryPill.getId());
            clearBtn.setNextFocusUpId(clearBtn.getId());
            clearBtn.setNextFocusRightId(mic != null ? mic.getId() : sourcesBtn.getId());
        }
        if (mic != null) {
            mic.setNextFocusLeftId(hasClear ? clearBtn.getId() : queryPill.getId());
            mic.setNextFocusUpId(mic.getId());
            mic.setNextFocusRightId(sourcesBtn.getId());
        }
        sourcesBtn.setNextFocusLeftId(mic != null ? mic.getId() : (hasClear ? clearBtn.getId() : queryPill.getId()));
        sourcesBtn.setNextFocusUpId(sourcesBtn.getId());
        sourcesBtn.setNextFocusRightId(sourcesBtn.getId());
    }

    void openSoftKeyboard() {
        if (closed) return;
        queryPill.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        queryEdit.setClickable(true);
        queryEdit.setFocusable(true);
        queryEdit.setFocusableInTouchMode(true);
        queryEdit.setShowSoftInputOnFocus(true);
        queryEdit.requestFocus();
        queryEdit.setSelection(queryEdit.getText() != null ? queryEdit.getText().length() : 0);
        queryEdit.post(() -> {
            if (closed) return;
            try {
                InputMethodManager imm = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    if (!imm.showSoftInput(queryEdit, InputMethodManager.SHOW_IMPLICIT)) {
                        imm.showSoftInput(queryEdit, InputMethodManager.SHOW_FORCED);
                    }
                }
            } catch (Throwable ignored) { }
        });
    }

    void hideSoftKeyboard() {
        queryEdit.setShowSoftInputOnFocus(false);
        try {
            InputMethodManager imm = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(queryEdit.getWindowToken(), 0);
            }
        } catch (Throwable ignored) { }
        queryEdit.clearFocus();
        queryEdit.setClickable(false);
        queryEdit.setFocusable(false);
        queryEdit.setFocusableInTouchMode(false);
        queryPill.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
    }

    void paintSourcesBtn() {
        if (sourcesBtn == null) return;
        boolean f = sourcesBtn.isFocused();
        sourcesBg.setColor(f ? 0xF2FFFFFF : 0x1EFFFFFF);
        sourcesBg.setStroke(Math.max(1, dp(0.8f)), f ? 0xFFFFFFFF : 0x2EFFFFFF);
        sourcesBtn.setImageBitmap(Glyphs.get("gear", dp(18), f ? 0xFF111114 : 0xFFF4F4F6));
    }

    void type(String s) {
        if (s == null || s.isEmpty()) return;
        if (s.equals(" ") && (query.length() == 0 || query.charAt(query.length() - 1) == ' ')) return;
        query.append(s);
        syncEditTextFromQuery();
        changed();
    }

    void backspace() {
        if (query.length() == 0) return;
        query.setLength(query.length() - 1);
        syncEditTextFromQuery();
        changed();
    }

    void clear() {
        query.setLength(0);
        activeTab = TAB_ALL;
        syncEditTextFromQuery();
        changed();
    }

    void setQuery(String q) {
        query.setLength(0);
        if (q != null) query.append(q);
        activeTab = TAB_ALL;
        syncEditTextFromQuery();
        changed();
    }

    void syncEditTextFromQuery() {
        suppressTextWatch = true;
        try {
            String text = query.toString();
            if (!text.equals(queryEdit.getText().toString())) {
                queryEdit.setText(text);
                queryEdit.setSelection(text.length());
            }
        } finally {
            suppressTextWatch = false;
        }
    }

    // ---------------------------------------------------------------- dictation

    /** Focused white; red while listening; glass otherwise. */
    void paintMic() {
        if (mic == null) return;
        boolean f = mic.isFocused();
        micBg.setColor(listening ? 0xFFFF3B30 : f ? 0xF2FFFFFF : 0x1EFFFFFF);
        micBg.setStroke(Math.max(1, dp(0.8f)), listening ? 0xFFFF3B30 : f ? 0xFFFFFFFF : 0x2EFFFFFF);
        mic.setImageBitmap(Glyphs.get("mic", dp(20), listening || !f ? 0xFFF4F4F6 : 0xFF111114));
    }

    void listen() {
        if (listening) {
            if (recognizer != null) recognizer.stopListening();
            return;
        }
        if (!live) {
            prompt();
            return;
        }
        if (a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            a.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        try {
            if (recognizer == null) {
                recognizer = SpeechRecognizer.createSpeechRecognizer(a);
                recognizer.setRecognitionListener(new Dictation());
            }
            listening = true;
            heard = false;
            paintMic();
            showQuery();
            recognizer.startListening(speechIntent());
        } catch (Exception e) {
            stopped();
            prompt();
        }
    }

    void onMicPermission(boolean granted) {
        if (granted) listen();
        else prompt();
    }

    Intent speechIntent() {
        boolean isTr = I18n.isTr(a);
        String langTag = I18n.locale(a).toLanguageTag();
        return new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag)
                .putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", new String[]{isTr || I18n.isRtl(a) ? "en-US" : "hi-IN"})
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, a.getPackageName())
                .putExtra(RecognizerIntent.EXTRA_PROMPT, I18n.resourceString(a, R.string.text_say_a_movie_show_or_app));
    }

    void prompt() {
        if (!voice) {
            host.toast(I18n.resourceString(a, R.string.text_voice_input_isn_t_available_on_this_tv));
            return;
        }
        try {
            Intent i = speechIntent();
            i.removeExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS);
            a.startActivityForResult(i, REQ_VOICE);
        } catch (Exception e) {
            host.toast(I18n.resourceString(a, R.string.text_voice_input_isn_t_available_on_this_tv));
        }
    }

    void stopped() {
        listening = false;
        if (mic != null) mic.animate().scaleX(mic.isFocused() ? 1.1f : 1f).scaleY(mic.isFocused() ? 1.1f : 1f).setDuration(150).start();
        paintMic();
        showQuery();
    }

    final class Dictation implements RecognitionListener {
        @Override public void onReadyForSpeech(Bundle b) { }
        @Override public void onBeginningOfSpeech() { }
        @Override public void onBufferReceived(byte[] buf) { }
        @Override public void onEndOfSpeech() { }
        @Override public void onEvent(int type, Bundle b) { }

        @Override public void onRmsChanged(float db) {
            if (mic == null || !listening) return;
            float s = 1f + Math.max(0f, Math.min(1f, (db + 2f) / 12f)) * 0.18f;
            mic.setScaleX(s);
            mic.setScaleY(s);
        }

        @Override public void onPartialResults(Bundle b) {
            String t = first(b);
            if (!t.isEmpty() && !closed) {
                heard = true;
                setQuery(t.toLowerCase());
            }
        }

        @Override public void onResults(Bundle b) {
            String t = first(b);
            if (closed) return;
            stopped();
            if (!t.isEmpty()) setQuery(t.toLowerCase());
        }

        @Override public void onError(int error) {
            if (closed) return;
            boolean wasHeard = heard;
            stopped();
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
                    || (!wasHeard && (error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_SERVER
                    || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY))) {
                prompt();
            } else if (!wasHeard) {
                queryEdit.setHint(error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT
                        ? I18n.resourceString(a, R.string.text_voice_needs_the_internet)
                        : I18n.resourceString(a, R.string.text_didn_t_catch_that_press_the_mic_to_try_a));
            }
        }

        String first(Bundle b) {
            ArrayList<String> r = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            return r == null || r.isEmpty() || r.get(0) == null ? "" : r.get(0).trim();
        }
    }

    void onVoice(Intent data) {
        if (data == null) return;
        ArrayList<String> r = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (r != null && !r.isEmpty()) setQuery(r.get(0));
    }

    void showQuery() {
        boolean empty = query.length() == 0;
        queryEdit.setHint(listening
                ? I18n.resourceString(a, R.string.text_listening)
                : I18n.resourceString(a, R.string.search_hint_click_to_type));
        clearBtn.setVisibility(empty ? View.GONE : View.VISIBLE);
        wireHeaderFocus();
    }

    /** Every key press: the local rows at once; titles and per-app API results once typing pauses. */
    void changed() {
        showQuery();
        host.handler().removeCallbacks(fetch);
        gen++;
        Search.cancel();
        if (q().length() < 2) activeTab = TAB_ALL;
        render();
        String q = q();
        if (q.length() >= 2 && ((Search.titlesEnabled(a) && !cache.containsKey(q.toLowerCase()))
                || !inAppCache.containsKey(q.toLowerCase()))) {
            host.handler().postDelayed(fetch, DEBOUNCE_MS);
        }
    }

    String q() {
        return query.toString().trim();
    }

    // ---------------------------------------------------------------- per-app grouping & tabs

    Map<String, List<Search.InAppResult>> groupInAppByPkg(List<Search.InAppResult> items) {
        Map<String, List<Search.InAppResult>> byPkg = new LinkedHashMap<>();
        if (items == null) return byPkg;
        for (Search.InAppResult r : items) {
            if (r == null || r.pkg == null || r.pkg.isEmpty()) continue;
            if (!Search.isSearchAppEnabled(a, r.pkg)) continue;
            List<Search.InAppResult> bucket = byPkg.get(r.pkg);
            if (bucket == null) {
                bucket = new ArrayList<>();
                byPkg.put(r.pkg, bucket);
            }
            bucket.add(r);
        }
        return byPkg;
    }

    void rebuildTabs(String q, Map<String, List<Search.InAppResult>> groupedInApp) {
        if (q.length() < 2) {
            tabScroll.setVisibility(View.GONE);
            tabDivider.setVisibility(View.GONE);
            tabRow.removeAllViews();
            activeTab = TAB_ALL;
            return;
        }
        // Build ordered tab list: All, Movies & TV (if enabled), plus one tab per API app that returned results
        List<String[]> tabs = new ArrayList<>();
        tabs.add(new String[]{TAB_ALL, I18n.resourceString(a, R.string.search_tab_all)});
        if (Search.titlesEnabled(a)) {
            List<Search.Title> tHits = cache.get(q.toLowerCase());
            String tLabel = I18n.resourceString(a, R.string.text_movies_tv);
            if (tHits != null && !tHits.isEmpty()) tLabel += " (" + tHits.size() + ")";
            tabs.add(new String[]{TAB_TITLES, tLabel});
        }
        for (Map.Entry<String, List<Search.InAppResult>> entry : groupedInApp.entrySet()) {
            List<Search.InAppResult> bucket = entry.getValue();
            if (bucket.isEmpty()) continue;
            String appName = bucket.get(0).appName;
            if (appName == null || appName.isEmpty()) appName = entry.getKey();
            tabs.add(new String[]{"app:" + entry.getKey(), appName + " (" + bucket.size() + ")"});
        }

        // Validate activeTab still exists
        boolean valid = false;
        for (String[] t : tabs) {
            if (t[0].equals(activeTab)) { valid = true; break; }
        }
        if (!valid) activeTab = TAB_ALL;

        String prevFocusedTabId = null;
        View curFocus = a.getCurrentFocus();
        if (curFocus != null && curFocus.getParent() == tabRow && curFocus.getTag() instanceof String) {
            prevFocusedTabId = (String) curFocus.getTag();
        }

        tabRow.removeAllViews();
        View restoreTabFocus = null;
        List<View> tabViews = new ArrayList<>();
        for (int i = 0; i < tabs.size(); i++) {
            final String tabId = tabs.get(i)[0];
            final String tabLabel = tabs.get(i)[1];
            final boolean selected = tabId.equals(activeTab);

            TextView tv = text(12.5f, Ui.font(a, selected ? "semibold" : "medium"), 1f);
            tv.setId(View.generateViewId());
            tv.setTag(tabId);
            tv.setText(tabLabel);
            tv.setSingleLine(true);
            tv.setGravity(Gravity.CENTER);
            tv.setShadowLayer(0, 0, 0, 0);
            tv.setPadding(dp(14), 0, dp(14), 0);
            tv.setFocusable(true);
            tv.setClickable(true);

            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(14));
            bg.setColor(selected ? 0x42FFFFFF : 0x14FFFFFF);
            bg.setStroke(Math.max(1, dp(0.9f)), selected ? 0x88FFFFFF : 0x22FFFFFF);
            tv.setBackground(bg);
            tv.setTextColor(selected ? 0xFFFFFFFF : 0xD4F4F4F6);

            tv.setOnFocusChangeListener((v, has) -> {
                boolean isSel = tabId.equals(activeTab);
                bg.setColor(has ? 0xF5FFFFFF : (isSel ? 0x42FFFFFF : 0x14FFFFFF));
                bg.setStroke(Math.max(1, dp(0.9f)), has ? 0xFFFFFFFF : (isSel ? 0x88FFFFFF : 0x22FFFFFF));
                tv.setTextColor(has ? 0xFF111114 : (isSel ? 0xFFFFFFFF : 0xD4F4F4F6));
                v.animate().scaleX(has ? 1.05f : 1f).scaleY(has ? 1.05f : 1f).setDuration(140).start();
            });
            tv.setOnClickListener(v -> {
                if (!tabId.equals(activeTab)) {
                    activeTab = tabId;
                    render();
                    for (int cIdx = 0; cIdx < tabRow.getChildCount(); cIdx++) {
                        View child = tabRow.getChildAt(cIdx);
                        if (tabId.equals(child.getTag())) {
                            child.requestFocus();
                            break;
                        }
                    }
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(29));
            if (i > 0) lp.setMarginStart(dp(8));
            tabRow.addView(tv, lp);
            tabViews.add(tv);
            if (tabId.equals(prevFocusedTabId)) restoreTabFocus = tv;
        }
        if (!tabViews.isEmpty()) {
            tabViews.get(0).setNextFocusLeftId(tabViews.get(0).getId());
            tabViews.get(tabViews.size() - 1).setNextFocusRightId(tabViews.get(tabViews.size() - 1).getId());
            for (View tv : tabViews) {
                tv.setNextFocusUpId(queryPill.getId());
            }
        }

        tabScroll.setVisibility(View.VISIBLE);
        tabDivider.setVisibility(View.VISIBLE);
        if (restoreTabFocus != null) restoreTabFocus.requestFocus();
    }

    // ---------------------------------------------------------------- results

    void render() {
        View focus = a.getCurrentFocus();
        boolean inResults = focus != null && isInside(focus, list);
        list.removeAllViews();
        titleRow = stremioRow = null;
        titleStatus = null;
        String q = q();
        String key = q.toLowerCase();
        Map<String, List<Search.InAppResult>> groupedInApp = q.length() >= 2
                ? groupInAppByPkg(inAppCache.get(key))
                : new LinkedHashMap<>();

        rebuildTabs(q, groupedInApp);

        if (q.isEmpty()) {
            renderSuggestions();
        } else if (activeTab.startsWith("app:")) {
            String targetPkg = activeTab.substring(4);
            List<Search.InAppResult> appItems = groupedInApp.get(targetPkg);
            renderSingleAppTab(q, targetPkg, appItems);
        } else if (TAB_TITLES.equals(activeTab)) {
            renderTitlesTab(q);
        } else {
            // TAB_ALL: local apps/settings + per-app API rows + Movies & TV + quick-open fallback chips
            List<View> local = localResults(q);
            if (!local.isEmpty()) addRow(I18n.resourceString(a, R.string.text_apps_settings), local, dp(92));

            if (q.length() >= 2) {
                // Dedicated horizontal row per enabled API app (YouTube, SmartTube, Plex, Kodi, etc.)
                for (Map.Entry<String, List<Search.InAppResult>> entry : groupedInApp.entrySet()) {
                    List<Search.InAppResult> bucket = entry.getValue();
                    if (bucket.isEmpty()) continue;
                    boolean landscape = bucket.get(0).landscape;
                    String appName = bucket.get(0).appName;
                    List<View> cards = new ArrayList<>();
                    for (Search.InAppResult r : bucket) cards.add(inAppCard(r));
                    addRow(appName, cards, landscape ? dp(134) : dp(162));
                }
            }

            if (q.length() >= 2 && Search.titlesEnabled(a)) {
                titleRow = addRow(I18n.resourceString(a, R.string.text_movies_tv), new ArrayList<>(), dp(162));
                List<Search.Title> hit = cache.get(key);
                if (hit != null) fillTitles(hit);
                else titleStatus(q.equals(failed)
                        ? I18n.resourceString(a, R.string.text_can_t_reach_the_internet)
                        : I18n.resourceString(a, R.string.text_searching));
                if (Search.hasStremioApp(a)) {
                    List<Search.Title> sh = stremioCache.get(key);
                    if (sh != null) fillStremio(sh);
                }
            }

            // Quick-open chips ONLY for enabled searchable apps that didn't already produce an API result row
            boolean hasAppTargets = false;
            if (q.length() >= 2) {
                List<Search.AppSearchTarget> targets = Search.appSearchTargets(searchableApps, q);
                List<View> chips = new ArrayList<>();
                for (Search.AppSearchTarget t : targets) {
                    if (groupedInApp.containsKey(t.pkg)) continue;
                    chips.add(chip(t.label, () -> {
                        if (Search.openAppSearch(a, t)) host.onExternalLaunched();
                    }));
                }
                if (!chips.isEmpty()) {
                    hasAppTargets = true;
                    addRow(I18n.resourceString(a, R.string.search_open_in_other_apps), chips, dp(40));
                }
            }

            if (local.isEmpty() && groupedInApp.isEmpty() && !hasAppTargets && !(q.length() >= 2 && Search.titlesEnabled(a))) {
                addNote(q.length() < 2
                        ? I18n.resourceString(a, R.string.search_keep_typing_all)
                        : I18n.resourceString(a, R.string.text_no_results));
            }
        }
        if (inResults) {
            View target = firstTabOrResult();
            if (target != null) target.requestFocus();
            else queryPill.requestFocus();
        }
    }

    void renderTitlesTab(String q) {
        String key = q.toLowerCase();
        titleRow = addRow(I18n.resourceString(a, R.string.text_movies_tv), new ArrayList<>(), dp(162));
        List<Search.Title> hit = cache.get(key);
        if (hit != null) fillTitles(hit);
        else titleStatus(q.equals(failed)
                ? I18n.resourceString(a, R.string.text_can_t_reach_the_internet)
                : I18n.resourceString(a, R.string.text_searching));
        if (Search.hasStremioApp(a)) {
            List<Search.Title> sh = stremioCache.get(key);
            if (sh != null) fillStremio(sh);
        }
    }

    void renderSingleAppTab(String q, String pkg, List<Search.InAppResult> appItems) {
        // Optional quick-open chip for full search inside this app
        Search.AppSearchTarget matchTarget = null;
        for (Search.AppSearchTarget t : Search.appSearchTargets(searchableApps, q)) {
            if (pkg.equals(t.pkg)) { matchTarget = t; break; }
        }
        if (appItems == null || appItems.isEmpty()) {
            addNote(I18n.resourceString(a, R.string.search_no_results_in_app));
            if (matchTarget != null) {
                final Search.AppSearchTarget ft = matchTarget;
                List<View> chips = new ArrayList<>();
                chips.add(chip(I18n.resourceString(a, R.string.search_open_search_in_app, ft.label),
                        () -> { if (Search.openAppSearch(a, ft)) host.onExternalLaunched(); }));
                addRow(ft.label, chips, dp(40));
            }
            return;
        }
        boolean landscape = appItems.get(0).landscape;
        String appName = appItems.get(0).appName;
        int perRow = landscape ? 4 : 6;
        int rowH = landscape ? dp(134) : dp(162);
        for (int start = 0; start < appItems.size(); start += perRow) {
            List<View> cards = new ArrayList<>();
            int end = Math.min(appItems.size(), start + perRow);
            for (int i = start; i < end; i++) {
                cards.add(inAppCard(appItems.get(i)));
            }
            String header = start == 0 ? appName : "";
            addRow(header, cards, rowH);
        }
        if (matchTarget != null) {
            final Search.AppSearchTarget ft = matchTarget;
            List<View> chips = new ArrayList<>();
            chips.add(chip(I18n.resourceString(a, R.string.search_open_full_search_in_app, ft.label),
                    () -> { if (Search.openAppSearch(a, ft)) host.onExternalLaunched(); }));
            addRow("", chips, dp(40));
        }
    }

    View firstKey() {
        return queryPill;
    }

    View firstTabOrResult() {
        if (tabScroll.getVisibility() == View.VISIBLE && tabRow.getChildCount() > 0) {
            return tabRow.getChildAt(0);
        }
        return firstResult();
    }

    static boolean isInside(View v, View parent) {
        for (Object p = v; p instanceof View; p = ((View) p).getParent()) if (p == parent) return true;
        return false;
    }

    /** Before typing: recent searches and what is trending in the carousel. */
    void renderSuggestions() {
        List<String> recent = Search.recent(a);
        if (!recent.isEmpty()) {
            List<View> chips = new ArrayList<>();
            for (String r : recent) chips.add(chip(r, () -> setQuery(r)));
            chips.add(chip(I18n.resourceString(a, R.string.text_clear_aeec76), () -> {
                Search.clearRecent(a);
                render();
                queryPill.requestFocus();
            }));
            addRow(I18n.resourceString(a, R.string.text_recent_searches), chips, dp(44));
        }
        List<View> trend = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<Suggestions.Item> items = host.heroItems();
        if (items == null || items.isEmpty()) items = Suggestions.cached(a, true);
        if (items != null) {
            for (Suggestions.Item it : items) {
                if ("news".equals(it.type) || it.title == null || it.title.isEmpty() || !seen.add(it.title)) continue;
                if (!it.pkg.isEmpty()) continue;
                trend.add(chip(it.title, () -> setQuery(it.title)));
                if (trend.size() >= 10) break;
            }
        }
        if (!trend.isEmpty()) addRow(I18n.resourceString(a, R.string.text_trending), trend, dp(44));
        if (recent.isEmpty() && trend.isEmpty()) {
            addNote(I18n.resourceString(a, R.string.search_empty_hint));
        }
    }

    /** Apps (including hidden ones), TV inputs, tvOS Launcher actions and TV settings matching q, best first. */
    List<View> localResults(String q) {
        List<Object[]> hits = new ArrayList<>();
        Map<String, MainActivity.AppEntry> allApps = host.apps();
        if (allApps != null) {
            for (MainActivity.AppEntry e : allApps.values()) {
                if (e.key.equals(MainActivity.FOLDER_KEY) || e.key.equals(MainActivity.INPUTS_KEY)) continue;
                int s = Search.score(e.label, null, q);
                if (s >= 0) hits.add(new Object[]{s, appCard(e)});
            }
        }
        List<Inputs.Input> ins = host.inputs();
        if (ins != null) {
            for (Inputs.Input in : ins) {
                int s = Search.score(in.label, keywords(R.string.search_keywords_input) + " scart", q);
                if (s >= 0) hits.add(new Object[]{s, actionCard(in.label, Inputs.glyph(in), () -> {
                    Inputs.open(a, in);
                    host.onExternalLaunched();
                })});
            }
        }
        for (Object[] act : actions()) {
            int s = Search.score((String) act[0], (String) act[1], q);
            if (s >= 0) hits.add(new Object[]{s + 1, actionCard((String) act[0], (String) act[2], (Runnable) act[3])});
        }
        java.util.Collections.sort(hits, (x, y) -> Integer.compare((int) x[0], (int) y[0]));
        List<View> out = new ArrayList<>();
        for (int i = 0; i < hits.size() && i < 14; i++) out.add((View) hits.get(i)[1]);
        return out;
    }

    List<Object[]> actions() {
        List<Object[]> l = new ArrayList<>();
        l.add(new Object[]{I18n.resourceString(a, R.string.text_control_center), keywords(R.string.search_keywords_control_center), "controls", (Runnable) () -> { close(); host.openControlCenter(); }});
        l.add(new Object[]{I18n.resourceString(a, R.string.text_weather_forecast_0d1601), keywords(R.string.search_keywords_weather), "refresh", (Runnable) () -> { close(); host.openWeather(); }});
        l.add(new Object[]{I18n.resourceString(a, R.string.text_switch_profile), keywords(R.string.search_keywords_profile), "controls", (Runnable) () -> { close(); host.openProfilePicker(); }});
        l.add(new Object[]{I18n.resourceString(a, R.string.text_home_settings_c5e57e), keywords(R.string.search_keywords_home_settings), "gear", (Runnable) () -> host.openHomeSettings()});
        l.add(new Object[]{I18n.resourceString(a, R.string.text_refresh_carousel), keywords(R.string.search_keywords_refresh), "refresh", (Runnable) () -> { close(); host.refreshHome(); }});
        l.add(new Object[]{"Wi-Fi", keywords(R.string.search_keywords_wifi), "wifi", settings(Settings.ACTION_WIFI_SETTINGS)});
        l.add(new Object[]{"Bluetooth", keywords(R.string.search_keywords_bluetooth), "gamepad", settings(Settings.ACTION_BLUETOOTH_SETTINGS)});
        l.add(new Object[]{I18n.resourceString(a, R.string.text_sound), keywords(R.string.search_keywords_sound), "audio", settings("android.settings.SOUND_SETTINGS")});
        l.add(new Object[]{I18n.resourceString(a, R.string.text_display), keywords(R.string.search_keywords_display), "present", settings(Settings.ACTION_DISPLAY_SETTINGS)});
        l.add(new Object[]{I18n.resourceString(a, R.string.text_screen_saver), keywords(R.string.search_keywords_screen_saver), "moon", settings("android.settings.DREAM_SETTINGS")});
        l.add(new Object[]{I18n.resourceString(a, R.string.text_date_time), keywords(R.string.search_keywords_date_time), "timer", settings(Settings.ACTION_DATE_SETTINGS)});
        l.add(new Object[]{I18n.resourceString(a, R.string.text_accessibility), keywords(R.string.search_keywords_accessibility), "accessibility", settings(Settings.ACTION_ACCESSIBILITY_SETTINGS)});
        l.add(new Object[]{I18n.resourceString(a, R.string.text_apps_825c0a), keywords(R.string.search_keywords_apps), "memory", settings(Settings.ACTION_APPLICATION_SETTINGS)});
        l.add(new Object[]{I18n.resourceString(a, R.string.text_storage), keywords(R.string.search_keywords_storage), "memory", settings(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)});
        l.add(new Object[]{I18n.resourceString(a, R.string.text_tv_settings_32ce87), keywords(R.string.search_keywords_tv_settings), "gear", settings(Settings.ACTION_SETTINGS)});
        return l;
    }

    Runnable settings(String action) {
        return () -> {
            if (Suggestions.start(a, new Intent(action)) || Suggestions.start(a, new Intent(Settings.ACTION_SETTINGS))) {
                host.onExternalLaunched();
            }
        };
    }

    /** A section title and a horizontal row; items keep focus inside the row at its ends. */
    LinearLayout addRow(String title, List<View> items, int height) {
        if (title != null && !title.isEmpty()) {
            TextView h = text(12.5f, Ui.font(a, "semibold"), 0.72f);
            h.setText(title);
            h.setShadowLayer(0, 0, 0, 0);
            h.setPadding(dp(22), dp(12), dp(22), dp(2));
            list.addView(h);
        }
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(View.OVER_SCROLL_NEVER);
        hs.setClipToPadding(false);
        hs.setClipChildren(false);
        hs.setPadding(dp(22), dp(8), dp(22), dp(8));
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        hs.addView(row);
        list.addView(hs, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height + dp(16)));
        setItems(row, items);
        return row;
    }

    void setItems(LinearLayout row, List<View> items) {
        row.removeAllViews();
        for (int i = 0; i < items.size(); i++) {
            View v = items.get(i);
            if (v.getId() == View.NO_ID) v.setId(View.generateViewId());
            LinearLayout.LayoutParams lp = v.getLayoutParams() instanceof LinearLayout.LayoutParams
                    ? (LinearLayout.LayoutParams) v.getLayoutParams()
                    : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(14);
            row.addView(v, lp);
        }
        if (!items.isEmpty()) {
            items.get(0).setNextFocusLeftId(items.get(0).getId());
            View last = items.get(items.size() - 1);
            last.setNextFocusRightId(last.getId());
        }
    }

    void addNote(String s) {
        TextView t = text(14, Ui.font(a, "regular"), 0.6f);
        t.setText(s);
        t.setShadowLayer(0, 0, 0, 0);
        t.setPadding(dp(22), dp(20), dp(22), 0);
        list.addView(t);
    }

    void titleStatus(String s) {
        if (titleRow == null) return;
        titleRow.removeAllViews();
        titleStatus = text(14, Ui.font(a, "regular"), 0.6f);
        titleStatus.setText(s);
        titleStatus.setShadowLayer(0, 0, 0, 0);
        titleRow.addView(titleStatus, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(144)));
        titleStatus.setGravity(Gravity.CENTER_VERTICAL);
    }

    // ---------------------------------------------------------------- titles & per-app APIs (network)

    void fetchTitles() {
        String q = q();
        if (q.length() < 2 || closed) return;
        int g = gen;
        String key = q.toLowerCase();
        if (Search.titlesEnabled(a) && !cache.containsKey(key)) {
            net.execute(() -> {
                List<Search.Title> r = null;
                try {
                    r = Search.titles(a, q, apps);
                } catch (Exception e) {
                    android.util.Log.w("TvHome", "search: " + e);
                }
                List<Search.Title> res = r;
                host.handler().post(() -> {
                    if (closed) return;
                    if (res != null) cache.put(key, res);
                    else failed = q;
                    if (g != gen) return;
                    rebuildTabs(q, groupInAppByPkg(inAppCache.get(key)));
                    if (res != null) fillTitles(res);
                    else titleStatus(I18n.resourceString(a, R.string.text_can_t_reach_the_internet));
                });
            });
        }
        if (Search.titlesEnabled(a) && Search.hasStremioApp(a) && !stremioCache.containsKey(key)) {
            net.execute(() -> {
                List<Search.Title> r;
                try {
                    r = Search.stremio(a, q);
                } catch (Exception e) {
                    return;
                }
                host.handler().post(() -> {
                    if (closed) return;
                    stremioCache.put(key, r);
                    if (g == gen) fillStremio(r);
                });
            });
        }
        if (!inAppCache.containsKey(key)) {
            net.execute(() -> {
                List<Search.InAppResult> r = Search.queryAppSearchProviders(a, q, 40);
                host.handler().post(() -> {
                    if (closed) return;
                    inAppCache.put(key, r);
                    if (g == gen) render();
                });
            });
        }
    }

    void fillTitles(List<Search.Title> ts) {
        if (titleRow == null) return;
        if (ts.isEmpty()) {
            titleStatus(I18n.resourceString(a, R.string.text_no_movies_or_shows_found));
            return;
        }
        List<View> cards = new ArrayList<>();
        for (Search.Title t : ts) cards.add(titleCard(t));
        setItems(titleRow, cards);
        List<Search.Title> sh = stremioCache.get(q().toLowerCase());
        if (sh != null) fillStremio(sh);
    }

    void fillStremio(List<Search.Title> ts) {
        if (!TAB_ALL.equals(activeTab) && !TAB_TITLES.equals(activeTab)) return;
        Set<String> listed = new HashSet<>();
        List<Search.Title> jw = cache.get(q().toLowerCase());
        if (jw != null) for (Search.Title t : jw) if (!t.imdb.isEmpty()) listed.add(t.imdb);
        List<View> cards = new ArrayList<>();
        for (Search.Title t : ts) if (!listed.contains(t.imdb)) cards.add(titleCard(t));
        if (cards.isEmpty()) return;
        if (stremioRow == null) {
            List<String> names = new ArrayList<>();
            for (Suggestions.Provider p : Suggestions.stremioApps(a)) names.add(p.name);
            if (names.isEmpty()) names.add(Suggestions.stremioApp(a).name);
            stremioRow = addRow(I18n.resourceString(a, R.string.search_available_on,
                    android.text.TextUtils.join(" \u00b7 ", names)), cards, dp(162));
        } else {
            setItems(stremioRow, cards);
        }
    }

    // ---------------------------------------------------------------- cards

    View inAppCard(Search.InAppResult r) {
        int w = r.landscape ? dp(166) : dp(86);
        int h = r.landscape ? dp(94) : dp(129);
        FrameLayout art = new FrameLayout(a);
        art.setBackgroundColor(0x22FFFFFF);
        ImageView poster = new ImageView(a);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.addView(poster, match());
        TextView fallback = text(11.5f, Ui.font(a, "semibold"), 0.85f);
        fallback.setText(r.title);
        fallback.setGravity(Gravity.CENTER);
        fallback.setPadding(dp(6), 0, dp(6), 0);
        art.addView(fallback, match());
        if (!r.art.isEmpty()) load(poster, r.art, w, fallback);
        String label = r.title + (!r.subtitle.isEmpty() ? "\n" + r.subtitle : "");
        View cell = r.landscape ? twoLineCell(art, w, h, r.title, r.subtitle, dp(10))
                : cell(art, w, h, label, dp(10));
        cell.setOnClickListener(v -> {
            Search.remember(a, q());
            if (Search.openInAppResult(a, r)) host.onExternalLaunched();
        });
        return cell;
    }

    View twoLineCell(View art, int w, int h, String title, String subtitle, int radius) {
        LinearLayout cell = new LinearLayout(a);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.START);
        cell.setFocusable(true);
        cell.setClickable(true);
        cell.setClipChildren(false);
        cell.setClipToPadding(false);
        round(art, radius);
        Drawable ring = SceneHome.createIconFocusRingDrawable(radius, dp(2f), false);
        cell.addView(art, new LinearLayout.LayoutParams(w, h));

        TextView l1 = text(11.2f, Ui.font(a, "medium"), 0.88f);
        l1.setText(title);
        l1.setSingleLine(true);
        l1.setEllipsize(TextUtils.TruncateAt.END);
        l1.setShadowLayer(0, 0, 0, 0);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp1.topMargin = dp(5);
        cell.addView(l1, lp1);

        TextView l2 = text(9.8f, Ui.font(a, "regular"), 0.56f);
        l2.setText(subtitle != null ? subtitle : "");
        l2.setSingleLine(true);
        l2.setEllipsize(TextUtils.TruncateAt.END);
        l2.setShadowLayer(0, 0, 0, 0);
        l2.setVisibility(subtitle != null && !subtitle.isEmpty() ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp2.topMargin = dp(1);
        cell.addView(l2, lp2);

        cell.setOnFocusChangeListener((v, has) -> {
            art.setForeground(has ? ring : null);
            art.animate().scaleX(has ? 1.07f : 1f).scaleY(has ? 1.07f : 1f)
                    .setDuration(170).setInterpolator(MainActivity.LIFT).start();
            l1.setAlpha(has ? 1f : 0.85f);
            l2.setAlpha(has ? 0.85f : 0.56f);
        });
        art.setPivotY(h / 2f);
        art.setPivotX(w / 2f);
        return cell;
    }

    View appCard(MainActivity.AppEntry e) {
        int sz = dp(60);
        int rad = dp(14);
        FrameLayout art = new FrameLayout(a);
        art.setBackgroundColor(e.color != 0 ? e.color : 0xFF1A1C22);
        ImageView iv = new ImageView(a);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Drawable d = e.icon != null ? e.icon : e.banner;
        iv.setImageDrawable(d);
        art.addView(iv, match());
        View cell = cell(art, sz, sz, e.label, rad, true);
        cell.setOnClickListener(v -> {
            Search.remember(a, q());
            host.launchApp(v, e);
        });
        return cell;
    }

    View actionCard(String label, String glyph, Runnable run) {
        int sz = dp(60);
        int rad = dp(14);
        ImageView art = new ImageView(a);
        art.setScaleType(ImageView.ScaleType.CENTER);
        art.setImageBitmap(Glyphs.get(glyph, dp(24), 0xFFF4F4F6));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0x38FFFFFF, 0x18FFFFFF});
        bg.setCornerRadius(rad);
        bg.setStroke(Math.max(1, dp(0.8f)), 0x26FFFFFF);
        art.setBackground(bg);
        View cell = cell(art, sz, sz, label, rad, true);
        cell.setOnClickListener(v -> {
            Search.remember(a, q());
            run.run();
        });
        return cell;
    }

    View titleCard(Search.Title t) {
        int w = dp(86), h = dp(129);
        FrameLayout art = new FrameLayout(a);
        art.setBackgroundColor(0x22FFFFFF);
        ImageView poster = new ImageView(a);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.addView(poster, match());
        TextView fallback = text(11.5f, Ui.font(a, "semibold"), 0.85f);
        fallback.setText(t.title);
        fallback.setGravity(Gravity.CENTER);
        fallback.setPadding(dp(6), 0, dp(6), 0);
        art.addView(fallback, match());
        LinearLayout logos = new LinearLayout(a);
        logos.setOrientation(LinearLayout.HORIZONTAL);
        logos.setPadding(dp(4), 0, 0, dp(4));
        int n = 0;
        for (Search.Offer o : t.offers) {
            if (o.icon.isEmpty() || n >= 3) continue;
            ImageView li = new ImageView(a);
            li.setScaleType(ImageView.ScaleType.FIT_CENTER);
            round(li, dp(4));
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(dp(18), dp(18));
            llp.rightMargin = dp(3);
            logos.addView(li, llp);
            load(li, o.icon, dp(18), null);
            n++;
        }
        art.addView(logos, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START));
        if (!t.poster.isEmpty()) load(poster, t.poster, w, fallback);
        View cell = cell(art, w, h, t.title + (t.year.isEmpty() ? "" : "  ·  " + t.year), dp(10), false);
        cell.setOnClickListener(v -> showSheet(t, v));
        return cell;
    }

    View cell(View art, int w, int h, String label, int radius) {
        return cell(art, w, h, label, radius, false);
    }

    View cell(View art, int w, int h, String label, int radius, boolean centerLabel) {
        LinearLayout cell = new LinearLayout(a);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(centerLabel ? Gravity.CENTER_HORIZONTAL : Gravity.START);
        cell.setFocusable(true);
        cell.setClickable(true);
        cell.setClipChildren(false);
        cell.setClipToPadding(false);
        round(art, radius);
        Drawable ring = SceneHome.createIconFocusRingDrawable(radius, dp(2f), false);
        cell.addView(art, new LinearLayout.LayoutParams(w, h));
        TextView l = text(11f, Ui.font(a, "medium"), 0.72f);
        l.setText(label);
        l.setGravity(centerLabel ? Gravity.CENTER_HORIZONTAL : Gravity.START);
        l.setSingleLine(true);
        l.setEllipsize(TextUtils.TruncateAt.END);
        l.setShadowLayer(0, 0, 0, 0);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                centerLabel ? Math.max(w, dp(74)) : w, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.topMargin = dp(6);
        cell.addView(l, llp);
        cell.setOnFocusChangeListener((v, has) -> {
            art.setForeground(has ? ring : null);
            art.animate().scaleX(has ? 1.09f : 1f).scaleY(has ? 1.09f : 1f)
                    .setDuration(170).setInterpolator(MainActivity.LIFT).start();
            l.setAlpha(has ? 1f : 0.72f);
            l.animate().translationY(has ? dp(3) : 0).setDuration(170).start();
        });
        art.setPivotY(h / 2f);
        art.setPivotX(w / 2f);
        return cell;
    }

    View chip(String label, Runnable click) {
        TextView t = text(12.5f, Ui.font(a, "medium"), 1f);
        t.setText(label);
        t.setSingleLine(true);
        t.setGravity(Gravity.CENTER);
        t.setShadowLayer(0, 0, 0, 0);
        t.setPadding(dp(15), 0, dp(15), 0);
        t.setFocusable(true);
        t.setClickable(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setColor(0x1AFFFFFF);
        bg.setStroke(Math.max(1, dp(0.8f)), 0x28FFFFFF);
        t.setBackground(bg);
        t.setOnFocusChangeListener((v, has) -> {
            bg.setColor(has ? 0xF2FFFFFF : 0x1AFFFFFF);
            bg.setStroke(Math.max(1, dp(0.8f)), has ? 0xFFFFFFFF : 0x28FFFFFF);
            t.setTextColor(has ? 0xFF111114 : 0xFFF4F4F6);
            v.animate().scaleX(has ? 1.06f : 1f).scaleY(has ? 1.06f : 1f).setDuration(160).start();
        });
        t.setOnClickListener(v -> click.run());
        t.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)));
        return t;
    }

    void round(View v, int r) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline o) {
                o.setRoundRect(0, 0, view.getWidth(), view.getHeight(), r);
            }
        });
        v.setClipToOutline(true);
    }

    void load(ImageView iv, String url, int width, View hideWhenLoaded) {
        iv.setTag(url);
        Bitmap mem = bitmaps.get(url);
        if (mem != null) {
            iv.setImageBitmap(mem);
            if (hideWhenLoaded != null) hideWhenLoaded.setVisibility(View.GONE);
            return;
        }
        img.execute(() -> {
            if (closed || !url.equals(iv.getTag())) return;
            Bitmap b = url.startsWith(Search.APP_ICON) ? appIcon(url.substring(Search.APP_ICON.length()), Math.max(64, width))
                    : Suggestions.image(a, url, "", Math.max(64, width));
            if (b == null) return;
            host.handler().post(() -> {
                if (closed) return;
                bitmaps.put(url, b);
                if (url.equals(iv.getTag())) {
                    iv.setImageBitmap(b);
                    iv.setAlpha(0f);
                    iv.animate().alpha(1f).setDuration(160).start();
                    if (hideWhenLoaded != null) hideWhenLoaded.setVisibility(View.GONE);
                }
            });
        });
    }

    Bitmap appIcon(String pkg, int size) {
        try {
            Drawable d = a.getPackageManager().getApplicationIcon(pkg);
            Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            d.setBounds(0, 0, size, size);
            d.draw(new android.graphics.Canvas(b));
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- Searchable Apps filter sheet

    void showSourcesSheet(View from) {
        closeSheet();
        sheetReturn = from;
        FrameLayout s = new FrameLayout(a);
        s.setClickable(true);
        s.setBackgroundColor(0x70000000);
        s.setElevation(dp(36));
        s.setOnClickListener(v -> closeSheet());
        s.setFocusable(false);

        int panelW = Math.min(dp(560), host.screenW() - dp(96));
        int panelH = Math.min(dp(420), host.screenH() - dp(72));
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(true);
        card.setFocusable(false);
        card.setBackgroundColor(0xF0171922);
        card.setOutlineProvider(roundedOutline(new float[]{dp(22)}));
        card.setClipToOutline(true);
        card.setElevation(dp(30));

        LinearLayout hdr = new LinearLayout(a);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setPadding(dp(22), dp(16), dp(18), dp(12));

        TextView title = text(16f, Ui.font(a, "semibold"), 1f);
        title.setText(I18n.resourceString(a, R.string.search_sources_title));
        title.setTextColor(0xFFFFFFFF);
        title.setShadowLayer(0, 0, 0, 0);
        hdr.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View resetBtn = chip(I18n.resourceString(a, R.string.search_reset_defaults), () -> {
            Search.resetSearchAppPreferences(a);
            searchableApps = Search.discoverSearchableApps(a);
            inAppCache.clear();
            showSourcesSheet(from);
            changed();
        });
        hdr.addView(resetBtn);
        card.addView(hdr);

        TextView sub = text(11.5f, Ui.font(a, "regular"), 0.7f);
        sub.setText(I18n.resourceString(a, R.string.search_sources_subtitle));
        sub.setShadowLayer(0, 0, 0, 0);
        sub.setPadding(dp(22), 0, dp(22), dp(10));
        card.addView(sub);

        View div = new View(a);
        div.setBackgroundColor(0x1FFFFFFF);
        card.addView(div, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        ScrollView sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout rows = new LinearLayout(a);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(dp(16), dp(10), dp(16), dp(16));

        List<Search.AppSearchEntry> allApps = Search.discoverAllSearchableApps(a);
        View firstRowView = null;
        for (final Search.AppSearchEntry entry : allApps) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setFocusable(true);
            row.setClickable(true);
            row.setPadding(dp(14), dp(9), dp(14), dp(9));

            GradientDrawable rbg = new GradientDrawable();
            rbg.setCornerRadius(dp(12));
            rbg.setColor(0x14FFFFFF);
            row.setBackground(rbg);

            LinearLayout textCol = new LinearLayout(a);
            textCol.setOrientation(LinearLayout.VERTICAL);
            TextView lbl = text(13.5f, Ui.font(a, "medium"), 1f);
            lbl.setText(entry.label);
            lbl.setTextColor(0xFFF4F4F6);
            lbl.setSingleLine(true);
            lbl.setShadowLayer(0, 0, 0, 0);
            textCol.addView(lbl);

            TextView meta = text(10.5f, Ui.font(a, "regular"), 0.62f);
            meta.setText((entry.hasApi
                    ? I18n.resourceString(a, R.string.settings_in_app_tab_api)
                    : I18n.resourceString(a, R.string.search_app_shortcut))
                    + " · " + entry.pkg);
            meta.setSingleLine(true);
            meta.setEllipsize(TextUtils.TruncateAt.END);
            meta.setShadowLayer(0, 0, 0, 0);
            textCol.addView(meta);

            row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            final TextView stateTv = text(12f, Ui.font(a, "semibold"), 1f);
            stateTv.setShadowLayer(0, 0, 0, 0);
            stateTv.setPadding(dp(10), dp(3), dp(10), dp(3));
            final GradientDrawable sbg = new GradientDrawable();
            sbg.setCornerRadius(dp(10));
            stateTv.setBackground(sbg);

            final Runnable paintState = () -> {
                boolean on = Search.isSearchAppEnabled(a, entry.pkg);
                boolean foc = row.isFocused();
                stateTv.setText(on
                        ? I18n.resourceString(a, R.string.status_on)
                        : I18n.resourceString(a, R.string.status_off));
                sbg.setColor(on ? 0xFF34C759 : (foc ? 0x33000000 : 0x26FFFFFF));
                stateTv.setTextColor(on ? 0xFFFFFFFF : (foc ? 0xFF111114 : 0xB8FFFFFF));
            };
            paintState.run();
            row.addView(stateTv);

            row.setOnFocusChangeListener((v, has) -> {
                rbg.setColor(has ? 0xF2FFFFFF : 0x14FFFFFF);
                lbl.setTextColor(has ? 0xFF111114 : 0xFFF4F4F6);
                meta.setTextColor(has ? 0x99111114 : 0x9EF4F4F6);
                paintState.run();
            });
            row.setOnClickListener(v -> {
                boolean next = !Search.isSearchAppEnabled(a, entry.pkg);
                Search.setSearchAppEnabled(a, entry.pkg, next);
                searchableApps = Search.discoverSearchableApps(a);
                inAppCache.clear();
                paintState.run();
                if (q().length() >= 2) changed();
            });

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(6);
            rows.addView(row, rlp);
            if (firstRowView == null) firstRowView = row;
        }
        if (allApps.isEmpty()) {
            TextView none = text(13f, Ui.font(a, "regular"), 0.65f);
            none.setText(I18n.resourceString(a, R.string.search_no_searchable_apps_tv));
            none.setPadding(dp(8), dp(16), dp(8), dp(16));
            rows.addView(none);
        }
        sv.addView(rows);
        card.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        s.addView(card, new FrameLayout.LayoutParams(panelW, panelH, Gravity.CENTER));
        layer.addView(s, match());
        sheet = s;
        s.setAlpha(0f);
        card.setScaleX(0.95f);
        card.setScaleY(0.95f);
        s.animate().alpha(1f).setDuration(180).start();
        card.animate().scaleX(1f).scaleY(1f).setDuration(200).setInterpolator(MainActivity.LIFT).start();
        if (firstRowView != null) firstRowView.requestFocus();
        else resetBtn.requestFocus();
    }

    // ---------------------------------------------------------------- How to Watch sheet

    void showSheet(Search.Title t, View from) {
        Search.remember(a, q());
        sheetReturn = from;
        FrameLayout s = new FrameLayout(a);
        s.setClickable(true);
        s.setBackgroundColor(0x66000000);
        s.setElevation(dp(36));
        s.setOnClickListener(v -> closeSheet());
        s.setFocusable(false);

        int panelW = Math.min(dp(780), Math.max(dp(520), host.screenW() - dp(72)));
        int panelH = Math.min(dp(448), Math.max(dp(340), host.screenH() - dp(60)));
        FrameLayout card = new FrameLayout(a);
        card.setClickable(true);
        card.setFocusable(false);
        card.setBackgroundColor(0xFF14161E);
        card.setOutlineProvider(roundedOutline(new float[]{dp(24)}));
        card.setClipToOutline(true);
        card.setElevation(dp(30));

        ImageView back = new ImageView(a);
        back.setScaleType(ImageView.ScaleType.CENTER_CROP);
        card.addView(back, match());
        View scrim = new View(a);
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xF012141C, 0xCC12141C, 0x4412141C}));
        card.addView(scrim, match());
        String art = !t.backdrop.isEmpty() ? t.backdrop : t.poster;
        if (!art.isEmpty()) load(back, art, Math.min(1280, panelW), null);

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        col.setPadding(dp(30), dp(28), dp(30), dp(24));
        TextView title = text(28, Ui.font(a, "display"), 1f);
        title.setText(t.title);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(title, new LinearLayout.LayoutParams(dp(480), ViewGroup.LayoutParams.WRAP_CONTENT));
        List<String> meta = new ArrayList<>();
        if (!t.year.isEmpty()) meta.add(t.year);
        meta.add(t.type.equals("tv")
                ? I18n.resourceString(a, R.string.text_series)
                : I18n.resourceString(a, R.string.text_movie));
        if (!t.genres.isEmpty()) meta.add(t.genres);
        if (t.rating > 0) meta.add(String.format(java.util.Locale.US, "IMDb %.1f", t.rating));
        TextView m = text(13, Ui.font(a, "medium"), 0.78f);
        m.setText(android.text.TextUtils.join("  \u00b7  ", meta));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = dp(6);
        col.addView(m, mlp);
        if (!t.overview.isEmpty()) {
            TextView o = text(13.5f, Ui.font(a, "regular"), 0.85f);
            o.setText(t.overview);
            o.setMaxLines(3);
            o.setEllipsize(TextUtils.TruncateAt.END);
            o.setLineSpacing(0, 1.15f);
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(dp(430), ViewGroup.LayoutParams.WRAP_CONTENT);
            olp.topMargin = dp(10);
            col.addView(o, olp);
        }
        TextView how = text(12, Ui.font(a, "semibold"), 0.72f);
        how.setText(I18n.resourceString(a, R.string.text_how_to_watch));
        how.setLetterSpacing(0.06f);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = dp(18);
        hlp.bottomMargin = dp(8);
        col.addView(how, hlp);
        List<View> buttons = new ArrayList<>();
        for (Search.Offer o : t.offers) {
            if (buttons.size() >= 4) break;
            View b = offerButton(t, o);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(360), dp(38));
            blp.bottomMargin = dp(8);
            col.addView(b, blp);
            buttons.add(b);
        }
        if (buttons.isEmpty()) {
            TextView none = text(14, Ui.font(a, "regular"), 0.7f);
            none.setText(I18n.resourceString(a, R.string.text_not_streaming_right_now));
            col.addView(none);
        }
        card.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        View border = new View(a);
        GradientDrawable bdr = new GradientDrawable();
        bdr.setCornerRadius(dp(24));
        bdr.setColor(Color.TRANSPARENT);
        bdr.setStroke(Math.max(1, dp(1f)), 0x33FFFFFF);
        border.setBackground(bdr);
        card.addView(border, match());

        s.addView(card, new FrameLayout.LayoutParams(panelW, panelH, Gravity.CENTER));
        layer.addView(s, match());
        sheet = s;
        s.setAlpha(0f);
        card.setScaleX(0.95f);
        card.setScaleY(0.95f);
        s.animate().alpha(1f).setDuration(200).start();
        card.animate().scaleX(1f).scaleY(1f).setDuration(210).setInterpolator(MainActivity.LIFT).start();
        if (!buttons.isEmpty()) buttons.get(0).requestFocus();
        else s.setFocusable(true);
        if (buttons.isEmpty()) s.requestFocus();
    }

    View offerButton(Search.Title t, Search.Offer o) {
        LinearLayout b = new LinearLayout(a);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setFocusable(true);
        b.setClickable(true);
        b.setPadding(dp(8), 0, dp(16), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(20));
        bg.setColor(0x33FFFFFF);
        b.setBackground(bg);
        ImageView logo = new ImageView(a);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        round(logo, dp(6));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(dp(26), dp(26));
        llp.rightMargin = dp(10);
        b.addView(logo, llp);
        if (!o.icon.isEmpty()) load(logo, o.icon, dp(26), null);
        else logo.setImageBitmap(Glyphs.get("present", dp(26), Color.WHITE));
        TextView name = text(15, Ui.font(a, "semibold"), 1f);
        name.setShadowLayer(0, 0, 0, 0);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        boolean have = o.installed();
        name.setText(I18n.resourceString(a, have ? R.string.search_open_in : R.string.search_get_app, o.service));
        b.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView kind = text(12, Ui.font(a, "medium"), 0.7f);
        kind.setShadowLayer(0, 0, 0, 0);
        String notInstalled = I18n.resourceString(a, R.string.text_not_installed);
        String kindLabel = o.label(a);
        kind.setText(have ? kindLabel : kindLabel.isEmpty() ? notInstalled : kindLabel + "  \u00b7  " + notInstalled);
        b.addView(kind);
        b.setOnFocusChangeListener((v, has) -> {
            bg.setColor(has ? Color.WHITE : 0x33FFFFFF);
            name.setTextColor(has ? 0xFF111114 : Color.WHITE);
            kind.setTextColor(has ? 0xFF111114 : Color.WHITE);
            v.animate().scaleX(has ? 1.05f : 1f).scaleY(has ? 1.05f : 1f).setDuration(180).setInterpolator(MainActivity.LIFT).start();
        });
        b.setPivotX(0);
        b.setOnClickListener(v -> {
            if (o.installed()) {
                host.noteLaunched(o.pkg);
                Search.open(a, t, o);
                host.onExternalLaunched();
            } else {
                Search.get(a, o);
                host.onExternalLaunched();
            }
        });
        return b;
    }

    void closeSheet() {
        FrameLayout s = sheet;
        sheet = null;
        if (s == null) return;
        s.animate().alpha(0f).setDuration(180).withEndAction(() -> layer.removeView(s)).start();
        if (sheetReturn != null && sheetReturn.isAttachedToWindow()) sheetReturn.requestFocus();
        else queryPill.requestFocus();
    }

    // ---------------------------------------------------------------- keys and lifecycle

    boolean dispatch(KeyEvent ev) {
        int k = ev.getKeyCode();
        boolean down = ev.getAction() == KeyEvent.ACTION_DOWN;
        if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) {
            if (!down) {
                if (sheet != null) {
                    closeSheet();
                } else if (queryEdit.isFocused()) {
                    hideSoftKeyboard();
                    queryPill.requestFocus();
                } else {
                    host.closeSearch();
                }
            }
            return true;
        }
        if (sheet != null) {
            return false;
        }
        if (k == KeyEvent.KEYCODE_SEARCH || k == KeyEvent.KEYCODE_VOICE_ASSIST) {
            if (!down && ev.getRepeatCount() == 0) {
                if (mic != null) mic.requestFocus();
                hideSoftKeyboard();
                listen();
            }
            return true;
        }
        View f = a.getCurrentFocus();
        if (f == null || !isInside(f, layer)) {
            if (down && (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN
                    || k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT
                    || k == KeyEvent.KEYCODE_DPAD_CENTER)) {
                queryPill.requestFocus();
                return true;
            }
        }

        // While actively editing inside the soft keyboard
        if (f == queryEdit) {
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) {
                    hideSoftKeyboard();
                    View target = firstTabOrResult();
                    if (target != null) target.requestFocus();
                    else queryPill.requestFocus();
                }
                return true;
            }
            return false;
        }

        // Focused on the clickable search box pill (keyboard closed)
        if (f == queryPill) {
            if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) {
                if (!down) openSoftKeyboard();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) {
                    View target = firstTabOrResult();
                    if (target != null) target.requestFocus();
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_LEFT) {
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down) {
                    View next = clearBtn.getVisibility() == View.VISIBLE ? clearBtn : (mic != null ? mic : sourcesBtn);
                    next.requestFocus();
                }
                return true;
            }
        }

        // Hardware keyboard typing while focus is elsewhere appends to queryEdit
        if (k == KeyEvent.KEYCODE_DEL) {
            if (down) backspace();
            return true;
        }
        if (down && k != KeyEvent.KEYCODE_DPAD_CENTER && k != KeyEvent.KEYCODE_ENTER) {
            int ch = ev.getUnicodeChar();
            if (ch > 0 && !Character.isISOControl(ch)) {
                type(String.valueOf((char) ch));
                return true;
            }
        }

        if (f == clearBtn || f == mic || f == sourcesBtn) {
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) {
                    View target = firstTabOrResult();
                    if (target != null) target.requestFocus();
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_UP) return true;
        }

        if (f != null && f.getParent() == tabRow) {
            if (k == KeyEvent.KEYCODE_DPAD_UP) {
                if (down) queryPill.requestFocus();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) {
                    View first = firstResult();
                    if (first != null) first.requestFocus();
                }
                return true;
            }
        }

        if (k == KeyEvent.KEYCODE_DPAD_UP && f != null && isInside(f, list) && f.getParent() == firstRow()) {
            if (down) {
                if (tabScroll.getVisibility() == View.VISIBLE && tabRow.getChildCount() > 0) {
                    tabRow.getChildAt(0).requestFocus();
                } else {
                    queryPill.requestFocus();
                }
            }
            return true;
        }
        return false;
    }

    LinearLayout firstRow() {
        for (int i = 0; i < list.getChildCount(); i++) {
            View c = list.getChildAt(i);
            if (c instanceof HorizontalScrollView) {
                LinearLayout row = (LinearLayout) ((HorizontalScrollView) c).getChildAt(0);
                if (row.getChildCount() > 0 && row.getChildAt(0).isFocusable()) return row;
            }
        }
        return null;
    }

    View firstResult() {
        LinearLayout r = firstRow();
        return r == null ? null : r.getChildAt(0);
    }

    void close() {
        hideSoftKeyboard();
        host.closeSearch();
    }

    void release() {
        closed = true;
        hideSoftKeyboard();
        if (recognizer != null) {
            recognizer.destroy();
            recognizer = null;
        }
        host.handler().removeCallbacks(fetch);
        Search.cancel();
        net.shutdownNow();
        img.shutdownNow();
        bitmaps.evictAll();
    }
}
