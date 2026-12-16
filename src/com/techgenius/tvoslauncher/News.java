package com.techgenius.tvoslauncher;

import android.content.Context;
import android.content.SharedPreferences;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * News for the top shelf from Portuguese newsrooms' RSS feeds, which carry a large image per
 * story (free, no key): Portugal, Desporto and Mundo stories mixed together. Each story becomes
 * a carousel item \u2014 headline, summary, image, section, source and age (no button: stories are
 * read on the shelf). Fork tvOS-LauncherTuga: the upstream "local" slot is repurposed as sports.
 */
final class News {
    static final String K_SOURCES = "news_sources";
    static final String INDIA = "india", LOCAL = "local", WORLD = "world";
    static final String[] SECTIONS = {INDIA, LOCAL, WORLD};

    /** A newsroom and its feed for each section ({city} is the local city's slug; null = none). */
    static final class Source {
        final String id, name, india, world, local;

        Source(String id, String name, String india, String world, String local) {
            this.id = id;
            this.name = name;
            this.india = india;
            this.world = world;
            this.local = local;
        }
    }

    static final List<Source> SOURCES = new ArrayList<>();

    static {
        // Fork tvOS-LauncherTuga: Portuguese newsrooms whose feeds carry an image per story.
        // Slots: national feed, world feed, sports feed (the upstream "local" slot, repurposed).
        SOURCES.add(new Source("rtp", "RTP",
                "https://www.rtp.pt/noticias/rss/pais",
                "https://www.rtp.pt/noticias/rss/mundo",
                "https://www.rtp.pt/noticias/rss/desporto"));
        SOURCES.add(new Source("nam", "Notícias ao Minuto",
                "https://www.noticiasaominuto.com/rss/ultima-hora",
                "https://www.noticiasaominuto.com/rss/mundo",
                "https://www.noticiasaominuto.com/rss/desporto"));
        SOURCES.add(new Source("cnn", "CNN Portugal",
                "https://cnnportugal.iol.pt/rss.xml", null, null));
    }

    /** The local city for news: the weather location (from the internet address or chosen). */
    static String city(Context c) {
        return Weather.place(c);
    }

    private News() {
    }

    static final String K_REFRESH = "news_refresh_min";
    static final int[] REFRESH_CHOICES = {15, 30, 60};

    /** Minutes between news updates (30 by default). */
    static int refreshMinutes(Context c) {
        return Suggestions.prefs(c).getInt(K_REFRESH, 30);
    }

    static Set<String> sources(Context c) {
        Set<String> def = new HashSet<>(java.util.Arrays.asList("rtp", "nam", "cnn"));
        return new HashSet<>(Suggestions.prefs(c).getStringSet(K_SOURCES, def));
    }

    static void setSources(Context c, Set<String> ids) {
        SharedPreferences p = Suggestions.prefs(c);
        p.edit().putStringSet(K_SOURCES, ids).apply();
    }

