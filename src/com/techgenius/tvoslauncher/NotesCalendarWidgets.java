package com.techgenius.tvoslauncher;

import android.Manifest;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.CalendarContract;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Shared Notes (checklist + free-text memo) and Calendar (Android/Google Calendar + iCal .ics URL
 * + local household events) widgets for the Liquid Glass Home Dashboard.
 */
final class NotesCalendarWidgets {

    static final int REQ_CALENDAR_PERM = 7305;

    private static final String PREF = "home_dashboard_prefs";
    private static final String KEY_NOTES_TITLE = "notes_title";
    private static final String KEY_NOTES_ITEMS = "notes_items_json";
    private static final String KEY_NOTES_TEXT = "notes_free_text";

    private static final String KEY_CAL_LOCAL_EVENTS = "cal_local_events_json";
    private static final String KEY_CAL_ICAL_URL = "cal_ical_url";
    private static final String KEY_CAL_ICAL_CACHE = "cal_ical_cache_raw";
    private static final String KEY_CAL_ICAL_CACHE_TS = "cal_ical_cache_ts";

    private static final ExecutorService IO = Ui.newIdlePool(1, 15L, "notes-cal-io");
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private NotesCalendarWidgets() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    private static int dp(Context c, float v) {
        return Math.max(1, Math.round(v * Ui.unit(c)));
    }

    // =========================================================================
    // SHARED NOTES DATA MODEL
    // =========================================================================

    static final class NoteItem {
        String text;
        boolean done;

        NoteItem(String text, boolean done) {
            this.text = text != null ? text : "";
            this.done = done;
        }
    }

    static String getNotesTitle(Context c) {
        String s = prefs(c).getString(KEY_NOTES_TITLE, "").trim();
        return s.isEmpty() ? I18n.resourceString(c, R.string.text_dash_notes) : s;
    }

    static void setNotesTitle(Context c, String title) {
        prefs(c).edit().putString(KEY_NOTES_TITLE, title == null ? "" : title.trim()).apply();
    }

    static String getNotesFreeText(Context c) {
        return prefs(c).getString(KEY_NOTES_TEXT, "");
    }

    static void setNotesFreeText(Context c, String text) {
        prefs(c).edit().putString(KEY_NOTES_TEXT, text == null ? "" : text).apply();
    }

