package com.hometv.shell;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lyrics for the song playing over AirPlay. The iPhone doesn't send lyrics and Apple has no
 * public API for them, so we query the open LRCLIB database (lrclib.net) by title, artist and
 * duration; it has time-synced lyrics like Apple Music.
 *
 * Cheap: one request per song on a background thread; only the current song's result is kept.
 */
final class Lyrics {

    private static final String TAG = "HomeTV-Lyrics";
    // LRCLIB asks clients to name the app and its homepage in User-Agent.
    private static final String UA = "HomeTV launcher (https://github.com/ka1nyy/android-tv-launcher)";
    private static final Pattern STAMP = Pattern.compile("\\[(\\d{1,2}):(\\d{2})(?:[.:](\\d{1,3}))?\\]");

    interface Ready {
        void onLyrics(Lyrics l);
    }

    /** Timed lines (ms from start). Empty: no lyrics. */
    final long[] at;
    final String[] line;
    /** Lyrics exist but without timing: shown as plain text. */
    final boolean synced;
    final String key;
    /** Couldn't reach the database (no network); worth retrying later. */
    boolean failed;

    private Lyrics(String key, long[] at, String[] line, boolean synced) {
        this.key = key;
        this.at = at;
        this.line = line;
        this.synced = synced;
    }

    boolean empty() {
        return line.length == 0;
    }

