package com.techgenius.tvoslauncher;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Nuvio Cloud account access for the dock's "continue watching" popup.
 * Sign-in is the same QR / device flow the Nuvio TV app uses, so no email or password is ever
 * stored here — only the session tokens. Every method blocks: call them off the UI thread.
 *
 * Endpoints: https://nuvio.tv/docs (public API). The three QR-login calls are not in the public
 * docs (same ones the Nuvio TV app and the Home Assistant integration use) and could change.
 */
final class NuvioCloud extends WatchCloud {

    static final String BASE = "https://api.nuvio.tv";
    /** Nuvio's public client key (published in its API docs; ships inside every Nuvio app). */
    static final String KEY = "sb_publishable_1Clq8rlTVACkdcZuqr6_AD__xUUC_EN";
    static final String PREFS = "nuvio_cloud";
    private static final String K_ACCESS = "access", K_REFRESH = "refresh", K_EXPIRES = "expires_at",
            K_PROFILE = "profile", K_META = "meta_cache", K_PROFILES = "profiles_cache",
            K_NEXT = "next_up_", K_SHARED_ADDONS = "shared_addons";
    static final int MAX_PROFILES = MAX_CACHED_PROFILES;
    /** Nuvio marks >= 90% as watched (WatchProgress.COMPLETED_THRESHOLD). */
    static final double WATCHED_FRACTION = 0.90;

    NuvioCloud(Context c) {
        super(c, PREFS);
    }

    @Override String name() { return "Nuvio"; }

    @Override boolean ownsPackage(String pkg) { return isNuvioApp(ctx, pkg); }

    @Override String defaultPackage() {
        String pkg = installedApp(ctx);
        return pkg != null ? pkg : OFFICIAL_PKG;
    }

    @Override List<String> deepLinks(Item it) {
        return titleLinks(it.isSeries(), it.contentId);
    }

    // ------------------------------------------------------------------ Nuvio apps (official + linked forks)

    /** The official Nuvio TV app. Every com.nuvio.* package is always treated as Nuvio. */
    static final String OFFICIAL_PKG = "com.nuvio.tv";
    /** "settings" prefs: packages of Nuvio forks the user linked in Settings › Apps › Nuvio. */
    static final String PREF_LINKED = "nuvio_linked_apps";

    /** The official Nuvio namespace (built in, can't be unlinked). */
    static boolean isOfficial(String pkg) {
        return pkg != null && pkg.startsWith("com.nuvio.");
    }

    /** Forks that sign in to the same Nuvio account (e.g. Nuvio Native Legacy), chosen by the user. */
    static Set<String> linkedApps(Context c) {
        Set<String> s = c.getSharedPreferences("settings", Context.MODE_PRIVATE).getStringSet(PREF_LINKED, null);
        return s == null ? new HashSet<>() : new HashSet<>(s);
    }

    static void setLinked(Context c, String pkg, boolean linked) {
        Set<String> s = linkedApps(c);
        if (linked) s.add(pkg); else s.remove(pkg);
        c.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putStringSet(PREF_LINKED, s).apply();
    }

    /** Whether this package shows Nuvio's continue watching: the official app or a linked fork. */
    static boolean isNuvioApp(Context c, String pkg) {
        return isOfficial(pkg) || (pkg != null && linkedApps(c).contains(pkg));
    }

    /** The installed Nuvio app titles open in: the official one, else a linked fork; null when none is installed. */
    static String installedApp(Context c) {
        List<String> all = installedApps(c);
        return all.isEmpty() ? null : all.get(0);
    }

    /** Every installed Nuvio app: the official one first, then linked forks (A-Z by package). */
    static List<String> installedApps(Context c) {
        List<String> out = new ArrayList<>();
        if (Suggestions.installed(c, OFFICIAL_PKG)) out.add(OFFICIAL_PKG);
        List<String> linked = new ArrayList<>(linkedApps(c));
        Collections.sort(linked);
        for (String pkg : linked) if (!out.contains(pkg) && Suggestions.installed(c, pkg)) out.add(pkg);
        return out;
    }

    /**
     * Links that open a title in a Nuvio app, most exact first (the opener uses the first one the
     * app handles): Nuvio's own detail page, then the title's IMDb page, which forks like Nuvio
     * Native Legacy open instead of nuvio:// links.
     */
    static List<String> titleLinks(boolean series, String contentId) {
        List<String> out = new ArrayList<>();
        out.add("nuvio://detail/" + (series ? "series" : "movie") + "/" + Uri.encode(contentId, ":"));
        int colon = contentId.indexOf(':');
        String base = colon >= 0 ? contentId.substring(0, colon) : contentId;
        if (base.startsWith("tt")) out.add("https://www.imdb.com/title/" + base + "/");
        return out;
    }

