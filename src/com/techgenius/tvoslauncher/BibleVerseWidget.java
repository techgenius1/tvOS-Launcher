package com.techgenius.tvoslauncher;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Daily Bible Verse widget ("Versículo del Día") for the Liquid Glass Home Dashboard.
 * Fetches the Spanish Verse of the Day from https://www.bible.com/es/verse-of-the-day
 * once per calendar day, caches it locally in SharedPreferences, and automatically
 * refreshes on day rollover, TV wake/resume, and midnight while attached.
 */
final class BibleVerseWidget {

    private static final String PREF = "home_dashboard_prefs";
    private static final String KEY_VERSE_DAY = "bible_verse_day";
    private static final String KEY_VERSE_REF = "bible_verse_ref";
    private static final String KEY_VERSE_TEXT = "bible_verse_text";
    private static final String KEY_VERSE_FETCH_TS = "bible_verse_fetch_ts";
    private static final String KEY_VERSE_STALE_RETRY = "bible_verse_stale_retry";
    private static final String VERSE_URL = "https://www.bible.com/es/verse-of-the-day";
    private static final long STALE_RETRY_MS = 60L * 60L * 1000L; // 1 hour retry if CDN hadn't flipped at midnight

    private static final ExecutorService IO = Ui.newIdlePool(1, 15L, "bible-io");
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean FETCHING = new AtomicBoolean(false);