    /** Latest stories: India, local and world mixed together, alternating between newsrooms. Blocking. */
    static List<Suggestions.Item> fetch(Context c, int max) {
        List<List<Suggestions.Item>> lists = new ArrayList<>();
        Set<String> chosen = sources(c);
        for (String sec : SECTIONS) {
            for (Source s : SOURCES) {
                if (!chosen.contains(s.id)) continue;
                String url = sec.equals(INDIA) ? s.india : sec.equals(WORLD) ? s.world : s.local;
                if (url == null) continue;
                String label = sec.equals(LOCAL)
                        ? I18n.resourceString(c, R.string.news_section_sports)
                        : sec.equals(WORLD)
                        ? I18n.resourceString(c, R.string.news_section_world)
                        : I18n.resourceString(c, R.string.news_section_portugal);
                try {
                    long maxAge = 2 * 86400000L;
                    List<Suggestions.Item> l = read(url, label + "  \u00b7  " + s.name, maxAge);
                    if (!l.isEmpty()) lists.add(l);
                } catch (Exception e) {
                    // skip a feed that can't be reached (or a city without its own feed)
                    android.util.Log.w("TvHome", "news feed " + url + ": " + e);
                }
            }
        }
        List<Suggestions.Item> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int round = 0; out.size() < max; round++) {
            boolean any = false;
            for (List<Suggestions.Item> l : lists) {
                if (round < l.size()) {
                    any = true;
                    Suggestions.Item it = l.get(round);
                    if (out.size() < max && seen.add(it.title.toLowerCase(Locale.ROOT))) out.add(it);
                }
            }
            if (!any) break;
        }
        return out;
    }

    private static List<Suggestions.Item> read(String url, String label, long maxAge) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(8000);
        con.setReadTimeout(12000);
        con.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android TV) tvOSLauncher");
        List<Suggestions.Item> out = new ArrayList<>();
        try (InputStream in = con.getInputStream()) {
            XmlPullParser x = XmlPullParserFactory.newInstance().newPullParser();
            x.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
            x.setInput(in, null);
            Suggestions.Item cur = null;
            String tag = null, rawDesc = "";
            int seenItems = 0;
            for (int ev = x.getEventType(); ev != XmlPullParser.END_DOCUMENT && out.size() < 30 && seenItems < 80; ev = x.next()) {
                if (ev == XmlPullParser.START_TAG) {
                    tag = x.getName();
                    if (tag.equals("item")) {
                        seenItems++;
                        cur = new Suggestions.Item();
                        cur.type = "news";
                        cur.title = cur.overview = cur.backdrop = cur.year = "";
                        cur.genres = label;
                        cur.logo = "";
                        rawDesc = "";
                    } else if (cur != null && (tag.equals("media:content") || tag.equals("media:thumbnail") || tag.equals("enclosure"))) {
                        String u = x.getAttributeValue(null, "url");
                        String type = x.getAttributeValue(null, "type");
                        if (u != null && (type == null || type.startsWith("image")) && cur.backdrop.isEmpty()) cur.backdrop = bigger(u);
                    }
                } else if (ev == XmlPullParser.TEXT && cur != null && tag != null) {
                    String t = x.getText();
                    switch (tag) {
                        case "title": cur.title += t; break;
                        case "link": cur.link += t.trim(); break;
                        case "description": cur.overview += t; rawDesc += t; break;
                        case "pubDate": cur.published = parseDate(t.trim()); break;
                        default: break;
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    if (x.getName().equals("item") && cur != null) {
                        cur.title = clean(cur.title);
                        cur.overview = clean(cur.overview);
                        if (cur.backdrop.isEmpty()) {  // some feeds (India Today) put the image in the summary
                            java.util.regex.Matcher m = java.util.regex.Pattern.compile("<img[^>]+src=\"([^\"]+)\"").matcher(rawDesc);
                            if (m.find()) cur.backdrop = bigger(m.group(1).replace("&amp;", "&"));
                        }
                        boolean fresh = cur.published == 0 || System.currentTimeMillis() - cur.published < maxAge;
                        if (!cur.title.isEmpty() && !cur.backdrop.isEmpty() && fresh) out.add(cur);
                        cur = null;
                    }
                    tag = null;
                }
            }
        } finally {
            con.disconnect();
        }
        java.util.Collections.sort(out, (a, b) -> Long.compare(b.published, a.published));  // newest first
        return out.size() > 8 ? new ArrayList<>(out.subList(0, 8)) : out;
    }

    /** Ask for a larger rendition where the newsroom's image URLs allow it. */
    private static String bigger(String u) {
        if (u.contains("cdn-images.rtp.pt")) return u.replaceAll("([?&])w=\\d+", "$1w=1280");
        return u;
    }

    /** Strip tags and entities; keep one short paragraph. */
    static String clean(String s) {
        String t = s.replaceAll("(?s)<[^>]*>", " ").replace("&nbsp;", " ").replace("&amp;", "&")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
                .replaceAll("\\s+", " ").trim();
        return t.length() > 260 ? t.substring(0, 257).trim() + "\u2026" : t;
    }

    /** RSS dates: RFC 822 ("Thu, 22 Oct 2026 13:33:54 +0530") or ISO 8601 (Times of India). */
    static long parseDate(String pub) {
        String[] fmts = {"EEE, dd MMM yyyy HH:mm:ss Z", "EEE, d MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm:ss zzz",
                "yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX"};
        for (String f : fmts) {
            try {
                return new SimpleDateFormat(f, Locale.US).parse(pub).getTime();
            } catch (Exception ignored) {
                // try the next format
            }
        }
        return 0;
    }

    /** "Just now", "5 min ago", "3 h ago", "Yesterday" \u2014 worked out when shown, so it never goes stale. */
    static String age(android.content.Context c, long published) {
        if (published <= 0) return "";
        long min = (System.currentTimeMillis() - published) / 60000;
        if (min < 1) return I18n.resourceString(c, R.string.news_age_now);
        if (min < 60) return I18n.resourceString(c, R.string.news_age_minutes, min);
        if (min < 24 * 60) return I18n.resourceString(c, R.string.news_age_hours, min / 60);
        if (min < 48 * 60) return I18n.resourceString(c, R.string.news_age_yesterday);
        long days = min / 1440;
        return I18n.resourceQuantityString(c, R.plurals.news_age_days,
                (int) Math.min(days, Integer.MAX_VALUE), days);
    }
}