    @Override String popupPrefKey() { return "nuvio_popup"; }

    /** More than the default five, so Up next and upcoming episodes fit behind the half-watched titles. */
    @Override int maxItems() { return 12; }

    @Override boolean isSignedIn() {
        return !prefs.getString(K_REFRESH, "").isEmpty();
    }

    /** Nuvio profile 1..6 whose progress is shown. Profile 1 is the main profile. */
    @Override int profile() {
        return prefs.getInt(K_PROFILE, 1);
    }

    @Override void setProfile(int index) {
        prefs.edit().putInt(K_PROFILE, Math.max(1, Math.min(MAX_PROFILES, index))).apply();
    }

    /** The account's profiles, sorted by index. Also cached for instant display next time. */
    @Override List<Profile> profiles() throws Exception {
        JSONArray a = new JSONArray(rpc("sync_pull_profiles", new JSONObject()));
        List<Profile> out = new ArrayList<>();
        Set<String> sharedAddons = new HashSet<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            int idx = o.optInt("profile_index", -1);
            if (idx < 1 || idx > MAX_PROFILES) continue;
            Profile p = new Profile();
            p.index = idx;
            p.name = o.isNull("name") ? "" : o.optString("name", "").trim();
            out.add(p);
            if (idx != 1 && o.optBoolean("uses_primary_addons")) sharedAddons.add(String.valueOf(idx));
        }
        Collections.sort(out, (x, y) -> Integer.compare(x.index, y.index));
        JSONArray cache = new JSONArray();
        for (Profile p : out) cache.put(new JSONObject().put("i", p.index).put("n", p.name));
        prefs.edit().putString(K_PROFILES, cache.toString()).putStringSet(K_SHARED_ADDONS, sharedAddons).apply();
        return out;
    }

    @Override List<Profile> loadProfilesCache() {
        List<Profile> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs.getString(K_PROFILES, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Profile p = new Profile();
                p.index = o.getInt("i");
                p.name = o.optString("n", "");
                out.add(p);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    @Override synchronized void signOut() {
        String access = prefs.getString(K_ACCESS, "");
        if (!access.isEmpty()) {
            try {
                // scope=local ends only this launcher's session. The default ("global") would
                // also sign the Nuvio apps out on every device.
                post("/auth/v1/logout?scope=local", null, access);
            } catch (Exception ignored) {
                // Signing out locally is what matters.
            }
        }
        SharedPreferences.Editor e = prefs.edit()
                .remove(K_ACCESS).remove(K_REFRESH).remove(K_EXPIRES).remove(K_PROFILES)
                .remove(K_SHARED_ADDONS);
        for (int p = 1; p <= MAX_PROFILES; p++) e.remove(K_NEXT + p);
        clearCache(e);
        e.apply();
    }

    // ------------------------------------------------------------------ QR login

    @Override QrLogin startQrLogin(String deviceName) throws Exception {
        byte[] raw = new byte[24];
        new SecureRandom().nextBytes(raw);
        String nonce = Base64.encodeToString(raw, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);

        JSONObject body = new JSONObject()
                .put("p_device_nonce", nonce)
                .put("p_redirect_base_url", "https://nuvio.tv/link")
                .put("p_device_type", "tv")
                .put("p_device_name", deviceName);
        JSONObject o = new JSONArray(post("/rest/v1/rpc/start_device_login_session", body, null)).optJSONObject(0);
        if (o == null) throw new IllegalStateException("Nuvio returned no login session");

        QrLogin l = new QrLogin();
        l.nonce = nonce;
        l.deviceCode = o.getString("device_code");
        l.userCode = o.getString("user_code");
        l.verificationUrl = o.optString("verification_uri", "https://nuvio.tv/link");
        String complete = o.optString("verification_uri_complete", "");
        l.qrUrl = complete.isEmpty() ? l.verificationUrl + "?code=" + l.userCode : complete;
        l.intervalMs = Math.max(2, o.optLong("poll_interval_seconds", 3)) * 1000L;
        // The server's codes last 5 minutes; it also reports "expired" itself when polled.
        l.expiresAt = System.currentTimeMillis() + 5 * 60_000L - 5_000L;
        return l;
    }

    @Override synchronized boolean pollQrLogin(QrLogin l) throws Exception {
        if (l.expired()) throw new QrExpiredException("expired");
        JSONObject body = new JSONObject().put("p_code", l.deviceCode).put("p_device_nonce", l.nonce);
        JSONObject s = new JSONArray(post("/rest/v1/rpc/poll_tv_login_session", body, null)).optJSONObject(0);
        if (s == null) return false;
        long next = s.optLong("poll_interval_seconds", 0);
        if (next > 0) l.intervalMs = Math.max(2, next) * 1000L;

        String status = s.optString("status", "").toLowerCase();
        if ("approved".equals(status)) {
            JSONObject ex = new JSONObject().put("code", l.deviceCode).put("device_nonce", l.nonce);
            saveSession(new JSONObject(post("/functions/v1/tv-logins-exchange", ex, null)));
            return true;
        }
        if ("expired".equals(status) || "used".equals(status) || "cancelled".equals(status)) {
            throw new QrExpiredException(status);
        }
        return false;  // "pending"
    }

    // ------------------------------------------------------------------ continue watching

    /**
     * The same row the Nuvio app shows, with title + poster filled in (see {@link #enrich}).
     * Follows the app's rules (NuvioTV HomeViewModelContinueWatching):
     * - Per title only its most recent entry counts (ties, e.g. a season marked watched at once:
     *   the highest episode). An older half-watched episode never comes back once a later one
     *   was finished. Episodes marked watched (watched_items) count as finished entries too, also
     *   for shows that have no playback progress (any more).
     * - That entry not finished (under 90%): a resume card.
     * - A show whose latest entry is finished: a card for the episode after the furthest finished
     *   one, "Up next" once it has aired and "Coming in 4 days" before that (see
     *   {@link #fetchNextEpisode}). Not for shows removed from the row in the app.
     *   Finished movies, and shows without a next episode, drop out.
     * - Newest first. A new episode counts from the day it aired, so its show moves to the front.
     */
    @Override List<Item> continueWatching(int profile, int max) throws Exception {
        JSONObject body = new JSONObject().put("p_profile_id", profile).put("p_limit", 200);
        JSONArray rows = new JSONArray(rpc("sync_pull_watch_progress", body));

        Map<String, Item> latest = new LinkedHashMap<>();
        Map<String, Item> furthestFinished = new HashMap<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject o = rows.getJSONObject(i);
            Item it = new Item();
            it.contentId = o.optString("content_id", "");
            it.type = normalizeType(o.optString("content_type", "movie"));
            it.videoId = o.optString("video_id", it.contentId);
            it.season = o.isNull("season") ? -1 : o.optInt("season", -1);
            it.episode = o.isNull("episode") ? -1 : o.optInt("episode", -1);
            it.position = o.optLong("position");
            it.duration = o.optLong("duration");
            it.lastWatched = o.optLong("last_watched");
            consider(it, latest, furthestFinished);
        }
        for (Item it : watchedItems(profile)) consider(it, latest, furthestFinished);

        AppSettings settings = appSettings(profile);
        List<Item> recent = new ArrayList<>(latest.values());
        Collections.sort(recent, (a, b) -> Long.compare(b.lastWatched, a.lastWatched));
        List<Item> out = new ArrayList<>();
        List<Item> seeds = new ArrayList<>();
        for (Item it : recent) {
            if (!finished(it)) {
                out.add(it);
                continue;
            }
            Item seed = furthestFinished.get(it.contentId);
            if (seed == null || !seed.baseId().startsWith("tt") || seeds.size() >= MAX_NEXT_UP_SHOWS
                    || settings.dismissed.contains(it.contentId)) {
                continue;
            }
            seed.lastWatched = it.lastWatched;
            seeds.add(seed);
        }
        for (Item next : nextUp(profile, seeds)) {
            if (settings.showUpcoming || !next.upcoming()) out.add(next);
        }

        final long now = System.currentTimeMillis();
        Collections.sort(out, (a, b) -> Long.compare(rowTime(b, now), rowTime(a, now)));
        if (out.size() > max) out = new ArrayList<>(out.subList(0, max));
        enrich(profile, out);
        saveCache(profile, out);
        return out;
    }

    /** A new episode stops moving its show to the front this long after it aired. */
    private static final long NEW_EPISODE_MS = 60L * 86_400_000L;

    /** What the row is sorted by: when the title was last watched, or when its new episode came out since. */
    private static long rowTime(Item it, long now) {
        boolean newEpisode = it.upNext && it.release > it.lastWatched
                && it.release <= now && now - it.release < NEW_EPISODE_MS;
        return newEpisode ? it.release : it.lastWatched;
    }

    /** The Nuvio app's own settings for this row, synced per profile. */
    private static final class AppSettings {
        /** Shows the user removed from the row; the app forgets one again when it's watched on. */
        final Set<String> dismissed = new HashSet<>();
        /** "Show unaired next up" (on by default). */
        boolean showUpcoming = true;
    }

    /** The app's defaults when they can't be loaded. */
    private AppSettings appSettings(int profile) throws Exception {
        AppSettings s = new AppSettings();
        try {
            JSONObject body = new JSONObject().put("p_profile_id", profile).put("p_platform", "tv");
            JSONObject row = new JSONArray(rpc("sync_pull_profile_settings_blob", body)).optJSONObject(0);
            JSONObject blob = row != null ? row.optJSONObject("settings_json") : null;
            JSONObject features = blob != null ? blob.optJSONObject("features") : null;
            if (features == null) return s;
            // Every setting is stored as {"type": ..., "value": ...}.
            JSONObject layout = features.optJSONObject("layout_settings");
            JSONObject unaired = layout != null ? layout.optJSONObject("show_unaired_next_up") : null;
            if (unaired != null) s.showUpcoming = unaired.optBoolean("value", true);
            JSONObject trakt = features.optJSONObject("trakt_settings");
            JSONObject keys = trakt != null ? trakt.optJSONObject("dismissed_next_up_keys") : null;
            JSONArray ids = keys != null ? keys.optJSONArray("value") : null;
            for (int i = 0; ids != null && i < ids.length(); i++) {
                s.dismissed.add(ids.optString(i).split("\\|", 2)[0].trim());  // older apps: "id|season|episode"
            }
        } catch (NotSignedInException e) {
            throw e;
        } catch (Exception e) {
            android.util.Log.w("NuvioCloud", "Couldn't load Nuvio's settings", e);
        }
        return s;
    }

    /** Adds one progress or watched entry: tracks each title's latest entry and furthest finished episode. */
    private static void consider(Item it, Map<String, Item> latest, Map<String, Item> furthestFinished) {
        if (it.contentId.isEmpty()) return;
        // Opened but never really started (e.g. the stream didn't load): not progress, and it
        // must not hide the show's Up next card.
        if (!finished(it) && it.position <= 0) return;
        Item prev = latest.get(it.contentId);
        if (prev == null || it.lastWatched > prev.lastWatched
                || (it.lastWatched == prev.lastWatched && episodeOrder(it, prev) > 0)) {
            latest.put(it.contentId, it);
        }
        if (it.isSeries() && it.season > 0 && it.episode >= 0 && finished(it)) {
            Item f = furthestFinished.get(it.contentId);
            if (f == null || episodeOrder(it, f) > 0) furthestFinished.put(it.contentId, it);
        }
    }

    private static String normalizeType(String type) {
        return "tv".equalsIgnoreCase(type) ? "series" : type.toLowerCase(java.util.Locale.ROOT);
    }

    /** Watched-items pages read per refresh (900 each, like the Nuvio app's sync). */
    private static final int WATCHED_PAGE_SIZE = 900, MAX_WATCHED_PAGES = 3;

    /**
     * The profile's watched items (marked watched or finished), as finished entries: full
     * progress, last watched = watched_at. Empty when they can't be loaded (the row then
     * falls back to progress alone).
     */
    private List<Item> watchedItems(int profile) throws Exception {
        List<Item> out = new ArrayList<>();
        try {
            for (int page = 1; page <= MAX_WATCHED_PAGES; page++) {
                JSONObject body = new JSONObject().put("p_profile_id", profile)
                        .put("p_page", page).put("p_page_size", WATCHED_PAGE_SIZE);
                JSONArray rows = new JSONArray(rpc("sync_pull_watched_items", body));
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject o = rows.getJSONObject(i);
                    Item it = new Item();
                    it.contentId = o.optString("content_id", "");
                    it.type = normalizeType(o.optString("content_type", "movie"));
                    it.season = o.isNull("season") ? -1 : o.optInt("season", -1);
                    it.episode = o.isNull("episode") ? -1 : o.optInt("episode", -1);
                    it.videoId = it.isSeries() && it.season >= 0 && it.episode >= 0
                            ? it.contentId + ":" + it.season + ":" + it.episode : it.contentId;
                    if (it.isSeries() && it.episode < 0) continue;  // a whole show, not an episode
                    it.position = 1;
                    it.duration = 1;
                    it.lastWatched = o.optLong("watched_at");
                    out.add(it);
                }
                if (rows.length() < WATCHED_PAGE_SIZE) break;
            }
        } catch (NotSignedInException e) {
            throw e;
        } catch (Exception e) {
            android.util.Log.w("NuvioCloud", "Couldn't load watched items", e);
        }
        return out;
    }

    /** Most recently watched shows checked for a next episode. */
    private static final int MAX_NEXT_UP_SHOWS = 100;
    /**
     * Shows looked up online per refresh (each one downloads the show's episode list), and how
     * many at once. Answers are kept, so the next refresh gets further.
     */
    private static final int MAX_NEXT_UP_LOOKUPS = 32, NEXT_UP_THREADS = 3;
    /** How long an answer is used: air dates move and new episodes get announced; aired ones stay. */
    private static final long NEXT_AIRED_TTL_MS = 7 * 86_400_000L, NEXT_OPEN_TTL_MS = 12 * 3_600_000L;
    /** Like the Nuvio app: a new season shows up this many days before its first episode. */
    private static final int NEW_SEASON_DAYS = 7;

    private static boolean finished(Item it) {
        return it.duration > 0 && it.fraction() >= WATCHED_FRACTION;
    }

    private static int episodeOrder(Item a, Item b) {
        if (a.season != b.season) return Integer.compare(a.season, b.season);
        return Integer.compare(a.episode, b.episode);
    }

    /**
     * Cards for the episode after each finished one in {@code seeds} (most recently watched
     * first). Shows without a next episode, or that couldn't be looked up, are left out.
     */
    private List<Item> nextUp(int profile, List<Item> seeds) {
        JSONObject old;
        try {
            old = new JSONObject(prefs.getString(K_NEXT + profile, "{}"));
        } catch (Exception e) {
            old = new JSONObject();
        }
        long now = System.currentTimeMillis();
        List<Item> due = new ArrayList<>();
        for (Item seed : seeds) {
            JSONObject known = old.optJSONObject(nextKey(seed));
            if (due.size() < MAX_NEXT_UP_LOOKUPS && (known == null || nextExpired(known, now))) due.add(seed);
        }
        List<MetaAddon> addons = due.isEmpty() ? new ArrayList<>() : metaAddons(profile);
        ExecutorService pool = Executors.newFixedThreadPool(NEXT_UP_THREADS);
        Map<String, Future<JSONObject>> lookups = new HashMap<>();
        for (Item seed : due) lookups.put(nextKey(seed), pool.submit(() -> fetchNextEpisode(seed, addons)));
        pool.shutdown();

        List<Item> out = new ArrayList<>();
        JSONObject kept = new JSONObject();  // only this row's shows, so the cache can't grow forever
        for (Item seed : seeds) {
            String key = nextKey(seed);
            JSONObject next = old.optJSONObject(key);
            Future<JSONObject> lookup = lookups.get(key);
            try {
                if (lookup != null) next = lookup.get();
            } catch (InterruptedException e) {
                pool.shutdownNow();
                Thread.currentThread().interrupt();
                return out;
            } catch (Exception e) {
                // Offline / server down: the older answer, if any, still beats no card.
            }
            if (next == null) continue;
            try {
                kept.put(key, next);
            } catch (Exception ignored) {
            }
            if (!next.has("v")) continue;  // no next episode
            Item it = new Item();
            it.contentId = seed.contentId;
            it.type = "series";
            it.videoId = next.optString("v");
            it.season = next.optInt("s", -1);
            it.episode = next.optInt("e", -1);
            it.release = next.optLong("r");
            it.upNext = true;
            it.lastWatched = seed.lastWatched;
            out.add(it);
        }
        if (!lookups.isEmpty()) prefs.edit().putString(K_NEXT + profile, kept.toString()).apply();
        return out;
    }

    /** "tt0903747:2:5": the finished episode an answer belongs to, so watching on asks again. */
    private static String nextKey(Item seed) {
        return seed.baseId() + ":" + seed.season + ":" + seed.episode;
    }

    private static boolean nextExpired(JSONObject next, long now) {
        long release = next.optLong("r");
        boolean aired = release > 0 && release <= now;
        long age = now - next.optLong("at");
        return age < 0 || age > (aired ? NEXT_AIRED_TTL_MS : NEXT_OPEN_TTL_MS);
    }

    /**
     * Looks up the episode after {@code seed} (season 0 specials skipped), aired or not. A later
     * season only counts from {@link #NEW_SEASON_DAYS} days before its first episode.
     * Returns {at: time asked} plus, when there is one, v: video id, s/e: season/episode, r: air time.
     */
    private static JSONObject fetchNextEpisode(Item seed, List<MetaAddon> addons) throws Exception {
        String id = seed.baseId();
        JSONArray videos = episodes(id, addons);
        JSONObject best = null;
        int bestS = 0, bestE = 0;
        for (int i = 0; i < videos.length(); i++) {
            JSONObject v = videos.optJSONObject(i);
            if (v == null) continue;
            int s = v.optInt("season", -1);
            int e = v.has("episode") ? v.optInt("episode", -1) : v.optInt("number", -1);
            if (s <= 0 || e < 0) continue;
            boolean after = s > seed.season || (s == seed.season && e > seed.episode);
            if (!after || (best != null && (s > bestS || (s == bestS && e >= bestE)))) continue;
            if (s != seed.season) {
                long release = airTime(v.opt("released"));
                if (release <= 0 || daysUntil(release) > NEW_SEASON_DAYS) continue;
            }
            best = v;
            bestS = s;
            bestE = e;
        }
        JSONObject out = new JSONObject().put("at", System.currentTimeMillis());
        if (best == null) return out;
        return out.put("v", best.optString("id", id + ":" + bestS + ":" + bestE))
                .put("s", bestS).put("e", bestE).put("r", airTime(best.opt("released")));
    }

    /**
     * The show's episode list from the account's own metadata add-on, so air dates match the ones
     * in the Nuvio app (add-ons can differ by a day); else from Cinemeta.
     */
    private static JSONArray episodes(String id, List<MetaAddon> addons) throws Exception {
        for (MetaAddon a : addons) {
            if (!a.supports(id)) continue;
            try {
                JSONArray videos = videos(get(a.url("/meta/series/" + Uri.encode(id, ":") + ".json")));
                if (videos.length() > 0) return videos;
            } catch (Exception ignored) {
                // Add-on down or doesn't know the show: ask the next one.
            }
        }
        return videos(get("https://v3-cinemeta.strem.io/meta/series/" + id + ".json"));
    }

    private static JSONArray videos(String json) throws Exception {
        JSONObject meta = new JSONObject(json).optJSONObject("meta");
        JSONArray videos = meta != null ? meta.optJSONArray("videos") : null;
        return videos != null ? videos : new JSONArray();
    }

    /** Epoch milliseconds of a release date; a plain "2027-01-03" is that day in the TV's time zone. */
    private static long airTime(Object released) {
        if (released instanceof String && ((String) released).trim().length() == 10) {
            try {
                return new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                        .parse(((String) released).trim()).getTime();
            } catch (Exception e) {
                return 0;
            }
        }
        return time(released);
    }

    /** One of the account's add-ons that has show metadata. */
    private static final class MetaAddon {
        /** The add-on's URL without "/manifest.json", and its "?..." part (usually empty). */
        final String base, query;
        /** Ids it knows start with one of these; empty = any id. */
        final List<String> idPrefixes = new ArrayList<>();

        MetaAddon(String url) {
            String u = url.trim();
            int q = u.indexOf('?');
            query = q >= 0 ? u.substring(q) : "";
            if (q >= 0) u = u.substring(0, q);
            base = u.replaceAll("/+$", "").replaceAll("/manifest\\.json$", "").replaceAll("/+$", "");
        }

        String url(String path) { return base + path + query; }

        boolean supports(String id) {
            for (String p : idPrefixes) if (id.startsWith(p)) return true;
            return idPrefixes.isEmpty();
        }
    }

    /** Add-ons asked per show before falling back to Cinemeta. */
    private static final int MAX_META_ADDONS = 2;

    /**
     * The first add-ons with show metadata, in the order set in the Nuvio app. Empty when they
     * can't be loaded. Their URLs can contain the user's own keys: never store or log them.
     */
    private List<MetaAddon> metaAddons(int profile) {
        List<MetaAddon> out = new ArrayList<>();
        try {
            Set<String> shared = prefs.getStringSet(K_SHARED_ADDONS, new HashSet<>());
            int owner = shared.contains(String.valueOf(profile)) ? 1 : profile;
            String user = new JSONArray("[" + rpc("get_sync_owner", new JSONObject()) + "]").getString(0);
            JSONArray rows = new JSONArray(authed("GET", "/rest/v1/addons?select=url,enabled&user_id=eq."
                    + Uri.encode(user) + "&profile_id=eq." + owner + "&order=sort_order", null));
            for (int i = 0; i < rows.length() && out.size() < MAX_META_ADDONS; i++) {
                JSONObject o = rows.getJSONObject(i);
                if (!o.optBoolean("enabled", true)) continue;
                MetaAddon a = new MetaAddon(o.optString("url", ""));
                try {
                    if (readManifest(a, new JSONObject(get(a.url("/manifest.json"))))) out.add(a);
                } catch (Exception ignored) {
                    // Add-on down: try the next one.
                }
            }
        } catch (Exception e) {
            android.util.Log.w("NuvioCloud", "Couldn't load Nuvio's add-ons: " + e.getClass().getSimpleName());
        }
        return out;
    }

    /** Whether the add-on has metadata for shows; also fills in the ids it supports. */
    private static boolean readManifest(MetaAddon a, JSONObject manifest) {
        JSONArray resources = manifest.optJSONArray("resources");
        for (int i = 0; resources != null && i < resources.length(); i++) {
            // Either "meta", or {"name": "meta", "types": [...], "idPrefixes": [...]}.
            JSONObject r = resources.optJSONObject(i);
            if (!"meta".equals(r != null ? r.optString("name") : resources.optString(i))) continue;
            JSONArray types = r != null ? r.optJSONArray("types") : null;
            if (types == null) types = manifest.optJSONArray("types");
            boolean series = types == null || types.length() == 0;
            for (int t = 0; types != null && t < types.length(); t++) series |= "series".equals(types.optString(t));
            if (!series) continue;
            JSONArray ids = r != null ? r.optJSONArray("idPrefixes") : null;
            if (ids == null || ids.length() == 0) ids = manifest.optJSONArray("idPrefixes");
            for (int p = 0; ids != null && p < ids.length(); p++) a.idPrefixes.add(ids.optString(p));
            return true;
        }
        return false;
    }

    /**
     * Progress rows carry no title or artwork. Fill them from (1) a small on-device cache,
     * (2) the profile's Nuvio library, (3) Cinemeta for IMDb ids, (4) TMDB for tmdb: ids when a
     * TMDB token is set in the launcher's Suggestions settings.
     */
    private void enrich(int profile, List<Item> items) {
        JSONObject meta;
        try {
            meta = new JSONObject(prefs.getString(K_META, "{}"));
        } catch (Exception e) {
            meta = new JSONObject();
        }
        Map<String, String[]> library = null;
        boolean changed = false;

        for (Item it : items) {
            String id = it.baseId();
            JSONObject m = meta.optJSONObject(id);
            if (m != null) {
                it.title = m.optString("t", "");
                it.poster = m.optString("p", "");
                if (!it.title.isEmpty()) continue;
            }
            String[] found = null;
            if (library == null) library = libraryIndex(profile);
            found = library.get(id);
            if (found == null || found[1].isEmpty()) {
                try {
                    String[] alt = id.startsWith("tt") ? cinemeta(it.isSeries(), id)
                            : id.startsWith("tmdb:") ? tmdb(it.isSeries(), id.substring(5)) : null;
                    if (alt != null) found = alt;
                } catch (Exception ignored) {
                    // Title stays empty; the card falls back to the content type.
                }
            }
            if (found != null) {
                it.title = found[0];
                it.poster = found[1];
                try {
                    meta.put(id, new JSONObject().put("t", it.title).put("p", it.poster));
                    changed = true;
                } catch (Exception ignored) {
                }
            }
        }
        if (changed) prefs.edit().putString(K_META, meta.toString()).apply();
    }

    /** content_id -> {name, poster} from the profile's Nuvio library (first 500 items). */
    private Map<String, String[]> libraryIndex(int profile) {
        Map<String, String[]> map = new HashMap<>();
        try {
            JSONObject body = new JSONObject().put("p_profile_id", profile).put("p_limit", 500).put("p_offset", 0);
            JSONArray a = new JSONArray(rpc("sync_pull_library", body));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                String poster = o.isNull("poster") ? "" : o.optString("poster", "");
                map.put(o.optString("content_id"), new String[]{o.optString("name", ""), poster});
            }
        } catch (Exception ignored) {
            // The library is only a shortcut for titles/posters.
        }
        return map;
    }

    private static String[] cinemeta(boolean series, String imdbId) throws Exception {
        String url = "https://v3-cinemeta.strem.io/meta/" + (series ? "series" : "movie") + "/" + imdbId + ".json";
        JSONObject meta = new JSONObject(get(url)).optJSONObject("meta");
        if (meta == null) return null;
        return new String[]{meta.optString("name", ""), meta.optString("poster", "")};
    }

    private String[] tmdb(boolean series, String tmdbId) throws Exception {
        if (!Suggestions.hasToken(ctx)) return null;
        JSONObject o = Suggestions.get(ctx, (series ? "/tv/" : "/movie/") + tmdbId);
        String title = o.optString(series ? "name" : "title", "");
        String path = o.isNull("poster_path") ? "" : o.optString("poster_path", "");
        return new String[]{title, path.isEmpty() ? "" : "https://image.tmdb.org/t/p/w342" + path};
    }

    // ------------------------------------------------------------------ session + HTTP

    private String rpc(String name, JSONObject body) throws Exception {
        return authed("POST", "/rest/v1/rpc/" + name, body);
    }

    /** Authenticated call; refreshes the session once if the access token was rejected. */
    private String authed(String method, String path, JSONObject body) throws Exception {
        String token = accessToken();
        try {
            return send(method, path, body, token);
        } catch (HttpException e) {
            if (e.code != 401) throw e;
            return send(method, path, body, refresh());
        }
    }

    private synchronized String accessToken() throws Exception {
        if (!isSignedIn()) throw new NotSignedInException("Nuvio");
        String access = prefs.getString(K_ACCESS, "");
        if (access.isEmpty() || System.currentTimeMillis() > prefs.getLong(K_EXPIRES, 0) - 60_000L) {
            return refresh();
        }
        return access;
    }

    private synchronized String refresh() throws Exception {
        String rt = prefs.getString(K_REFRESH, "");
        if (rt.isEmpty()) throw new NotSignedInException("Nuvio");
        try {
            JSONObject j = new JSONObject(post("/auth/v1/token?grant_type=refresh_token",
                    new JSONObject().put("refresh_token", rt), null));
            saveSession(j);
            return j.getString("access_token");
        } catch (HttpException e) {
            // 400/401: the refresh token is dead -> back to signed out (the popup shows the QR again).
            // Anything else (5xx, 429, offline): keep the session and try again later.
            if (e.code == 400 || e.code == 401) {
                prefs.edit().remove(K_ACCESS).remove(K_REFRESH).remove(K_EXPIRES).apply();
                throw new NotSignedInException("Nuvio");
            }
            throw e;
        }
    }

    private void saveSession(JSONObject j) throws Exception {
        String access = j.getString("access_token");
        String refresh = j.optString("refresh_token", "");
        if (refresh.isEmpty()) refresh = prefs.getString(K_REFRESH, "");
        if (refresh.isEmpty()) throw new IllegalStateException("Nuvio returned no refresh token");
        long expiresIn = j.optLong("expires_in", 3600);
        prefs.edit()
                .putString(K_ACCESS, access)
                .putString(K_REFRESH, refresh)
                .putLong(K_EXPIRES, System.currentTimeMillis() + expiresIn * 1000L)
                .apply();
    }

    private static String post(String path, JSONObject body, String bearer) throws Exception {
        return send("POST", path, body, bearer);
    }

    /** Request to Nuvio. Unauthenticated calls send the public key as the bearer, like Nuvio's own apps. */
    private static String send(String method, String path, JSONObject body, String bearer) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(BASE + path).openConnection();
        try {
            con.setRequestMethod(method);
            con.setConnectTimeout(10_000);
            con.setReadTimeout(15_000);
            con.setRequestProperty("apikey", KEY);
            con.setRequestProperty("Authorization", "Bearer " + (bearer != null ? bearer : KEY));
            con.setRequestProperty("Accept", "application/json");
            if (method.equals("POST")) {
                con.setDoOutput(true);
                con.setRequestProperty("Content-Type", "application/json");
                try (OutputStream os = con.getOutputStream()) {
                    os.write((body != null ? body : new JSONObject()).toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = con.getResponseCode();
            InputStream in = code < 400 ? con.getInputStream() : con.getErrorStream();
            String text = in == null ? "" : read(in);
            if (code < 200 || code >= 300) throw new HttpException(code, text);
            return text.isEmpty() ? "null" : text;
        } finally {
            con.disconnect();
        }
    }
}
