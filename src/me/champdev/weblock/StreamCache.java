package me.champdev.weblock;

import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * The pieces of the film being watched, kept on disk: seeking back plays from here, and a retry does not download them again.
 * One film at a time; it is emptied when the player closes. Playlists, keys and subtitles always come from the server.
 */
final class StreamCache {
    static final long MAX = 512L << 20, MIN = 64L << 20;
    private static SimpleCache cache;
    private static int users;

    /** The cache, or null when the device has too little room to spare (a quarter of what is free, 64 to 512 MB). */
    static synchronized SimpleCache open() {
        users++;
        if (cache != null) return cache;
        File dir = new File(App.app.getCacheDir(), "stream");
        long room = Math.min(MAX, App.app.getCacheDir().getUsableSpace() / 4);
        if (room < MIN) return null;
        try {
            return cache = new SimpleCache(dir, new LeastRecentlyUsedCacheEvictor(room), new androidx.media3.database.StandaloneDatabaseProvider(App.app));
        } catch (RuntimeException e) {   // a damaged cache must never stop a film
            android.util.Log.w("cache", "no stream cache", e);
            return null;
        }
    }

    static void close() {
        synchronized (StreamCache.class) { users--; }
        App.io.execute(() -> {
            synchronized (StreamCache.class) {
                if (users > 0 || cache == null) return;   // the next film opened already: the oldest pieces go as it needs the room
                for (String k : cache.getKeys()) cache.removeResource(k);
            }
        });
    }

    /** `web` with the cache in front for video and sound pieces. */
    static DataSource.Factory over(DataSource.Factory web) {
        SimpleCache c = open();
        if (c == null) return web;
        DataSource.Factory kept = new CacheDataSource.Factory().setCache(c).setUpstreamDataSourceFactory(web).setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
        return () -> new Pick(web.createDataSource(), kept.createDataSource());
    }

    /** ExoPlayer allows gzip only for text (playlists, subtitles) and keys: those go straight to the server. */
    private static final class Pick implements DataSource {
        final DataSource web, kept;
        DataSource now;

        Pick(DataSource web, DataSource kept) { this.web = web; this.kept = kept; now = web; }

        @Override public long open(DataSpec s) throws IOException {
            now = s.isFlagSet(DataSpec.FLAG_ALLOW_GZIP) || s.httpMethod != DataSpec.HTTP_METHOD_GET ? web : kept;
            return now.open(s);
        }
        @Override public int read(byte[] b, int o, int n) throws IOException { return now.read(b, o, n); }
        @Override public void addTransferListener(TransferListener l) { web.addTransferListener(l); kept.addTransferListener(l); }
        @Override public android.net.Uri getUri() { return now.getUri(); }
        @Override public Map<String, List<String>> getResponseHeaders() { return now.getResponseHeaders(); }
        @Override public void close() throws IOException { now.close(); }
    }

    private StreamCache() { }
}
