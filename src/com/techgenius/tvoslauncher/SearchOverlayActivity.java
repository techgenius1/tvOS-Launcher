package com.techgenius.tvoslauncher;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Translucent fullscreen Search overlay Activity so tvOS Launcher's Search (with native Android TV
 * keyboard, voice dictation, per-app tabs, and Searchable Apps filter) can be opened directly from
 * the Quick Settings Control Panel overlay or Button Mapper over ANY running app, without leaving
 * that app or returning to the Home Screen.
 */
public class SearchOverlayActivity extends Activity {

    static volatile Bitmap pendingBackdropBlur;
    private static WeakReference<SearchOverlayActivity> activeRef;

    final Handler handler = new Handler(Looper.getMainLooper());
    int screenW, screenH;
    float unit;
    Bitmap backdropBlur;
    MainActivity.LiquidGlass.Backdrop glassSource;
    Map<String, MainActivity.AppEntry> apps = new LinkedHashMap<>();
    List<Inputs.Input> inputs = new ArrayList<>();
    SearchPanel search;
    boolean closing;

    public static boolean isShowing() {
        SearchOverlayActivity inst = activeRef != null ? activeRef.get() : null;
        return inst != null && !inst.isFinishing() && !inst.isDestroyed();
    }

    public static void dismissActive() {
        SearchOverlayActivity inst = activeRef != null ? activeRef.get() : null;
        if (inst != null && !inst.isFinishing() && !inst.isDestroyed()) {
            inst.runOnUiThread(inst::finishImmediate);
        }
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(I18n.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        overridePendingTransition(0, 0);
        activeRef = new WeakReference<>(this);

        if (getWindow() != null) {
            getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            getWindow().setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                            | WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED);
        }

        Point sz = Ui.screen(this);
        screenW = sz.x;
        screenH = sz.y;
        unit = Ui.unit(this);

        Bitmap passed = pendingBackdropBlur;
        pendingBackdropBlur = null;
        if (passed != null && !passed.isRecycled()) {
            backdropBlur = passed;
        } else if (MainActivity.activeInstance != null
                && MainActivity.activeInstance.resumed
                && MainActivity.activeInstance.glassSource != null) {
            Bitmap homeBlur = MainActivity.activeInstance.glassSource.get();
            if (homeBlur != null && !homeBlur.isRecycled()) backdropBlur = homeBlur;
        }

        boolean blurryMode = ControlPanelOverlay.isBlurryBgMode(this);
        if (blurryMode && backdropBlur == null && Build.VERSION.SDK_INT >= 31 && getWindow() != null) {
            try {
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                WindowManager.LayoutParams wlp = getWindow().getAttributes();
                wlp.setBlurBehindRadius(Math.round(42 * unit));
                getWindow().setAttributes(wlp);
            } catch (Throwable ignored) { }
        }

        glassSource = () -> (backdropBlur != null && !backdropBlur.isRecycled()) ? backdropBlur : null;

        loadAppsAndInputs();

        search = new SearchPanel(this, new OverlayHost());
        I18n.keepLtr(this, search.layer);
        setContentView(search.layer);

        search.layer.setAlpha(0f);
        search.layer.animate().alpha(1f).setDuration(190).start();
        search.layer.post(() -> {
            if (search != null && !closing) {
                search.firstKey().requestFocus();
                handleIntentExtras(getIntent(), LaunchTrust.isInitialLaunchTrusted(this, getIntent()));
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        boolean trusted = LaunchTrust.isNewIntentTrusted(this, intent);
        if (!trusted) return;
        setIntent(intent);
        if (search != null && !closing) {
            handleIntentExtras(intent, true);
        }
    }

    private void handleIntentExtras(Intent intent, boolean trusted) {
        if (intent == null || search == null || !trusted) return;
        String q = intent.getStringExtra("q");
        if (q != null && !q.isEmpty()) {
            search.setQuery(q);
        }
        if (intent.getBooleanExtra("voice", false)) {
            if (search.mic != null) search.mic.requestFocus();
            search.listen();
        }
    }

    private void loadAppsAndInputs() {
        MainActivity main = MainActivity.activeInstance;
        if (main != null && main.all != null && !main.all.isEmpty()) {
            apps = new LinkedHashMap<>(main.all);
            inputs = main.inputs != null ? new ArrayList<>(main.inputs) : Inputs.list(this);
            return;
        }
        apps = new LinkedHashMap<>();
        try {
            PackageManager pm = getPackageManager();
            String selfPkg = getPackageName();
            String[] cats = {Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER};
            for (String cat : cats) {
                Intent probe = new Intent(Intent.ACTION_MAIN).addCategory(cat);
                List<ResolveInfo> list = pm.queryIntentActivities(probe, 0);
                if (list == null) continue;
                for (ResolveInfo ri : list) {
                    if (ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (pkg == null || pkg.equals(selfPkg) || apps.containsKey(pkg)) continue;
                    Intent launch = pm.getLeanbackLaunchIntentForPackage(pkg);
                    if (launch == null) launch = pm.getLaunchIntentForPackage(pkg);
                    if (launch == null) continue;
                    MainActivity.AppEntry e = new MainActivity.AppEntry();
                    e.key = pkg;
                    e.pkg = pkg;
                    CharSequence raw = ri.loadLabel(pm);
                    e.defaultLabel = raw != null && raw.length() > 0 ? raw.toString() : pkg;
                    e.label = MainActivity.getCustomAppName(this, e.key, e.pkg, e.defaultLabel);
                    try {
                        e.icon = ri.activityInfo.loadIcon(pm);
                    } catch (Throwable ignored) { }
                    try {
                        e.banner = ri.activityInfo.loadBanner(pm);
                    } catch (Throwable ignored) { }
                    e.launch = launch;
                    apps.put(pkg, e);
                }
            }
        } catch (Throwable ignored) { }
        try {
            inputs = Inputs.list(this);
        } catch (Throwable ignored) {
            inputs = new ArrayList<>();
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent ev) {
        MainActivity.navSound(this, ev);
        if (search != null && search.dispatch(ev)) return true;
        return super.dispatchKeyEvent(ev);
    }

    @Override
    public void onBackPressed() {
        finishOverlay();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == SearchPanel.REQ_VOICE && res == RESULT_OK && search != null) {
            search.onVoice(data);
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        if (req == SearchPanel.REQ_MIC && search != null) {
            boolean granted = grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED;
            search.onMicPermission(granted);
        }
    }

    void finishOverlay() {
        if (closing) return;
        closing = true;
        final SearchPanel sp = search;
        if (sp != null) {
            sp.hideSoftKeyboard();
            sp.layer.animate().alpha(0f).setDuration(150).withEndAction(() -> {
                sp.release();
                search = null;
                finish();
                overridePendingTransition(0, 0);
            }).start();
        } else {
            finish();
            overridePendingTransition(0, 0);
        }
    }

    void finishImmediate() {
        if (closing) return;
        closing = true;
        if (search != null) {
            search.release();
            search = null;
        }
        finish();
        overridePendingTransition(0, 0);
    }

    @Override
    protected void onDestroy() {
        if (search != null) {
            search.release();
            search = null;
        }
        SearchOverlayActivity cur = activeRef != null ? activeRef.get() : null;
        if (cur == this) activeRef = null;
        super.onDestroy();
    }

    private final class OverlayHost implements SearchPanel.Host {
        @Override public Handler handler() { return handler; }
        @Override public int screenW() { return screenW; }
        @Override public int screenH() { return screenH; }
        @Override public float unit() { return unit; }
        @Override public MainActivity.LiquidGlass.Backdrop glassSource() { return glassSource; }

        @Override
        public void addBackdrop(FrameLayout layer) {
            if (backdropBlur != null && !backdropBlur.isRecycled()) {
                ImageView bg = new ImageView(SearchOverlayActivity.this);
                bg.setScaleType(ImageView.ScaleType.FIT_XY);
                bg.setImageBitmap(backdropBlur);
                bg.setColorFilter(0x55000000, android.graphics.PorterDuff.Mode.SRC_OVER);
                layer.addView(bg, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            } else {
                View shade = new View(SearchOverlayActivity.this);
                shade.setBackgroundColor(0x88000000);
                layer.addView(shade, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
        }

        @Override public Map<String, MainActivity.AppEntry> apps() { return apps; }
        @Override public List<Inputs.Input> inputs() { return inputs; }

        @Override
        public List<Suggestions.Item> heroItems() {
            MainActivity main = MainActivity.activeInstance;
            return main != null ? main.heroItems : null;
        }

        @Override
        public void launchApp(View from, final MainActivity.AppEntry e) {
            if (e == null || e.launch == null) return;
            PinLock.guardAppLaunch(SearchOverlayActivity.this, e.pkg, e.label, () -> {
                noteLaunched(e.pkg);
                Intent i = new Intent(e.launch).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (Suggestions.start(SearchOverlayActivity.this, i)) {
                    finishImmediate();
                } else {
                    toast(I18n.resourceString(SearchOverlayActivity.this, R.string.message_cannot_open_app,
                            e.label != null ? e.label : ""));
                }
            });
        }

        @Override
        public void noteLaunched(String pkg) {
            if (pkg != null && MainActivity.activeInstance != null) {
                try {
                    MainActivity.activeInstance.noteLaunched(pkg);
                } catch (Throwable ignored) { }
            }
        }

        @Override
        public void onExternalLaunched() {
            finishImmediate();
        }

        @Override
        public void closeSearch() {
            finishOverlay();
        }

        @Override
        public void toast(String msg) {
            Toast.makeText(SearchOverlayActivity.this, msg, Toast.LENGTH_SHORT).show();
        }

        @Override
        public void openControlCenter() {
            final Context appCtx = getApplicationContext();
            finishImmediate();
            handler.postDelayed(() -> ControlPanelOverlay.show(appCtx), 180);
        }

        @Override
        public void openWeather() {
            finishImmediate();
            Intent i = new Intent(SearchOverlayActivity.this, MainActivity.class)
                    .putExtra("panel", "weather")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            Suggestions.start(SearchOverlayActivity.this, LaunchTrust.markInternal(i));
        }

        @Override
        public void openProfilePicker() {
            finishImmediate();
            Intent i = new Intent(SearchOverlayActivity.this, MainActivity.class)
                    .putExtra("panel", "profiles")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            Suggestions.start(SearchOverlayActivity.this, LaunchTrust.markInternal(i));
        }

        @Override
        public void openHomeSettings() {
            finishImmediate();
            Intent i = new Intent(SearchOverlayActivity.this, SettingsActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            Suggestions.start(SearchOverlayActivity.this, i);
        }

        @Override
        public void refreshHome() {
            finishImmediate();
            if (MainActivity.activeInstance != null) {
                MainActivity.activeInstance.runOnUiThread(() -> MainActivity.activeInstance.refreshAll());
            }
        }
    }
}