    private static final Pattern META_OG_DESC_1 = Pattern.compile(
            "<meta[^>]+(?:property|name)\\s*=\\s*[\"']og:description[\"'][^>]+content\\s*=\\s*[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern META_OG_DESC_2 = Pattern.compile(
            "<meta[^>]+content\\s*=\\s*[\"']([^\"']+)[\"'][^>]+(?:property|name)\\s*=\\s*[\"']og:description[\"']",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REF_SPLIT = Pattern.compile(
            "^([1-3]?\\s*[A-Z\\u00C1\\u00C9\\u00CD\\u00D3\\u00DA\\u00DC\\u00D1]"
                    + "[A-Z\\u00C1\\u00C9\\u00CD\\u00D3\\u00DA\\u00DC\\u00D1a-z\\u00E1\\u00E9\\u00ED\\u00F3\\u00FA\\u00FC\\u00F1.\\s]{1,28}?"
                    + "\\s+\\d+:\\d+(?:[-\\u2013]\\d+)?)\\s+(.+)$");
    private static final Pattern HTML_NUM_ENTITY = Pattern.compile("&#(x?[0-9a-fA-F]+);");

    private BibleVerseWidget() {
    }

    static final class VerseData {
        final String ref;
        final String text;
        final String day;

        VerseData(String ref, String text, String day) {
            this.ref = ref != null ? ref : "";
            this.text = text != null ? text : "";
            this.day = day != null ? day : "";
        }

        boolean isValid() {
            return !text.trim().isEmpty();
        }
    }

    interface Callback {
        void onResult(VerseData data);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    private static int dp(Context c, float v) {
        return Math.max(1, Math.round(v * Ui.unit(c)));
    }

    private static String todayKey() {
        return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
    }

    private static String todayPretty(Context c) {
        return java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG, I18n.locale(c)).format(new Date());
    }

    private static long msUntilNextMidnight() {
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_YEAR, 1);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 20);
        cal.set(Calendar.MILLISECOND, 0);
        long delay = cal.getTimeInMillis() - System.currentTimeMillis();
        return Math.max(60_000L, delay);
    }

    static VerseData getCachedVerse(Context c) {
        SharedPreferences sp = prefs(c);
        String ref = sp.getString(KEY_VERSE_REF, "");
        String text = sp.getString(KEY_VERSE_TEXT, "");
        String day = sp.getString(KEY_VERSE_DAY, "");
        if (text == null || text.trim().isEmpty()) return null;
        return new VerseData(ref, text, day);
    }

    static boolean needsFetch(Context c) {
        SharedPreferences sp = prefs(c);
        VerseData cached = getCachedVerse(c);
        if (cached == null || !cached.isValid()) return true;
        String today = todayKey();
        if (!today.equals(cached.day)) return true;
        if (sp.getBoolean(KEY_VERSE_STALE_RETRY, false)) {
            long lastTs = sp.getLong(KEY_VERSE_FETCH_TS, 0L);
            if (System.currentTimeMillis() - lastTs >= STALE_RETRY_MS) {
                return true;
            }
        }
        return false;
    }

    static void fetchVerse(final Context c, final boolean force, final Callback cb) {
        final Context app = c.getApplicationContext();
        final String today = todayKey();
        if (!force && !needsFetch(app)) {
            final VerseData cached = getCachedVerse(app);
            MAIN.post(() -> cb.onResult(cached));
            return;
        }
        if (!force && !FETCHING.compareAndSet(false, true)) {
            return;
        }
        if (force) {
            FETCHING.set(true);
        }
        IO.execute(() -> {
            try {
                VerseData prev = getCachedVerse(app);
                VerseData fetched = fetchFromWeb(today);
                if (fetched != null && fetched.isValid()) {
                    // If the day rolled over but bible.com still served yesterday's verse
                    // (e.g. timezone offset right after midnight), allow a retry in 1 hour.
                    boolean sameAsPreviousDay = prev != null
                            && !today.equals(prev.day)
                            && fetched.text.equals(prev.text);
                    prefs(app).edit()
                            .putString(KEY_VERSE_DAY, fetched.day)
                            .putString(KEY_VERSE_REF, fetched.ref)
                            .putString(KEY_VERSE_TEXT, fetched.text)
                            .putLong(KEY_VERSE_FETCH_TS, System.currentTimeMillis())
                            .putBoolean(KEY_VERSE_STALE_RETRY, sameAsPreviousDay)
                            .apply();
                    final VerseData res = fetched;
                    MAIN.post(() -> cb.onResult(res));
                } else {
                    final VerseData fallback = getCachedVerse(app);
                    MAIN.post(() -> cb.onResult(fallback));
                }
            } finally {
                FETCHING.set(false);
            }
        });
    }

    private static VerseData fetchFromWeb(String today) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(VERSE_URL);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setUseCaches(false);
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("Cache-Control", "no-cache");
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 11; TV) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36");
            conn.setRequestProperty("Accept-Language", "es-ES,es;q=0.9");
            if (conn.getResponseCode() != 200) return null;

            StringBuilder sb = new StringBuilder(16384);
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                    // og:description is in <head>; stop reading once we pass </head> to keep memory tiny.
                    if (sb.length() > 32768 || line.contains("</head>")) break;
                }
            }

            String html = sb.toString();
            String raw = extractOgDescription(html);
            if (raw == null || raw.trim().isEmpty()) return null;

            String decoded = unescapeHtml(raw).trim().replaceAll("\\s+", " ");
            String ref = "";
            String text = decoded;
            Matcher m = REF_SPLIT.matcher(decoded);
            if (m.matches()) {
                ref = m.group(1).trim();
                text = m.group(2).trim();
            }
            return new VerseData(ref, text, today);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String extractOgDescription(String html) {
        Matcher m1 = META_OG_DESC_1.matcher(html);
        if (m1.find()) return m1.group(1);
        Matcher m2 = META_OG_DESC_2.matcher(html);
        if (m2.find()) return m2.group(1);
        return null;
    }

    private static String unescapeHtml(String s) {
        String out = s
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&");
        Matcher m = HTML_NUM_ENTITY.matcher(out);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String tok = m.group(1);
            try {
                int cp = (tok.startsWith("x") || tok.startsWith("X"))
                        ? Integer.parseInt(tok.substring(1), 16)
                        : Integer.parseInt(tok, 10);
                m.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(cp))));
            } catch (Throwable ignored) {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    // =========================================================================
    // WIDGET CARD & LIQUID GLASS MODAL
    // =========================================================================

    static View createBibleWidgetCard(final MainActivity host) {
        final FrameLayout card = HomeDashboard.createBaseGlassCard(host, 0xFFF59E0B);

        LinearLayout col = new LinearLayout(host);
        col.setOrientation(LinearLayout.VERTICAL);

        LinearLayout head = new LinearLayout(host);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(host);
        head.addView(dot, new LinearLayout.LayoutParams(dp(host, 6), dp(host, 6)));
        TextView headerTitle = new TextView(host);
        HomeDashboard.styleUnifiedWidgetHeader(host, dot, headerTitle, I18n.resourceString(host, R.string.widget_bible_title));
        head.addView(headerTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView badgeTv = new TextView(host);
        badgeTv.setText("\uD83D\uDCD6");
        badgeTv.setTextColor(0xD8FDE68A);
        badgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.0f);
        badgeTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        badgeTv.setSingleLine(true);
        badgeTv.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(badgeTv);

        col.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final TextView refTv = new TextView(host);
        refTv.setTextColor(0xFFFDE68A);
        refTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        refTv.setTypeface(Ui.font(host, "semibold"));
        refTv.setSingleLine(true);
        refTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(host, 4);
        col.addView(refTv, rlp);

        final TextView bodyTv = new TextView(host);
        bodyTv.setTextColor(0xF0FFFFFF);
        bodyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f);
        bodyTv.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        bodyTv.setMaxLines(3);
        bodyTv.setLineSpacing(dp(host, 1.5f), 1.0f);
        bodyTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(host, 2);
        col.addView(bodyTv, blp);

        card.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final VerseData[] latestRef = new VerseData[1];
        final Runnable applyUi = () -> {
            VerseData v = latestRef[0];
            if (v != null && v.isValid()) {
                refTv.setText(v.ref.isEmpty() ? I18n.resourceString(host, R.string.widget_bible_fallback_ref) : v.ref);
                refTv.setVisibility(View.VISIBLE);
                bodyTv.setText("\u201C" + v.text + "\u201D");
            } else {
                refTv.setVisibility(View.GONE);
                bodyTv.setText(I18n.resourceString(host, R.string.widget_bible_loading));
            }
        };

        final Runnable refreshCard = () -> {
            VerseData cached = getCachedVerse(host);
            if (cached != null && cached.isValid()) {
                latestRef[0] = cached;
                applyUi.run();
            }
            if (needsFetch(host)) {
                fetchVerse(host, false, data -> {
                    if (data != null && data.isValid()) {
                        latestRef[0] = data;
                        applyUi.run();
                    } else if (latestRef[0] == null) {
                        refTv.setVisibility(View.GONE);
                        bodyTv.setText(I18n.resourceString(host, R.string.widget_bible_offline));
                    }
                });
            }
        };

        // Schedule a single zero-CPU wakeup at next local midnight while the card is attached.
        final Runnable[] midnightTick = new Runnable[1];
        midnightTick[0] = () -> {
            refreshCard.run();
            MAIN.removeCallbacks(midnightTick[0]);
            MAIN.postDelayed(midnightTick[0], msUntilNextMidnight());
        };
        card.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                refreshCard.run();
                MAIN.removeCallbacks(midnightTick[0]);
                MAIN.postDelayed(midnightTick[0], msUntilNextMidnight());
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                MAIN.removeCallbacks(midnightTick[0]);
            }
        });

        // Register for in-place refresh on TV wake, onResume, and Home presses (just like Weather).
        HomeDashboard.registerCardRefresher(card, refreshCard);

        latestRef[0] = getCachedVerse(host);
        applyUi.run();
        refreshCard.run();

        card.setOnClickListener(v -> showBibleModal(host, latestRef[0], refreshCard));
        return card;
    }

    static void showBibleModal(final MainActivity host, VerseData initialData, final Runnable onUpdated) {
        final Dialog d = HomeDashboard.createNativeGlassDialog(host);
        final LinearLayout panel = HomeDashboard.createModalContainer(host, dp(host, 640));

        LinearLayout hdr = new LinearLayout(host);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setClipChildren(false);
        hdr.setClipToPadding(false);

        TextView titleTv = new TextView(host);
        titleTv.setText("\uD83D\uDCD6  " + I18n.resourceString(host, R.string.widget_bible_title));
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
        titleTv.setTypeface(Ui.font(host, "semibold"));
        titleTv.setSingleLine(true);
        hdr.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView refreshBtn = HomeDashboard.createActionPill(host, I18n.resourceString(host, R.string.text_refresh));
        LinearLayout.LayoutParams rblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rblp.setMarginEnd(dp(host, 8));
        hdr.addView(refreshBtn, rblp);

        TextView closeBtn = HomeDashboard.createActionPill(host, I18n.resourceString(host, R.string.text_close));
        closeBtn.setOnClickListener(v -> d.dismiss());
        hdr.addView(closeBtn);

        panel.addView(hdr, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView dateTv = new TextView(host);
        dateTv.setText(todayPretty(host));
        dateTv.setTextColor(0x99FFFFFF);
        dateTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(host, 4);
        panel.addView(dateTv, dlp);

        LinearLayout quoteBox = new LinearLayout(host);
        quoteBox.setOrientation(LinearLayout.VERTICAL);
        quoteBox.setPadding(dp(host, 20), dp(host, 18), dp(host, 20), dp(host, 18));
        GradientDrawable qBg = new GradientDrawable();
        qBg.setCornerRadius(dp(host, 16));
        qBg.setColor(0x1EFFFFFF);
        qBg.setStroke(dp(host, 1), 0x33FDE68A);
        quoteBox.setBackground(qBg);

        final TextView modalVerseTv = new TextView(host);
        modalVerseTv.setTextColor(0xFFFFFFFF);
        modalVerseTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        modalVerseTv.setTypeface(Typeface.create("serif", Typeface.NORMAL));
        modalVerseTv.setLineSpacing(dp(host, 5), 1.0f);
        quoteBox.addView(modalVerseTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final TextView modalRefTv = new TextView(host);
        modalRefTv.setTextColor(0xFFFDE68A);
        modalRefTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        modalRefTv.setTypeface(Ui.font(host, "semibold"));
        modalRefTv.setGravity(Gravity.END);
        LinearLayout.LayoutParams mrlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mrlp.topMargin = dp(host, 14);
        quoteBox.addView(modalRefTv, mrlp);

        ScrollView scroll = new ScrollView(host);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(quoteBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(host, 14);
        panel.addView(scroll, slp);

        TextView srcTv = new TextView(host);
        srcTv.setText(I18n.resourceString(host, R.string.widget_bible_source, "bible.com/es/verse-of-the-day"));
        srcTv.setTextColor(0x66FFFFFF);
        srcTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        LinearLayout.LayoutParams srclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srclp.topMargin = dp(host, 10);
        panel.addView(srcTv, srclp);

        final Runnable[] renderRef = new Runnable[1];
        final VerseData[] cur = new VerseData[] { initialData != null ? initialData : getCachedVerse(host) };
        renderRef[0] = () -> {
            VerseData v = cur[0];
            if (v != null && v.isValid()) {
                modalVerseTv.setText("\u201C" + v.text + "\u201D");
                modalRefTv.setText(v.ref.isEmpty() ? "" : "\u2014 " + v.ref);
            } else {
                modalVerseTv.setText(I18n.resourceString(host, R.string.widget_bible_load_failed));
                modalRefTv.setText("");
            }
        };
        renderRef[0].run();

        if (needsFetch(host)) {
            fetchVerse(host, false, fresh -> {
                if (fresh != null && fresh.isValid()) {
                    cur[0] = fresh;
                    renderRef[0].run();
                }
            });
        }

        refreshBtn.setOnClickListener(v -> {
            modalVerseTv.setText(I18n.resourceString(host, R.string.widget_bible_refreshing));
            modalRefTv.setText("");
            fetchVerse(host, true, fresh -> {
                if (fresh != null && fresh.isValid()) {
                    cur[0] = fresh;
                    if (onUpdated != null) onUpdated.run();
                }
                renderRef[0].run();
            });
        });

        HomeDashboard.presentNativeGlassDialog(host, d, panel);
        d.setOnDismissListener(dialog -> {
            HomeDashboard.clearActiveDialogRef(d);
            if (onUpdated != null) onUpdated.run();
        });
        closeBtn.requestFocus();
    }
}
