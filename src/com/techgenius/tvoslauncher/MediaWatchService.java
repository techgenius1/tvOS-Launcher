package com.techgenius.tvoslauncher;

import android.app.ActivityOptions;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds the Continue Watching list. Android's own Watch Next list is reserved for system
 * launchers, so instead this listens to the media sessions apps publish while they play (title,
 * artwork, position) and remembers the latest per title. Requires notification-listener access:
 *   adb shell cmd notification allow_listener pt.oficinaos.tvlauncher/com.techgenius.tvoslauncher.MediaWatchService
 */
public class MediaWatchService extends NotificationListenerService {

    MediaSessionManager msm;
    final Map<MediaSession.Token, MediaController.Callback> tracked = new HashMap<>();
    final MediaSessionManager.OnActiveSessionsChangedListener sessions = this::onSessions;

    /** Live instance while the listener is connected (Control Center uses it for Do Not Disturb). */
    static MediaWatchService instance;

    static final class NotifItem {
        final String key, pkg, appName, title, text;
        final long postTime;
        final boolean clearable, ongoing, autoCancel;
        final PendingIntent contentIntent;

        NotifItem(String key, String pkg, String appName, String title, String text,
                long postTime, boolean clearable, boolean ongoing, boolean autoCancel,
                PendingIntent contentIntent) {
            this.key = key;
            this.pkg = pkg;
            this.appName = appName;
            this.title = title;
            this.text = text;
            this.postTime = postTime;
            this.clearable = clearable;
            this.ongoing = ongoing;
            this.autoCancel = autoCancel;
            this.contentIntent = contentIntent;
        }
    }

    interface NotificationsListener {
        void onNotificationsChanged();
    }

    interface ActiveMediaListener {
        void onActiveMediaChanged();
    }

    static final class ActiveMedia {
        final String pkg, appName, title, subtitle;
        final boolean playing;
        final Bitmap artwork;
        final MediaController controller;
        final MediaSession.Token token;

        ActiveMedia(String pkg, String appName, String title, String subtitle,
                boolean playing, Bitmap artwork, MediaController controller, MediaSession.Token token) {
            this.pkg = pkg;
            this.appName = appName;
            this.title = title;
            this.subtitle = subtitle;
            this.playing = playing;
            this.artwork = artwork;
            this.controller = controller;
            this.token = token;
        }
    }

    private static NotificationsListener notifListener;
    private static ActiveMediaListener activeMediaListener;
    private static final Runnable NOTIF_CHANGED_DISPATCH = () -> {
        NotificationsListener l = notifListener;
        if (l != null) {
            l.onNotificationsChanged();
        }
    };
    private static final Runnable MEDIA_CHANGED_DISPATCH = () -> {
        ActiveMediaListener l = activeMediaListener;
        if (l != null) {
            l.onActiveMediaChanged();
        }
    };

    static void setNotificationsListener(NotificationsListener l) {
        notifListener = l;
        if (l == null) {
            MAIN_HANDLER.removeCallbacks(NOTIF_CHANGED_DISPATCH);
        }
    }

    static void setActiveMediaListener(ActiveMediaListener l) {
        activeMediaListener = l;
        if (l == null) {
            MAIN_HANDLER.removeCallbacks(MEDIA_CHANGED_DISPATCH);
        }
    }

    static void notifyNotificationsChanged() {
        if (notifListener == null) return;
        MAIN_HANDLER.removeCallbacks(NOTIF_CHANGED_DISPATCH);
        MAIN_HANDLER.postDelayed(NOTIF_CHANGED_DISPATCH, 150L);
    }

    private static void notifyActiveMediaChanged() {
        if (activeMediaListener == null) return;
        MAIN_HANDLER.removeCallbacks(MEDIA_CHANGED_DISPATCH);
        MAIN_HANDLER.postDelayed(MEDIA_CHANGED_DISPATCH, 120L);
    }

    private static final android.os.Handler MAIN_HANDLER = new android.os.Handler(android.os.Looper.getMainLooper());
    private static MediaSessionManager fallbackMsm;
    private static final Map<MediaSession.Token, MediaController.Callback> fallbackTracked = new HashMap<>();
    private static boolean fallbackListenerRegistered = false;
    private static boolean periodicPollScheduled = false;
    private static long lastPollMs = 0L;
    private static Context trackedAppCtx;
    private static final MediaSessionManager.OnActiveSessionsChangedListener fallbackSessionsListener = list -> {
        if (trackedAppCtx != null) {
            syncControllersStatic(trackedAppCtx, list);
        }
    };
    private static final Runnable PERIODIC_POLL_TICK = new Runnable() {
        @Override
        public void run() {
            MAIN_HANDLER.removeCallbacks(this);
            if (trackedAppCtx == null) {
                periodicPollScheduled = false;
                return;
            }
            try {
                if (!isListenerConnected()) {
                    android.os.PowerManager pm = trackedAppCtx.getSystemService(android.os.PowerManager.class);
                    if (pm == null || pm.isInteractive()) {
                        pollActiveSessionsImmediate(trackedAppCtx);
                    }
                }
            } catch (Throwable ignored) {
            }
            MAIN_HANDLER.postDelayed(this, 30_000L);
        }
    };

    @Override
    public void onListenerConnected() {
        instance = this;
        trackedAppCtx = getApplicationContext();
        try {
            msm = getSystemService(MediaSessionManager.class);
            if (msm != null) {
                ComponentName me = new ComponentName(this, MediaWatchService.class);
                msm.addOnActiveSessionsChangedListener(sessions, me);
                onSessions(msm.getActiveSessions(me));
            }
        } catch (Throwable e) {
            android.util.Log.w("tvOSLauncher", "media sessions: " + e);
        }
        notifyNotificationsChanged();
        notifyActiveMediaChanged();
    }

    @Override
    public void onListenerDisconnected() {
        instance = null;
        try {
            if (msm != null) msm.removeOnActiveSessionsChangedListener(sessions);
        } catch (Throwable ignored) {
        }
        tracked.clear();
        notifyNotificationsChanged();
        notifyActiveMediaChanged();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn != null) {
            pollActiveSessionsAsync(this);
            notifyNotificationsChanged();
            notifyActiveMediaChanged();
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        notifyNotificationsChanged();
        notifyActiveMediaChanged();
    }

    void onSessions(List<MediaController> list) {
        if (list == null) return;
        for (MediaController mc : list) {
            if (mc == null || mc.getSessionToken() == null) continue;
            if (!tracked.containsKey(mc.getSessionToken())) {
                MediaController.Callback cb = new MediaController.Callback() {
                    @Override public void onMetadataChanged(MediaMetadata m) {
                        Store.record(MediaWatchService.this, mc.getPackageName(), m, mc.getPlaybackState(), mc.getQueueTitle());
                        notifyActiveMediaChanged();
                    }

                    @Override public void onPlaybackStateChanged(PlaybackState s) {
                        Store.record(MediaWatchService.this, mc.getPackageName(), mc.getMetadata(), s, mc.getQueueTitle());
                        notifyActiveMediaChanged();
                    }

                    @Override public void onSessionDestroyed() {
                        tracked.remove(mc.getSessionToken());
                        notifyActiveMediaChanged();
                    }
                };
                try {
                    mc.registerCallback(cb, MAIN_HANDLER);
                    tracked.put(mc.getSessionToken(), cb);
                } catch (Throwable ignored) {
                }
            }
            Store.record(this, mc.getPackageName(), mc.getMetadata(), mc.getPlaybackState(), mc.getQueueTitle());
        }
        notifyActiveMediaChanged();
    }

