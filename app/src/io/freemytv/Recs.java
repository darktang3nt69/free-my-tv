package io.freemytv;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Shader;
import android.graphics.BitmapFactory;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * What you've watched on Trakt, newest first: the home screen's cards and background, and the screensaver. TMDB (with
 * the person's own free key) gives each title's picture, genre and the TV app it streams on, asked once and kept on disk.
 *
 * The key is given on the TV (Home Settings > TMDB key) or is config.properties' "tmdb_key". It never goes to the log.
 */
final class Recs {
    static final class Pick {
        int id;
        String kind;            // "movie" or "tv"
        String title, backdrop, poster, meta = "", app, pkg;   // poster: the portrait image of the narrow cards
        String link;            // opens the title in its app (looked up with Watchmode), or null: the app's home
        String servicePkg;      // open_in_stremio/-_nuvio: the TV's own app it streams on (pkg is then Stremio's or Nuvio's)
        String tag;             // Trakt: "Up next: S2 E5", "On your watchlist"…, first in the meta; else null
        String watchedAt;       // Trakt watched-history ISO timestamp, for the ambient background's title label; else null
        boolean detailed;
        java.io.File photo;     // one of your own photos (Photos): no title, no caption
    }

    interface Listener { void onRecs(); }

    // TMDB's own mirror of api.themoviedb.org, on the images' domain: some ISPs block the other name (Jio, #327)
    private static final String API = "https://api.tmdb.org/3";
    /** The most cards per tab and hour (Prefs.cards() picks how many, 3 by default); the home screen shows 3 at a time and scrolls. */
    static final int MAX_CARDS = 6;

    /** The backdrops: on a 720p UI, TMDB's 1280-wide copy shows the same and is lighter to download and decode. */
    private static final String IMAGES = "https://image.tmdb.org/t/p/" + (Backdrop.W <= 1280 ? "w1280" : "original");
    private static final String POSTERS = "https://image.tmdb.org/t/p/w500";   // the lists are kept on disk and read again once a day
    /** Bump when what `cache` holds changes (it's cleared). */
    private static final int CACHE_VERSION = 7;   // 7: only Watchmode's links; the trending list is gone
    /** The newest titles kept ready with their pictures, for the cards and the screensaver. */
    private static final int POOL = 24;
    /** Images kept on disk: a backdrop and a poster for every title the list can hold. */
    private static final int FILES = 2 * (POOL + MAX_CARDS) + 2 * POOL;   // a backdrop and a poster each, plus the background's
    /** Service name on TMDB (part of the name, lowercase) → TV app (HomeApps key, package). */
    private static final String[][] SERVICES = {
        {"netflix", "netflix", "com.netflix.ninja"},
        {"prime video", "prime", "com.amazon.amazonvideo.livingroom"},
        {"prime video", "prime", "com.amazon.firebat"},
        {"prime video", "prime", "com.amazon.avod"},
        {"disney", "disney", "com.disney.disneyplus"},
        {"hulu", "hulu", "com.hulu.livingroomplus"},
        {"hulu", "hulu", "com.hulu.plus"},
        {"paramount", "paramount", "com.cbs.ott"},
        {"paramount", "paramount", "com.cbs.ca"},      // Paramount+ outside the US (a Sony in the UK; Canada)
        {"peacock", "peacock", "com.peacocktv.peacockandroid"},
        {"peacock", "peacock", "com.peacock.peacockfiretv"},
        {"globoplay", "globoplay", "com.globo.globotv"},
        {"max", "max", "com.wbd.stream"},
        {"max", "max", "com.hbo.hbonow"},
        {"apple tv", "appletv", "com.apple.atve.androidtv.appletv"},
        {"apple tv", "appletv", "com.apple.atve.sony.appletv"},   // Sony's own build
        {"apple tv", "appletv", "com.apple.atve.amazon.appletv"},
        {"hotstar", "hotstar", "in.startv.hotstar"},   // TMDB: "JioHotstar" (earlier "Disney Plus Hotstar")
        {"crunchyroll", "crunchyroll", "com.crunchyroll.crunchyroid"},
        {"now tv", "now", "com.bskyb.nowtv.beta"},     // UK: Sky's NOW (TMDB: "Now TV", "Now TV Cinema")
        {"oneplay", "oneplay", "net.cme.voyo.cz.tvapp"},    // Czechia: Voyo and O2 TV became Oneplay, same app
        // Germany (TMDB's watch providers for DE)
        {"ard mediathek", "ard", "de.swr.avp.ard.tv"},
        {"zdf", "zdf", "com.zdf.android.mediathek"},
        {"arte", "arte", "tv.arte.plus7"},
        {"joyn", "joyn", "de.prosiebensat1digital.seventv"},   // TMDB: "Joyn" and "Joyn Plus", same app
        {"rtl+", "rtl", "de.rtli.tvnow"},
        {"wow", "wow", "de.sky.online"},                       // Sky's WOW (was Sky Ticket)
        {"magenta", "magenta", "de.telekom.magentatv.tv"},     // TMDB: "MagentaTV" and "Magenta TV+"
        // Russia (TMDB's watch providers for RU)
        {"okko", "okko", "ru.more.play"},
        {"kinopoisk", "kinopoisk", "ru.kinopoisk.tv"},
        {"premier", "premier", "gpm.tnt_premier"},
        {"amediateka", "amediateka", "ru.amediateka"},
        {"more tv", "wink", "ru.rt.video.app.tv"},   // TMDB: "More TV" (more.tv is part of Rostelecom's Wink now)
    };
    /** Services matched by their whole name, where a part would catch another: "WOW Presents Plus", "Belas Artes à La Carte". */
    private static final Set<String> WHOLE_NAME = new HashSet<>(Arrays.asList("wow", "arte"));
    /**
     * With open_in_stremio=true and Stremio on the TV: a pick from one of the TV's apps opens on its page in Stremio
     * (stremio:///detail/<type>/<imdb id>) instead of in that app. Only an Open in: what is picked doesn't change.
     */
    private static final String STREMIO = "com.stremio.one";
    /**
     * Nuvio (open_in_nuvio): the release APK and Google Play's, the same app. It takes nuvio://tmdb/<type>/<tmdb id>
     * (its DeepLinkParser), not the stremio:// page above, which it reads only for addon installs. Asked before Stremio:
     * with both apps on the TV, Nuvio opens.
     */
    private static final String[] NUVIO = {"com.nuvio.tv", "com.nuvio.app"};
    private static final Map<String, String> SERVICE_NAME = new HashMap<>();
    static {
        SERVICE_NAME.put("stremio", "Stremio");
        SERVICE_NAME.put("nuvio", "Nuvio");
        SERVICE_NAME.put("netflix", "Netflix");
        SERVICE_NAME.put("prime", "Prime Video");
        SERVICE_NAME.put("disney", "Disney+");
        SERVICE_NAME.put("hulu", "Hulu");
        SERVICE_NAME.put("paramount", "Paramount+");
        SERVICE_NAME.put("peacock", "Peacock");
        SERVICE_NAME.put("globoplay", "Globoplay");
        SERVICE_NAME.put("max", "Max");
        SERVICE_NAME.put("appletv", "Apple TV");
        SERVICE_NAME.put("hotstar", "JioHotstar");
        SERVICE_NAME.put("okko", "Okko");
        SERVICE_NAME.put("crunchyroll", "Crunchyroll");
        SERVICE_NAME.put("now", "NOW");
        SERVICE_NAME.put("oneplay", "Oneplay");
        SERVICE_NAME.put("ard", "ARD Mediathek");
        SERVICE_NAME.put("zdf", "ZDF");
        SERVICE_NAME.put("arte", "ARTE");
        SERVICE_NAME.put("joyn", "Joyn");
        SERVICE_NAME.put("rtl", "RTL+");
        SERVICE_NAME.put("wow", "WOW");
        SERVICE_NAME.put("magenta", "MagentaTV");
        SERVICE_NAME.put("kinopoisk", "Кинопоиск");
        SERVICE_NAME.put("premier", "Premier");
        SERVICE_NAME.put("amediateka", "Амедиатека");
        SERVICE_NAME.put("wink", "Wink");
    }
    /** Country for "what streams where" (config.properties "tmdb_region", e.g. US, GB, BR). */
    static final String REGION = Place.region();

    private static Recs instance;

    static synchronized Recs get(Context c) {
        if (instance == null) instance = new Recs(c.getApplicationContext());
        return instance;
    }

    /** A narrow card's portrait and its shader: the shader holds the bitmap, so they leave together. */
    static final class Poster {
        final Bitmap bitmap;
        final BitmapShader shader;

        Poster(Bitmap bitmap) {
            this.bitmap = bitmap;
            shader = new BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        }
    }

    private final Context context;
    private final SharedPreferences cache;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    // The image wanted on screen now: on `io` it would wait out a whole Trakt sync, minutes of blank background.
    private final ExecutorService imageIo = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<>();
    private final Map<String, Poster> posters = new LinkedHashMap<>();   // narrow-card portraits, same keys as images
    private final Map<String, Backdrop> images = new LinkedHashMap<>(16, 0.75f, true);   // the cards', built and ready to draw
    private final java.util.Set<String> pending = new java.util.HashSet<>();
    // Neon cyberpunk fork: everything watched on Trakt, newest first. Only Trakt's own data (id, title, date) until a
    // title's turn on screen comes: then its details and picture are fetched (ambient). Kept on disk (watchedFile), so
    // the background is there right after a start.
    private volatile List<Pick> traktWatched = new ArrayList<>();
    /** The same titles, one per franchise, shuffled: the home screen background's rotation. */
    private volatile List<Pick> ambientPool = new ArrayList<>();
    /** Ready for the home screen's background: the one showing and the next. */
    private final Map<String, Backdrop> ambient = new LinkedHashMap<>(4, 0.75f, true);
    private volatile String watchedStamp = "";   // "day|account|language" traktWatched was read for; another one reads it again
    private volatile boolean cardsTried;    // the newest titles' pictures were asked for since the cards want them
    private volatile int totalWatchedCount, totalWatchedThisYear;
    private volatile int totalMovies, totalMoviesThisYear, totalShows, totalShowsThisYear, totalEpisodes, totalEpisodesThisYear;
    private volatile long traktWatchedAt;   // the last try
    private volatile boolean traktWatchedFetching;
    private static final long TRAKT_WATCHED_RETRY = 10 * 60_000L;
    private volatile boolean light;     // light design: builds only the cards (all three tabs' cards fit in memory)
    private volatile long linkRetryAt;
    private volatile long loadedAt;   // the saved watched list's time, where this process has no Trakt

    private Recs(Context c) {
        context = c;
        cache = c.getSharedPreferences("recs", Context.MODE_PRIVATE);
        if (cache.getInt("version", 0) != CACHE_VERSION) cache.edit().clear().putInt("version", CACHE_VERSION).apply();
        if (Trakt.available()) io.execute(this::loadWatched);
        // Right after the TV starts, the first read runs before the Wi-Fi is up and fails: try again as the network comes.
        try {
            ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
            if (cm != null) cm.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    traktWatchedAt = 0;
                    cardsTried = false;
                    main.postDelayed(() -> {
                        if (listeners.isEmpty()) return;   // nothing showing: no downloads under another app
                        refreshIfStale();
                    }, 2000);   // the routes and DNS settle just after
                }
            });
        } catch (RuntimeException e) {
            AppLog.w("recommendations: no network callback: " + e.getMessage());
        }
    }

    void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    void removeListener(Listener l) { listeners.remove(l); }

    static boolean hasKey(Context c) {
        return !key().isEmpty();
    }

    private static volatile String cachedKey = "";
    private static volatile int keyVersion = -1;

    /**
     * The key given on the TV, else the one built in from config.properties ("" for neither). The home screen asks
     * while drawing: read again only when a setting changed (Prefs.version).
     */
    static String key() {
        int version = Prefs.version;
        if (version != keyVersion) {
            String given = Prefs.tmdbKey();
            cachedKey = given.isEmpty() ? Config.TMDB_KEY.trim() : given;
            keyVersion = version;
        }
        return cachedKey;
    }

    private static volatile String cachedWatchmodeKey = "";
    private static volatile int watchmodeKeyVersion = -1;

    /** The Watchmode key given on the TV, else the one built in from config.properties. Asked while drawing, as key(). */
    static String watchmodeKey() {
        int version = Prefs.version;
        if (version != watchmodeKeyVersion) {
            String given = Prefs.watchmodeKey();
            cachedWatchmodeKey = given.isEmpty() ? Config.WATCHMODE_KEY.trim() : given;
            watchmodeKeyVersion = version;
        }
        return cachedWatchmodeKey;
    }

    /**
     * A key as pasted (spaces, line breaks taken out), or "" when it can't be one: an API key (32 hex digits) or an API
     * Read Access Token (a JWT, "eyJ…").
     */
    static String cleanKey(String pasted) {
        String key = pasted == null ? "" : pasted.replaceAll("\\s+", "");
        return key.matches("[A-Za-z0-9._-]{16,1024}") ? key : "";
    }

    /** Asks TMDB whether a key works, before it's saved: null if it does, else why not, for the screen. Never logged. */
    static String checkKey(String key) {
        try {
            request("/configuration", key);
            return null;
        } catch (IOException e) {
            if (REJECTED.equals(e.getMessage())) return Ui.tr("TMDB refused this key.");
            return Ui.trf("Couldn't reach TMDB: {error}", "error", e.getMessage() == null ? e.toString() : e.getMessage());
        } catch (org.json.JSONException e) {
            return Ui.trf("Couldn't reach TMDB: {error}", "error", e.getMessage());
        } catch (RuntimeException e) {   // never out of KeyPage's thread (the watchdog counts it); the name only: no header value
            return Ui.trf("Couldn't reach TMDB: {error}", "error", e.getClass().getSimpleName());
        }
    }

    /** Asks Watchmode whether a key works, before it's saved: null if it does, else why not. The key is in the URL: only our own message or the error's name. */
    static String checkWatchmodeKey(String key) {
        try {
            watchmode("/status/", key);
            return null;
        } catch (IOException | RuntimeException e) {
            String message = String.valueOf(e.getMessage());
            if ("Watchmode returned HTTP 401".equals(message)) return Ui.tr("Watchmode refused this key.");
            return Ui.trf("Couldn't reach Watchmode: {error}", "error", message.startsWith("Watchmode returned") ? message : e.getClass().getSimpleName());
        }
    }

    /** The cards: what you've watched, newest first ("movie", "tv", or null for both), with a picture on disk. */
    List<Pick> now(String kind) {
        List<Pick> out = new ArrayList<>();
        for (Pick p : traktWatched) if ((kind == null || kind.equals(p.kind)) && hasImage(p)) out.add(p);
        return out;
    }

    /** "Law & Order: Special Victims Unit" → "law & order" (what comes before ":" or " - "). */
    static String franchise(String title) {
        String t = title == null ? "" : title.toLowerCase(Locale.ROOT);
        int cut = t.indexOf(':');
        if (cut < 0) cut = t.indexOf(" - ");
        return (cut > 0 ? t.substring(0, cut) : t).trim();
    }

    /** Name of the service the pick is on ("Netflix"), or empty. */
    static String serviceName(Pick p) {
        return p == null || p.app == null ? "" : name(p.app);
    }

    private static String name(String key) {
        String known = SERVICE_NAME.get(key);
        if (known != null) return known;
        return "";
    }

    /** The pick's ready backdrop (or null: builds it in the background and notifies when it's ready). */
    Backdrop backdrop(Pick p) {
        if (p == null || p.backdrop == null) return null;
        final String key = p.backdrop;    // the details may swap the image midway
        synchronized (images) {
            Backdrop b = images.get(key);
            if (b != null) return b;
            if (!pending.add(key)) return null;
        }
        imageIo.execute(() -> {
            try {
                loadImage(p);
            } finally {
                synchronized (images) { pending.remove(key); }
            }
        });
        return null;
    }

    private boolean hasImage(Pick p) {
        return p.backdrop != null && imageFile(p).exists();
    }

    private File imageFile(Pick p) {
        return new File(new File(context.getCacheDir(), "recs"), p.backdrop.replace("/", ""));
    }

    /** Called when a screen shows and every 15 s: reads the day's Trakt history if it isn't here yet. */
    void refreshIfStale() {
        if (Trakt.available()) refreshTraktWatchedIfDue();
        else reloadWatched();
    }

    /** The screensaver's own process (Android 11 to 12L) has no Trakt: it reads what the home screen saved. */
    private void reloadWatched() {
        long saved = watchedFile().lastModified();   // 0: signed out, the file is gone
        if (saved == loadedAt) return;
        loadedAt = saved;
        io.execute(() -> {
            if (saved == 0) setWatched(new ArrayList<>());
            else loadWatched();
            notifyListeners();
        });
    }

    /** Home screen design: the ready images are rebuilt for it (the light design uses cards, not the whole photo). */
    void setLight(boolean value) {
        if (value == light) return;
        light = value;
        synchronized (images) {
            images.clear();
            posters.clear();
        }
    }

    /**
     * The screensaver's slides: newest first, only titles whose picture is on disk, one per franchise.
     */
    List<Pick> showcaseWatched() {
        List<Pick> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Pick p : traktWatched) if (hasImage(p) && seen.add(franchise(p.title))) out.add(p);
        return out;
    }

    /** The pick's original image if it's already on disk (the screensaver loads it in its own way), or null. */
    File readyImage(Pick p) {
        return hasImage(p) ? imageFile(p) : null;
    }

    /** The title for this turn of the home screen's rotation (past those TMDB has no picture for), or null. */
    Pick ambientAt(long turn) {
        List<Pick> pool = ambientPool;
        for (int i = 0; i < pool.size(); i++) {
            Pick p = pool.get((int) Math.floorMod(turn + i, (long) pool.size()));
            if (!p.detailed || p.backdrop != null) return p;
        }
        return null;
    }

    /** The title's background, or null: then its details and picture are fetched and the listeners told. */
    Backdrop ambient(Pick p) {
        final String key = key(p);
        synchronized (images) {
            Backdrop b = ambient.get(key);
            if (b != null) return b;
            if (!pending.add(key)) return null;
        }
        imageIo.execute(() -> {
            try {
                if (!p.detailed) {
                    fetchDetails(p);
                    saveWatched();   // never asked about again
                }
                if (p.backdrop != null) {
                    File f = imageFile(p);
                    if (!f.exists()) fetchFile(f, (HttpURLConnection) new URL(IMAGES + p.backdrop).openConnection());
                    //noinspection ResultOfMethodCallIgnored
                    f.setLastModified(System.currentTimeMillis());   // prune() drops the ones shown longest ago
                    Backdrop b = Backdrop.make(decode(f, p), true, false, true);
                    synchronized (images) {
                        ambient.put(key, b);
                        while (ambient.size() > 2) ambient.remove(ambient.keySet().iterator().next());
                    }
                }
            } catch (java.io.FileNotFoundException e) {   // gone from TMDB: the rotation skips it
                p.detailed = true;
                p.backdrop = null;
            } catch (Exception | OutOfMemoryError e) {   // asked again at the home screen's next tick
                AppLog.w("background \u201c" + p.title + "\u201d: " + e.getMessage());
                return;
            } finally {
                synchronized (images) { pending.remove(key); }
            }
            notifyListeners();
        });
        return null;
    }

    /**
     * Neon cyberpunk fork: reads the watched history once a day (and for another account or language); the rest of the
     * time it comes from disk. No TMDB here: Trakt sends the titles.
     */
    private void refreshTraktWatchedIfDue() {
        if (!hasKey(context) || traktWatchedFetching || !Trakt.available()) return;
        if (!Trakt.signedIn(context)) {
            if (!traktWatched.isEmpty()) {   // signed out: nothing of theirs stays
                setWatched(new ArrayList<>());
                watchedStamp = "";
                //noinspection ResultOfMethodCallIgnored
                watchedFile().delete();
            }
            return;
        }
        // The picks' cards and the screensaver show the newest titles straight from disk.
        boolean cards = Prefs.TOP_PICKS.equals(Prefs.topContent()) || Prefs.saverTraktWatched();
        if (!cards) cardsTried = false;
        String stamp = watchedStampNow();
        boolean old = !stamp.equals(watchedStamp);
        if (!old && (!cards || cardsTried)) return;
        long sinceTry = System.currentTimeMillis() - traktWatchedAt;
        if (old && traktWatchedAt != 0 && sinceTry >= 0 && sinceTry < TRAKT_WATCHED_RETRY) return;
        traktWatchedFetching = true;
        io.execute(() -> {
            try {
                if (!stamp.equals(watchedStamp)) {   // checked again here: the saved list loads first, on this thread
                    traktWatchedAt = System.currentTimeMillis();
                    Trakt.Lists trakt = Trakt.history(context);
                    Map<String, Pick> known = new HashMap<>();
                    if (watchedStamp.endsWith("|" + Ui.language)) for (Pick p : traktWatched) known.put(key(p), p);
                    List<Pick> list = new ArrayList<>();
                    for (String k : trakt.watchedRecent) {
                        Pick p = known.get(k);
                        if (p == null) p = titled(k, trakt.titles.get(k));
                        p.watchedAt = trakt.watchedAt.get(k);
                        list.add(p);
                    }
                    totalWatchedCount = trakt.totalWatchedRaw;
                    totalWatchedThisYear = trakt.totalWatchedRawThisYear;
                    totalMovies = trakt.totalMovies;
                    totalMoviesThisYear = trakt.totalMoviesThisYear;
                    totalShows = trakt.totalShows;
                    totalShowsThisYear = trakt.totalShowsThisYear;
                    totalEpisodes = trakt.totalEpisodes;
                    totalEpisodesThisYear = trakt.totalEpisodesThisYear;
                    setWatched(list);
                    watchedStamp = stamp;
                    saveWatched();
                    AppLog.w("trakt: " + list.size() + " watched, " + ambientPool.size() + " in the background's rotation");
                    notifyListeners();
                }
                if (cards) {
                    cardsTried = true;
                    List<Pick> newest = traktWatched;
                    boolean found = false;
                    for (int i = 0; i < newest.size() && i < POOL; i++) {
                        Pick p = newest.get(i);
                        if (hasImage(p) && !needsLink(p)) continue;
                        try {
                            if (!p.detailed) {
                                fetchDetails(p);
                                found = true;
                            }
                            if (p.backdrop == null) continue;
                            download(p);
                            String link = p.link;
                            findLink(p);
                            found |= link != p.link;
                            notifyListeners();
                        } catch (Exception e) {
                            AppLog.w("trakt watched image: " + e.getMessage());
                        }
                    }
                    if (found) saveWatched();
                }
            } catch (Exception e) {
                AppLog.w("trakt watched: " + e.getMessage());
            } finally {
                traktWatchedFetching = false;
            }
        });
    }

    private String watchedStampNow() {
        return day(0) + "|" + Trakt.stamp(context) + "|" + Ui.language;
    }

    /** A Trakt key ("movie:603") as a pick with only its title: fetchDetails brings the rest. */
    private static Pick titled(String k, String title) {
        Pick p = new Pick();
        p.kind = k.substring(0, k.indexOf(':'));
        p.id = Integer.parseInt(k.substring(k.indexOf(':') + 1));
        p.title = title == null ? "" : title;
        return p;
    }

    /** The list and what comes from it: the rotation (one per franchise, shuffled the same way every time) and "On this day". */
    private void setWatched(List<Pick> list) {
        List<Pick> pool = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Pick p : list) if (p.title.isEmpty() || seen.add(franchise(p.title))) pool.add(p);
        java.util.Collections.shuffle(pool, new java.util.Random(0xF4EE57));
        String today = day(0);
        int thisYear = Integer.parseInt(today.substring(0, 4));
        Pick anniversary = null;
        for (Pick p : list) {
            String at = p.watchedAt;
            if (at == null || at.length() < 10 || !at.startsWith(today.substring(4), 4) || at.startsWith(today.substring(0, 4))) continue;
            int years;
            try {
                years = thisYear - Integer.parseInt(at.substring(0, 4));
            } catch (NumberFormatException e) {
                continue;
            }
            anniversary = titled(key(p), p.title);
            anniversary.watchedAt = at;
            anniversary.tag = years == 1 ? Ui.tr("1 year ago") : Ui.trf("{n} years ago", "n", years);
            break;
        }
        traktWatched = list;
        ambientPool = pool;
        onThisDay = anniversary;
    }

    // Neon cyberpunk fork: the title most recently watched on this month and day of a past year, `tag` saying how long ago.
    private volatile Pick onThisDay;

    /** Today's "on this day" title, or null (also when TMDB has no picture for it). */
    Pick onThisDay() {
        Pick p = onThisDay;
        return p == null || (p.detailed && p.backdrop == null) || !p.watchedAt.startsWith(day(0).substring(4), 4) ? null : p;
    }

    /** "2021-03-14T10:00:00.000Z" -> "Mar 14, 2021"; "" on anything that doesn't parse. */
    static String watchedLabel(String iso) {
        if (iso == null || iso.length() < 10) return "";
        try {
            java.util.Date d = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(iso.substring(0, 10));
            return new java.text.SimpleDateFormat("MMM d, yyyy", Ui.locale()).format(d);
        } catch (Exception e) {
            return "";
        }
    }

    /** `traktWatched` and the totals between starts, with the details found so far. The account's: gone on sign-out. */
    private File watchedFile() {
        return new File(context.getFilesDir(), "trakt-watched.json");
    }

    private synchronized void saveWatched() {
        if (watchedStamp.isEmpty()) return;
        File part = new File(watchedFile().getPath() + ".part");
        try (FileOutputStream out = new FileOutputStream(part)) {
            JSONArray totals = new JSONArray();
            for (int n : new int[] {totalWatchedCount, totalWatchedThisYear, totalMovies, totalMoviesThisYear,
                    totalShows, totalShowsThisYear, totalEpisodes, totalEpisodesThisYear}) totals.put(n);
            out.write(new JSONObject().put("stamp", watchedStamp).put("totals", totals).put("titles", json(traktWatched))
                    .toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            AppLog.w("trakt watched, saving: " + e.getMessage());
            return;
        }
        //noinspection ResultOfMethodCallIgnored
        part.renameTo(watchedFile());
    }

    /** The last list, shown until a day's new one is read (on `io`). */
    private void loadWatched() {
        if (!watchedFile().exists()) return;
        try (InputStream in = new java.io.FileInputStream(watchedFile())) {
            JSONObject o = new JSONObject(read(in));
            String stamp = o.getString("stamp");
            if (Trakt.available() && !stamp.endsWith("|" + Trakt.stamp(context) + "|" + Ui.language)) return;
            List<Pick> list = parse(o.getJSONArray("titles"));
            for (Pick p : list) {
                p.detailed &= !p.backdrop.isEmpty();   // without a picture last time: TMDB may have one by now
                if (!p.detailed) p.backdrop = null;
            }
            JSONArray totals = o.getJSONArray("totals");
            totalWatchedCount = totals.getInt(0);
            totalWatchedThisYear = totals.getInt(1);
            totalMovies = totals.getInt(2);
            totalMoviesThisYear = totals.getInt(3);
            totalShows = totals.getInt(4);
            totalShowsThisYear = totals.getInt(5);
            totalEpisodes = totals.getInt(6);
            totalEpisodesThisYear = totals.getInt(7);
            setWatched(list);
            watchedStamp = stamp;
            notifyListeners();
        } catch (Exception e) {
            AppLog.w("trakt watched, reading: " + e.getMessage());
        }
    }

    int totalWatchedCount() {
        return totalWatchedCount;
    }


    int totalMovies() {
        return totalMovies;
    }

    int totalMoviesThisYear() {
        return totalMoviesThisYear;
    }

    int totalShows() {
        return totalShows;
    }

    int totalShowsThisYear() {
        return totalShowsThisYear;
    }

    int totalEpisodes() {
        return totalEpisodes;
    }

    int totalEpisodesThisYear() {
        return totalEpisodesThisYear;
    }

    /** Movies and shows are numbered separately on TMDB: a pick is identified by type + number. */
    static String key(Pick p) {
        return p.kind + ":" + p.id;
    }

    private void notifyListeners() {
        main.post(() -> { for (Listener l : new ArrayList<>(listeners)) l.onRecs(); });
    }

    /** Language of titles and genres (TMDB's "fr-FR", "zh-CN"…); the services come from the region. */
    private static String lang() {
        String lang = Ui.language;
        if (lang.equals("en")) return "en-US";
        if (lang.equals("pt")) return "pt-BR";
        if (lang.equals("es")) return "ES".equals(java.util.Locale.getDefault().getCountry()) ? "es-ES" : "es-MX";
        if (lang.equals("de")) return "de-DE";   // TMDB's de-AT and de-CH have few translations of their own
        if (lang.indexOf('-') > 0) return lang;
        return lang + "-" + Ui.locale().getCountry();
    }

    /** The date `offset` days from today, as "2026-10-19" (negative = in the past). */
    private static String day(int offset) {
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_YEAR, offset);
        return String.format(Locale.US, "%04d-%02d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
    }

    private static String runtime(int minutes) {
        if (minutes <= 0) return null;
        return minutes >= 60 ? Ui.trf("{h}h {m}m", "h", minutes / 60, "m", minutes % 60) : Ui.trf("{m}m", "m", minutes);
    }

    private static String seasons(int n) {
        return n <= 0 ? null : Ui.plural("plural|one:{n} season|other:{n} seasons", n);
    }

    /** Genre, runtime (or seasons) and the service it's on, among the ones the TV has. */
    private void fetchDetails(Pick p) throws Exception {
        JSONObject o = get("/" + p.kind + "/" + p.id
                + "?language=" + lang() + "&append_to_response=watch/providers" + (Config.OPEN_IN_STREMIO ? ",external_ids" : ""));
        p.title = title(p, o);
        String poster = o.optString("poster_path", "");
        if (!poster.isEmpty() && !"null".equals(poster)) p.poster = poster;
        // TMDB's own single curated backdrop_path, not the crowd-uploaded images.backdrops[] array: that array can
        // hold a mistagged image for the right id (a real title that showed an unrelated courtroom scene, #trakt).
        String official = o.optString("backdrop_path", "");
        if (!official.isEmpty() && !"null".equals(official)) p.backdrop = official;
        List<String> parts = new ArrayList<>();
        JSONArray genres = o.optJSONArray("genres");
        if (p.kind.equals("tv")) parts.add(Ui.tr("Series"));
        if (genres != null && genres.length() > 0) {
            String name = genres.getJSONObject(0).optString("name");
            parts.add(genre(name));
        }
        String length = p.kind.equals("movie") ? runtime(o.optInt("runtime")) : seasons(o.optInt("number_of_seasons"));
        if (length != null) parts.add(length);
        JSONObject wp = o.optJSONObject("watch/providers");
        JSONObject br = wp == null ? null : wp.optJSONObject("results") == null ? null : wp.optJSONObject("results").optJSONObject(REGION);
        // A subscription first, then a free service with ads (Pluto TV, Tubi), then a free one: never rent or buy.
        for (String type : new String[] {"flatrate", "ads", "free"}) {
            JSONArray list = br == null ? null : br.optJSONArray(type);
            for (int i = 0; list != null && i < list.length() && p.app == null; i++) {
                String[] s = service(list.getJSONObject(i).optString("provider_name"), list.getJSONObject(i).optInt("provider_id"));
                if (s != null && installed(s[2])) {
                    p.app = s[1];
                    p.pkg = s[2];
                }
            }
        }
        if (p.app != null) parts.add(name(p.app));
        if (p.tag != null) parts.add(0, p.tag);
        JSONObject ext = o.optJSONObject("external_ids");
        String imdb = ext == null ? "" : ext.optString("imdb_id", "");
        String nuvio = p.app == null ? null : nuvio();
        if (nuvio != null) {     // the meta still names the TV's app it's on
            p.servicePkg = p.pkg;   // its switch in Picks from (and the app itself) still decide whether it shows
            p.app = "nuvio";
            p.pkg = nuvio;
            p.link = nuvioLink(p.kind, p.id);
        } else if (p.app != null && stremio() && imdb.startsWith("tt")) {
            p.servicePkg = p.pkg;
            p.app = "stremio";
            p.pkg = STREMIO;
            p.link = "stremio:///detail/" + (p.kind.equals("movie") ? "movie" : "series") + "/" + imdb;
        }
        p.meta = String.join(" · ", parts);
        p.detailed = true;
    }

    /**
     * Without a title in the TV's language TMDB answers with the original one, so a Korean series on a German TV reads
     * "닥터X: 하얀 마피아의 시대". Then the English title, when TMDB has one (one more request, only for those).
     */
    private String title(Pick p, JSONObject o) {
        String field = p.kind.equals("movie") ? "title" : "name";
        String own = o.optString(field, p.title);
        String original = o.optString("original_language");
        String lang = Ui.language.replaceAll("-.*", "");   // TMDB's original_language has no country: "zh", not "zh-CN"
        if (lang.equals("en") || own.isEmpty() || !own.equals(o.optString("original_" + field))
                || lang.equals(original) || "en".equals(original)) return own;
        try {
            String english = get("/" + p.kind + "/" + p.id + "?language=en-US").optString(field);
            return english.isEmpty() ? own : english;
        } catch (Exception e) {
            return own;
        }
    }

    /** TV genres that TMDB returns in English even in other languages (pt-BR, es, de…). */
    private static String genre(String name) {
        switch (name) {
            case "Action & Adventure": return Ui.tr("genre|Action & Adventure");
            case "Sci-Fi & Fantasy": return Ui.tr("genre|Sci-Fi & Fantasy");
            case "War & Politics": return Ui.tr("genre|War & Politics");
            case "Kids": return Ui.tr("genre|Kids");
            case "News": return Ui.tr("genre|News");
            case "Soap": return Ui.tr("genre|Soap");
            case "Talk": return Ui.tr("genre|Talk");
            default: return name;
        }
    }

    /** The SERVICES row for a TMDB name: the installed one first, when a service has more than one package. */
    private String[] service(String name, int providerId) {
        String n = name.toLowerCase(Locale.ROOT);
        String[] first = null;
        // "HBO Max Amazon Channel", "Apple TV Amazon Channel"...: a subscription sold inside another app, not this one.
        if (n.contains(" channel")) return null;
        for (String[] s : SERVICES) {
            // Apple TV: only the streaming service (TMDB provider 350); provider 2 is the Apple TV Store (rent or buy).
            if (s[1].equals("appletv") && providerId != 350) continue;
            if (!(s[0].equals("max") ? n.matches(".*\\bmax\\b.*") : WHOLE_NAME.contains(s[0]) ? n.equals(s[0]) : n.contains(s[0]))) continue;
            if (installed(s[2])) return s;
            if (first == null) first = s;
        }
        return first;
    }

    /** The streaming services whose app is on this TV, as {key, name}, for Home Settings (Picks from). */
    static List<String[]> installedServices(Context c) {
        List<String[]> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String[] s : SERVICES) {
            if (HomeApps.launchIntent(c.getPackageManager(), s[2]) != null && seen.add(s[1])) out.add(new String[] {s[1], SERVICE_NAME.get(s[1])});
        }
        return out;
    }

    /**
     * The service's app is on the TV, and the person hasn't switched the service off (Home Settings > Picks from; the
     * hide_services line of config.properties is where those switches start: an app the TV ships without a subscription).
     */
    private boolean installed(String pkg) {
        for (String[] s : SERVICES) if (s[2].equals(pkg) && Prefs.serviceOff(s[1])) return false;
        return HomeApps.launchIntent(context.getPackageManager(), pkg) != null;
    }

    private boolean stremio() {
        return Config.OPEN_IN_STREMIO && HomeApps.launchIntent(context.getPackageManager(), STREMIO) != null;
    }

    /** Nuvio's package when open_in_nuvio is on and the app is on the TV: the release APK first, else Google Play's. */
    private String nuvio() {
        if (!Config.OPEN_IN_NUVIO) return null;
        for (String pkg : NUVIO) if (HomeApps.launchIntent(context.getPackageManager(), pkg) != null) return pkg;
        return null;
    }

    /** Nuvio's own page for a title (nuvio://tmdb/movie/603), as the web app sends it to the TV on LG and Samsung. */
    static String nuvioLink(String kind, long id) {
        return "nuvio://tmdb/" + ("movie".equals(kind) ? "movie" : "series") + "/" + id;
    }

    // MARK: - Watchmode (the title's own page in its app; the free plan's web addresses are what the apps open)

    private static String linkKey(Pick p) {
        return "wm2:" + p.kind + p.id + p.app;   // wm2: links found before the channel check are looked up again
    }

    private boolean needsLink(Pick p) {
        return linksOn() && p.id > 0 && p.pkg != null && p.link == null
                && cache.getString(linkKey(p), null) == null && System.currentTimeMillis() >= linkRetryAt;
    }

    /**
     * A key is set, Watchmode hasn't refused it (a refused key isn't tried again until it changes) and the picks are on
     * the home screen: with Continue Watching or the clock there, nothing opens them, so no lookups spend the quota.
     */
    private boolean linksOn() {
        String key = watchmodeKey();
        return !key.isEmpty() && cache.getInt("wm:refused", 0) != key.hashCode() && Prefs.topContent().equals(Prefs.TOP_PICKS);
    }

    /** Sets p.link from what was looked up before, or looks it up (2 requests of the free plan's 2,500 a month). */
    private void findLink(Pick p) {
        if (!linksOn() || p.pkg == null || p.link != null) return;
        String saved = cache.getString(linkKey(p), null);
        if (saved != null) {
            p.link = saved.isEmpty() ? null : saved;
            return;
        }
        if (System.currentTimeMillis() < linkRetryAt) return;
        try {
            String link = "";
            JSONArray found = new JSONObject(watchmode("/search/?search_field=tmdb_" + p.kind + "_id&search_value=" + p.id, watchmodeKey()))
                    .optJSONArray("title_results");
            if (found != null && found.length() > 0) {
                JSONArray sources = new JSONArray(watchmode("/title/" + found.getJSONObject(0).getInt("id") + "/sources/?regions=" + REGION, watchmodeKey()));
                String[] service = null;
                for (String[] s : SERVICES) if (s[1].equals(p.app)) service = s;
                for (int i = 0; service != null && i < sources.length() && link.isEmpty(); i++) {
                    JSONObject s = sources.getJSONObject(i);
                    String words = s.optString("name").toLowerCase(Locale.ROOT), name = words.replace(" ", "");
                    String want = service[0].replace(" ", "");
                    // Not a channel sold inside another app ("AppleTV+ Amazon Channel", "Paramount+ (Via Amazon Prime)"):
                    // that link opens Amazon or Apple's app, not the one the pick is for.
                    boolean resold = name.contains("channel") || name.contains("(via");
                    // Max as a word, as for TMDB's providers: Watchmode calls it "HBO Max" again, and Cinemax isn't it.
                    boolean same = !resold && (want.equals("max") ? words.matches(".*\\bmax\\b.*")
                            : WHOLE_NAME.contains(want) ? name.equals(want) : name.contains(want));
                    if (same && s.optString("type").equals("sub") && s.optString("web_url").startsWith("https://")) link = s.optString("web_url");
                }
            }
            cache.edit().putString(linkKey(p), link).apply();
            p.link = link.isEmpty() ? null : link;
        } catch (Exception e) {
            if ("Watchmode returned HTTP 401".equals(e.getMessage())) {
                cache.edit().putInt("wm:refused", watchmodeKey().hashCode()).apply();
            }
            linkRetryAt = System.currentTimeMillis() + 10 * 60_000L;   // quota or network: not again right away
            AppLog.w("watchmode: " + e.getMessage());
        }
    }

    private static String watchmode(String path, String key) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("https://api.watchmode.com/v1" + path + (path.contains("?") ? "&" : "?")
                + "apiKey=" + URLEncoder.encode(key, "UTF-8")).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("Watchmode returned HTTP " + code);
            return read(c.getInputStream());
        } finally {
            c.disconnect();
        }
    }

    private JSONObject get(String path) throws IOException, org.json.JSONException {
        String key = key();
        if (key.isEmpty()) throw new IOException("no TMDB key");
        return request(path, key);
    }

    private static final String REJECTED = "TMDB rejected the key";

    private static JSONObject request(String path, String key) throws IOException, org.json.JSONException {
        boolean bearer = key.startsWith("eyJ");   // read access token (v4) or API key (v3)
        String url = API + path + (bearer ? "" : (path.contains("?") ? "&" : "?") + "api_key=" + URLEncoder.encode(key, "UTF-8"));
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setRequestProperty("Accept", "application/json");
        if (bearer) c.setRequestProperty("Authorization", "Bearer " + key);
        try {
            int code = c.getResponseCode();
            if (code == 401) throw new IOException(REJECTED);
            if (code == 404) throw new java.io.FileNotFoundException("TMDB returned HTTP 404");
            if (code != 200) throw new IOException("TMDB returned HTTP " + code);
            return new JSONObject(read(c.getInputStream()));
        } finally {
            c.disconnect();
        }
    }

    // MARK: - Images (TMDB originals on disk, what prune() keeps; the ones on screen ready in memory)

    private void download(Pick p) throws IOException {
        File f = imageFile(p);
        if (!f.exists()) fetchFile(f, (HttpURLConnection) new URL(IMAGES + p.backdrop).openConnection());
        File poster = posterFile(p);
        if (poster == null || poster.exists()) return;
        try {   // the narrow cards: without a poster they crop the backdrop
            fetchFile(poster, (HttpURLConnection) new URL(POSTERS + p.poster).openConnection());
        } catch (IOException e) {
            AppLog.w("poster: " + e.getMessage());
        }
    }

    private File posterFile(Pick p) {
        return p.poster == null || p.poster.isEmpty() ? null : new File(new File(context.getCacheDir(), "recs"), "p" + p.poster.replace("/", ""));
    }

    private void fetchFile(File f, HttpURLConnection c) throws IOException {
        //noinspection ResultOfMethodCallIgnored
        f.getParentFile().mkdirs();
        File part = new File(f.getPath() + "." + Thread.currentThread().getId() + ".part");   // two threads may fetch
        c.setConnectTimeout(8000);
        c.setReadTimeout(20000);
        try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(part)) {
            byte[] buffer = new byte[16384];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw e;
        } finally {
            c.disconnect();
        }
        if (!part.renameTo(f)) throw new IOException("couldn't save the image");
        prune(f.getParentFile());
    }

    /** The photo at the smallest size that still covers the UI's width; a file that can't be read is deleted. */
    private static Bitmap decode(File f, Pick p) throws IOException {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), opts);
        int width = opts.outWidth, height = opts.outHeight;
        opts.inJustDecodeBounds = false;
        opts.inSampleSize = 1;
        while (width / (opts.inSampleSize * 2) >= Backdrop.W) opts.inSampleSize *= 2;
        Bitmap b = BitmapFactory.decodeFile(f.getPath(), opts);
        if (b == null) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            throw new IOException("unreadable image");
        }
        AppLog.w("backdrop \u201c" + p.title + "\u201d: " + width + "×" + height + " → " + Backdrop.W + "×" + Backdrop.H);
        return b;
    }

    /** Reads the photo (≥ the UI's width) and builds the backdrop (Backdrop: cards plus frosted and glass versions). */
    private void loadImage(Pick p) {
        synchronized (images) {
            if (images.containsKey(p.backdrop)) return;
        }
        File f = imageFile(p);
        try {
            download(p);
            Bitmap b = decode(f, p);
            boolean forLight = light;
            Backdrop backdrop = Backdrop.make(b, forLight);
            if (forLight != light) return;   // the design changed midway: this one is stale
            Poster poster = forLight ? loadPoster(p) : null;
            synchronized (images) {
                images.put(p.backdrop, backdrop);
                if (poster != null) posters.put(p.backdrop, poster);
                while (images.size() > (forLight ? Prefs.cards() + 7 : 4)) images.remove(images.keySet().iterator().next());
                posters.keySet().retainAll(images.keySet());
            }
            notifyListeners();
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            AppLog.w("recommendation image: " + e.getMessage());
        }
    }

    /** The poster at the narrow card's size, or null (not downloaded yet or unreadable). */
    private Poster loadPoster(Pick p) {
        File f = posterFile(p);
        if (f == null || !f.exists()) return null;
        Bitmap full = BitmapFactory.decodeFile(f.getPath());
        if (full == null) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            return null;
        }
        // A poster is 2:3 and the narrow card a little wider: the strip comes off the bottom (the credits' end), not
        // half off the top, where the title often is.
        Bitmap card = Backdrop.card(full, Backdrop.TALL_W, Backdrop.TALL_H, 0);
        if (card != full && !full.isRecycled()) full.recycle();   // the decoded 500 × 750 poster is 1.5 MB
        return new Poster(card);
    }

    Poster poster(Pick p) {
        synchronized (images) {
            return p == null || p.backdrop == null ? null : posters.get(p.backdrop);
        }
    }

    void trim() {
        // Explore's picks stay: the home screen opens on that tab, so its cards are never gray when you come back.
        java.util.Set<String> keep = new java.util.HashSet<>();
        for (Pick p : now(null)) if (p.backdrop != null) keep.add(p.backdrop);
        synchronized (images) {
            images.keySet().retainAll(keep);
            posters.keySet().retainAll(keep);
            ambient.clear();
        }
    }

    private static void prune(File dir) {
        // A download cut off when the system stopped the app leaves its .part behind.
        long stale = System.currentTimeMillis() - 10 * 60_000L;
        File[] parts = dir.listFiles((d, name) -> name.endsWith(".part"));
        for (int i = 0; parts != null && i < parts.length; i++) {
            //noinspection ResultOfMethodCallIgnored
            if (parts[i].lastModified() < stale) parts[i].delete();
        }
        File[] files = dir.listFiles((d, name) -> !name.endsWith(".part"));
        if (files == null || files.length <= FILES) return;
        Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (int i = 0; i < files.length - FILES; i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }

    private static JSONArray json(List<Pick> list) throws org.json.JSONException {
        JSONArray a = new JSONArray();
        for (Pick p : list) {
            a.put(new JSONObject().put("id", p.id).put("kind", p.kind).put("title", p.title).put("backdrop", p.backdrop)
                    .put("poster", p.poster == null ? "" : p.poster).put("link", p.link == null ? "" : p.link)
                    .put("meta", p.meta).put("app", p.app == null ? "" : p.app).put("pkg", p.pkg == null ? "" : p.pkg)
                    .put("servicePkg", p.servicePkg == null ? "" : p.servicePkg)
                    .put("tag", p.tag == null ? "" : p.tag).put("detailed", p.detailed)
                    .put("watchedAt", p.watchedAt));
        }
        return a;
    }

    private static List<Pick> parse(JSONArray a) {
        List<Pick> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            Pick p = new Pick();
            p.id = o.optInt("id");
            p.kind = o.optString("kind");
            p.title = o.optString("title");
            p.backdrop = o.optString("backdrop");
            p.poster = o.optString("poster");
            p.link = o.optString("link").isEmpty() ? null : o.optString("link");
            p.meta = o.optString("meta");
            p.app = o.optString("app").isEmpty() ? null : o.optString("app");
            p.pkg = o.optString("pkg").isEmpty() ? null : o.optString("pkg");
            p.servicePkg = o.optString("servicePkg").isEmpty() ? null : o.optString("servicePkg");
            p.tag = o.optString("tag").isEmpty() ? null : o.optString("tag");
            p.watchedAt = o.optString("watchedAt").isEmpty() ? null : o.optString("watchedAt");
            p.detailed = o.optBoolean("detailed");
            out.add(p);
        }
        return out;
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        return out.toString(StandardCharsets.UTF_8.name());
    }
}
