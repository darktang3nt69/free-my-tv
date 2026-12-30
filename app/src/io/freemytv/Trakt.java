package io.freemytv;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.JsonReader;
import android.util.JsonToken;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Trakt (trakt.tv), only for someone who signs in with their own account: what they've watched fills the home screen's
 * cards, its background and the screensaver. It only reads. Needs the person's own API app (config.properties
 * "trakt_client_id"); without it, or until they sign in, nothing here runs.
 *
 * Signing in is Trakt's device code with PKCE: the TV shows a short code, they type it at trakt.tv/activate on their
 * phone. Only the Client ID is needed, so no secret is ever built into the APK (Trakt made it optional, trakt-api#974).
 * The tokens stay in this process's SharedPreferences (:home, where Settings and the home screen both run), and
 * only :home uses them: on Android 11 to 12L the screensaver runs in the main process (ScreensaverAlone), where a
 * renewal from its own copy would leave :home's refresh token spent, and so signed out.
 */
final class Trakt {
    private Trakt() {}

    private static final String API = "https://api.trakt.tv";

    /** What the picks need, as Recs keys ("movie:603", "tv:1396"). */
    static final class Lists {
        /** Neon cyberpunk fork: "movie:603" or "tv:1399", most recently watched first. */
        final List<String> watchedRecent = new ArrayList<>();
        /** Neon cyberpunk fork: watched-at ISO date string ("2024-03-17T...") per key, for "On this day". */
        final Map<String, String> watchedAt = new HashMap<>();
        /** Each watched key's title, as Trakt has it: enough to choose what to show without asking TMDB for every one. */
        final Map<String, String> titles = new HashMap<>();
        /** Neon cyberpunk fork: every watched movie+show Trakt has, even ones with no TMDB id (so no poster, and
         *  left out of `watchedRecent`) — the real total, for the stats flash. */
        int totalWatchedRaw, totalWatchedRawThisYear;
        /** Neon cyberpunk fork: movies and shows broken out separately, and episodes watched (Trakt's own
         *  episode-level history, not just "a show counts once"). */
        int totalMovies, totalMoviesThisYear, totalShows, totalShowsThisYear, totalEpisodes, totalEpisodesThisYear;
    }

    // Sign-in in progress (Settings shows it in the Trakt row); null when none.
    private static volatile String code, url, message = "";
    private static volatile boolean signingIn;
    /** Its own lock: a token renewal (network, on the picks' thread) never holds up OK on the Trakt row. */
    private static final Object SIGN_IN = new Object();

    /** The person put their own Trakt API app in config.properties (and this is :home: see above). */
    static boolean available() {
        return !Config.TRAKT_CLIENT_ID.trim().isEmpty() && inHome();
    }

    private static volatile Boolean home;

    private static boolean inHome() {
        if (home == null) {
            String name = "";
            try (FileInputStream in = new FileInputStream("/proc/self/cmdline")) {
                byte[] b = new byte[128];
                int n = Math.max(0, in.read(b)), end = 0;
                while (end < n && b[end] != 0) end++;
                name = new String(b, 0, end, StandardCharsets.US_ASCII);
            } catch (IOException ignored) {
            }
            home = name.endsWith(":home");
        }
        return home;
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("trakt", Context.MODE_PRIVATE);
    }

    static boolean signedIn(Context c) {
        return available() && !sp(c).getString("refresh", "").isEmpty();
    }

    /** The account's name ("" if not signed in). */
    static String user(Context c) {
        return signedIn(c) ? sp(c).getString("user", "") : "";
    }

    /** Changes when the account does: the picks are fetched again. */
    static long stamp(Context c) {
        return signedIn(c) ? 31L * sp(c).getString("user", "").hashCode() + 1 : 0;
    }

    /** The code to type at the address, while signing in; else null. */
    static String code() { return signingIn ? code : null; }
    static String url() { return url; }

    /** Asking Trakt for a code, or waiting for it to be typed. */
    static boolean busy() { return signingIn; }

    /** How the last sign-in went ("" when there's nothing to say). */
    static String message() { return message; }

    // MARK: - Sign in and out

    /** Starts Trakt's device sign-in in the background; `changed` runs (on that thread) at every step. */
    static void signIn(Context c, Runnable changed) {
        synchronized (SIGN_IN) {
            if (signingIn || !available()) return;
            signingIn = true;
        }
        code = null;
        message = "";
        Context app = c.getApplicationContext();
        new Thread(() -> {
            try {
                // PKCE: a one-time secret for this sign-in; Trakt gets its hash now and the secret itself with the code.
                byte[] random = new byte[48];
                new SecureRandom().nextBytes(random);
                String verifier = base64Url(random);
                String challenge = base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
                JSONObject start = new JSONObject(request("POST", "/oauth/device/code", new JSONObject().put("client_id", clientId())
                        .put("code_challenge", challenge).put("code_challenge_method", "S256"), null, 200));
                code = start.getString("user_code");
                url = start.optString("verification_url", "https://trakt.tv/activate").replaceFirst("^https?://", "");
                changed.run();
                String deviceCode = start.getString("device_code");
                long interval = Math.max(5, start.optLong("interval", 5)) * 1000L;
                long until = System.currentTimeMillis() + start.optLong("expires_in", 600) * 1000L;
                while (System.currentTimeMillis() < until) {
                    Thread.sleep(interval);
                    Response r = send("POST", "/oauth/device/token", new JSONObject().put("code", deviceCode)
                            .put("client_id", clientId()).put("code_verifier", verifier), null);
                    if (r.code == 200) {
                        save(app, new JSONObject(r.body));
                        String name = "";
                        try {
                            name = new JSONObject(get(app, "/users/settings")).getJSONObject("user").optString("username");
                        } catch (Exception e) {
                            AppLog.w("trakt user: " + e.getMessage());
                        }
                        sp(app).edit().putString("user", name).apply();
                        Prefs.version++;
                        AppLog.w("trakt: signed in");
                        return;
                    }
                    if (r.code == 400) continue;                     // not typed yet
                    if (r.code == 429) { interval += 1000; continue; }  // too fast
                    if (r.code == 418) { message = Ui.tr("Sign-in declined on Trakt."); return; }
                    if (r.code == 410) break;
                    throw new IOException("HTTP " + r.code);
                }
                message = Ui.tr("The code expired. Press OK for a new one.");
            } catch (Exception e) {
                message = Ui.trf("Couldn't sign in: {error}", "error", e.getMessage());
                AppLog.w("trakt sign-in: " + e.getMessage());
            } finally {
                signingIn = false;
                changed.run();
            }
        }, "trakt").start();
    }

    /** Forgets the account here and tells Trakt to drop the token (in the background, best effort). */
    static void signOut(Context c) {
        SharedPreferences sp = sp(c);
        String token = sp.getString("access", "");
        sp.edit().clear().apply();
        message = "";
        Prefs.version++;
        if (token.isEmpty()) return;
        new Thread(() -> {
            try {
                send("POST", "/oauth/revoke", new JSONObject().put("token", token).put("client_id", clientId()), null);
            } catch (Exception ignored) {
            }
        }, "trakt").start();
    }

    private static void save(Context c, JSONObject t) {
        long created = t.optLong("created_at", System.currentTimeMillis() / 1000);
        sp(c).edit().putString("access", t.optString("access_token")).putString("refresh", t.optString("refresh_token"))
                .putLong("expires", (created + t.optLong("expires_in", 86400)) * 1000L).apply();
    }

    /** A valid access token, renewed when it's about to expire (Trakt's last a day). Off the UI thread. */
    private static synchronized String token(Context c) throws Exception {
        SharedPreferences sp = sp(c);
        String refresh = sp.getString("refresh", "");
        if (refresh.isEmpty()) throw new IOException("not signed in");
        if (System.currentTimeMillis() < sp.getLong("expires", 0) - 3600_000L) return sp.getString("access", "");
        Response r = send("POST", "/oauth/token", new JSONObject().put("refresh_token", refresh).put("client_id", clientId())
                .put("redirect_uri", "urn:ietf:wg:oauth:2.0:oob").put("grant_type", "refresh_token"), null);
        if (r.code == 400 || r.code == 401) {
            // The person disconnected the app on trakt.tv (or the token is gone): signed out here too.
            sp.edit().clear().apply();
            Prefs.version++;
            throw new IOException("Trakt signed this TV out");
        }
        if (r.code != 200) throw new IOException("Trakt returned HTTP " + r.code);
        // Signed out (or in again) while this was on its way: the new token isn't theirs anymore.
        if (!refresh.equals(sp.getString("refresh", ""))) throw new IOException("not signed in");
        save(c, new JSONObject(r.body));
        return sp.getString("access", "");
    }

    // MARK: - Lists

    /** What they've watched, newest first, and the totals: all the ambient background needs. Off the UI thread. */
    static Lists history(Context c) throws Exception {
        Lists out = new Lists();
        watchedTitles(c, out);
        int[] episodes = episodeCounts(c);   // no catch: a failed read must not be kept for the whole day
        out.totalEpisodes = episodes[0];
        out.totalEpisodesThisYear = episodes[1];
        out.watchedRecent.addAll(out.watchedAt.keySet());
        out.watchedRecent.sort((a, b) -> out.watchedAt.get(b).compareTo(out.watchedAt.get(a)));
        return out;
    }

    /** Fills the watched titles and their totals. */
    private static void watchedTitles(Context c, Lists out) throws Exception {
        int[] movieCount = {0, 0}, showCount = {0, 0};
        watched(c, "/sync/watched/movies", "movie", out, movieCount);
        watched(c, "/sync/watched/shows?extended=noseasons", "show", out, showCount);
        out.totalMovies = movieCount[0];
        out.totalMoviesThisYear = movieCount[1];
        out.totalShows = showCount[0];
        out.totalShowsThisYear = showCount[1];
        out.totalWatchedRaw = movieCount[0] + showCount[0];
        out.totalWatchedRawThisYear = movieCount[1] + showCount[1];
    }

    /**
     * Also when each was last watched or marked watched (`at`): marking a show watched "on its release date" leaves
     * last_watched_at in the past, but last_updated_at is when it was marked. Read as it arrives (a long history is
     * megabytes of JSON): only the ids, the title and the two dates are kept.
     *
     * Neon cyberpunk fork: `rawCount` counts every entry Trakt returns, even ones with no TMDB id
     * (skipped everywhere else, since there's no poster to show for them) — the "titles watched" stat shouldn't
     * undercount just because some of the account's history wasn't matched to TMDB.
     */
    private static void watched(Context c, String path, String type, Lists out, int[] rawCount) throws Exception {
        String thisYear = String.valueOf(java.util.Calendar.getInstance().get(java.util.Calendar.YEAR));
        Parser perPage = r -> {
            r.beginArray();
            while (r.hasNext()) {
                String watchedAt = "", updatedAt = "", title = "";
                int tmdb = 0;
                r.beginObject();
                while (r.hasNext()) {
                    String name = r.nextName();
                    if (name.equals("last_watched_at")) watchedAt = string(r);
                    else if (name.equals("last_updated_at")) updatedAt = string(r);
                    else if (name.equals(type) && r.peek() == JsonToken.BEGIN_OBJECT) {
                        r.beginObject();
                        while (r.hasNext()) {
                            String field = r.nextName();
                            if (field.equals("title")) {
                                title = string(r);
                            } else if (field.equals("ids") && r.peek() == JsonToken.BEGIN_OBJECT) {
                                r.beginObject();
                                while (r.hasNext()) {
                                    String id = r.nextName();
                                    if (id.equals("tmdb")) tmdb = number(r);
                                    else r.skipValue();
                                }
                                r.endObject();
                            } else {
                                r.skipValue();
                            }
                        }
                        r.endObject();
                    } else {
                        r.skipValue();
                    }
                }
                r.endObject();
                String latest = watchedAt.compareTo(updatedAt) > 0 ? watchedAt : updatedAt;
                rawCount[0]++;
                if (latest.startsWith(thisYear)) rawCount[1]++;
                if (tmdb <= 0) continue;
                String key = (type.equals("show") ? "tv" : "movie") + ":" + tmdb;
                out.watchedAt.put(key, latest);
                out.titles.put(key, title);
            }
            r.endArray();
        };
        // Trakt paginates /sync/watched/* at 100 a page by default (a large account otherwise looks like it has
        // only ~100 movies and ~100 shows): a high `limit` usually gets everything in one page, and the loop below
        // still follows `X-Pagination-Page-Count` for accounts bigger than that.
        String sep = path.contains("?") ? "&" : "?";
        int page = 1, pageCount;
        do {
            pageCount = stream(c, path + sep + "page=" + page + "&limit=1000", perPage);
            page++;
        } while (page <= pageCount);
    }

    /**
     * Neon cyberpunk fork: {total episodes watched, episodes watched this year}. /sync/watched/shows never carries
     * a "seasons" breakdown for an account with no individual episode-play history (e.g. shows bulk-marked watched),
     * so the all-time count comes from Trakt's own /users/me/stats (its "episodes.watched" tally), and the this-year
     * count from the item count of /sync/history/episodes for the year (a play-event count, not a distinct-episode
     * one, but close enough for this flash card).
     */
    private static int[] episodeCounts(Context c) throws Exception {
        int watched = historyCount(c, "/sync/history/episodes?limit=1");
        int year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
        String start = year + "-01-01T00:00:00.000Z";
        String end = (year + 1) + "-01-01T00:00:00.000Z";
        int thisYear = historyCount(c, "/sync/history/episodes?start_at=" + start + "&end_at=" + end + "&limit=1");
        return new int[]{watched, thisYear};
    }

    /** X-Pagination-Item-Count for a paginated GET, without reading its body. */
    private static int historyCount(Context c, String path) throws Exception {
        HttpURLConnection h = open("GET", path, token(c));
        try {
            int code = h.getResponseCode();
            if (code != 200) return 0;
            try (InputStream in = h.getInputStream()) { while (in.read() != -1) { } }
            String ic = h.getHeaderField("X-Pagination-Item-Count");
            try {
                return ic == null ? 0 : Integer.parseInt(ic);
            } catch (NumberFormatException e) {
                return 0;
            }
        } finally {
            h.disconnect();
        }
    }

    private static String string(JsonReader r) throws IOException {
        if (r.peek() == JsonToken.STRING) return r.nextString();
        r.skipValue();
        return "";
    }

    private static int number(JsonReader r) throws IOException {
        if (r.peek() == JsonToken.NUMBER) return r.nextInt();
        r.skipValue();
        return 0;
    }

    // MARK: - HTTP

    private static final class Response {
        int code;
        String body = "";
    }

    private static String clientId() {
        return Config.TRAKT_CLIENT_ID.trim();
    }

    private static String base64Url(byte[] bytes) {
        return android.util.Base64.encodeToString(bytes, android.util.Base64.URL_SAFE | android.util.Base64.NO_PADDING | android.util.Base64.NO_WRAP);
    }

    private static String get(Context c, String path) throws Exception {
        return request("GET", path, null, token(c), 200);
    }

    private interface Parser {
        void read(JsonReader r) throws IOException;
    }

    /** A GET read as it arrives, without the whole body in memory. Returns the page count (1 when unpaginated). */
    private static int stream(Context c, String path, Parser parser) throws Exception {
        HttpURLConnection h = open("GET", path, token(c));
        try {
            int code = h.getResponseCode();
            if (code == 401) throw new IOException("Trakt refused the key or the sign-in");
            if (code != 200) throw new IOException("Trakt returned HTTP " + code);
            try (JsonReader r = new JsonReader(new InputStreamReader(new BufferedInputStream(h.getInputStream()), StandardCharsets.UTF_8))) {
                parser.read(r);
            }
            String pc = h.getHeaderField("X-Pagination-Page-Count");
            if (pc == null) return 1;
            try {
                return Integer.parseInt(pc);
            } catch (NumberFormatException e) {
                return 1;
            }
        } finally {
            h.disconnect();
        }
    }

    private static String request(String method, String path, JSONObject body, String token, int want) throws IOException {
        Response r = send(method, path, body, token);
        if (r.code == 401) throw new IOException("Trakt refused the key or the sign-in");
        if (r.code != want) throw new IOException("Trakt returned HTTP " + r.code);
        return r.body;
    }

    private static HttpURLConnection open(String method, String path, String token) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(API + path).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(15000);
        c.setInstanceFollowRedirects(false);   // HttpURLConnection keeps custom headers across hosts: the token must not follow a redirect
        c.setRequestMethod(method);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("User-Agent", "FreeMyTV");
        c.setRequestProperty("trakt-api-version", "2");
        c.setRequestProperty("trakt-api-key", clientId());
        if (token != null) c.setRequestProperty("Authorization", "Bearer " + token);
        return c;
    }

    private static Response send(String method, String path, JSONObject body, String token) throws IOException {
        HttpURLConnection c = open(method, path, token);
        try {
            if (body != null) {
                c.setDoOutput(true);
                try (OutputStream out = c.getOutputStream()) {
                    out.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            Response r = new Response();
            r.code = c.getResponseCode();
            InputStream in = r.code < 400 ? c.getInputStream() : c.getErrorStream();
            if (in != null) {
                try (InputStream s = in) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    int n;
                    while ((n = s.read(buffer)) > 0) bytes.write(buffer, 0, n);
                    r.body = bytes.toString(StandardCharsets.UTF_8.name());
                }
            }
            return r;
        } finally {
            c.disconnect();
        }
    }
}
