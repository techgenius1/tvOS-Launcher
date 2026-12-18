package com.techgenius.tvoslauncher;

import android.animation.ObjectAnimator;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Notifications column displayed on the left side of Home Screen Quick Settings
 * ({@link MainActivity#showControlCenter()}).
 */
final class NotificationsPanel {

    private final MainActivity host;
    private final int panelWidth;
    private final int maxHeight;
    private final boolean blurryBg;
    private final List<View> rightControlCells;
    private final List<View> sharedPickerCells;

    private final LinearLayout rootContainer;
    private final TextView countBadge;
    private final FrameLayout settingsBtn;
    private final TextView clearAllBtn;
    private final FrameLayout bodyHost;

    private final List<View> notifCards = new ArrayList<>();
    private final List<MediaWatchService.NotifItem> boundItems = new ArrayList<>();
    private final Map<String, Bitmap> iconCache = new HashMap<>();
    private View enableBtn;
    private ScrollView listScroll;
    private boolean detached;

    NotificationsPanel(
            MainActivity host,
            int panelWidth,
            int maxHeight,
            boolean blurryBg,
            List<View> rightControlCells,
            List<View> sharedPickerCells) {
        this.host = host;
        this.panelWidth = panelWidth;
        this.maxHeight = maxHeight;
        this.blurryBg = blurryBg;
        this.rightControlCells = rightControlCells;
        this.sharedPickerCells = sharedPickerCells;

        this.rootContainer = new LinearLayout(host);
        this.rootContainer.setOrientation(LinearLayout.VERTICAL);
        this.rootContainer.setClipChildren(false);
        this.rootContainer.setClipToPadding(false);
        I18n.keepLtr(host, this.rootContainer);

        // Header row
        LinearLayout header = new LinearLayout(host);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setClipChildren(false);
        header.setClipToPadding(false);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(12);

        ImageView bellIv = new ImageView(host);
        bellIv.setImageBitmap(Glyphs.get("bell", dp(18), 0xF2FFFFFF));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(18), dp(18));
        blp.rightMargin = dp(8);
        header.addView(bellIv, blp);

        TextView title = new TextView(host);
        title.setText(I18n.resourceString(host, R.string.notifications_title));
        title.setTextColor(0xF2FFFFFF);
        title.setTypeface(Ui.font(host, "semibold"));
        Ui.textSize(title, 16f);
        title.setShadowLayer(dp(8), 0, dp(2), 0x99000000);
        header.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        countBadge = new TextView(host);
        countBadge.setTextColor(0xE6FFFFFF);
        countBadge.setTypeface(Ui.font(host, "semibold"));
        Ui.textSize(countBadge, 11f);
        countBadge.setGravity(Gravity.CENTER);
        countBadge.setPadding(dp(7), dp(1), dp(7), dp(1));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setCornerRadius(dp(10));
        badgeBg.setColor(0x28FFFFFF);
        countBadge.setBackground(badgeBg);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = dp(8);
        header.addView(countBadge, clp);

        settingsBtn = new FrameLayout(host);
        settingsBtn.setFocusable(true);
        settingsBtn.setFocusableInTouchMode(true);
        settingsBtn.setClickable(true);
        settingsBtn.setContentDescription(I18n.resourceString(host, R.string.settings_notif_hidden_apps));
        final MainActivity.LiquidGlass gearGlass = new MainActivity.LiquidGlass(
                dp(14), 0x22FFFFFF, blurryBg ? host.glassSource : () -> null, host.screenW, host.screenH, host.unit)
                .adaptive().darker(blurryBg ? 0x52 : 0x3E);
        gearGlass.lens = dp(5);
        final GradientDrawable gearFocusBg = new GradientDrawable();
        gearFocusBg.setShape(GradientDrawable.OVAL);
        gearFocusBg.setColor(0xF7FFFFFF);
        final Bitmap gearIconNormal = Glyphs.get("gear", dp(19), 0xE6FFFFFF);
        final Bitmap gearIconFocus = Glyphs.get("gear", dp(19), 0xFF111318);
        final ImageView gearIv = new ImageView(host);
        gearIv.setImageBitmap(gearIconNormal);
        settingsBtn.addView(gearIv, new FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER));
        settingsBtn.setBackground(gearGlass);
        settingsBtn.setOnFocusChangeListener((v, has) -> {
            settingsBtn.setBackground(has ? gearFocusBg : gearGlass);
            gearIv.setImageBitmap(has ? gearIconFocus : gearIconNormal);
            v.animate().scaleX(has ? 1.12f : 1f).scaleY(has ? 1.12f : 1f)
                    .setDuration(150).setInterpolator(MainActivity.EASE).start();
        });
        settingsBtn.setOnClickListener(v -> {
            host.closeProfilePicker();
            host.returningFromSettings = true;
            Intent intent = new Intent(host, SettingsActivity.class)
                    .putExtra("page", "control_panel")
                    .putExtra("submenu", "cp_notif_hidden_apps");
            host.startActivity(intent);
        });
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(dp(28), dp(28));
        sblp.leftMargin = dp(8);
        header.addView(settingsBtn, sblp);

        View spacer = new View(host);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        clearAllBtn = new TextView(host);
        clearAllBtn.setText(I18n.resourceString(host, R.string.notifications_clear_all));
        clearAllBtn.setTextColor(0xE6FFFFFF);
        clearAllBtn.setTypeface(Ui.font(host, "semibold"));
        Ui.textSize(clearAllBtn, 12f);
        clearAllBtn.setFocusable(true);
        clearAllBtn.setClickable(true);
        clearAllBtn.setPadding(dp(13), dp(6), dp(13), dp(6));
        final MainActivity.LiquidGlass clearGlass = new MainActivity.LiquidGlass(
                dp(15), 0x22FFFFFF, blurryBg ? host.glassSource : () -> null, host.screenW, host.screenH, host.unit)
                .adaptive().darker(blurryBg ? 0x52 : 0x3E);
        clearGlass.lens = dp(5);
        final GradientDrawable clearFocusBg = new GradientDrawable();
        clearFocusBg.setCornerRadius(dp(15));
        clearFocusBg.setColor(0xF7FFFFFF);
        clearAllBtn.setBackground(clearGlass);
        clearAllBtn.setOnFocusChangeListener((v, has) -> {
            clearAllBtn.setBackground(has ? clearFocusBg : clearGlass);
            clearAllBtn.setTextColor(has ? 0xFF111318 : 0xE6FFFFFF);
            v.animate().scaleX(has ? 1.06f : 1f).scaleY(has ? 1.06f : 1f)
                    .setDuration(150).setInterpolator(MainActivity.EASE).start();
        });
        clearAllBtn.setOnClickListener(v -> {
            MediaWatchService.clearAllNotifications();
            refresh(false);
            focusRightFallback();
        });
        header.addView(clearAllBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rootContainer.addView(header, hlp);

        bodyHost = new FrameLayout(host);
        bodyHost.setClipChildren(false);
        bodyHost.setClipToPadding(false);
        rootContainer.addView(bodyHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        refresh(false);
    }

    View getRootView() {
        return rootContainer;
    }

    void detach() {
        detached = true;
        MediaWatchService.setNotificationsListener(null);
        notifCards.clear();
        boundItems.clear();
        iconCache.clear();
    }

    void refresh(boolean restoreFocusIfOwned) {
        if (detached) return;
        View currentFocus = host.getCurrentFocus();
        boolean focusWasOurs = isOwnedFocus(currentFocus);
        String focusedKey = null;
        boolean wasClearAll = (currentFocus == clearAllBtn);
        boolean wasSettingsBtn = (currentFocus == settingsBtn);
        int focusedIdx = notifCards.indexOf(currentFocus);
        if (focusedIdx >= 0 && focusedIdx < boundItems.size()) {
            focusedKey = boundItems.get(focusedIdx).key;
        }

        bodyHost.removeAllViews();
        notifCards.clear();
        boundItems.clear();
        enableBtn = null;
        listScroll = null;

        boolean hasPerm = MediaWatchService.granted(host);
        if (!hasPerm) {
            countBadge.setVisibility(View.GONE);
            clearAllBtn.setVisibility(View.GONE);
            buildAccessNeededCard();
            syncPickerCells();
            if (restoreFocusIfOwned && focusWasOurs) {
                if (wasSettingsBtn) settingsBtn.requestFocus();
                else if (enableBtn != null) enableBtn.requestFocus();
            }
            return;
        }

        List<MediaWatchService.NotifItem> items = MediaWatchService.getActiveNotificationsList(host);
        if (items.isEmpty() && !MediaWatchService.isListenerConnected()) {
            MediaWatchService.ensureSessionTracking(host);
        }

        if (items.isEmpty()) {
            countBadge.setVisibility(View.GONE);
            clearAllBtn.setVisibility(View.GONE);
            buildEmptyCard();
            syncPickerCells();
            if (restoreFocusIfOwned && focusWasOurs) {
                if (wasSettingsBtn) settingsBtn.requestFocus();
                else focusRightFallback();
            }
            return;
        }

        countBadge.setVisibility(View.VISIBLE);
        countBadge.setText(String.valueOf(items.size()));

        boolean anyClearable = false;
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).clearable) {
                anyClearable = true;
                break;
            }
        }
        clearAllBtn.setVisibility(anyClearable ? View.VISIBLE : View.GONE);

        final int maxListH = Math.max(dp(180), maxHeight - dp(46));
        final ScrollView sv = new ScrollView(host) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int maxSpec = MeasureSpec.makeMeasureSpec(maxListH, MeasureSpec.AT_MOST);
                super.onMeasure(widthMeasureSpec, maxSpec);
            }
        };
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.setFocusable(false);
        listScroll = sv;

        LinearLayout listBox = new LinearLayout(host);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setClipChildren(false);
        listBox.setClipToPadding(false);
        listBox.setPadding(dp(8), dp(6), dp(8), dp(12));

        for (int i = 0; i < items.size(); i++) {
            final MediaWatchService.NotifItem item = items.get(i);
            View card = buildNotificationCard(item, sv);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.topMargin = dp(10);
            listBox.addView(card, lp);
            notifCards.add(card);
            boundItems.add(item);
        }

        sv.addView(listBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bodyHost.addView(sv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        syncPickerCells();

        if (restoreFocusIfOwned && focusWasOurs) {
            if (wasSettingsBtn) {
                settingsBtn.requestFocus();
            } else if (wasClearAll && clearAllBtn.getVisibility() == View.VISIBLE) {
                clearAllBtn.requestFocus();
            } else if (focusedKey != null) {
                int matchIdx = -1;
                for (int i = 0; i < boundItems.size(); i++) {
                    if (focusedKey.equals(boundItems.get(i).key)) {
                        matchIdx = i;
                        break;
                    }
                }
                if (matchIdx >= 0) {
                    notifCards.get(matchIdx).requestFocus();
                } else if (!notifCards.isEmpty()) {
                    int clamped = Math.min(Math.max(0, focusedIdx), notifCards.size() - 1);
                    notifCards.get(clamped).requestFocus();
                } else {
                    focusRightFallback();
                }
            } else if (!notifCards.isEmpty()) {
                notifCards.get(0).requestFocus();
            } else {
                focusRightFallback();
            }
        }
    }

    private void buildAccessNeededCard() {
        LinearLayout card = new LinearLayout(host);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setPadding(dp(18), dp(18), dp(18), dp(18));
        MainActivity.LiquidGlass glass = new MainActivity.LiquidGlass(
                dp(22), 0x24FFFFFF, blurryBg ? host.glassSource : () -> null, host.screenW, host.screenH, host.unit)
                .adaptive().darker(blurryBg ? 0x59 : 0x45);
        glass.lens = dp(7);
        card.setBackground(glass);

        FrameLayout badge = new FrameLayout(host);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setShape(GradientDrawable.OVAL);
        badgeBg.setColor(0x28FFFFFF);
        badge.setBackground(badgeBg);
        ImageView iv = new ImageView(host);
        iv.setImageBitmap(Glyphs.get("bell", dp(20), 0xF0FFFFFF));
        badge.addView(iv, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(40), dp(40));
        blp.bottomMargin = dp(12);
        card.addView(badge, blp);

        TextView title = new TextView(host);
        title.setText(I18n.resourceString(host, R.string.notifications_access_needed));
        title.setTextColor(0xF2FFFFFF);
        title.setTypeface(Ui.font(host, "semibold"));
        Ui.textSize(title, 14.5f);
        card.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView desc = new TextView(host);
        desc.setText(I18n.resourceString(host, R.string.notifications_access_desc));
        desc.setTextColor(0xB0FFFFFF);
        desc.setTypeface(Ui.font(host, "regular"));
        Ui.textSize(desc, 12f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(5);
        dlp.bottomMargin = dp(14);
        card.addView(desc, dlp);

        TextView btn = new TextView(host);
        btn.setText(I18n.resourceString(host, R.string.notifications_enable_btn));
        btn.setTextColor(0xFFFFFFFF);
        btn.setTypeface(Ui.font(host, "semibold"));
        Ui.textSize(btn, 12.5f);
        btn.setGravity(Gravity.CENTER);
        btn.setFocusable(true);
        btn.setClickable(true);
        btn.setPadding(dp(16), dp(9), dp(16), dp(9));
        final MainActivity.LiquidGlass btnGlass = new MainActivity.LiquidGlass(
                dp(18), 0x2FFFFFFF, blurryBg ? host.glassSource : () -> null, host.screenW, host.screenH, host.unit)
                .adaptive().darker(blurryBg ? 0x45 : 0x35);
        final GradientDrawable btnFocusBg = new GradientDrawable();
        btnFocusBg.setCornerRadius(dp(18));
        btnFocusBg.setColor(0xF7FFFFFF);
        btn.setBackground(btnGlass);
        btn.setOnFocusChangeListener((v, has) -> {
            btn.setBackground(has ? btnFocusBg : btnGlass);
            btn.setTextColor(has ? 0xFF111318 : 0xFFFFFFFF);
            v.animate().scaleX(has ? 1.04f : 1f).scaleY(has ? 1.04f : 1f)
                    .setDuration(150).setInterpolator(MainActivity.EASE).start();
        });
        btn.setOnClickListener(v -> {
            host.closeProfilePicker();
            Perms.requestListener(host);
        });
        enableBtn = btn;
        card.addView(btn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        bodyHost.addView(card, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void buildEmptyCard() {
        LinearLayout card = new LinearLayout(host);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(18), dp(18), dp(18), dp(18));
        MainActivity.LiquidGlass glass = new MainActivity.LiquidGlass(
                dp(22), 0x1EFFFFFF, blurryBg ? host.glassSource : () -> null, host.screenW, host.screenH, host.unit)
                .adaptive().darker(blurryBg ? 0x59 : 0x45);
        glass.lens = dp(7);
        card.setBackground(glass);

        FrameLayout badge = new FrameLayout(host);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setShape(GradientDrawable.OVAL);
        badgeBg.setColor(0x1EFFFFFF);
        badge.setBackground(badgeBg);
        ImageView iv = new ImageView(host);
        iv.setImageBitmap(Glyphs.get("bell", dp(18), 0x80FFFFFF));
        badge.addView(iv, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(36), dp(36));
        blp.rightMargin = dp(12);
        card.addView(badge, blp);

        LinearLayout col = new LinearLayout(host);
        col.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(host);
        title.setText(I18n.resourceString(host, R.string.notifications_empty_title));
        title.setTextColor(0xD8FFFFFF);
        title.setTypeface(Ui.font(host, "semibold"));
        Ui.textSize(title, 13.5f);
        col.addView(title);

        TextView sub = new TextView(host);
        sub.setText(I18n.resourceString(host, R.string.notifications_empty_desc));
        sub.setTextColor(0x88FFFFFF);
        sub.setTypeface(Ui.font(host, "regular"));
        Ui.textSize(sub, 11.5f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(2);
        col.addView(sub, slp);

        card.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bodyHost.addView(card, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private View buildNotificationCard(final MediaWatchService.NotifItem item, final ScrollView sv) {
        final LinearLayout card = new LinearLayout(host);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.TOP);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setFocusable(true);
        card.setClickable(true);
        card.setClipChildren(false);
        card.setClipToPadding(false);

        final MainActivity.LiquidGlass glass = new MainActivity.LiquidGlass(
                dp(20), 0x24FFFFFF, blurryBg ? host.glassSource : () -> null, host.screenW, host.screenH, host.unit)
                .adaptive().darker(blurryBg ? 0x59 : 0x45);
        glass.lens = dp(7);
        final GradientDrawable focusBg = new GradientDrawable();
        focusBg.setCornerRadius(dp(20));
        focusBg.setColor(0xF7FFFFFF);
        card.setBackground(glass);

        // App icon badge
        ImageView iconIv = new ImageView(host);
        int iconSz = dp(34);
        Bitmap appSq = resolvePackageSquareIcon(item.pkg);
        if (appSq != null) {
            iconIv.setScaleType(ImageView.ScaleType.FIT_XY);
            iconIv.setImageDrawable(SceneHome.createSmoothSquircleDrawable(appSq, dp(9), 1.0f, 0xFF1C1E26));
        } else {
            GradientDrawable fallbackBg = new GradientDrawable();
            fallbackBg.setCornerRadius(dp(9));
            fallbackBg.setColor(0x2AFFFFFF);
            iconIv.setBackground(fallbackBg);
            iconIv.setScaleType(ImageView.ScaleType.CENTER);
            iconIv.setImageBitmap(Glyphs.get("bell", dp(18), 0xEBFFFFFF));
        }
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(iconSz, iconSz);
        ilp.topMargin = dp(2);
        card.addView(iconIv, ilp);

        // Text column
        LinearLayout textCol = new LinearLayout(host);
        textCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(12);

        // Meta row (App Name + Relative Time)
        LinearLayout metaRow = new LinearLayout(host);
        metaRow.setOrientation(LinearLayout.HORIZONTAL);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);

        final TextView appTv = new TextView(host);
        appTv.setText(item.appName != null ? item.appName : "");
        appTv.setTextColor(0x9EFFFFFF);
        appTv.setTypeface(Ui.font(host, "semibold"));
        Ui.textSize(appTv, 11f);
        appTv.setSingleLine(true);
        appTv.setEllipsize(TextUtils.TruncateAt.END);
        metaRow.addView(appTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView timeTv = new TextView(host);
        timeTv.setText(formatRelativeTime(item.postTime));
        timeTv.setTextColor(0x88FFFFFF);
        timeTv.setTypeface(Ui.font(host, "medium"));
        Ui.textSize(timeTv, 10.5f);
        timeTv.setSingleLine(true);
        LinearLayout.LayoutParams timeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        timeLp.leftMargin = dp(8);
        metaRow.addView(timeTv, timeLp);
        textCol.addView(metaRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final TextView titleTv;
        if (item.title != null && !item.title.isEmpty()) {
            titleTv = new TextView(host);
            titleTv.setText(item.title);
            titleTv.setTextColor(0xF5FFFFFF);
            titleTv.setTypeface(Ui.font(host, "semibold"));
            Ui.textSize(titleTv, 13.5f);
            titleTv.setMaxLines(1);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams ttlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ttlp.topMargin = dp(2);
            textCol.addView(titleTv, ttlp);
        } else {
            titleTv = null;
        }

        final TextView bodyTv;
        if (item.text != null && !item.text.isEmpty()) {
            bodyTv = new TextView(host);
            bodyTv.setText(item.text);
            bodyTv.setTextColor(0xC2FFFFFF);
            bodyTv.setTypeface(Ui.font(host, "regular"));
            Ui.textSize(bodyTv, 12f);
            bodyTv.setMaxLines(2);
            bodyTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams bdl = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bdl.topMargin = dp(2);
            textCol.addView(bodyTv, bdl);
        } else {
            bodyTv = null;
        }

        card.addView(textCol, tlp);

        card.setOnFocusChangeListener((v, has) -> {
            card.setBackground(has ? focusBg : glass);
            appTv.setTextColor(has ? 0x99111318 : 0x9EFFFFFF);
            timeTv.setTextColor(has ? 0x80111318 : 0x88FFFFFF);
            if (titleTv != null) titleTv.setTextColor(has ? 0xFF111318 : 0xF5FFFFFF);
            if (bodyTv != null) bodyTv.setTextColor(has ? 0xCC111318 : 0xC2FFFFFF);
            v.setTranslationZ(has ? dp(6) : 0);
            v.animate()
                    .scaleX(has ? 1.03f : 1f)
                    .scaleY(has ? 1.03f : 1f)
                    .setDuration(160)
                    .setInterpolator(MainActivity.EASE)
                    .start();
            if (has) {
                v.post(() -> {
                    int yTop = v.getTop() - dp(10);
                    int yBot = v.getBottom() + dp(14);
                    int curY = sv.getScrollY();
                    int h = sv.getHeight();
                    if (h > 0) {
                        if (yTop < curY) sv.smoothScrollTo(0, Math.max(0, yTop));
                        else if (yBot > curY + h) sv.smoothScrollTo(0, yBot - h);
                    }
                });
            }
        });

        card.setOnClickListener(v -> {
            host.closeProfilePicker();
            MediaWatchService.openNotification(host, item);
        });

        return card;
    }

    boolean isNotificationCardFocused(View v) {
        return v != null && notifCards.contains(v);
    }

    private void swipeDismissCard(final View card, final MediaWatchService.NotifItem item) {
        if (card == null || item == null) return;
        if (!item.clearable) {
            ObjectAnimator.ofFloat(card, "translationX",
                    0f, -dp(8), dp(6), -dp(4), 0f).setDuration(240).start();
            host.toast(I18n.resourceString(host, R.string.notifications_ongoing_toast));
            return;
        }
        if (Boolean.TRUE.equals(card.getTag())) return;
        card.setTag(Boolean.TRUE);
        card.animate()
                .translationX(-dp(84))
                .alpha(0f)
                .setDuration(150)
                .setInterpolator(MainActivity.EASE)
                .withEndAction(() -> dismissItem(item))
                .start();
    }

    private void dismissItem(MediaWatchService.NotifItem item) {
        if (item == null) return;
        if (!item.clearable) {
            host.toast(I18n.resourceString(host, R.string.notifications_ongoing_toast));
            return;
        }
        MediaWatchService.dismissNotification(item.key);
        refresh(true);
    }

    private Bitmap resolvePackageSquareIcon(String pkg) {
        if (pkg == null || pkg.isEmpty()) return null;
        if (iconCache.containsKey(pkg)) return iconCache.get(pkg);
        Bitmap bmp = null;
        for (MainActivity.AppEntry e : host.all.values()) {
            if (e != null && pkg.equals(e.pkg)) {
                bmp = host.sceneHome != null
                        ? host.sceneHome.getSquareAppIcon(e)
                        : SceneHome.resolveSquareAppIcon(host, e);
                break;
            }
        }
        if (bmp == null) {
            bmp = SceneHome.loadSquareAppLogoAsset(host, pkg);
        }
        if (bmp == null) {
            try {
                PackageManager pm = host.getPackageManager();
                Drawable raw = pm.getApplicationIcon(pkg);
                if (raw != null) {
                    MainActivity.AppEntry temp = new MainActivity.AppEntry();
                    temp.pkg = pkg;
                    temp.key = pkg;
                    temp.icon = raw;
                    temp.color = MainActivity.tintFrom(raw);
                    bmp = SceneHome.buildFullSquareIcon(temp);
                }
            } catch (Throwable ignored) {
            }
        }
        if (bmp != null) iconCache.put(pkg, bmp);
        return bmp;
    }

    private String formatRelativeTime(long postTime) {
        if (postTime <= 0L) return "";
        long diffMs = Math.max(0L, System.currentTimeMillis() - postTime);
        long mins = diffMs / 60_000L;
        if (mins < 1L) return I18n.resourceString(host, R.string.notifications_time_now);
        if (mins < 60L) return mins + "m";
        long hours = mins / 60L;
        if (hours < 24L) return hours + "h";
        long days = hours / 24L;
        return days + "d";
    }

    private boolean isOwnedFocus(View v) {
        if (v == null) return false;
        return v == settingsBtn || v == clearAllBtn || v == enableBtn || notifCards.contains(v);
    }

    private void syncPickerCells() {
        sharedPickerCells.clear();
        sharedPickerCells.addAll(rightControlCells);
        if (settingsBtn != null) sharedPickerCells.add(settingsBtn);
        if (enableBtn != null) sharedPickerCells.add(enableBtn);
        if (clearAllBtn.getVisibility() == View.VISIBLE) sharedPickerCells.add(clearAllBtn);
        sharedPickerCells.addAll(notifCards);
    }

    private void focusRightFallback() {
        if (!rightControlCells.isEmpty()) {
            rightControlCells.get(0).requestFocus();
        }
    }

    private static void visualCenter(View v, float[] out) {
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        out[0] = loc[0] + v.getWidth() * v.getScaleX() / 2f;
        out[1] = loc[1] + v.getHeight() * v.getScaleY() / 2f;
    }

    private void focusClosestRightTile(View from) {
        if (rightControlCells.isEmpty()) return;
        float[] fc = new float[2];
        if (from != null && from.isAttachedToWindow()) {
            visualCenter(from, fc);
        }
        int minLeft = Integer.MAX_VALUE;
        int[] loc = new int[2];
        for (View v : rightControlCells) {
            if (!v.isAttachedToWindow() || !v.isShown()) continue;
            v.getLocationOnScreen(loc);
            if (loc[0] < minLeft) minLeft = loc[0];
        }
        View bestEdge = null;
        float bestEdgeDy = Float.MAX_VALUE;
        View bestAny = null;
        float bestAnyDy = Float.MAX_VALUE;
        float[] vc = new float[2];
        for (View v : rightControlCells) {
            if (!v.isAttachedToWindow() || !v.isShown()) continue;
            v.getLocationOnScreen(loc);
            visualCenter(v, vc);
            float dy = Math.abs(vc[1] - fc[1]);
            if (dy < bestAnyDy) {
                bestAnyDy = dy;
                bestAny = v;
            }
            if (loc[0] <= minLeft + dp(20) && dy < bestEdgeDy) {
                bestEdgeDy = dy;
                bestEdge = v;
            }
        }
        View target = bestEdge != null ? bestEdge : bestAny;
        target = ControlPanelOverlay.redirectMediaEntry(from, target);
        if (target != null) target.requestFocus();
    }

    private void focusClosestLeftItem(View from) {
        if (enableBtn != null && enableBtn.isAttachedToWindow() && enableBtn.isShown()) {
            enableBtn.requestFocus();
            return;
        }
        if (!notifCards.isEmpty()) {
            float[] fc = new float[2];
            if (from != null && from.isAttachedToWindow()) {
                visualCenter(from, fc);
            }
            View best = null;
            float bestDy = Float.MAX_VALUE;
            float[] vc = new float[2];
            for (View card : notifCards) {
                if (!isVisibleInScrollViewport(card)) continue;
                visualCenter(card, vc);
                float dy = Math.abs(vc[1] - fc[1]);
                if (dy < bestDy) {
                    bestDy = dy;
                    best = card;
                }
            }
            if (best == null) best = notifCards.get(0);
            best.requestFocus();
            return;
        }
        if (clearAllBtn.getVisibility() == View.VISIBLE && clearAllBtn.isAttachedToWindow()) {
            clearAllBtn.requestFocus();
            return;
        }
        if (settingsBtn.isAttachedToWindow() && settingsBtn.isShown()) {
            settingsBtn.requestFocus();
        }
    }

    private void moveWithinRightPanel(View cur, int keyCode) {
        float[] curC = new float[2];
        visualCenter(cur, curC);
        float curH = cur.getHeight() * cur.getScaleY();
        float[] vc = new float[2];

        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            boolean goLeft = (keyCode == KeyEvent.KEYCODE_DPAD_LEFT);
            View sameRowBest = null;
            float bestDx = Float.MAX_VALUE;
            for (View v : rightControlCells) {
                if (v == cur || !v.isAttachedToWindow() || !v.isShown()) continue;
                visualCenter(v, vc);
                float vh = v.getHeight() * v.getScaleY();
                if (Math.abs(vc[1] - curC[1]) >= Math.max(curH, vh) * 0.55f) continue;
                float dx = goLeft ? (curC[0] - vc[0]) : (vc[0] - curC[0]);
                if (dx > dp(8) && dx < bestDx) {
                    bestDx = dx;
                    sameRowBest = v;
                }
            }
            if (sameRowBest != null) {
                sameRowBest = ControlPanelOverlay.redirectMediaEntry(cur, sameRowBest);
                if (sameRowBest != null) sameRowBest.requestFocus();
            } else if (goLeft) {
                focusClosestLeftItem(cur);
            }
            return;
        }

        boolean goUp = (keyCode == KeyEvent.KEYCODE_DPAD_UP);
        View best = null;
        float bestScore = Float.MAX_VALUE;
        for (View v : rightControlCells) {
            if (v == cur || !v.isAttachedToWindow() || !v.isShown()) continue;
            visualCenter(v, vc);
            float main = goUp ? (curC[1] - vc[1]) : (vc[1] - curC[1]);
            float cross = vc[0] - curC[0];
            if (main <= dp(8)) continue;
            float score = main + Math.abs(cross) * 2.2f;
            if (score < bestScore) {
                bestScore = score;
                best = v;
            }
        }
        if (best == null && goUp) {
            best = ControlPanelOverlay.findBottomRowClosest(rightControlCells, cur, curC[0], dp(24));
        }
        best = ControlPanelOverlay.redirectMediaEntry(cur, best);
        if (best != null) best.requestFocus();
    }

    boolean handleDpadKey(View focused, int keyCode) {
        if (focused == settingsBtn) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (clearAllBtn.getVisibility() == View.VISIBLE) clearAllBtn.requestFocus();
                else focusClosestRightTile(settingsBtn);
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (enableBtn != null) enableBtn.requestFocus();
                else if (!notifCards.isEmpty()) notifCards.get(0).requestFocus();
            }
            return true;
        }
        if (focused == enableBtn) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                settingsBtn.requestFocus();
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                focusClosestRightTile(focused);
            }
            return true;
        }
        if (focused == clearAllBtn) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                settingsBtn.requestFocus();
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && !notifCards.isEmpty()) {
                notifCards.get(0).requestFocus();
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                focusClosestRightTile(focused);
            }
            return true;
        }
        int idx = notifCards.indexOf(focused);
        if (idx >= 0) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                if (idx > 0) {
                    notifCards.get(idx - 1).requestFocus();
                } else if (clearAllBtn.getVisibility() == View.VISIBLE) {
                    clearAllBtn.requestFocus();
                } else {
                    settingsBtn.requestFocus();
                }
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (idx + 1 < notifCards.size()) {
                    notifCards.get(idx + 1).requestFocus();
                }
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (idx < boundItems.size()) {
                    swipeDismissCard(focused, boundItems.get(idx));
                }
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                focusClosestRightTile(focused);
            }
            return true;
        }
        if (rightControlCells.contains(focused)) {
            moveWithinRightPanel(focused, keyCode);
            return true;
        }
        focusRightFallback();
        return true;
    }

    boolean handleMenuOrDeleteKey(View focused, int keyCode) {
        if (keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_FORWARD_DEL) {
            int idx = notifCards.indexOf(focused);
            if (idx >= 0 && idx < boundItems.size()) {
                dismissItem(boundItems.get(idx));
                return true;
            }
        }
        return false;
    }

    static boolean isVisibleInScrollViewport(View v) {
        if (v == null || !v.isAttachedToWindow() || !v.isShown()) return false;
        android.view.ViewParent p = v.getParent();
        while (p instanceof View) {
            if (p instanceof ScrollView) {
                ScrollView sv = (ScrollView) p;
                int[] svLoc = new int[2];
                int[] vLoc = new int[2];
                sv.getLocationOnScreen(svLoc);
                v.getLocationOnScreen(vLoc);
                float cy = vLoc[1] + v.getHeight() / 2f;
                return cy >= svLoc[1] && cy <= svLoc[1] + sv.getHeight();
            }
            p = p.getParent();
        }
        return true;
    }

    private int dp(float val) {
        return Math.round(val * host.unit);
    }
}
