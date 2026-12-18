package org.schabi.newpipe.player.modesty;

import android.net.Uri;

import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;

import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.util.Map;

import org.schabi.newpipe.extractor.services.youtube.invidious.InvidiousBackend;
import org.schabi.newpipe.player.datasource.InvidiousDataSource;
import org.schabi.newpipe.player.datasource.YoutubeHttpDataSource;
import org.schabi.newpipe.player.helper.PlayerDataSource;

/** Exact, bounded byte ranges through the player's HTTP implementation. */
public final class DashRanges {
    private static final Object EXACT_RANGE = new Object();
    // Reject corrupt indexes rather than allocating unbounded memory or downloading a whole video.
    static final int MAX_BYTES = 16 * 1024 * 1024;

    private DashRanges() { }

    static DataSource.Factory factory() {
        return InvidiousBackend.isEnabled()
                ? InvidiousDataSource.restrict(new YoutubeHttpDataSource.Factory()
                        .setRangeParameterEnabled(false).setRnParameterEnabled(false))
                : PlayerDataSource.getYoutubeHttpDataSourceFactory(true, true);
    }

    public static void checkResponse(DataSpec spec, HttpURLConnection connection, int status,
                                     boolean queryRange) throws IOException {
        if (spec.customData != EXACT_RANGE) return;
        String span = spec.position + "-" + (spec.position + spec.length - 1);
        String query = connection.getURL().getQuery();
        String contentRange = connection.getHeaderField("Content-Range");
        boolean exact = status == 206 && contentRange != null && contentRange.startsWith("bytes " + span + "/");
        if (status == 200 && queryRange && query != null) {
            exact = java.util.Arrays.asList(query.split("&")).contains("range=" + span)
                    && Long.toString(spec.length).equals(connection.getHeaderField("Content-Length"));
        }
        if (!exact) throw new IOException("Unverified DASH response (HTTP " + status + ")");
    }

    static byte[] read(DataSource.Factory factory, Uri uri, Map<String, String> headers,
                       long start, long end) throws IOException {
        if (start < 0 || end < start || end - start >= MAX_BYTES) throw new IOException("Invalid DASH range");
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Analysis stopped");
        byte[] bytes = new byte[(int) (end - start + 1)];
        DataSource source = factory.createDataSource();
        try {
            source.open(new DataSpec.Builder().setUri(uri).setPosition(start).setLength(bytes.length)
                    .setHttpRequestHeaders(headers != null ? headers : java.util.Collections.emptyMap())
                    .setCustomData(EXACT_RANGE).build());
            int at = 0;
            while (at < bytes.length) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Analysis stopped");
                int count = source.read(bytes, at, bytes.length - at);
                if (count < 0) throw new EOFException("DASH range cut short");
                if (count == 0) throw new IOException("DASH range made no progress");
                at += count;
            }
            return bytes;
        } finally {
            source.close();
        }
    }
}
