package com.example.vision.modesty;

import android.net.Uri;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;

/** Exact, bounded byte ranges through ExoPlayer's verified YouTube DataSource factory. */
@UnstableApi
public final class DashRanges {
    private static final Object EXACT_RANGE = new Object();
    static final int MAX_BYTES = 16 * 1024 * 1024;

    private DashRanges() { }

    public static void checkResponse(
            DataSpec spec,
            HttpURLConnection connection,
            int status,
            boolean queryRange) throws IOException {
        if (spec.customData != EXACT_RANGE) {
            return;
        }
        String span = spec.position + "-" + (spec.position + spec.length - 1);
        String query = connection.getURL().getQuery();
        String contentRange = connection.getHeaderField("Content-Range");
        boolean exact = status == 206 && contentRange != null
                && contentRange.startsWith("bytes " + span + "/");
        if (status == 200 && queryRange && query != null) {
            exact = Arrays.asList(query.split("&")).contains("range=" + span)
                    && Long.toString(spec.length).equals(connection.getHeaderField("Content-Length"));
        }
        if (!exact) {
            throw new IOException("Unverified DASH response (HTTP " + status + ")");
        }
    }

    public static byte[] read(
            DataSource.Factory factory,
            Uri uri,
            Map<String, String> headers,
            long start,
            long end) throws IOException {
        if (start < 0 || end < start || end - start >= MAX_BYTES) {
            throw new IOException("Invalid DASH range");
        }
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Analysis stopped");
        }
        byte[] bytes = new byte[(int) (end - start + 1)];
        DataSource source = factory.createDataSource();
        try {
            source.open(new DataSpec.Builder()
                    .setUri(uri)
                    .setPosition(start)
                    .setLength(bytes.length)
                    .setHttpRequestHeaders(headers != null ? headers : Collections.emptyMap())
                    .setCustomData(EXACT_RANGE)
                    .build());
            int at = 0;
            while (at < bytes.length) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException("Analysis stopped");
                }
                int count = source.read(bytes, at, bytes.length - at);
                if (count < 0) {
                    throw new EOFException("DASH range cut short");
                }
                if (count == 0) {
                    throw new IOException("DASH range made no progress");
                }
                at += count;
            }
            return bytes;
        } finally {
            try {
                source.close();
            } catch (IOException ignored) { }
        }
    }
}