    /** Index of the line being sung now; -1 before the first one. */
    int indexAt(long ms) {
        int lo = 0, hi = at.length - 1, found = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (at[mid] <= ms) {
                found = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return found;
    }

    static String keyOf(String title, String artist) {
        return (artist == null ? "" : artist.trim()) + "\u0000" + (title == null ? "" : title.trim());
    }

    private static Lyrics current;
    private static String loading;
    private static final Handler ui = new Handler(Looper.getMainLooper());

    static void forget() {
        current = null;
    }

    /** Lyrics for a song: immediately if cached, otherwise fetched and delivered via ready. */
    static Lyrics get(String title, String artist, String album, long durationMs, Ready ready) {
        if (title == null || title.trim().isEmpty()) return null;
        String key = keyOf(title, artist);
        Lyrics have = current;
        if (have != null && have.key.equals(key)) return have;
        if (key.equals(loading)) return null;
        loading = key;
        new Thread(() -> {
            Lyrics l = fetch(key, title.trim(), artist, album, durationMs);
            ui.post(() -> {
                if (!key.equals(loading)) return; // song has changed meanwhile
                loading = null;
                current = l;
                if (ready != null) ready.onLyrics(l);
            });
        }, "lyrics").start();
        return null;
    }

    private static Lyrics fetch(String key, String title, String artist, String album, long durationMs) {
        try {
            String clean = cleanTitle(title);
            JSONObject best = null;
            // 1) Exact match by title, artist, album and duration.
            if (artist != null && durationMs > 0) {
                String body = http("https://lrclib.net/api/get?track_name=" + enc(title) + "&artist_name=" + enc(artist.trim())
                        + (album != null ? "&album_name=" + enc(album.trim()) : "")
                        + "&duration=" + Math.round(durationMs / 1000.0));
                if (body != null) best = new JSONObject(body);
            }
            // 2) Search by title and artist.
            if (!hasSynced(best) && artist != null) {
                String body = http("https://lrclib.net/api/search?track_name=" + enc(clean) + "&artist_name=" + enc(artist.trim()));
                if (body != null) best = better(best, pick(new JSONArray(body), durationMs, artist));
            }
            // 3) Title only: the iPhone sends Russian artists transliterated ("Valentin Strykalo"),
            //    while the database often has them in Cyrillic. Duration decides whether it's the same song.
            if (!hasSynced(best)) {
                String body = http("https://lrclib.net/api/search?q=" + enc(clean));
                if (body != null) best = better(best, pick(new JSONArray(body), durationMs, artist));
            }
            Lyrics l = best == null ? null : parse(key, best);
            Log.i(TAG, artist + " — " + title + " (" + durationMs / 1000 + " s): " + (l == null || l.empty() ? "no lyrics"
                    : (l.synced ? "synced lyrics" : "plain lyrics") + ", lines: " + l.line.length));
            return l != null ? l : new Lyrics(key, new long[0], new String[0], false);
        } catch (Exception e) {
            Log.w(TAG, "could not fetch lyrics: " + e);
            Lyrics none = new Lyrics(key, new long[0], new String[0], false);
            none.failed = true;
            return none;
        }
    }

    /** «Song (feat. X)», «Song (from "Film")», «Song (Single)», «Song - Remastered 2011» → «Song». */
    static String cleanTitle(String t) {
        String c = t.replaceAll("(?i)\\s*[\\(\\[](feat\\.?|ft\\.?|with|from|single|remaster|bonus|live|прод\\.?)[^\\)\\]]*[\\)\\]]", "")
                .replaceAll("(?i)\\s+-\\s+(\\d{4}\\s+)?(remaster(ed)?|single version|radio edit|mono|stereo).*$", "")
                .trim();
        return c.isEmpty() ? t : c;
    }

    private static boolean hasSynced(JSONObject o) {
        return o != null && !o.optString("syncedLyrics", "").isEmpty();
    }

    private static JSONObject better(JSONObject a, JSONObject b) {
        if (b == null) return a;
        if (a == null) return b;
        return hasSynced(b) && !hasSynced(a) ? b : a;
    }

    /** Of the results, pick synced lyrics closest in duration, preferring the same artist. */
    private static JSONObject pick(JSONArray all, long durationMs, String artist) {
        JSONObject best = null;
        double bestScore = Double.MAX_VALUE;
        String want = artist == null ? "" : artist.toLowerCase(java.util.Locale.ROOT);
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o == null || o.optBoolean("instrumental")) continue;
            boolean synced = !o.optString("syncedLyrics", "").isEmpty();
            boolean plain = !o.optString("plainLyrics", "").isEmpty();
            if (!synced && !plain) continue;
            double diff = durationMs > 0 ? Math.abs(o.optDouble("duration", 0) - durationMs / 1000.0) : 0;
            if (durationMs > 0 && diff > 6) continue; // different version of the song: lyrics would drift
            String got = o.optString("artistName", "").toLowerCase(java.util.Locale.ROOT);
            boolean sameArtist = !want.isEmpty() && (got.contains(want) || want.contains(got));
            if (durationMs <= 0 && !sameArtist) continue; // without a duration, don't trust a different artist
            double score = diff + (synced ? 0 : 1000) + (sameArtist ? 0 : 3);
            if (score < bestScore) {
                bestScore = score;
                best = o;
            }
        }
        return best;
    }

    private static Lyrics parse(String key, JSONObject o) {
        String synced = o.optString("syncedLyrics", "");
        if (!synced.isEmpty()) {
            List<Long> at = new ArrayList<>();
            List<String> lines = new ArrayList<>();
            for (String raw : synced.split("\n")) {
                Matcher m = STAMP.matcher(raw);
                int end = 0;
                List<Long> stamps = new ArrayList<>();
                while (m.find() && m.start() == end) {
                    long ms = Long.parseLong(m.group(1)) * 60_000 + Long.parseLong(m.group(2)) * 1000;
                    String frac = m.group(3);
                    if (frac != null) ms += Long.parseLong((frac + "00").substring(0, 3));
                    stamps.add(ms);
                    end = m.end();
                }
                if (stamps.isEmpty()) continue;
                String text = raw.substring(end).trim();
                for (long ms : stamps) {
                    int i = 0;
                    while (i < at.size() && at.get(i) <= ms) i++;
                    at.add(i, ms);
                    lines.add(i, text);
                }
            }
            long[] a = new long[at.size()];
            for (int i = 0; i < a.length; i++) a[i] = at.get(i);
            return new Lyrics(key, a, lines.toArray(new String[0]), true);
        }
        String plain = o.optString("plainLyrics", "");
        if (plain.isEmpty()) return null;
        List<String> lines = new ArrayList<>();
        for (String s : plain.split("\n")) lines.add(s.trim());
        return new Lyrics(key, new long[lines.size()], lines.toArray(new String[0]), false);
    }

    private static String http(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(6000);
        c.setReadTimeout(8000);
        c.setRequestProperty("User-Agent", UA);
        try {
            if (c.getResponseCode() != 200) return null;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > 512 * 1024) break; // lyrics are never this large
                }
                return out.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }
}