    static List<NoteItem> getNoteItems(Context c) {
        List<NoteItem> out = new ArrayList<>();
        String raw = prefs(c).getString(KEY_NOTES_ITEMS, "");
        if (raw == null || raw.isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String t = o.optString("t", "").trim();
                if (!t.isEmpty()) out.add(new NoteItem(t, o.optBoolean("d", false)));
            }
        } catch (Throwable ignored) { }
        return out;
    }

    static void saveNoteItems(Context c, List<NoteItem> items) {
        JSONArray arr = new JSONArray();
        if (items != null) {
            for (NoteItem it : items) {
                if (it == null || it.text == null || it.text.trim().isEmpty()) continue;
                try {
                    JSONObject o = new JSONObject();
                    o.put("t", it.text.trim());
                    o.put("d", it.done);
                    arr.put(o);
                } catch (Throwable ignored) { }
            }
        }
        prefs(c).edit().putString(KEY_NOTES_ITEMS, arr.toString()).apply();
    }

    // =========================================================================
    // SHARED NOTES WIDGET CARD & MODAL
    // =========================================================================

    static View createNotesWidgetCard(final MainActivity host) {
        final FrameLayout card = HomeDashboard.createBaseGlassCard(host, 0xFFFACC15);

        LinearLayout col = new LinearLayout(host);
        col.setOrientation(LinearLayout.VERTICAL);

        LinearLayout head = new LinearLayout(host);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(host);
        head.addView(dot, new LinearLayout.LayoutParams(dp(host, 6), dp(host, 6)));
        TextView headerTitle = new TextView(host);
        HomeDashboard.styleUnifiedWidgetHeader(host, dot, headerTitle, getNotesTitle(host));
        head.addView(headerTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView countTv = new TextView(host);
        countTv.setTextColor(0xA8FDE047);
        countTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.8f);
        countTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        countTv.setSingleLine(true);
        head.addView(countTv);

        col.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        List<NoteItem> items = getNoteItems(host);
        String freeText = getNotesFreeText(host).trim();

        int remaining = 0;
        List<String> previewLines = new ArrayList<>();
        for (NoteItem it : items) {
            if (!it.done) {
                remaining++;
                if (previewLines.size() < 3) previewLines.add("\u25CB  " + it.text);
            }
        }
        if (previewLines.size() < 3) {
            for (NoteItem it : items) {
                if (it.done && previewLines.size() < 3) {
                    previewLines.add("\u2713  " + it.text);
                }
            }
        }
        if (previewLines.size() < 3 && !freeText.isEmpty()) {
            for (String ln : freeText.split("\\r?\\n")) {
                String tr = ln.trim();
                if (!tr.isEmpty() && previewLines.size() < 3) {
                    previewLines.add(tr);
                }
            }
        }

        if (remaining > 0) {
            countTv.setText(I18n.resourceString(host, R.string.notes_remaining_count, remaining));
        } else if (!items.isEmpty()) {
            countTv.setText(I18n.resourceString(host, R.string.notes_all_done));
        } else {
            countTv.setText("📝");
        }

        if (previewLines.isEmpty()) {
            TextView emptyTv = new TextView(host);
            emptyTv.setText(I18n.resourceString(host, R.string.notes_empty_card));
            emptyTv.setTextColor(0x9EFFFFFF);
            emptyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            emptyTv.setMaxLines(3);
            emptyTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            elp.topMargin = dp(host, 6);
            col.addView(emptyTv, elp);
        } else {
            for (int i = 0; i < previewLines.size(); i++) {
                String line = previewLines.get(i);
                boolean isDone = line.startsWith("\u2713");
                TextView rowTv = new TextView(host);
                rowTv.setText(line);
                rowTv.setTextColor(isDone ? 0x7AFFFFFF : 0xF2FFFFFF);
                rowTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                rowTv.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
                rowTv.setSingleLine(true);
                rowTv.setEllipsize(TextUtils.TruncateAt.END);
                if (isDone) rowTv.setPaintFlags(rowTv.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.topMargin = i == 0 ? dp(host, 5) : dp(host, 2);
                col.addView(rowTv, rlp);
            }
        }

        card.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        card.setOnClickListener(v -> showNotesModal(host));
        return card;
    }

    static void showNotesModal(final MainActivity host) {
        final Dialog d = HomeDashboard.createNativeGlassDialog(host);
        final LinearLayout panel = HomeDashboard.createModalContainer(host, dp(host, 610));

        // Header: Title + Edit Title + Clear Done
        LinearLayout hdr = new LinearLayout(host);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setClipChildren(false);
        hdr.setClipToPadding(false);

        final TextView titleTv = new TextView(host);
        titleTv.setText("📝  " + getNotesTitle(host));
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        titleTv.setTypeface(Ui.font(host, "semibold"));
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        hdr.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView renameBtn = HomeDashboard.createActionPill(host, I18n.resourceString(host, R.string.text_rename_f9a6a6));
        LinearLayout.LayoutParams rblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rblp.setMarginEnd(dp(host, 8));
        hdr.addView(renameBtn, rblp);

        TextView clearDoneBtn = HomeDashboard.createActionPill(host, I18n.resourceString(host, R.string.notes_clear_done));
        hdr.addView(clearDoneBtn);

        panel.addView(hdr, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Add checklist item row: [EditText] [+ Add]
        LinearLayout addRow = new LinearLayout(host);
        addRow.setOrientation(LinearLayout.HORIZONTAL);
        addRow.setGravity(Gravity.CENTER_VERTICAL);
        addRow.setClipChildren(false);
        addRow.setClipToPadding(false);
        LinearLayout.LayoutParams arlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arlp.topMargin = dp(host, 12);
        arlp.bottomMargin = dp(host, 8);

        final Runnable[] updateLiftRef = new Runnable[1];

        final EditText addEt = new EditText(host);
        addEt.setHint(I18n.resourceString(host, R.string.notes_add_item_hint));
        addEt.setTextColor(Color.WHITE);
        addEt.setHintTextColor(0x78FFFFFF);
        addEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        addEt.setSingleLine(true);
        addEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        addEt.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        addEt.setPadding(dp(host, 14), dp(host, 9), dp(host, 14), dp(host, 9));
        GradientDrawable etBg = new GradientDrawable();
        etBg.setCornerRadius(dp(host, 12));
        etBg.setColor(0x1CFFFFFF);
        etBg.setStroke(dp(host, 1), 0x33FFFFFF);
        addEt.setBackground(etBg);
        addEt.setOnFocusChangeListener((v, has) -> {
            etBg.setStroke(dp(host, has ? 1.8f : 1f), has ? 0xFFFFFFFF : 0x33FFFFFF);
            etBg.setColor(has ? 0x2BFFFFFF : 0x1CFFFFFF);
            if (updateLiftRef[0] != null) updateLiftRef[0].run();
        });
        LinearLayout.LayoutParams etlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        etlp.setMarginEnd(dp(host, 10));
        addRow.addView(addEt, etlp);

        TextView addBtn = HomeDashboard.createActionPill(host, "+ " + I18n.resourceString(host, R.string.text_add));
        addRow.addView(addBtn);
        panel.addView(addRow, arlp);

        // Scrollable checklist + free-text memo
        final LinearLayout listBox = new LinearLayout(host);
        listBox.setOrientation(LinearLayout.VERTICAL);

        final List<NoteItem> items = getNoteItems(host);
        final LinearLayout itemsContainer = new LinearLayout(host);
        itemsContainer.setOrientation(LinearLayout.VERTICAL);
        itemsContainer.setClipChildren(false);
        itemsContainer.setClipToPadding(false);
        listBox.addView(itemsContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Free-text memo box
        TextView memoLbl = new TextView(host);
        memoLbl.setText(I18n.resourceString(host, R.string.notes_memo_header));
        memoLbl.setTextColor(0x99FFFFFF);
        memoLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        memoLbl.setTypeface(Ui.font(host, "semibold"));
        memoLbl.setLetterSpacing(0.06f);
        LinearLayout.LayoutParams mllp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mllp.topMargin = dp(host, 10);
        mllp.bottomMargin = dp(host, 6);
        listBox.addView(memoLbl, mllp);

        final EditText memoEt = new EditText(host);
        memoEt.setText(getNotesFreeText(host));
        memoEt.setHint(I18n.resourceString(host, R.string.notes_memo_hint));
        memoEt.setTextColor(0xF2FFFFFF);
        memoEt.setHintTextColor(0x66FFFFFF);
        memoEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        memoEt.setMinLines(2);
        memoEt.setMaxLines(3);
        memoEt.setGravity(Gravity.TOP | Gravity.START);
        memoEt.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        memoEt.setPadding(dp(host, 12), dp(host, 9), dp(host, 12), dp(host, 9));
        GradientDrawable memoBg = new GradientDrawable();
        memoBg.setCornerRadius(dp(host, 12));
        memoBg.setColor(0x16FFFFFF);
        memoBg.setStroke(dp(host, 1), 0x28FFFFFF);
        memoEt.setBackground(memoBg);
        memoEt.setOnFocusChangeListener((v, has) -> {
            memoBg.setStroke(dp(host, has ? 1.8f : 1f), has ? 0xFFFFFFFF : 0x28FFFFFF);
            memoBg.setColor(has ? 0x24FFFFFF : 0x16FFFFFF);
            if (updateLiftRef[0] != null) updateLiftRef[0].run();
        });
        listBox.addView(memoEt, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final ScrollView sv = HomeDashboard.addModalScrollList(host, panel, listBox, 188, 0);

        updateLiftRef[0] = () -> {
            if (panel.getHeight() <= 0) return;
            float targetY = 0f;
            if (memoEt.isFocused()) {
                int desiredTop = dp(host, 14);
                targetY = -Math.max(0, panel.getTop() - desiredTop);
                sv.post(() -> sv.fullScroll(View.FOCUS_DOWN));
            }
            panel.animate().translationY(targetY).setDuration(180).start();
        };

        final Runnable[] renderItems = new Runnable[1];
        renderItems[0] = () -> {
            itemsContainer.removeAllViews();
            if (items.isEmpty()) {
                TextView hint = new TextView(host);
                hint.setText(I18n.resourceString(host, R.string.notes_no_items));
                hint.setTextColor(0x78FFFFFF);
                hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                hint.setPadding(dp(host, 6), dp(host, 8), dp(host, 6), dp(host, 8));
                itemsContainer.addView(hint);
                return;
            }
            for (int i = 0; i < items.size(); i++) {
                final int idx = i;
                final NoteItem it = items.get(i);
                LinearLayout row = new LinearLayout(host);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setClipChildren(false);
                row.setClipToPadding(false);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = dp(host, 6);

                final LinearLayout toggleBtn = new LinearLayout(host);
                toggleBtn.setOrientation(LinearLayout.HORIZONTAL);
                toggleBtn.setGravity(Gravity.CENTER_VERTICAL);
                toggleBtn.setFocusable(true);
                toggleBtn.setClickable(true);
                toggleBtn.setPadding(dp(host, 12), dp(host, 8), dp(host, 12), dp(host, 8));
                final GradientDrawable tbg = new GradientDrawable();
                tbg.setCornerRadius(dp(host, 11));
                tbg.setColor(it.done ? 0x10FFFFFF : 0x1CFFFFFF);
                toggleBtn.setBackground(tbg);

                final TextView checkTv = new TextView(host);
                checkTv.setText(it.done ? "\u2713" : "\u25CB");
                checkTv.setTextColor(it.done ? 0xFF4ADE80 : 0xFFFACC15);
                checkTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                checkTv.setTypeface(Typeface.DEFAULT_BOLD);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(host, 22), ViewGroup.LayoutParams.WRAP_CONTENT);
                toggleBtn.addView(checkTv, clp);

                final TextView textTv = new TextView(host);
                textTv.setText(it.text);
                textTv.setTextColor(it.done ? 0x78FFFFFF : 0xFFF4F4F6);
                textTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
                if (it.done) textTv.setPaintFlags(textTv.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
                toggleBtn.addView(textTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                toggleBtn.setOnFocusChangeListener((v, has) -> {
                    tbg.setColor(has ? 0xF2FFFFFF : (it.done ? 0x10FFFFFF : 0x1CFFFFFF));
                    textTv.setTextColor(has ? 0xFF111114 : (it.done ? 0x78FFFFFF : 0xFFF4F4F6));
                });
                toggleBtn.setOnClickListener(v -> {
                    it.done = !it.done;
                    saveNoteItems(host, items);
                    renderItems[0].run();
                });

                LinearLayout.LayoutParams tblp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                tblp.setMarginEnd(dp(host, 8));
                row.addView(toggleBtn, tblp);

                TextView delBtn = HomeDashboard.createActionPill(host, "\u2715");
                delBtn.setPadding(dp(host, 11), dp(host, 7), dp(host, 11), dp(host, 7));
                delBtn.setOnClickListener(v -> {
                    if (idx >= 0 && idx < items.size()) {
                        items.remove(idx);
                        saveNoteItems(host, items);
                        renderItems[0].run();
                    }
                });
                row.addView(delBtn);

                itemsContainer.addView(row, rlp);
            }
        };
        renderItems[0].run();

        final Runnable doAdd = () -> {
            String txt = addEt.getText() != null ? addEt.getText().toString().trim() : "";
            if (txt.isEmpty()) return;
            items.add(0, new NoteItem(txt, false));
            saveNoteItems(host, items);
            addEt.setText("");
            renderItems[0].run();
        };
        addBtn.setOnClickListener(v -> doAdd.run());
        addEt.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO) {
                doAdd.run();
                return true;
            }
            return false;
        });

        clearDoneBtn.setOnClickListener(v -> {
            boolean removed = false;
            for (int i = items.size() - 1; i >= 0; i--) {
                if (items.get(i).done) {
                    items.remove(i);
                    removed = true;
                }
            }
            if (removed) {
                saveNoteItems(host, items);
                renderItems[0].run();
            }
        });

        renameBtn.setOnClickListener(v -> {
            EditText et = new EditText(host);
            et.setText(getNotesTitle(host));
            et.setSingleLine(true);
            AlertDialog ad = new AlertDialog.Builder(host, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(I18n.resourceString(host, R.string.notes_widget_title_dialog))
                    .setView(et)
                    .setPositiveButton(I18n.resourceString(host, R.string.text_save), (dlg, w) -> {
                        setNotesTitle(host, et.getText().toString());
                        titleTv.setText("📝  " + getNotesTitle(host));
                    })
                    .setNegativeButton(I18n.resourceString(host, R.string.text_cancel), null)
                    .show();
            Ui.setupDialogEditText(et, ad);
        });

        // Bottom Save & Close button
        LinearLayout footer = new LinearLayout(host);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END);
        footer.setClipChildren(false);
        footer.setClipToPadding(false);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = dp(host, 10);

        TextView saveBtn = HomeDashboard.createActionPill(host, I18n.resourceString(host, R.string.notes_save_and_close));
        saveBtn.setOnClickListener(v -> {
            setNotesFreeText(host, memoEt.getText() != null ? memoEt.getText().toString() : "");
            saveNoteItems(host, items);
            d.dismiss();
        });
        footer.addView(saveBtn);
        panel.addView(footer, flp);

        HomeDashboard.presentNativeGlassDialog(host, d, panel);
        // Register after presentNativeGlassDialog so pressing Back also persists edits & refreshes card.
        d.setOnDismissListener(dialog -> {
            HomeDashboard.clearActiveDialogRef(d);
            setNotesFreeText(host, memoEt.getText() != null ? memoEt.getText().toString() : "");
            saveNoteItems(host, items);
            HomeDashboard.refreshHostDashboardAndFocus(host, HomeDashboard.WIDGET_NOTES);
        });
        addEt.requestFocus();
    }

    // =========================================================================
    // CALENDAR DATA MODEL (Android CalendarContract + iCal .ics + Local Events)
    // =========================================================================

    static final class CalEvent {
        String id = "";
        String title = "";
        String location = "";
        String source = "local"; // "device", "ical", "lunar", "local"
        long startMs;
        boolean allDay;
    }

    static boolean hasCalendarPermission(Context c) {
        return c != null && c.checkSelfPermission(Manifest.permission.READ_CALENDAR)
                == PackageManager.PERMISSION_GRANTED;
    }

    static String getIcalUrl(Context c) {
        return prefs(c).getString(KEY_CAL_ICAL_URL, "").trim();
    }

    static void setIcalUrl(Context c, String url) {
        String clean = url == null ? "" : url.trim();
        if (clean.startsWith("webcal://")) {
            clean = "https://" + clean.substring("webcal://".length());
        }
        prefs(c).edit()
                .putString(KEY_CAL_ICAL_URL, clean)
                .remove(KEY_CAL_ICAL_CACHE_TS)
                .apply();
    }

    static List<CalEvent> getLocalEvents(Context c) {
        List<CalEvent> out = new ArrayList<>();
        String raw = prefs(c).getString(KEY_CAL_LOCAL_EVENTS, "");
        if (raw == null || raw.isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                CalEvent ev = new CalEvent();
                ev.id = o.optString("id", String.valueOf(i));
                ev.title = o.optString("title", "").trim();
                ev.startMs = o.optLong("startMs", 0L);
                ev.allDay = o.optBoolean("allDay", false);
                ev.source = "local";
                if (!ev.title.isEmpty() && ev.startMs > 0) out.add(ev);
            }
        } catch (Throwable ignored) { }
        return out;
    }

    static void addLocalEvent(Context c, String title, long startMs, boolean allDay) {
        List<CalEvent> list = getLocalEvents(c);
        CalEvent ev = new CalEvent();
        ev.id = "loc_" + System.currentTimeMillis();
        ev.title = title.trim();
        ev.startMs = startMs;
        ev.allDay = allDay;
        ev.source = "local";
        list.add(ev);
        saveLocalEvents(c, list);
    }

    static void deleteLocalEvent(Context c, String id) {
        List<CalEvent> list = getLocalEvents(c);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (id.equals(list.get(i).id)) list.remove(i);
        }
        saveLocalEvents(c, list);
    }

    private static void saveLocalEvents(Context c, List<CalEvent> list) {
        JSONArray arr = new JSONArray();
        for (CalEvent ev : list) {
            try {
                JSONObject o = new JSONObject();
                o.put("id", ev.id);
                o.put("title", ev.title);
                o.put("startMs", ev.startMs);
                o.put("allDay", ev.allDay);
                arr.put(o);
            } catch (Throwable ignored) { }
        }
        prefs(c).edit().putString(KEY_CAL_LOCAL_EVENTS, arr.toString()).apply();
    }

    private static long startOfTodayMs() {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    /** Loads merged upcoming events (today .. +14 days) from Android Calendar, iCal URL, and local events. */
    static List<CalEvent> loadUpcomingEventsSync(Context c, boolean forceRefreshIcal) {
        long startWin = startOfTodayMs();
        long endWin = startWin + 14L * 86_400_000L;
        List<CalEvent> merged = new ArrayList<>();

        // 1) Local household events
        for (CalEvent ev : getLocalEvents(c)) {
            if (ev.startMs >= startWin && ev.startMs <= endWin) {
                merged.add(ev);
            }
        }

        // 2) Android System / Google Calendar sync via CalendarContract.Instances
        if (hasCalendarPermission(c)) {
            Cursor cur = null;
            try {
                Uri.Builder builder = CalendarContract.Instances.CONTENT_URI.buildUpon();
                ContentUris.appendId(builder, startWin);
                ContentUris.appendId(builder, endWin);
                String[] proj = {
                    CalendarContract.Instances.EVENT_ID,
                    CalendarContract.Instances.TITLE,
                    CalendarContract.Instances.BEGIN,
                    CalendarContract.Instances.ALL_DAY,
                    CalendarContract.Instances.EVENT_LOCATION
                };
                cur = c.getContentResolver().query(
                        builder.build(), proj, null, null, CalendarContract.Instances.BEGIN + " ASC");
                if (cur != null) {
                    int count = 0;
                    while (cur.moveToNext() && count < 40) {
                        String title = cur.isNull(1) ? "" : cur.getString(1);
                        if (title == null || title.trim().isEmpty()) continue;
                        long begin = cur.getLong(2);
                        boolean allDay = cur.getInt(3) != 0;
                        // All-day events in CalendarContract are stored in UTC midnight; adjust to local date start
                        if (allDay) {
                            begin = utcMidnightToLocalMidnight(begin);
                        }
                        if (begin < startWin || begin > endWin) continue;
                        CalEvent ev = new CalEvent();
                        ev.id = "dev_" + cur.getLong(0) + "_" + begin;
                        ev.title = title.trim();
                        ev.startMs = begin;
                        ev.allDay = allDay;
                        ev.location = cur.isNull(4) ? "" : (cur.getString(4) != null ? cur.getString(4).trim() : "");
                        ev.source = "device";
                        merged.add(ev);
                        count++;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (cur != null) {
                    try { cur.close(); } catch (Throwable ignored) { }
                }
            }
        }

        // 3) Optional iCal (.ics) URL sync (Google Calendar Secret iCal, Apple iCloud, Nextcloud, Home Assistant)
        String icalUrl = getIcalUrl(c);
        if (!icalUrl.isEmpty()) {
            String icsBody = fetchOrCachedIcal(c, icalUrl, forceRefreshIcal);
            if (icsBody != null && !icsBody.isEmpty()) {
                merged.addAll(parseIcalEvents(icsBody, startWin, endWin));
            }
        }

        // 4) Vietnamese lunar & public milestones when Vietnamese UI language is active
        if (I18n.LANG_VI.equals(I18n.getLang(c))) {
            for (LunarCalendar.Milestone m : LunarCalendar.upcomingMilestones(startWin, 14)) {
                CalEvent ev = new CalEvent();
                ev.id = m.id;
                ev.title = m.title;
                ev.startMs = m.dayStartMs;
                ev.allDay = true;
                ev.source = "lunar";
                merged.add(ev);
            }
        }

        Collections.sort(merged, new Comparator<CalEvent>() {
            @Override
            public int compare(CalEvent a, CalEvent b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
        return merged;
    }

    private static long utcMidnightToLocalMidnight(long utcMs) {
        Calendar utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        utc.setTimeInMillis(utcMs);
        Calendar loc = Calendar.getInstance();
        loc.set(utc.get(Calendar.YEAR), utc.get(Calendar.MONTH), utc.get(Calendar.DAY_OF_MONTH), 0, 0, 0);
        loc.set(Calendar.MILLISECOND, 0);
        return loc.getTimeInMillis();
    }

    private static String fetchOrCachedIcal(Context c, String urlStr, boolean force) {
        SharedPreferences sp = prefs(c);
        long age = System.currentTimeMillis() - sp.getLong(KEY_CAL_ICAL_CACHE_TS, 0L);
        String cached = sp.getString(KEY_CAL_ICAL_CACHE, "");
        if (!force && !cached.isEmpty() && age < 30L * 60_000L) {
            return cached;
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(7000);
            conn.setRequestProperty("User-Agent", "tvOSLauncher/2.2");
            if (conn.getResponseCode() == 200) {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8), 8192)) {
                    String line;
                    while ((line = br.readLine()) != null && sb.length() < 512_000) {
                        sb.append(line).append('\n');
                    }
                }
                String res = sb.toString();
                sp.edit().putString(KEY_CAL_ICAL_CACHE, res)
                        .putLong(KEY_CAL_ICAL_CACHE_TS, System.currentTimeMillis()).apply();
                return res;
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return cached;
    }

    private static List<CalEvent> parseIcalEvents(String ics, long startWin, long endWin) {
        List<CalEvent> out = new ArrayList<>();
        // Unfold RFC 5545 folded lines (\r\n + space/tab)
        String unfolded = ics.replaceAll("\\r?\\n[ \\t]", "");
        String[] lines = unfolded.split("\\r?\\n");
        boolean inEvent = false;
        String summary = "", dtStart = "", location = "";
        for (String raw : lines) {
            String line = raw.trim();
            if ("BEGIN:VEVENT".equalsIgnoreCase(line)) {
                inEvent = true;
                summary = "";
                dtStart = "";
                location = "";
            } else if ("END:VEVENT".equalsIgnoreCase(line)) {
                if (inEvent && !summary.isEmpty() && !dtStart.isEmpty()) {
                    long[] parsed = parseIcalDate(dtStart);
                    if (parsed != null && parsed[0] >= startWin && parsed[0] <= endWin) {
                        CalEvent ev = new CalEvent();
                        ev.id = "ics_" + parsed[0] + "_" + summary.hashCode();
                        ev.title = unescapeIcal(summary);
                        ev.location = unescapeIcal(location);
                        ev.startMs = parsed[0];
                        ev.allDay = parsed[1] == 1L;
                        ev.source = "ical";
                        out.add(ev);
                    }
                }
                inEvent = false;
            } else if (inEvent) {
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String key = line.substring(0, colon).toUpperCase(Locale.ROOT);
                String val = line.substring(colon + 1).trim();
                if (key.equals("SUMMARY") || key.startsWith("SUMMARY;")) {
                    summary = val;
                } else if (key.equals("DTSTART") || key.startsWith("DTSTART;")) {
                    dtStart = val;
                } else if (key.equals("LOCATION") || key.startsWith("LOCATION;")) {
                    location = val;
                }
            }
        }
        return out;
    }

    private static String unescapeIcal(String s) {
        if (s == null) return "";
        return s.replace("\\n", " ").replace("\\,", ",").replace("\\;", ";").replace("\\\\", "\\").trim();
    }

    /** Returns { epochMs, isAllDay (1 or 0) } or null. */
    private static long[] parseIcalDate(String val) {
        if (val == null || val.length() < 8) return null;
        try {
            if (val.length() == 8 && !val.contains("T")) {
                SimpleDateFormat df = new SimpleDateFormat("yyyyMMdd", Locale.US);
                Date d = df.parse(val);
                return d != null ? new long[]{d.getTime(), 1L} : null;
            }
            boolean utc = val.endsWith("Z");
            String clean = utc ? val.substring(0, val.length() - 1) : val;
            if (clean.length() >= 15) {
                SimpleDateFormat df = new SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US);
                if (utc) df.setTimeZone(TimeZone.getTimeZone("UTC"));
                Date d = df.parse(clean.substring(0, 15));
                return d != null ? new long[]{d.getTime(), 0L} : null;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static String formatEventShortWhen(Context c, CalEvent ev) {
        long today = startOfTodayMs();
        long tomorrow = today + 86_400_000L;
        long dayAfter = tomorrow + 86_400_000L;
        Locale loc = I18n.locale(c);
        SimpleDateFormat tf = new SimpleDateFormat(Scenes.isClock24h(c) ? "HH:mm" : "h:mm a", loc);
        SimpleDateFormat df = new SimpleDateFormat("EEE d", loc);

        if (ev.startMs >= today && ev.startMs < tomorrow) {
            return ev.allDay ? I18n.resourceString(c, R.string.cal_today) : tf.format(new Date(ev.startMs));
        }
        if (ev.startMs >= tomorrow && ev.startMs < dayAfter) {
            return I18n.resourceString(c, R.string.cal_tomorrow_short) + (ev.allDay ? "" : " " + tf.format(new Date(ev.startMs)));
        }
        return df.format(new Date(ev.startMs)) + (ev.allDay ? "" : " " + tf.format(new Date(ev.startMs)));
    }

    // =========================================================================
    // CALENDAR WIDGET CARD & MODAL
    // =========================================================================

    static View createCalendarWidgetCard(final MainActivity host) {
        final FrameLayout card = HomeDashboard.createBaseGlassCard(host, 0xFF60A5FA);

        LinearLayout rootRow = new LinearLayout(host);
        rootRow.setOrientation(LinearLayout.HORIZONTAL);
        rootRow.setGravity(Gravity.CENTER_VERTICAL);

        // Left Apple-Calendar style day badge
        LinearLayout dayBadge = new LinearLayout(host);
        dayBadge.setOrientation(LinearLayout.VERTICAL);
        dayBadge.setGravity(Gravity.CENTER_HORIZONTAL);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setCornerRadius(dp(host, 10));
        badgeBg.setColor(0x20FFFFFF);
        badgeBg.setStroke(dp(host, 0.8f), 0x33FFFFFF);
        dayBadge.setBackground(badgeBg);
        dayBadge.setOutlineProvider(host.roundedOutline(new float[]{dp(host, 10)}));
        dayBadge.setClipToOutline(true);

        Date now = new Date();
        Locale loc = I18n.locale(host);
        TextView dowTv = new TextView(host);
        dowTv.setText(new SimpleDateFormat("EEE", loc).format(now).toUpperCase(loc));
        dowTv.setTextColor(Color.WHITE);
        dowTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f);
        dowTv.setTypeface(Ui.font(host, "semibold"));
        dowTv.setGravity(Gravity.CENTER);
        dowTv.setBackgroundColor(0xD9EF4444);
        dowTv.setPadding(0, dp(host, 2), 0, dp(host, 2));
        dayBadge.addView(dowTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView domTv = new TextView(host);
        domTv.setText(new SimpleDateFormat("d", loc).format(now));
        domTv.setTextColor(Color.WHITE);
        domTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f);
        domTv.setTypeface(Ui.font(host, "semibold"));
        domTv.setGravity(Gravity.CENTER);
        dayBadge.addView(domTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        if (I18n.LANG_VI.equals(I18n.getLang(host))) {
            domTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
            domTv.setIncludeFontPadding(false);
            LunarCalendar.LunarDate ld = LunarCalendar.today();
            TextView lunarTv = new TextView(host);
            lunarTv.setText(ld.shortDayMonth() + " \u00c2L");
            boolean specialDay = (ld.day == 1 || ld.day == 15);
            lunarTv.setTextColor(specialDay ? 0xFFFDE68A : 0xCCFFFFFF);
            lunarTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 7.5f);
            lunarTv.setTypeface(Ui.font(host, specialDay ? "semibold" : "regular"));
            lunarTv.setGravity(Gravity.CENTER);
            lunarTv.setSingleLine(true);
            lunarTv.setIncludeFontPadding(false);
            lunarTv.setPadding(0, 0, 0, dp(host, 2));
            dayBadge.addView(lunarTv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        rootRow.addView(dayBadge, new LinearLayout.LayoutParams(dp(host, 48), dp(host, 56)));

        // Right column: Header + upcoming events
        final LinearLayout col = new LinearLayout(host);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colp.leftMargin = dp(host, 10);

        LinearLayout head = new LinearLayout(host);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(host);
        head.addView(dot, new LinearLayout.LayoutParams(dp(host, 6), dp(host, 6)));
        TextView headerTitle = new TextView(host);
        HomeDashboard.styleUnifiedWidgetHeader(host, dot, headerTitle, I18n.resourceString(host, R.string.text_dash_calendar));
        head.addView(headerTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView badgeTv = new TextView(host);
        badgeTv.setTextColor(0xA893C5FD);
        badgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f);
        badgeTv.setSingleLine(true);
        head.addView(badgeTv);
        col.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final LinearLayout linesBox = new LinearLayout(host);
        linesBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lblp.topMargin = dp(host, 4);
        col.addView(linesBox, lblp);

        rootRow.addView(col, colp);
        card.addView(rootRow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final Runnable bindEmpty = () -> {
            linesBox.removeAllViews();
            TextView tv = new TextView(host);
            tv.setText(I18n.resourceString(host, R.string.cal_empty_card));
            tv.setTextColor(0x9EFFFFFF);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
            tv.setMaxLines(2);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            linesBox.addView(tv);
        };
        bindEmpty.run();

        final Context appCtx = host.getApplicationContext();
        IO.execute(() -> {
            final List<CalEvent> events = loadUpcomingEventsSync(appCtx, false);
            MAIN.post(() -> {
                if (!card.isAttachedToWindow() && host.isFinishing()) return;
                linesBox.removeAllViews();
                if (events.isEmpty()) {
                    badgeTv.setText("");
                    bindEmpty.run();
                    return;
                }
                long tmrw = startOfTodayMs() + 86_400_000L;
                int todayCount = 0;
                for (CalEvent ev : events) {
                    if (ev.startMs < tmrw) todayCount++;
                }
                badgeTv.setText(todayCount > 0
                        ? I18n.resourceString(host, R.string.cal_badge_today, todayCount)
                        : I18n.resourceString(host, R.string.cal_badge_upcoming, events.size()));
                int max = Math.min(3, events.size());
                for (int i = 0; i < max; i++) {
                    CalEvent ev = events.get(i);
                    TextView rowTv = new TextView(host);
                    rowTv.setText(formatEventShortWhen(host, ev) + "  ·  " + ev.title);
                    rowTv.setTextColor(i == 0 ? Color.WHITE : 0xCCFFFFFF);
                    rowTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                    rowTv.setSingleLine(true);
                    rowTv.setEllipsize(TextUtils.TruncateAt.END);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (i > 0) rlp.topMargin = dp(host, 2);
                    linesBox.addView(rowTv, rlp);
                }
            });
        });

        card.setOnClickListener(v -> showCalendarModal(host));
        return card;
    }

    static void showCalendarModal(final MainActivity host) {
        final Dialog d = HomeDashboard.createNativeGlassDialog(host);
        final LinearLayout panel = HomeDashboard.createModalContainer(host, dp(host, 640));

        LinearLayout hdr = new LinearLayout(host);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setClipChildren(false);
        hdr.setClipToPadding(false);

        Locale loc = I18n.locale(host);
        String todayStr = new SimpleDateFormat("EEEE, d MMM", loc).format(new Date());
        TextView titleTv = new TextView(host);
        String lunarSuffix = I18n.LANG_VI.equals(I18n.getLang(host))
                ? ("  \u00b7  " + LunarCalendar.today().formatLong())
                : "";
        titleTv.setText("📅  " + I18n.resourceString(host, R.string.text_dash_calendar) + "  ·  " + todayStr + lunarSuffix);
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        titleTv.setTypeface(Ui.font(host, "semibold"));
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        hdr.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtn = HomeDashboard.createActionPill(host, I18n.resourceString(host, R.string.text_close));
        closeBtn.setOnClickListener(v -> d.dismiss());
        hdr.addView(closeBtn);
        panel.addView(hdr, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Action pills row: [+ Add Event] [Google / Device Calendar] [iCal URL]
        LinearLayout actionsRow = new LinearLayout(host);
        actionsRow.setOrientation(LinearLayout.HORIZONTAL);
        actionsRow.setGravity(Gravity.CENTER_VERTICAL);
        actionsRow.setClipChildren(false);
        actionsRow.setClipToPadding(false);
        LinearLayout.LayoutParams arlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arlp.topMargin = dp(host, 12);
        arlp.bottomMargin = dp(host, 12);

        TextView addEvBtn = HomeDashboard.createActionPill(host, "+ " + I18n.resourceString(host, R.string.cal_add_event));
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p1.setMarginEnd(dp(host, 8));
        actionsRow.addView(addEvBtn, p1);

        boolean permGranted = hasCalendarPermission(host);
        TextView syncBtn = HomeDashboard.createActionPill(host, permGranted
                ? I18n.resourceString(host, R.string.cal_google_synced)
                : I18n.resourceString(host, R.string.cal_sync_google));
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p2.setMarginEnd(dp(host, 8));
        actionsRow.addView(syncBtn, p2);

        String icalUrl = getIcalUrl(host);
        TextView icalBtn = HomeDashboard.createActionPill(host, icalUrl.isEmpty()
                ? I18n.resourceString(host, R.string.cal_ical_url_btn)
                : I18n.resourceString(host, R.string.cal_ical_synced));
        actionsRow.addView(icalBtn);

        panel.addView(actionsRow, arlp);

        final LinearLayout listBox = new LinearLayout(host);
        listBox.setOrientation(LinearLayout.VERTICAL);
        HomeDashboard.addModalScrollList(host, panel, listBox, 270, 0);

        final Runnable[] reload = new Runnable[1];
        reload[0] = () -> {
            listBox.removeAllViews();
            TextView loading = new TextView(host);
            loading.setText(I18n.resourceString(host, R.string.cal_loading));
            loading.setTextColor(0x99FFFFFF);
            loading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            loading.setPadding(dp(host, 6), dp(host, 12), dp(host, 6), dp(host, 12));
            listBox.addView(loading);

            final Context appCtx = host.getApplicationContext();
            IO.execute(() -> {
                final List<CalEvent> events = loadUpcomingEventsSync(appCtx, true);
                MAIN.post(() -> {
                    listBox.removeAllViews();
                    if (events.isEmpty()) {
                        TextView none = new TextView(host);
                        none.setText(I18n.resourceString(host, R.string.cal_no_upcoming_14d));
                        none.setTextColor(0xA8FFFFFF);
                        none.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                        none.setPadding(dp(host, 8), dp(host, 16), dp(host, 8), dp(host, 16));
                        listBox.addView(none);
                        return;
                    }
                    SimpleDateFormat dayFmt = new SimpleDateFormat("EEEE, d MMM", I18n.locale(host));
                    SimpleDateFormat timeFmt = new SimpleDateFormat(
                            Scenes.isClock24h(host) ? "HH:mm" : "h:mm a", I18n.locale(host));
                    long today = startOfTodayMs();
                    long tmrw = today + 86_400_000L;
                    long dayAfter = tmrw + 86_400_000L;
                    String lastDayHeader = null;

                    for (final CalEvent ev : events) {
                        String dayHeader;
                        if (ev.startMs >= today && ev.startMs < tmrw) {
                            dayHeader = I18n.resourceString(host, R.string.cal_header_today);
                        } else if (ev.startMs >= tmrw && ev.startMs < dayAfter) {
                            dayHeader = I18n.resourceString(host, R.string.cal_header_tomorrow);
                        } else {
                            dayHeader = dayFmt.format(new Date(ev.startMs)).toUpperCase(I18n.locale(host));
                        }
                        if (!dayHeader.equals(lastDayHeader)) {
                            lastDayHeader = dayHeader;
                            TextView dh = new TextView(host);
                            dh.setText(dayHeader);
                            dh.setTextColor(0xFF93C5FD);
                            dh.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                            dh.setTypeface(Ui.font(host, "semibold"));
                            dh.setLetterSpacing(0.06f);
                            LinearLayout.LayoutParams dhlp = new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                            dhlp.topMargin = listBox.getChildCount() > 0 ? dp(host, 10) : dp(host, 2);
                            dhlp.bottomMargin = dp(host, 4);
                            listBox.addView(dh, dhlp);
                        }

                        LinearLayout row = new LinearLayout(host);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setClipChildren(false);
                        row.setClipToPadding(false);
                        row.setPadding(dp(host, 12), dp(host, 8), dp(host, 12), dp(host, 8));
                        GradientDrawable rbg = new GradientDrawable();
                        rbg.setCornerRadius(dp(host, 11));
                        rbg.setColor(0x18FFFFFF);
                        row.setBackground(rbg);

                        TextView tTv = new TextView(host);
                        tTv.setText(ev.allDay ? I18n.resourceString(host, R.string.cal_all_day) : timeFmt.format(new Date(ev.startMs)));
                        tTv.setTextColor(0xFFBFDBFE);
                        tTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                        tTv.setTypeface(Ui.font(host, "semibold"));
                        row.addView(tTv, new LinearLayout.LayoutParams(dp(host, 68), ViewGroup.LayoutParams.WRAP_CONTENT));

                        LinearLayout mid = new LinearLayout(host);
                        mid.setOrientation(LinearLayout.VERTICAL);
                        TextView eTitle = new TextView(host);
                        eTitle.setText(ev.title);
                        eTitle.setTextColor(Color.WHITE);
                        eTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
                        eTitle.setSingleLine(true);
                        eTitle.setEllipsize(TextUtils.TruncateAt.END);
                        mid.addView(eTitle);

                        String srcLabel = "device".equals(ev.source)
                                ? I18n.resourceString(host, R.string.cal_source_device)
                                : ("ical".equals(ev.source) ? "iCal" : ("lunar".equals(ev.source) ? I18n.resourceString(host, R.string.cal_source_lunar) : I18n.resourceString(host, R.string.cal_source_local)));
                        String subLine = !ev.location.isEmpty() ? (ev.location + " · " + srcLabel) : srcLabel;
                        TextView eSub = new TextView(host);
                        eSub.setText(subLine);
                        eSub.setTextColor(0x88FFFFFF);
                        eSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                        eSub.setSingleLine(true);
                        eSub.setEllipsize(TextUtils.TruncateAt.END);
                        mid.addView(eSub);
                        row.addView(mid, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                        if ("local".equals(ev.source)) {
                            TextView del = HomeDashboard.createActionPill(host, "\u2715");
                            del.setPadding(dp(host, 10), dp(host, 5), dp(host, 10), dp(host, 5));
                            del.setOnClickListener(v -> {
                                deleteLocalEvent(host, ev.id);
                                reload[0].run();
                                HomeDashboard.refreshHostDashboardAndFocus(host, HomeDashboard.WIDGET_CALENDAR);
                            });
                            row.addView(del);
                        }

                        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        rlp.bottomMargin = dp(host, 5);
                        listBox.addView(row, rlp);
                    }
                });
            });
        };
        reload[0].run();

        addEvBtn.setOnClickListener(v -> promptAddEventDialog(host, () -> {
            reload[0].run();
            HomeDashboard.refreshHostDashboardAndFocus(host, HomeDashboard.WIDGET_CALENDAR);
        }));

        syncBtn.setOnClickListener(v -> {
            if (!hasCalendarPermission(host)) {
                d.dismiss();
                host.requestPermissions(new String[]{Manifest.permission.READ_CALENDAR}, REQ_CALENDAR_PERM);
            } else {
                reload[0].run();
                host.toast(I18n.resourceString(host, R.string.cal_synced_toast));
            }
        });

        icalBtn.setOnClickListener(v -> promptIcalUrlDialog(host, () -> {
            d.dismiss();
            showCalendarModal(host);
            HomeDashboard.refreshHostDashboardAndFocus(host, HomeDashboard.WIDGET_CALENDAR);
        }));

        HomeDashboard.presentNativeGlassDialog(host, d, panel);
        addEvBtn.requestFocus();
    }

    static void promptAddEventDialog(final Context c, final Runnable onAdded) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = dp(c, 16);
        box.setPadding(p, dp(c, 10), p, dp(c, 4));

        final EditText titleEt = new EditText(c);
        titleEt.setHint(I18n.resourceString(c, R.string.cal_event_title_hint));
        titleEt.setSingleLine(true);
        box.addView(titleEt);

        SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        final EditText dateEt = new EditText(c);
        dateEt.setHint("YYYY-MM-DD");
        dateEt.setText(df.format(new Date()));
        dateEt.setSingleLine(true);
        box.addView(dateEt);

        final EditText timeEt = new EditText(c);
        timeEt.setHint(I18n.resourceString(c, R.string.cal_event_time_hint));
        timeEt.setSingleLine(true);
        box.addView(timeEt);

        AlertDialog ad = new AlertDialog.Builder(c, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(I18n.resourceString(c, R.string.cal_add_event_dialog_title))
                .setView(box)
                .setPositiveButton(I18n.resourceString(c, R.string.text_add), (dlg, w) -> {
                    String title = titleEt.getText() != null ? titleEt.getText().toString().trim() : "";
                    String dateStr = dateEt.getText() != null ? dateEt.getText().toString().trim() : "";
                    String timeStr = timeEt.getText() != null ? timeEt.getText().toString().trim() : "";
                    if (title.isEmpty()) return;
                    try {
                        Date base = df.parse(dateStr.isEmpty() ? df.format(new Date()) : dateStr);
                        Calendar cal = Calendar.getInstance();
                        if (base != null) cal.setTime(base);
                        boolean allDay = timeStr.isEmpty();
                        if (!allDay) {
                            String[] parts = timeStr.split(":");
                            int hh = parts.length > 0 ? Integer.parseInt(parts[0].trim()) : 9;
                            int mm = parts.length > 1 ? Integer.parseInt(parts[1].trim()) : 0;
                            cal.set(Calendar.HOUR_OF_DAY, Math.max(0, Math.min(23, hh)));
                            cal.set(Calendar.MINUTE, Math.max(0, Math.min(59, mm)));
                        } else {
                            cal.set(Calendar.HOUR_OF_DAY, 0);
                            cal.set(Calendar.MINUTE, 0);
                        }
                        cal.set(Calendar.SECOND, 0);
                        cal.set(Calendar.MILLISECOND, 0);
                        addLocalEvent(c, title, cal.getTimeInMillis(), allDay);
                        if (onAdded != null) onAdded.run();
                    } catch (Throwable ignored) { }
                })
                .setNegativeButton(I18n.resourceString(c, R.string.text_cancel), null)
                .show();
        Ui.setupDialogEditText(titleEt, ad);
    }

    static void promptIcalUrlDialog(final Context c, final Runnable onSaved) {
        final EditText et = new EditText(c);
        et.setHint("https://calendar.google.com/calendar/ical/.../basic.ics");
        et.setText(getIcalUrl(c));
        et.setSingleLine(true);
        AlertDialog ad = new AlertDialog.Builder(c, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(I18n.resourceString(c, R.string.cal_ical_dialog_title))
                .setMessage(I18n.resourceString(c, R.string.cal_ical_dialog_msg))
                .setView(et)
                .setPositiveButton(I18n.resourceString(c, R.string.text_save), (dlg, w) -> {
                    setIcalUrl(c, et.getText() != null ? et.getText().toString() : "");
                    if (onSaved != null) onSaved.run();
                })
                .setNegativeButton(I18n.resourceString(c, R.string.text_cancel), null)
                .show();
        Ui.setupDialogEditText(et, ad);
    }
}