    /**
     * Ensures active MediaSession tracking is running even on low-RAM Android TVs (where
     * NotificationManagerService refuses to bind NotificationListenerService in the background,
     * yet MediaSessionManager.getActiveSessions() works as long as enabled_notification_listeners is set).
     */
    static void ensureSessionTracking(Context c) {
        if (c == null) return;
        final Context appCtx = c.getApplicationContext();
        trackedAppCtx = appCtx;
        MAIN_HANDLER.post(() -> {
            try {
                // Automatic repair must never run while an intentional revoke/uninstall is in
                // progress: this poll would re-grant the listener and re-write the hidden API
                // overrides within seconds of the cleanup having removed them. Explicit grant
                // flows clear the intentional-revoke flag first, so they are unaffected.
                if (!granted(appCtx) && LocalAdb.hasWriteSecureSettings(appCtx)
                        && !LocalAdb.isIntentionalRevokeActive(appCtx)) {
                    LocalAdb.repairPermissionsViaSecureSettings(appCtx);
                }
                if (!granted(appCtx)) return;

                if (instance == null && android.os.Build.VERSION.SDK_INT >= 24) {
                    try {
                        requestRebind(new ComponentName(appCtx, MediaWatchService.class));
                    } catch (Throwable ignored) {
                    }
                }

                if (!periodicPollScheduled) {
                    periodicPollScheduled = true;
                    MAIN_HANDLER.postDelayed(PERIODIC_POLL_TICK, 30_000L);
                }

                ComponentName me = new ComponentName(appCtx, MediaWatchService.class);
                if (instance != null && instance.msm != null) {
                    instance.onSessions(instance.msm.getActiveSessions(me));
                    return;
                }

                if (fallbackMsm == null) {
                    fallbackMsm = appCtx.getSystemService(MediaSessionManager.class);
                }
                if (fallbackMsm != null) {
                    if (!fallbackListenerRegistered) {
                        try {
                            fallbackMsm.addOnActiveSessionsChangedListener(fallbackSessionsListener, me, MAIN_HANDLER);
                            fallbackListenerRegistered = true;
                        } catch (Throwable ignored) {
                        }
                    }
                    List<MediaController> active = fallbackMsm.getActiveSessions(me);
                    syncControllersStatic(appCtx, active);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    static void pollActiveSessionsAsync(Context c) {
        if (c == null) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastPollMs < 1500L) return;
        lastPollMs = now;
        ensureSessionTracking(c);
    }

    static void pollActiveSessionsImmediate(Context c) {
        if (c == null) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastPollMs < 250L) return;
        lastPollMs = now;
        ensureSessionTracking(c);
    }

    private static void syncControllersStatic(Context appCtx, List<MediaController> list) {
        if (appCtx == null || list == null) return;
        for (MediaController mc : list) {
            if (mc == null || mc.getSessionToken() == null) continue;
            if (!fallbackTracked.containsKey(mc.getSessionToken())) {
                MediaController.Callback cb = new MediaController.Callback() {
                    @Override public void onMetadataChanged(MediaMetadata m) {
                        Store.record(appCtx, mc.getPackageName(), m, mc.getPlaybackState(), mc.getQueueTitle());
                        notifyActiveMediaChanged();
                    }

                    @Override public void onPlaybackStateChanged(PlaybackState s) {
                        Store.record(appCtx, mc.getPackageName(), mc.getMetadata(), s, mc.getQueueTitle());
                        notifyActiveMediaChanged();
                    }

                    @Override public void onSessionDestroyed() {
                        fallbackTracked.remove(mc.getSessionToken());
                        notifyActiveMediaChanged();
                    }
                };
                try {
                    mc.registerCallback(cb, MAIN_HANDLER);
                    fallbackTracked.put(mc.getSessionToken(), cb);
                } catch (Throwable ignored) {
                }
            }
            Store.record(appCtx, mc.getPackageName(), mc.getMetadata(), mc.getPlaybackState(), mc.getQueueTitle());
        }
        notifyActiveMediaChanged();
    }

    static boolean granted(Context c) {
        if (instance != null) return true;
        if (c == null) return false;
        try {
            String flat = android.provider.Settings.Secure.getString(
                    c.getContentResolver(), "enabled_notification_listeners");
            if (flat != null && !flat.isEmpty()) {
                ComponentName cn = new ComponentName(c, MediaWatchService.class);
                if (flat.contains(cn.flattenToString()) || flat.contains(cn.flattenToShortString())) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            try {
                android.app.NotificationManager nm = c.getSystemService(android.app.NotificationManager.class);
                return nm != null && nm.isNotificationListenerAccessGranted(new ComponentName(c, MediaWatchService.class));
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    static boolean isListenerConnected() {
        return instance != null;
    }

    private static String extractCharSeq(Bundle extras, String... keys) {
        if (extras == null) return "";
        for (String k : keys) {
            try {
                CharSequence cs = extras.getCharSequence(k);
                if (cs != null) {
                    String trimmed = cs.toString().trim();
                    if (!trimmed.isEmpty()) return trimmed;
                }
            } catch (Throwable ignored) {
            }
        }
        return "";
    }

    static List<NotifItem> getActiveNotificationsList(Context c) {
        if (c == null) return Collections.emptyList();
        MediaWatchService svc = instance;
        if (svc == null) {
            if (granted(c) && Build.VERSION.SDK_INT >= 24) {
                try {
                    requestRebind(new ComponentName(c.getApplicationContext(), MediaWatchService.class));
                } catch (Throwable ignored) {
                }
            }
            return Collections.emptyList();
        }
        StatusBarNotification[] raw;
        try {
            raw = svc.getActiveNotifications();
        } catch (Throwable t) {
            return Collections.emptyList();
        }
        if (raw == null || raw.length == 0) return Collections.emptyList();

        String selfPkg = c.getPackageName();
        Set<String> hiddenPkgs = ControlPanelOverlay.getHiddenNotificationPackages(c);
        Set<String> childGroupKeys = new HashSet<>();
        for (StatusBarNotification sbn : raw) {
            if (sbn == null || sbn.getNotification() == null) continue;
            if (selfPkg.equals(sbn.getPackageName()) || hiddenPkgs.contains(sbn.getPackageName())) continue;
            Notification n = sbn.getNotification();
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) == 0 && sbn.getGroupKey() != null) {
                childGroupKeys.add(sbn.getGroupKey());
            }
        }

        PackageManager pm = c.getPackageManager();
        Map<String, String> appNameCache = new HashMap<>();
        List<NotifItem> out = new ArrayList<>();
        for (StatusBarNotification sbn : raw) {
            if (sbn == null || sbn.getNotification() == null) continue;
            String pkg = sbn.getPackageName();
            if (pkg == null || selfPkg.equals(pkg) || hiddenPkgs.contains(pkg)) continue;
            Notification n = sbn.getNotification();
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0
                    && sbn.getGroupKey() != null
                    && childGroupKeys.contains(sbn.getGroupKey())) {
                continue;
            }
            Bundle extras = n.extras;
            String title = extractCharSeq(extras, Notification.EXTRA_TITLE_BIG, Notification.EXTRA_TITLE);
            String text = extractCharSeq(extras, Notification.EXTRA_BIG_TEXT, Notification.EXTRA_TEXT, Notification.EXTRA_SUB_TEXT);
            if (title.isEmpty() && text.isEmpty()) continue;

            String appName = appNameCache.get(pkg);
            if (appName == null) {
                appName = pkg;
                try {
                    ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                    CharSequence lbl = pm.getApplicationLabel(ai);
                    if (lbl != null && lbl.length() > 0) appName = lbl.toString();
                } catch (Throwable ignored) {
                }
                appNameCache.put(pkg, appName);
            }
            boolean clearable = sbn.isClearable();
            boolean ongoing = sbn.isOngoing() || (n.flags & Notification.FLAG_NO_CLEAR) != 0;
            boolean autoCancel = (n.flags & Notification.FLAG_AUTO_CANCEL) != 0;
            out.add(new NotifItem(
                    sbn.getKey(), pkg, appName, title, text,
                    sbn.getPostTime(), clearable, ongoing, autoCancel, n.contentIntent));
        }

        Collections.sort(out, (a, b) -> Long.compare(b.postTime, a.postTime));
        if (out.size() > 30) {
            return new ArrayList<>(out.subList(0, 30));
        }
        return out;
    }

    static Map<String, String> getActiveNotificationSourceApps(Context c) {
        Map<String, String> sources = new java.util.LinkedHashMap<>();
        if (c == null || instance == null) return sources;
        StatusBarNotification[] raw;
        try {
            raw = instance.getActiveNotifications();
        } catch (Throwable t) {
            return sources;
        }
        if (raw == null) return sources;
        String selfPkg = c.getPackageName();
        PackageManager pm = c.getPackageManager();
        for (StatusBarNotification sbn : raw) {
            if (sbn == null || sbn.getNotification() == null) continue;
            String pkg = sbn.getPackageName();
            if (pkg == null || pkg.isEmpty() || selfPkg.equals(pkg) || sources.containsKey(pkg)) continue;
            String label = pkg;
            try {
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                CharSequence cs = pm.getApplicationLabel(ai);
                if (cs != null && cs.length() > 0) label = cs.toString();
            } catch (Throwable ignored) {
            }
            sources.put(pkg, label);
        }
        return sources;
    }

    static boolean dismissNotification(String key) {
        MediaWatchService svc = instance;
        if (svc == null || key == null || key.isEmpty()) return false;
        try {
            svc.cancelNotification(key);
            notifyNotificationsChanged();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void clearAllNotifications() {
        MediaWatchService svc = instance;
        if (svc == null) return;
        try {
            svc.cancelAllNotifications();
            notifyNotificationsChanged();
        } catch (Throwable ignored) {
        }
    }

    static boolean openNotification(final Context c, final NotifItem item) {
        if (c == null || item == null) return false;
        if (PinLock.isAppLocked(c, item.pkg)) {
            PinLock.guardAppLaunch(c, item.pkg, item.appName, () -> openNotificationInternal(c, item));
            return true;
        }
        return openNotificationInternal(c, item);
    }

    private static boolean openNotificationInternal(Context c, NotifItem item) {
        if (item.contentIntent != null) {
            try {
                if (Build.VERSION.SDK_INT >= 34) {
                    Bundle opts = ActivityOptions.makeBasic()
                            .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                            .toBundle();
                    item.contentIntent.send(c, 0, null, null, null, null, opts);
                } else {
                    item.contentIntent.send();
                }
                if (item.autoCancel && item.clearable) {
                    dismissNotification(item.key);
                }
                return true;
            } catch (Throwable ignored) {
            }
        }
        if (item.pkg != null && !item.pkg.isEmpty()) {
            try {
                PackageManager pm = c.getPackageManager();
                Intent launch = pm.getLeanbackLaunchIntentForPackage(item.pkg);
                if (launch == null) launch = pm.getLaunchIntentForPackage(item.pkg);
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                    c.startActivity(launch);
                    if (item.autoCancel && item.clearable) {
                        dismissNotification(item.key);
                    }
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static Bitmap scaleArtworkBitmap(Bitmap src) {
        if (src == null || src.isRecycled()) return null;
        int w = src.getWidth(), h = src.getHeight();
        if (w <= 0 || h <= 0) return null;
        if (w <= 128 && h <= 128) return src;
        float ratio = Math.min(128f / w, 128f / h);
        int dw = Math.max(1, Math.round(w * ratio));
        int dh = Math.max(1, Math.round(h * ratio));
        try {
            return Bitmap.createScaledBitmap(src, dw, dh, true);
        } catch (Throwable ignored) {
            return src;
        }
    }

    private static Bitmap extractNotifArtwork(Context c, Notification n) {
        if (c == null || n == null || Build.VERSION.SDK_INT < 23) return null;
        try {
            Icon large = n.getLargeIcon();
            if (large == null) return null;
            Drawable d = large.loadDrawable(c);
            if (d == null) return null;
            if (d instanceof BitmapDrawable) {
                Bitmap b = ((BitmapDrawable) d).getBitmap();
                if (b != null && !b.isRecycled()) return scaleArtworkBitmap(b);
            }
            int w = Math.min(128, Math.max(64, d.getIntrinsicWidth()));
            int h = Math.min(128, Math.max(64, d.getIntrinsicHeight()));
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(out);
            d.setBounds(0, 0, w, h);
            d.draw(cv);
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static ActiveMedia getActiveMedia(Context c) {
        if (c == null) return null;
        String selfPkg = c.getPackageName();
        List<MediaController> controllers = new ArrayList<>();
        Set<MediaSession.Token> seenTokens = new HashSet<>();

        try {
            MediaSessionManager mgr = (instance != null && instance.msm != null)
                    ? instance.msm
                    : (fallbackMsm != null ? fallbackMsm : c.getSystemService(MediaSessionManager.class));
            if (mgr != null) {
                ComponentName me = new ComponentName(c, MediaWatchService.class);
                List<MediaController> active = mgr.getActiveSessions(me);
                if (active != null) {
                    for (MediaController mc : active) {
                        if (mc == null || mc.getSessionToken() == null) continue;
                        if (seenTokens.add(mc.getSessionToken())) {
                            controllers.add(mc);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        Map<String, Notification> pkgNotifs = new HashMap<>();
        MediaWatchService svc = instance;
        if (svc != null) {
            try {
                StatusBarNotification[] raw = svc.getActiveNotifications();
                if (raw != null) {
                    for (StatusBarNotification sbn : raw) {
                        if (sbn == null || sbn.getNotification() == null) continue;
                        String pkg = sbn.getPackageName();
                        if (pkg == null || selfPkg.equals(pkg)) continue;
                        Notification n = sbn.getNotification();
                        if (!pkgNotifs.containsKey(pkg) || n.extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) {
                            pkgNotifs.put(pkg, n);
                        }
                        try {
                            MediaSession.Token tok = n.extras.getParcelable(Notification.EXTRA_MEDIA_SESSION);
                            if (tok != null && seenTokens.add(tok)) {
                                controllers.add(new MediaController(c, tok));
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        if (controllers.isEmpty()) return null;

        MediaController chosen = null;
        boolean chosenPlaying = false;
        for (MediaController mc : controllers) {
            String pkg = mc.getPackageName();
            if (pkg == null || selfPkg.equals(pkg)) continue;
            PlaybackState ps;
            try {
                ps = mc.getPlaybackState();
            } catch (Throwable ignored) {
                continue;
            }
            if (ps == null) continue;
            int st = ps.getState();
            if (st == PlaybackState.STATE_STOPPED || st == PlaybackState.STATE_NONE || st == PlaybackState.STATE_ERROR) {
                continue;
            }
            boolean isPlaying = (st == PlaybackState.STATE_PLAYING
                    || st == PlaybackState.STATE_BUFFERING
                    || st == PlaybackState.STATE_FAST_FORWARDING
                    || st == PlaybackState.STATE_REWINDING
                    || st == PlaybackState.STATE_SKIPPING_TO_NEXT
                    || st == PlaybackState.STATE_SKIPPING_TO_PREVIOUS);
            if (!isPlaying && st != PlaybackState.STATE_PAUSED) continue;

            if (chosen == null || (isPlaying && !chosenPlaying)) {
                chosen = mc;
                chosenPlaying = isPlaying;
                if (chosenPlaying) break;
            }
        }

        if (chosen == null) return null;

        String pkg = chosen.getPackageName();
        String appName = pkg;
        try {
            PackageManager pm = c.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence lbl = pm.getApplicationLabel(ai);
            if (lbl != null && lbl.length() > 0) appName = lbl.toString();
        } catch (Throwable ignored) {
        }

        MediaMetadata meta = null;
        try {
            meta = chosen.getMetadata();
        } catch (Throwable ignored) {
        }

        String title = "";
        String subtitle = "";
        Bitmap art = null;
        if (meta != null) {
            title = Store.text(meta,
                    MediaMetadata.METADATA_KEY_DISPLAY_TITLE,
                    MediaMetadata.METADATA_KEY_TITLE,
                    MediaMetadata.METADATA_KEY_ALBUM,
                    MediaMetadata.METADATA_KEY_ARTIST);
            subtitle = Store.text(meta,
                    MediaMetadata.METADATA_KEY_ARTIST,
                    MediaMetadata.METADATA_KEY_ALBUM_ARTIST,
                    MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE,
                    MediaMetadata.METADATA_KEY_WRITER);
            for (String k : new String[]{
                    MediaMetadata.METADATA_KEY_ALBUM_ART,
                    MediaMetadata.METADATA_KEY_ART,
                    MediaMetadata.METADATA_KEY_DISPLAY_ICON}) {
                try {
                    Bitmap b = meta.getBitmap(k);
                    if (b != null && !b.isRecycled()) {
                        art = scaleArtworkBitmap(b);
                        if (art != null) break;
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        if (title.isEmpty()) {
            Notification n = pkgNotifs.get(pkg);
            if (n != null && n.extras != null) {
                title = extractCharSeq(n.extras, Notification.EXTRA_TITLE_BIG, Notification.EXTRA_TITLE);
                if (subtitle.isEmpty()) {
                    subtitle = extractCharSeq(n.extras, Notification.EXTRA_TEXT, Notification.EXTRA_SUB_TEXT);
                }
            }
        }
        if (art == null) {
            art = extractNotifArtwork(c, pkgNotifs.get(pkg));
        }

        if (title.isEmpty()) title = appName;
        if (subtitle.isEmpty()) subtitle = appName;

        return new ActiveMedia(pkg, appName, title, subtitle, chosenPlaying, art, chosen, chosen.getSessionToken());
    }

    static void mediaPlayPause(Context c, ActiveMedia am) {
        if (am == null || am.controller == null) return;
        try {
            MediaController.TransportControls tc = am.controller.getTransportControls();
            if (tc != null) {
                if (am.playing) tc.pause();
                else tc.play();
                MAIN_HANDLER.postDelayed(MEDIA_CHANGED_DISPATCH, 180L);
            }
        } catch (Throwable ignored) {
        }
    }

    static void mediaPrevious(Context c, ActiveMedia am) {
        if (am == null || am.controller == null) return;
        try {
            MediaController.TransportControls tc = am.controller.getTransportControls();
            if (tc != null) {
                tc.skipToPrevious();
                MAIN_HANDLER.postDelayed(MEDIA_CHANGED_DISPATCH, 220L);
            }
        } catch (Throwable ignored) {
        }
    }

    static void mediaNext(Context c, ActiveMedia am) {
        if (am == null || am.controller == null) return;
        try {
            MediaController.TransportControls tc = am.controller.getTransportControls();
            if (tc != null) {
                tc.skipToNext();
                MAIN_HANDLER.postDelayed(MEDIA_CHANGED_DISPATCH, 220L);
            }
        } catch (Throwable ignored) {
        }
    }

    static boolean openActiveMediaApp(final Context c, final ActiveMedia am) {
        if (c == null || am == null) return false;
        if (PinLock.isAppLocked(c, am.pkg)) {
            PinLock.guardAppLaunch(c, am.pkg, am.appName, () -> openActiveMediaAppInternal(c, am));
            return true;
        }
        return openActiveMediaAppInternal(c, am);
    }

    private static boolean openActiveMediaAppInternal(Context c, ActiveMedia am) {
        if (am.controller != null) {
            try {
                PendingIntent pi = am.controller.getSessionActivity();
                if (pi != null) {
                    if (Build.VERSION.SDK_INT >= 34) {
                        Bundle opts = ActivityOptions.makeBasic()
                                .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                                .toBundle();
                        pi.send(c, 0, null, null, null, null, opts);
                    } else {
                        pi.send();
                    }
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        if (am.pkg != null && !am.pkg.isEmpty()) {
            try {
                PackageManager pm = c.getPackageManager();
                Intent launch = pm.getLeanbackLaunchIntentForPackage(am.pkg);
                if (launch == null) launch = pm.getLaunchIntentForPackage(am.pkg);
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                    c.startActivity(launch);
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /** The Continue Watching list on disk (files/continue.json + artwork in files/cw/). */
    static final class Store {
        static final int MAX = 20;

        static File file(Context c) {
            return new File(c.getFilesDir(), Profiles.continueFile(Profiles.current(c).id));
        }

        static synchronized JSONArray read(Context c) {
            try {
                return new JSONArray(new String(Suggestions.readAll(new FileInputStream(file(c))), StandardCharsets.UTF_8));
            } catch (Exception e) {
                return new JSONArray();
            }
        }

        static synchronized void write(Context c, JSONArray a) {
            try (OutputStream os = new FileOutputStream(file(c))) {
                os.write(a.toString().getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) {
            }
        }

        static String text(MediaMetadata m, String... keys) {
            for (String k : keys) {
                CharSequence s = m.getText(k);
                if (s != null && s.length() > 0) return s.toString();
            }
            return "";
        }

        static synchronized void record(Context c, String pkg, MediaMetadata m, PlaybackState s) {
            record(c, pkg, m, s, null);
        }

        static synchronized void record(Context c, String pkg, MediaMetadata m, PlaybackState s, CharSequence queueTitle) {
            if (pkg == null || pkg.equals(c.getPackageName())) return;
            String title = "";
            String sub = "";
            long dur = 0L;
            if (m != null) {
                title = text(m, MediaMetadata.METADATA_KEY_DISPLAY_TITLE, MediaMetadata.METADATA_KEY_TITLE,
                        MediaMetadata.METADATA_KEY_ALBUM, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE,
                        MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_WRITER);
                sub = text(m, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, MediaMetadata.METADATA_KEY_ARTIST,
                        MediaMetadata.METADATA_KEY_ALBUM, MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION);
                if (sub.equals(title)) sub = "";
                dur = m.getLong(MediaMetadata.METADATA_KEY_DURATION);
            }
            if (title.isEmpty() && queueTitle != null && queueTitle.length() > 0) {
                title = queueTitle.toString().trim();
            }
            if (title.isEmpty()) return;
            long pos = -1;
            int state = PlaybackState.STATE_NONE;
            if (s != null) {
                state = s.getState();
                pos = s.getPosition();
                if (state == PlaybackState.STATE_PLAYING && s.getLastPositionUpdateTime() > 0) {
                    pos += (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
                }
            }
            String key = pkg + "|" + title;
            unmarkDismissed(c, key);
            JSONArray old = read(c);
            JSONArray out = new JSONArray();
            JSONObject prev = null;
            for (int i = 0; i < old.length(); i++) {
                JSONObject o = old.optJSONObject(i);
                if (o == null) continue;
                if (key.equals(o.optString("key"))) prev = o;
                else out.put(o);
            }
            if (prev != null) {
                long prevPos = prev.optLong("pos", -1L);
                long prevDur = prev.optLong("dur", 0L);
                if (dur <= 0 && prevDur > 0) dur = prevDur;
                // When exiting a video player (Prime Video, HBO Max, TiviMate, ExoPlayer), the player often resets
                // position to 0 / -1 on STATE_STOPPED / STATE_PAUSED / STATE_NONE right before destroying the session.
                if (prevPos > 5000L && (pos <= 1000L || state == PlaybackState.STATE_STOPPED
                        || state == PlaybackState.STATE_NONE || state == PlaybackState.STATE_ERROR)) {
                    pos = prevPos;
                }
                if (sub.isEmpty()) sub = prev.optString("sub", "");
            }
            // Finished (last 3%): drop it from the list.
            if (dur > 0 && pos > dur * 0.97) {
                write(c, out);
                return;
            }
            try {
                String art = prev != null ? prev.optString("art") : "";
                Bitmap bmp = m != null ? m.getBitmap(MediaMetadata.METADATA_KEY_ART) : null;
                if (bmp == null && m != null) bmp = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
                if (bmp == null && m != null) bmp = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
                if (bmp != null && bmp.getWidth() >= 64) {
                    File dir = new File(c.getFilesDir(), "cw");
                    dir.mkdirs();
                    File f = new File(dir, Integer.toHexString(key.hashCode()) + ".jpg");
                    float sc = Math.min(1f, 960f / bmp.getWidth());
                    Bitmap small = sc < 1f ? Bitmap.createScaledBitmap(bmp, Math.round(bmp.getWidth() * sc),
                            Math.round(bmp.getHeight() * sc), true) : bmp;
                    try (OutputStream os = new FileOutputStream(f)) {
                        small.compress(Bitmap.CompressFormat.JPEG, 88, os);
                    }
                    art = f.getAbsolutePath();
                } else if (art.isEmpty() && m != null) {
                    String uri = text(m, MediaMetadata.METADATA_KEY_ART_URI, MediaMetadata.METADATA_KEY_ALBUM_ART_URI,
                            MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI);
                    if (uri.startsWith("http") || uri.startsWith("content://") || uri.startsWith("android.resource://")) {
                        art = uri;
                    }
                }
                String link = prev != null ? prev.optString("link", "") : "";
                String metaUri = m != null ? text(m, MediaMetadata.METADATA_KEY_MEDIA_URI) : "";
                if (metaUri.startsWith("http") || metaUri.startsWith("vnd.youtube") || metaUri.contains("://")) {
                    link = metaUri;
                }
                String artUri = m != null ? text(m, MediaMetadata.METADATA_KEY_ART_URI, MediaMetadata.METADATA_KEY_ALBUM_ART_URI,
                        MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI) : "";
                String mediaId = m != null ? text(m, MediaMetadata.METADATA_KEY_MEDIA_ID) : "";
                if (isYouTubePkg(pkg)) {
                    String ytId = extractYouTubeVideoId(metaUri);
                    if (ytId.isEmpty()) ytId = extractYouTubeVideoId(artUri);
                    if (ytId.isEmpty()) ytId = extractYouTubeVideoId(mediaId);
                    if (!ytId.isEmpty()) {
                        link = "https://www.youtube.com/watch?v=" + ytId;
                    }
                }
                JSONObject e = new JSONObject().put("key", key).put("pkg", pkg).put("title", title).put("sub", sub)
                        .put("art", art).put("pos", pos).put("dur", dur).put("ts", System.currentTimeMillis())
                        .put("link", link);
                JSONArray res = new JSONArray().put(e);
                for (int i = 0; i < out.length() && res.length() < MAX; i++) res.put(out.get(i));
                write(c, res);

                if (isYouTubePkg(pkg) && link.isEmpty()) {
                    final Context appCtx = c.getApplicationContext();
                    final String fKey = key;
                    final String fTitle = title;
                    final String fSub = sub;
                    new Thread(() -> {
                        String resolvedId = searchYouTubeVideoId(fTitle, fSub);
                        if (!resolvedId.isEmpty()) {
                            updateLinkForKey(appCtx, fKey, "https://www.youtube.com/watch?v=" + resolvedId);
                        }
                    }, "yt-cw-resolve").start();
                }
            } catch (Exception ignored) {
            }
        }

        static synchronized void updateLinkForKey(Context c, String key, String link) {
            if (key == null || link == null || link.isEmpty()) return;
            try {
                JSONArray a = read(c);
                boolean changed = false;
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.optJSONObject(i);
                    if (o != null && key.equals(o.optString("key"))) {
                        o.put("link", link);
                        changed = true;
                    }
                }
                if (changed) write(c, a);
            } catch (Exception ignored) {
            }
        }

        /** Drops entries last played more than 7 days ago (and their saved artwork). */
        static synchronized JSONArray pruneExpired(Context c) {
            JSONArray a = read(c), keep = new JSONArray();
            long now = System.currentTimeMillis();
            boolean changed = false;
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                if (now - o.optLong("ts", now) > EXPIRE_MS) {
                    changed = true;
                    String art = o.optString("art");
                    if (art.startsWith("/")) new File(art).delete();
                } else {
                    keep.put(o);
                }
            }
            if (changed) write(c, keep);
            return keep;
        }

        static synchronized void remove(Context c, String key) {
            remove(c, key, null, null);
        }

        static synchronized void remove(Context c, String key, String pkg, String title) {
            markDismissed(c, key);
            String altKey = (pkg != null && !pkg.isEmpty() && title != null && !title.isEmpty())
                    ? (pkg + "|" + title) : "";
            if (!altKey.isEmpty() && !altKey.equals(key)) {
                markDismissed(c, altKey);
            }
            JSONArray old = read(c), out = new JSONArray();
            for (int i = 0; i < old.length(); i++) {
                JSONObject o = old.optJSONObject(i);
                if (o == null) continue;
                String ok = o.optString("key");
                if (key.equals(ok) || (!altKey.isEmpty() && altKey.equals(ok))) continue;
                out.put(o);
            }
            write(c, out);
        }

        private static java.util.Set<String> getDismissedKeys(Context c) {
            if (c == null) return java.util.Collections.emptySet();
            try {
                String pId = Profiles.current(c).id;
                return new java.util.HashSet<>(c.getSharedPreferences("cw_dismissed", Context.MODE_PRIVATE)
                        .getStringSet("keys_" + pId, java.util.Collections.emptySet()));
            } catch (Throwable t) {
                return java.util.Collections.emptySet();
            }
        }

        private static void markDismissed(Context c, String key) {
            if (c == null || key == null || key.isEmpty()) return;
            try {
                String pId = Profiles.current(c).id;
                android.content.SharedPreferences sp = c.getSharedPreferences("cw_dismissed", Context.MODE_PRIVATE);
                java.util.Set<String> cur = new java.util.HashSet<>(sp.getStringSet("keys_" + pId, java.util.Collections.emptySet()));
                cur.add(key);
                sp.edit().putStringSet("keys_" + pId, cur).apply();
            } catch (Throwable ignored) {
            }
        }

        private static void unmarkDismissed(Context c, String key) {
            if (c == null || key == null || key.isEmpty()) return;
            try {
                String pId = Profiles.current(c).id;
                android.content.SharedPreferences sp = c.getSharedPreferences("cw_dismissed", Context.MODE_PRIVATE);
                java.util.Set<String> orig = sp.getStringSet("keys_" + pId, null);
                if (orig != null && orig.contains(key)) {
                    java.util.Set<String> cur = new java.util.HashSet<>(orig);
                    cur.remove(key);
                    sp.edit().putStringSet("keys_" + pId, cur).apply();
                }
            } catch (Throwable ignored) {
            }
        }

        static synchronized void clear(Context c) {
            write(c, new JSONArray());
        }

        /** Newest first, as carousel items (pkg set, progress 0..1 or -1). */
        /** Titles not played again for this long drop off Continue Watching. */
        static final long EXPIRE_MS = 7L * 24 * 60 * 60 * 1000;

        static List<Suggestions.Item> list(Context c) {
            JSONArray a = pruneExpired(c);
            java.util.Set<String> dismissed = getDismissedKeys(c);
            java.util.Set<String> seenKeys = new java.util.HashSet<>();
            List<Suggestions.Item> out = new ArrayList<>();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null || !Suggestions.installed(c, o.optString("pkg"))) continue;
                String k = o.optString("key");
                if (dismissed.contains(k) || !seenKeys.add(k)) continue;
                Suggestions.Item it = itemFromJson(o);
                out.add(it);
            }
            // Merge system Android TV Watch Next programs across installed apps
            for (Suggestions.Item wn : queryAllTvProviderWatchNext(c, 12)) {
                if (out.size() >= MAX) break;
                if (dismissed.contains(wn.key) || !seenKeys.add(wn.key)) continue;
                out.add(wn);
            }
            return out;
        }

        /**
         * Returns Continue Watching / Watch Next / Preview Channel items specifically for {@code pkg}
         * (combining MediaSession history + Android TV Watch Next + Android TV App Preview rows).
         */
        static List<Suggestions.Item> listForPackage(Context c, String pkg, int max) {
            if (c == null || pkg == null || pkg.isEmpty() || max <= 0) return java.util.Collections.emptyList();
            JSONArray a = pruneExpired(c);
            java.util.Set<String> dismissed = getDismissedKeys(c);
            java.util.Set<String> seenTitles = new java.util.HashSet<>();
            List<Suggestions.Item> out = new ArrayList<>();

            // 1. Active/recent MediaSession items recorded for this package
            for (int i = 0; i < a.length() && out.size() < max; i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                String oPkg = o.optString("pkg");
                if (!matchesPackage(pkg, oPkg)) continue;
                String k = o.optString("key");
                String rawTitle = o.optString("title");
                String tNorm = normalizeTitleKey(rawTitle);
                if (dismissed.contains(k) || dismissed.contains(pkg + "|" + rawTitle)
                        || tNorm.isEmpty() || !seenTitles.add(tNorm)) continue;
                Suggestions.Item it = itemFromJson(o);
                it.pkg = pkg;
                out.add(it);
            }

            // 2. Android TV TvProvider (watch_next_programs + preview_programs for this package)
            if (out.size() < max) {
                List<Suggestions.Item> tvItems = queryTvProviderForPackage(c, pkg, max * 2);
                for (Suggestions.Item tvIt : tvItems) {
                    if (out.size() >= max) break;
                    if (dismissed.contains(tvIt.key) || dismissed.contains(pkg + "|" + tvIt.title)) continue;
                    String tNorm = normalizeTitleKey(tvIt.title);
                    if (tNorm.isEmpty() || !seenTitles.add(tNorm)) continue;
                    out.add(tvIt);
                }
            }
            return out;
        }

        private static Suggestions.Item itemFromJson(JSONObject o) {
            Suggestions.Item it = new Suggestions.Item();
            it.id = o.optString("key").hashCode();
            it.type = "continue";
            it.pkg = o.optString("pkg");
            it.key = o.optString("key");
            it.title = o.optString("title");
            it.overview = o.optString("sub");
            it.backdrop = o.optString("art");
            it.link = o.optString("link", "");
            it.year = "";
            it.genres = "";
            long pos = o.optLong("pos", -1), dur = o.optLong("dur", 0);
            it.published = pos; // store raw resume position (ms) for deep-link resume
            it.progress = dur > 0 && pos >= 0 ? Math.min(1f, pos / (float) dur) : -1f;
            it.remainingMin = dur > 0 && pos >= 0 ? (int) Math.max(1, (dur - pos) / 60000) : -1;
            return it;
        }

        private static String normalizeTitleKey(String t) {
            return t == null ? "" : t.trim().toLowerCase(java.util.Locale.ROOT);
        }

        private static boolean matchesPackage(String targetPkg, String candidatePkg) {
            if (targetPkg == null || candidatePkg == null) return false;
            if (targetPkg.equals(candidatePkg)) return true;
            if (("com.amazon.amazonvideo.livingroom".equals(targetPkg) || "com.amazon.avod.thirdpartyclient".equals(targetPkg))
                    && ("com.amazon.amazonvideo.livingroom".equals(candidatePkg) || "com.amazon.avod.thirdpartyclient".equals(candidatePkg))) {
                return true;
            }
            if (("com.wbd.stream".equals(targetPkg) || "com.hbo.hbonow".equals(targetPkg))
                    && ("com.wbd.stream".equals(candidatePkg) || "com.hbo.hbonow".equals(candidatePkg))) {
                return true;
            }
            return false;
        }

        private static List<String> packageCandidates(String pkg) {
            List<String> list = new ArrayList<>(2);
            list.add(pkg);
            if ("com.amazon.amazonvideo.livingroom".equals(pkg)) list.add("com.amazon.avod.thirdpartyclient");
            else if ("com.amazon.avod.thirdpartyclient".equals(pkg)) list.add("com.amazon.amazonvideo.livingroom");
            else if ("com.wbd.stream".equals(pkg)) list.add("com.hbo.hbonow");
            else if ("com.hbo.hbonow".equals(pkg)) list.add("com.wbd.stream");
            return list;
        }

        private static final class RawTvProgram {
            long id;
            String pkg;
            String title;
            String sub;
            String art;
            String link;
            long pos;
            long dur;
            long engagementTs;
            int weight;
            int priorityBucket; // 0 = watch_next, 1 = preview with progress, 2 = continue/recent channel, 3 = general preview
        }

        static List<Suggestions.Item> queryAllTvProviderWatchNext(Context c, int max) {
            List<Suggestions.Item> out = new ArrayList<>();
            if (c == null || max <= 0) return out;
            List<RawTvProgram> rows = new ArrayList<>();
            android.database.Cursor cur = null;
            try {
                android.net.Uri uri = android.net.Uri.parse("content://android.media.tv/watch_next_program");
                cur = c.getContentResolver().query(uri, null, null, null, null);
                if (cur != null) {
                    while (cur.moveToNext()) {
                        long pos = colLong(cur, "last_playback_position_millis", -1L);
                        if (colInt(cur, "browsable", 1) == 0 && pos <= 0) continue;
                        String p = colStr(cur, "package_name");
                        if (p.isEmpty() || !Suggestions.installed(c, p)) continue;
                        RawTvProgram r = parseTvProgramRow(cur, p, "", "", 0);
                        if (r != null) rows.add(r);
                    }
                }
            } catch (Throwable t) {
                android.util.Log.w("tvOSLauncher", "watch_next_program query failed: " + t);
            } finally {
                if (cur != null) {
                    try { cur.close(); } catch (Throwable ignored) { }
                }
            }
            java.util.Collections.sort(rows, (a, b) -> {
                int cmp = Long.compare(b.engagementTs, a.engagementTs);
                return cmp != 0 ? cmp : Long.compare(b.id, a.id);
            });
            for (RawTvProgram r : rows) {
                if (out.size() >= max) break;
                out.add(toSuggestionItem(r));
            }
            return out;
        }

        private static boolean isPriorityChannelName(String dName) {
            if (dName == null || dName.isEmpty()) return false;
            String low = dName.toLowerCase(java.util.Locale.ROOT);
            return low.contains("continue") || low.contains("watch next")
                    || low.contains("resume") || low.contains("recent")
                    || low.contains("history") || low.contains("up next")
                    || low.contains("favorite") || low.contains("devam")
                    || low.contains("son ") || low.contains("favori")
                    || low.contains("시청")
                    || low.contains("продолж") || low.contains("смотреть")
                    || low.contains("истор") || low.contains("избран")
                    || low.contains("позже") || low.contains("сейчас")
                    || low.contains("continu") || low.contains("assistir")
                    || low.contains("weiter") || low.contains("reprendre");
        }

        private static void collectChannelRow(
                android.database.Cursor chCur,
                List<Long> channelIds,
                Map<Long, String> channelNames,
                Map<Long, String> channelLinks,
                Map<Long, Boolean> channelPriority) {
            long cid = colLong(chCur, "_id", -1L);
            if (cid < 0) return;
            String dName = colStr(chCur, "display_name");
            String cLink = colStr(chCur, "app_link_intent_uri");
            if (!channelNames.containsKey(cid)) channelIds.add(cid);
            channelNames.put(cid, dName);
            channelLinks.put(cid, cLink);
            channelPriority.put(cid, isPriorityChannelName(dName));
        }

        private static int collectPreviewProgramRows(
                android.database.Cursor ppCur,
                String pkg,
                boolean filterByPkg,
                Map<Long, String> channelNames,
                Map<Long, String> channelLinks,
                Map<Long, Boolean> channelPriority,
                java.util.Set<Long> seenPpIds,
                List<RawTvProgram> rows) {
            int added = 0;
            if (ppCur == null) return 0;
            while (ppCur.moveToNext()) {
                long cid = colLong(ppCur, "channel_id", -1L);
                String rowPkg = colStr(ppCur, "package_name");
                if (filterByPkg) {
                    boolean pkgMatch = !rowPkg.isEmpty() && matchesPackage(pkg, rowPkg);
                    boolean chMatch = channelNames.containsKey(cid);
                    if (!pkgMatch && !chMatch) continue;
                }
                long id = colLong(ppCur, "_id", -1L);
                if (id >= 0 && !seenPpIds.add(id)) continue;

                String chName = channelNames.get(cid);
                if (chName == null) chName = "";
                String chLink = channelLinks.get(cid);
                if (chLink == null) chLink = "";
                boolean isPriCh = Boolean.TRUE.equals(channelPriority.get(cid));
                long pos = colLong(ppCur, "last_playback_position_millis", -1L);
                String effPkg = rowPkg.isEmpty() ? pkg : rowPkg;
                // YouTube publishes unrelated old recommended/trending videos in preview_program;
                // only include YouTube preview rows that have playback progress or a priority CW channel.
                boolean isYouTube = effPkg.startsWith("com.google.android.youtube");
                if (isYouTube && pos <= 0 && !isPriCh) continue;

                int bucket = (pos > 0) ? 1 : (isPriCh ? 2 : 3);
                RawTvProgram r = parseTvProgramRow(ppCur, pkg, chName, chLink, bucket);
                if (r != null) {
                    rows.add(r);
                    added++;
                }
            }
            return added;
        }

        static List<Suggestions.Item> queryTvProviderForPackage(Context c, String pkg, int max) {
            List<Suggestions.Item> out = new ArrayList<>();
            if (c == null || pkg == null || pkg.isEmpty() || max <= 0) return out;
            List<RawTvProgram> rows = new ArrayList<>();
            java.util.Set<Long> seenWnIds = new java.util.HashSet<>();

            // 1. Query watch_next_program unfiltered first (works with READ_TV_LISTINGS), then ?package= fallback
            int wnMatched = 0;
            android.database.Cursor wnAllCur = null;
            try {
                android.net.Uri wnUri = android.net.Uri.parse("content://android.media.tv/watch_next_program");
                wnAllCur = c.getContentResolver().query(wnUri, null, null, null, null);
                if (wnAllCur != null) {
                    while (wnAllCur.moveToNext()) {
                        String rowPkg = colStr(wnAllCur, "package_name");
                        if (!matchesPackage(pkg, rowPkg)) continue;
                        long pos = colLong(wnAllCur, "last_playback_position_millis", -1L);
                        if (colInt(wnAllCur, "browsable", 1) == 0 && pos <= 0) continue;
                        long id = colLong(wnAllCur, "_id", -1L);
                        if (id >= 0 && !seenWnIds.add(id)) continue;
                        RawTvProgram r = parseTvProgramRow(wnAllCur, pkg, "", "", 0);
                        if (r != null) {
                            rows.add(r);
                            wnMatched++;
                        }
                    }
                }
            } catch (Throwable t) {
                android.util.Log.w("tvOSLauncher", "watch_next_program query failed for " + pkg + ": " + t);
            } finally {
                if (wnAllCur != null) {
                    try { wnAllCur.close(); } catch (Throwable ignored) { }
                }
            }

            if (wnMatched == 0) {
                for (String queryPkg : packageCandidates(pkg)) {
                    android.database.Cursor wnCur = null;
                    try {
                        android.net.Uri wnUri = android.net.Uri.parse("content://android.media.tv/watch_next_program")
                                .buildUpon().appendQueryParameter("package", queryPkg).build();
                        wnCur = c.getContentResolver().query(wnUri, null, null, null, null);
                        if (wnCur != null) {
                            while (wnCur.moveToNext()) {
                                long pos = colLong(wnCur, "last_playback_position_millis", -1L);
                                if (colInt(wnCur, "browsable", 1) == 0 && pos <= 0) continue;
                                long id = colLong(wnCur, "_id", -1L);
                                if (id >= 0 && !seenWnIds.add(id)) continue;
                                RawTvProgram r = parseTvProgramRow(wnCur, pkg, "", "", 0);
                                if (r != null) rows.add(r);
                            }
                        }
                    } catch (Throwable t) {
                        android.util.Log.w("tvOSLauncher", "watch_next_program?package query failed for " + queryPkg + ": " + t);
                    } finally {
                        if (wnCur != null) {
                            try { wnCur.close(); } catch (Throwable ignored) { }
                        }
                    }
                }
            }

            // 2. Query channels unfiltered first, then ?package= fallback
            List<Long> channelIds = new ArrayList<>();
            Map<Long, String> channelNames = new HashMap<>();
            Map<Long, String> channelLinks = new HashMap<>();
            Map<Long, Boolean> channelPriority = new HashMap<>();
            android.database.Cursor chAllCur = null;
            try {
                android.net.Uri chUri = android.net.Uri.parse("content://android.media.tv/channel");
                chAllCur = c.getContentResolver().query(chUri, null, null, null, null);
                if (chAllCur != null) {
                    while (chAllCur.moveToNext()) {
                        String rowPkg = colStr(chAllCur, "package_name");
                        if (!matchesPackage(pkg, rowPkg)) continue;
                        collectChannelRow(chAllCur, channelIds, channelNames, channelLinks, channelPriority);
                    }
                }
            } catch (Throwable t) {
                android.util.Log.w("tvOSLauncher", "channel query failed for " + pkg + ": " + t);
            } finally {
                if (chAllCur != null) {
                    try { chAllCur.close(); } catch (Throwable ignored) { }
                }
            }

            if (channelIds.isEmpty()) {
                for (String queryPkg : packageCandidates(pkg)) {
                    android.database.Cursor chCur = null;
                    try {
                        android.net.Uri chUri = android.net.Uri.parse("content://android.media.tv/channel")
                                .buildUpon().appendQueryParameter("package", queryPkg).build();
                        chCur = c.getContentResolver().query(chUri, null, null, null, null);
                        if (chCur != null) {
                            while (chCur.moveToNext()) {
                                collectChannelRow(chCur, channelIds, channelNames, channelLinks, channelPriority);
                            }
                        }
                    } catch (Throwable t) {
                        android.util.Log.w("tvOSLauncher", "channel?package query failed for " + queryPkg + ": " + t);
                    } finally {
                        if (chCur != null) {
                            try { chCur.close(); } catch (Throwable ignored) { }
                        }
                    }
                }
            }

            // 3. Query preview_program per channel (?channel=<cid>) first (standard AOSP READ_TV_LISTINGS URI),
            //    with unfiltered and ?package= fallbacks.
            java.util.Set<Long> seenPpIds = new java.util.HashSet<>();
            int ppAdded = 0;
            for (Long cidObj : channelIds) {
                android.database.Cursor ppChCur = null;
                try {
                    android.net.Uri ppChUri = android.net.Uri.parse("content://android.media.tv/preview_program")
                            .buildUpon().appendQueryParameter("channel", String.valueOf(cidObj)).build();
                    ppChCur = c.getContentResolver().query(ppChUri, null, null, null, null);
                    ppAdded += collectPreviewProgramRows(
                            ppChCur, pkg, false, channelNames, channelLinks, channelPriority, seenPpIds, rows);
                } catch (Throwable t) {
                    android.util.Log.w("tvOSLauncher", "preview_program?channel query failed for cid=" + cidObj + ": " + t);
                } finally {
                    if (ppChCur != null) {
                        try { ppChCur.close(); } catch (Throwable ignored) { }
                    }
                }
            }

            if (ppAdded == 0) {
                android.database.Cursor ppAllCur = null;
                try {
                    android.net.Uri ppUri = android.net.Uri.parse("content://android.media.tv/preview_program");
                    ppAllCur = c.getContentResolver().query(ppUri, null, null, null, null);
                    ppAdded += collectPreviewProgramRows(
                            ppAllCur, pkg, true, channelNames, channelLinks, channelPriority, seenPpIds, rows);
                } catch (Throwable t) {
                    android.util.Log.w("tvOSLauncher", "preview_program query failed for " + pkg + ": " + t);
                } finally {
                    if (ppAllCur != null) {
                        try { ppAllCur.close(); } catch (Throwable ignored) { }
                    }
                }
            }

            if (ppAdded == 0) {
                for (String queryPkg : packageCandidates(pkg)) {
                    android.database.Cursor ppCur = null;
                    try {
                        android.net.Uri ppUri = android.net.Uri.parse("content://android.media.tv/preview_program")
                                .buildUpon().appendQueryParameter("package", queryPkg).build();
                        ppCur = c.getContentResolver().query(ppUri, null, null, null, null);
                        collectPreviewProgramRows(
                                ppCur, pkg, false, channelNames, channelLinks, channelPriority, seenPpIds, rows);
                    } catch (Throwable t) {
                        android.util.Log.w("tvOSLauncher", "preview_program?package query failed for " + queryPkg + ": " + t);
                    } finally {
                        if (ppCur != null) {
                            try { ppCur.close(); } catch (Throwable ignored) { }
                        }
                    }
                }
            }

            java.util.Collections.sort(rows, (a, b) -> {
                int cmp = Integer.compare(a.priorityBucket, b.priorityBucket);
                if (cmp != 0) return cmp;
                if (a.priorityBucket == 0 || a.priorityBucket == 1) {
                    int eCmp = Long.compare(b.engagementTs, a.engagementTs);
                    if (eCmp != 0) return eCmp;
                    return Long.compare(b.id, a.id);
                }
                int wCmp = Integer.compare(b.weight, a.weight);
                if (wCmp != 0) return wCmp;
                return Long.compare(a.id, b.id);
            });

            for (RawTvProgram r : rows) {
                if (out.size() >= max) break;
                out.add(toSuggestionItem(r));
            }
            return out;
        }

        private static RawTvProgram parseTvProgramRow(
                android.database.Cursor cur, String pkg, String channelName, String channelLink, int bucket) {
            String title = colStr(cur, "title");
            String epTitle = colStr(cur, "episode_title");
            String seasonNum = colStr(cur, "season_display_number");
            String epNum = colStr(cur, "episode_display_number");
            String shortDesc = colStr(cur, "short_description");
            if (title.isEmpty() && !epTitle.isEmpty()) {
                title = epTitle;
                epTitle = "";
            }
            if (title.isEmpty() && !shortDesc.isEmpty()) {
                title = shortDesc;
                shortDesc = "";
            }
            if (title.isEmpty() && channelName != null && !channelName.isEmpty()) {
                title = channelName;
            }
            if (title.isEmpty()) return null;

            long pos = colLong(cur, "last_playback_position_millis", -1L);
            long dur = colLong(cur, "duration_millis", 0L);
            if (dur > 0 && pos > dur * 0.97) return null;

            StringBuilder subSb = new StringBuilder();
            if (!seasonNum.isEmpty() && !epNum.isEmpty()) {
                subSb.append('S').append(seasonNum).append(" · E").append(epNum);
                if (!epTitle.isEmpty() && !epTitle.equalsIgnoreCase(title)) {
                    subSb.append(" · ").append(epTitle);
                }
            } else if (!epNum.isEmpty()) {
                subSb.append('E').append(epNum);
                if (!epTitle.isEmpty() && !epTitle.equalsIgnoreCase(title)) {
                    subSb.append(" · ").append(epTitle);
                }
            } else if (!epTitle.isEmpty() && !epTitle.equalsIgnoreCase(title)) {
                subSb.append(epTitle);
            } else if (!shortDesc.isEmpty() && !shortDesc.equalsIgnoreCase(title)) {
                subSb.append(shortDesc);
            } else if (channelName != null && !channelName.isEmpty() && !channelName.equalsIgnoreCase(title)) {
                subSb.append(channelName);
            }

            String thumbUri = colStr(cur, "thumbnail_uri");
            String posterUri = colStr(cur, "poster_art_uri");
            String logoUri = colStr(cur, "logo_uri");
            String art = !thumbUri.isEmpty() ? thumbUri : (!posterUri.isEmpty() ? posterUri : logoUri);

            String intentUri = colStr(cur, "intent_uri");
            if (intentUri.isEmpty()) intentUri = colStr(cur, "preview_video_uri");
            if (intentUri.isEmpty() && channelLink != null) intentUri = channelLink;

            RawTvProgram r = new RawTvProgram();
            r.id = colLong(cur, "_id", 0L);
            r.pkg = pkg;
            r.title = title;
            r.sub = subSb.toString();
            r.art = art;
            r.link = intentUri;
            r.pos = pos;
            r.dur = dur;
            r.engagementTs = colLong(cur, "last_engagement_time_utc_millis", 0L);
            r.weight = colInt(cur, "weight", 0);
            r.priorityBucket = bucket;
            return r;
        }

        private static Suggestions.Item toSuggestionItem(RawTvProgram r) {
            Suggestions.Item it = new Suggestions.Item();
            it.key = r.pkg + "|" + r.title;
            it.id = it.key.hashCode();
            it.type = "continue";
            it.pkg = r.pkg;
            it.title = r.title;
            it.overview = r.sub != null ? r.sub : "";
            it.backdrop = r.art != null ? r.art : "";
            it.link = r.link != null ? r.link : "";
            it.year = "";
            it.genres = "";
            it.published = r.pos;
            it.progress = r.dur > 0 && r.pos > 0 ? Math.min(1f, r.pos / (float) r.dur) : -1f;
            it.remainingMin = r.dur > 0 && r.pos > 0 ? (int) Math.max(1, (r.dur - r.pos) / 60000L) : -1;
            return it;
        }

        private static String colStr(android.database.Cursor c, String col) {
            try {
                int idx = c.getColumnIndex(col);
                if (idx >= 0 && !c.isNull(idx)) {
                    String s = c.getString(idx);
                    return s != null ? s.trim() : "";
                }
            } catch (Throwable ignored) {
            }
            return "";
        }

        private static long colLong(android.database.Cursor c, String col, long def) {
            try {
                int idx = c.getColumnIndex(col);
                if (idx >= 0 && !c.isNull(idx)) {
                    return c.getLong(idx);
                }
            } catch (Throwable ignored) {
            }
            return def;
        }

        private static int colInt(android.database.Cursor c, String col, int def) {
            try {
                int idx = c.getColumnIndex(col);
                if (idx >= 0 && !c.isNull(idx)) {
                    return c.getInt(idx);
                }
            } catch (Throwable ignored) {
            }
            return def;
        }

        static boolean isYouTubePkg(String pkg) {
            if (pkg == null) return false;
            String p = pkg.toLowerCase(java.util.Locale.ROOT);
            return p.contains("youtube") || p.contains("smarttube") || p.contains("teamsmart.videomanager");
        }

        static String extractYouTubeVideoId(String raw) {
            if (raw == null || raw.isEmpty()) return "";
            String s = raw.trim();
            if (s.matches("^[a-zA-Z0-9_-]{11}$")) return s;
            java.util.regex.Matcher mVi = java.util.regex.Pattern
                    .compile("(?:/vi/|/vi_webp/|v=|youtu\\.be/|/embed/|/shorts/)([a-zA-Z0-9_-]{11})")
                    .matcher(s);
            if (mVi.find()) return mVi.group(1);
            return "";
        }

        static String searchYouTubeVideoId(String title, String sub) {
            if (title == null || title.trim().isEmpty()) return "";
            java.net.HttpURLConnection conn = null;
            try {
                String q = title.trim() + (sub != null && !sub.trim().isEmpty() ? " " + sub.trim() : "");
                String urlStr = "https://www.youtube.com/results?search_query="
                        + java.net.URLEncoder.encode(q, "UTF-8") + "&hl=en";
                conn = (java.net.HttpURLConnection) new java.net.URL(urlStr).openConnection();
                conn.setConnectTimeout(3500);
                conn.setReadTimeout(3500);
                conn.setRequestProperty("User-Agent",
                        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36");
                try (java.io.InputStream in = conn.getInputStream()) {
                    byte[] bytes = Suggestions.readAll(in);
                    String html = new String(bytes, StandardCharsets.UTF_8);
                    java.util.regex.Matcher m = java.util.regex.Pattern
                            .compile("\"videoId\":\"([a-zA-Z0-9_-]{11})\"")
                            .matcher(html);
                    if (m.find()) {
                        return m.group(1);
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
            return "";
        }

        static void openContinueItem(MainActivity host, Suggestions.Item it, Runnable fallbackAppLaunch) {
            if (host == null || it == null) return;
            final String pkg = it.pkg != null ? it.pkg : "";
            final String existingLink = it.link != null ? it.link.trim() : "";
            final long posMs = it.published;

            // 1. Handle Android TV TvContract intent_uri ("intent://...#Intent;...;end" or "#Intent;...")
            if (existingLink.startsWith("intent:") || existingLink.contains("#Intent;")) {
                try {
                    android.content.Intent parsed = android.content.Intent.parseUri(
                            existingLink, android.content.Intent.URI_INTENT_SCHEME);
                    if (parsed != null) {
                        if (parsed.getPackage() == null && parsed.getComponent() == null && !pkg.isEmpty()) {
                            parsed.setPackage(pkg);
                        }
                        host.prepareForAppLaunch();
                        if (Suggestions.start(host, parsed)) {
                            host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit);
                            host.io.execute(() -> host.noteLaunched(pkg));
                            return;
                        }
                        if (parsed.getPackage() != null) {
                            parsed.setPackage(null);
                            if (Suggestions.start(host, parsed)) {
                                host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit);
                                host.io.execute(() -> host.noteLaunched(pkg));
                                return;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            if (isYouTubePkg(pkg)) {
                String ytId = extractYouTubeVideoId(existingLink);
                if (ytId.isEmpty()) ytId = extractYouTubeVideoId(it.backdrop);
                if (!ytId.isEmpty()) {
                    if (launchYouTubeVideo(host, pkg, ytId, posMs)) return;
                }
                if (!existingLink.isEmpty() && !existingLink.startsWith("intent:")) {
                    android.content.Intent viewIntent = new android.content.Intent(
                            android.content.Intent.ACTION_VIEW, android.net.Uri.parse(existingLink))
                            .setPackage(pkg);
                    host.prepareForAppLaunch();
                    if (Suggestions.start(host, viewIntent)) {
                        host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit);
                        host.io.execute(() -> host.noteLaunched(pkg));
                        return;
                    }
                }
                // Resolve videoId asynchronously from title + channel name if not cached yet
                host.io.execute(() -> {
                    String resolvedId = searchYouTubeVideoId(it.title, it.overview);
                    if (!resolvedId.isEmpty()) {
                        updateLinkForKey(host.getApplicationContext(), it.key,
                                "https://www.youtube.com/watch?v=" + resolvedId);
                        it.link = "https://www.youtube.com/watch?v=" + resolvedId;
                        host.handler.post(() -> {
                            if (!launchYouTubeVideo(host, pkg, resolvedId, posMs) && fallbackAppLaunch != null) {
                                fallbackAppLaunch.run();
                            }
                        });
                    } else {
                        host.handler.post(() -> {
                            android.content.Intent searchIntent = new android.content.Intent(android.content.Intent.ACTION_SEARCH)
                                    .setPackage(pkg)
                                    .putExtra(android.app.SearchManager.QUERY, it.title);
                            host.prepareForAppLaunch();
                            if (Suggestions.start(host, searchIntent)) {
                                host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit);
                                host.io.execute(() -> host.noteLaunched(pkg));
                            } else if (fallbackAppLaunch != null) {
                                fallbackAppLaunch.run();
                            }
                        });
                    }
                });
                return;
            }

            if (!existingLink.isEmpty()) {
                try {
                    android.content.Intent viewIntent = new android.content.Intent(
                            android.content.Intent.ACTION_VIEW, android.net.Uri.parse(existingLink));
                    if (!pkg.isEmpty()) viewIntent.setPackage(pkg);
                    host.prepareForAppLaunch();
                    if (Suggestions.start(host, viewIntent)) {
                        host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit);
                        host.io.execute(() -> host.noteLaunched(pkg));
                        return;
                    }
                    if (!pkg.isEmpty()) {
                        viewIntent.setPackage(null);
                        if (Suggestions.start(host, viewIntent)) {
                            host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit);
                            host.io.execute(() -> host.noteLaunched(pkg));
                            return;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (fallbackAppLaunch != null) {
                fallbackAppLaunch.run();
            }
        }

        private static boolean launchYouTubeVideo(MainActivity host, String pkg, String videoId, long posMs) {
            long resumeSec = posMs > 5000L ? (posMs / 1000L) : 0L;
            String watchUrl = "https://www.youtube.com/watch?v=" + videoId
                    + (resumeSec > 0 ? "&t=" + resumeSec + "s" : "");
            String vndUrl = "vnd.youtube://" + videoId
                    + (resumeSec > 0 ? "?t=" + resumeSec : "");
            String[] urls = {watchUrl, vndUrl};
            for (String u : urls) {
                android.content.Intent vi = new android.content.Intent(
                        android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u))
                        .setPackage(pkg);
                vi.putExtra("force_fullscreen", true);
                host.prepareForAppLaunch();
                if (Suggestions.start(host, vi)) {
                    host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit);
                    host.io.execute(() -> host.noteLaunched(pkg));
                    return true;
                }
            }
            return false;
        }
    }
}
