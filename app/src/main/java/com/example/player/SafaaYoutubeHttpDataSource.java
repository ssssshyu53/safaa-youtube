package com.example.player;

import static androidx.media3.datasource.DefaultHttpDataSource.DEFAULT_CONNECT_TIMEOUT_MILLIS;
import static androidx.media3.datasource.DefaultHttpDataSource.DEFAULT_READ_TIMEOUT_MILLIS;
import static androidx.media3.datasource.HttpUtil.buildRangeRequestHeader;

import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSourceException;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DataSpec.HttpMethod;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.HttpUtil;
import androidx.media3.datasource.TransferListener;
import com.example.data.InnerTubeFallbackExtractor;
import com.example.data.OkHttpDownloader;
import com.example.vision.modesty.DashRanges;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.NoRouteToHostException;
import java.net.URL;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * Port of Sawn's anti-403 {@code YoutubeHttpDataSource} for Safaa:
 * <ul>
 *   <li>For {@code /videoplayback} URLs: sends YouTube's expected {@code POST {0x78, 0}} body,
 *       appends {@code &rn=<N>} (request counter) and optional {@code &range=} parameter, sets
 *       {@code TE: trailers}, resolves the exact client User-Agent matching the URL's {@code c=}
 *       parameter, and attaches {@code Origin}/{@code Referer}/{@code Sec-Fetch-*} only for
 *       Web/MWeb/TV-Embedded streams.</li>
 *   <li>For non-{@code /videoplayback} URLs (such as HLS {@code .m3u8} playlists and segments):
 *       performs standard HTTP {@code GET} / requested method with clean redirect handling.</li>
 * </ul>
 */
@UnstableApi
public final class SafaaYoutubeHttpDataSource extends BaseDataSource implements HttpDataSource {

    public static final class Factory implements HttpDataSource.Factory {
        private final RequestProperties defaultRequestProperties = new RequestProperties();
        @Nullable private TransferListener transferListener;
        private int connectTimeoutMs = DEFAULT_CONNECT_TIMEOUT_MILLIS;
        private int readTimeoutMs = DEFAULT_READ_TIMEOUT_MILLIS;
        private boolean allowCrossProtocolRedirects = true;
        private boolean rangeParameterEnabled = false;
        private boolean rnParameterEnabled = true;

        @NonNull
        @Override
        public Factory setDefaultRequestProperties(@NonNull Map<String, String> properties) {
            defaultRequestProperties.clearAndSet(properties);
            return this;
        }

        public Factory setConnectTimeoutMs(int connectTimeoutMsValue) {
            connectTimeoutMs = connectTimeoutMsValue;
            return this;
        }

        public Factory setReadTimeoutMs(int readTimeoutMsValue) {
            readTimeoutMs = readTimeoutMsValue;
            return this;
        }

        public Factory setAllowCrossProtocolRedirects(boolean allowCrossProtocolRedirectsValue) {
            allowCrossProtocolRedirects = allowCrossProtocolRedirectsValue;
            return this;
        }

        public Factory setRangeParameterEnabled(boolean rangeParameterEnabledValue) {
            rangeParameterEnabled = rangeParameterEnabledValue;
            return this;
        }

        public Factory setRnParameterEnabled(boolean rnParameterEnabledValue) {
            rnParameterEnabled = rnParameterEnabledValue;
            return this;
        }

        public Factory setTransferListener(@Nullable TransferListener transferListenerToUse) {
            this.transferListener = transferListenerToUse;
            return this;
        }

        @NonNull
        @Override
        public SafaaYoutubeHttpDataSource createDataSource() {
            SafaaYoutubeHttpDataSource ds = new SafaaYoutubeHttpDataSource(
                    connectTimeoutMs,
                    readTimeoutMs,
                    allowCrossProtocolRedirects,
                    rangeParameterEnabled,
                    rnParameterEnabled,
                    defaultRequestProperties);
            if (transferListener != null) {
                ds.addTransferListener(transferListener);
            }
            return ds;
        }
    }

    private static final int MAX_REDIRECTS = 20;
    private static final int HTTP_STATUS_TEMPORARY_REDIRECT = 307;
    private static final int HTTP_STATUS_PERMANENT_REDIRECT = 308;
    private static final String RN_PARAMETER = "&rn=";
    private static final String YOUTUBE_BASE_URL = "https://www.youtube.com";
    private static final byte[] POST_BODY = new byte[] {0x78, 0};

    private static final String SAFARI_USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15";
    private static final String VISION_OS_USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko)";

    private final boolean allowCrossProtocolRedirects;
    private final boolean rangeParameterEnabled;
    private final boolean rnParameterEnabled;
    private final int connectTimeoutMillis;
    private final int readTimeoutMillis;
    @Nullable private final RequestProperties defaultRequestProperties;
    private final RequestProperties requestProperties = new RequestProperties();

    @Nullable private DataSpec dataSpec;
    @Nullable private HttpURLConnection connection;
    @Nullable private InputStream inputStream;
    private boolean opened;
    private int responseCode;
    private long bytesToRead;
    private long bytesRead;
    private long requestNumber;
    private boolean effectiveRangeParameterUsed;

    private SafaaYoutubeHttpDataSource(
            int connectTimeoutMillis,
            int readTimeoutMillis,
            boolean allowCrossProtocolRedirects,
            boolean rangeParameterEnabled,
            boolean rnParameterEnabled,
            @Nullable RequestProperties defaultRequestProperties) {
        super(true);
        this.connectTimeoutMillis = connectTimeoutMillis;
        this.readTimeoutMillis = readTimeoutMillis;
        this.allowCrossProtocolRedirects = allowCrossProtocolRedirects;
        this.rangeParameterEnabled = rangeParameterEnabled;
        this.rnParameterEnabled = rnParameterEnabled;
        this.defaultRequestProperties = defaultRequestProperties;
    }

    @Override
    @Nullable
    public Uri getUri() {
        return connection == null ? null : Uri.parse(connection.getURL().toString());
    }

    @Override
    public int getResponseCode() {
        return connection == null || responseCode <= 0 ? -1 : responseCode;
    }

    @NonNull
    @Override
    public Map<String, List<String>> getResponseHeaders() {
        if (connection == null) {
            return Collections.emptyMap();
        }
        Map<String, List<String>> raw = connection.getHeaderFields();
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, List<String>> filtered = new HashMap<>(raw.size());
        for (Map.Entry<String, List<String>> entry : raw.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                filtered.put(entry.getKey(), entry.getValue());
            }
        }
        return Collections.unmodifiableMap(filtered);
    }

    @Override
    public void setRequestProperty(@NonNull String name, @NonNull String value) {
        requestProperties.set(name, value);
    }

    @Override
    public void clearRequestProperty(@NonNull String name) {
        requestProperties.remove(name);
    }

    @Override
    public void clearAllRequestProperties() {
        requestProperties.clear();
    }

    @Override
    public long open(@NonNull DataSpec dataSpecParameter) throws HttpDataSourceException {
        this.dataSpec = dataSpecParameter;
        bytesRead = 0;
        bytesToRead = 0;
        effectiveRangeParameterUsed = rangeParameterEnabled;
        transferInitializing(dataSpecParameter);

        HttpURLConnection httpURLConnection;
        String responseMessage;
        try {
            this.connection = makeConnection(dataSpecParameter);
            httpURLConnection = this.connection;
            responseCode = httpURLConnection.getResponseCode();
            responseMessage = httpURLConnection.getResponseMessage();
            DashRanges.checkResponse(
                    dataSpecParameter, httpURLConnection, responseCode, effectiveRangeParameterUsed);
        } catch (IOException e) {
            closeConnectionQuietly();
            throw HttpDataSourceException.createForIOException(
                    e, dataSpecParameter, HttpDataSourceException.TYPE_OPEN);
        }

        if (responseCode < 200 || responseCode > 299) {
            Map<String, List<String>> headers = getResponseHeaders();
            if (responseCode == 416) {
                long documentSize = HttpUtil.getDocumentSize(
                        httpURLConnection.getHeaderField("Content-Range"));
                if (dataSpecParameter.position == documentSize) {
                    opened = true;
                    transferStarted(dataSpecParameter);
                    return dataSpecParameter.length != C.LENGTH_UNSET
                            ? dataSpecParameter.length : 0;
                }
            }
            byte[] errorResponseBody = Util.EMPTY_BYTE_ARRAY;
            InputStream errorStream = httpURLConnection.getErrorStream();
            if (errorStream != null) {
                try {
                    errorResponseBody = Util.toByteArray(errorStream);
                } catch (IOException ignored) { }
            }
            closeConnectionQuietly();
            IOException cause = responseCode == 416
                    ? new DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
                    : null;
            throw new InvalidResponseCodeException(
                    responseCode, responseMessage, cause, headers, dataSpecParameter, errorResponseBody);
        }

        long bytesToSkip = (!effectiveRangeParameterUsed
                && responseCode == 200 && dataSpecParameter.position != 0)
                ? dataSpecParameter.position : 0;

        boolean isCompressed = "gzip".equalsIgnoreCase(httpURLConnection.getHeaderField("Content-Encoding"));
        if (!isCompressed) {
            if (dataSpecParameter.length != C.LENGTH_UNSET) {
                bytesToRead = dataSpecParameter.length;
            } else {
                long contentLength = HttpUtil.getContentLength(
                        httpURLConnection.getHeaderField("Content-Length"),
                        httpURLConnection.getHeaderField("Content-Range"));
                bytesToRead = contentLength != C.LENGTH_UNSET
                        ? Math.max(0L, contentLength - bytesToSkip)
                        : C.LENGTH_UNSET;
            }
        } else {
            bytesToRead = dataSpecParameter.length;
        }

        try {
            inputStream = httpURLConnection.getInputStream();
            if (isCompressed) {
                inputStream = new GZIPInputStream(inputStream);
            }
        } catch (IOException e) {
            closeConnectionQuietly();
            throw new HttpDataSourceException(
                    e, dataSpecParameter, PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    HttpDataSourceException.TYPE_OPEN);
        }

        opened = true;
        transferStarted(dataSpecParameter);

        try {
            skipFully(bytesToSkip, dataSpecParameter);
        } catch (IOException e) {
            closeConnectionQuietly();
            if (e instanceof HttpDataSourceException) {
                throw (HttpDataSourceException) e;
            }
            throw new HttpDataSourceException(
                    e, dataSpecParameter, PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    HttpDataSourceException.TYPE_OPEN);
        }

        return bytesToRead;
    }

    @Override
    public int read(@NonNull byte[] buffer, int offset, int length) throws HttpDataSourceException {
        if (length == 0) {
            return 0;
        }
        try {
            int readLength = length;
            if (bytesToRead != C.LENGTH_UNSET) {
                long remaining = bytesToRead - bytesRead;
                if (remaining <= 0) {
                    return C.RESULT_END_OF_INPUT;
                }
                readLength = (int) Math.min(readLength, remaining);
            }
            int read = Util.castNonNull(inputStream).read(buffer, offset, readLength);
            if (read == -1) {
                return C.RESULT_END_OF_INPUT;
            }
            bytesRead += read;
            bytesTransferred(read);
            return read;
        } catch (IOException e) {
            throw HttpDataSourceException.createForIOException(
                    e, Util.castNonNull(dataSpec), HttpDataSourceException.TYPE_READ);
        }
    }

    @Override
    public void close() throws HttpDataSourceException {
        try {
            InputStream stream = this.inputStream;
            if (stream != null) {
                try {
                    stream.close();
                } catch (IOException e) {
                    throw new HttpDataSourceException(
                            e, Util.castNonNull(dataSpec), PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                            HttpDataSourceException.TYPE_CLOSE);
                }
            }
        } finally {
            inputStream = null;
            closeConnectionQuietly();
            if (opened) {
                opened = false;
                transferEnded();
            }
        }
    }

    @NonNull
    private HttpURLConnection makeConnection(@NonNull DataSpec spec) throws IOException {
        URL initialUrl = new URL(spec.uri.toString());
        HttpURLConnection conn = makeConnectionWithRedirects(
                spec, initialUrl, rangeParameterEnabled, true);
        if (conn.getResponseCode() == HttpURLConnection.HTTP_FORBIDDEN && isVideoPlaybackUrl(initialUrl)) {
            // Some clients (IOS / ANDROID_VR / progressive streams) reject &range= or POST {0x78,0} with 403;
            // fall back cleanly to standard GET + HTTP Range header from the original URL.
            conn.disconnect();
            effectiveRangeParameterUsed = false;
            conn = makeConnectionWithRedirects(spec, initialUrl, false, false);
        }
        return conn;
    }

    @NonNull
    private HttpURLConnection makeConnectionWithRedirects(
            @NonNull DataSpec spec,
            @NonNull URL initialUrl,
            boolean useRangeParam,
            boolean useYoutubePostAndRn) throws IOException {
        URL url = initialUrl;
        @HttpMethod int httpMethod = spec.httpMethod;
        byte[] httpBody = spec.httpBody;
        long position = spec.position;
        long length = spec.length;
        boolean allowGzip = spec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP);

        int redirectCount = 0;
        while (redirectCount++ <= MAX_REDIRECTS) {
            HttpURLConnection conn = openSingleConnection(
                    url, httpMethod, httpBody, position, length, allowGzip, spec.httpRequestHeaders,
                    useRangeParam, useYoutubePostAndRn);
            int code = conn.getResponseCode();
            String location = conn.getHeaderField("Location");
            if (code == HttpURLConnection.HTTP_MULT_CHOICE
                    || code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == HTTP_STATUS_TEMPORARY_REDIRECT
                    || code == HTTP_STATUS_PERMANENT_REDIRECT) {
                conn.disconnect();
                if (httpMethod == DataSpec.HTTP_METHOD_POST && code != HttpURLConnection.HTTP_MOVED_TEMP) {
                    httpMethod = DataSpec.HTTP_METHOD_GET;
                    httpBody = null;
                }
                url = resolveRedirect(url, location, spec);
            } else {
                return conn;
            }
        }
        throw new HttpDataSourceException(
                new NoRouteToHostException("Too many redirects"),
                spec,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                HttpDataSourceException.TYPE_OPEN);
    }

    @NonNull
    private HttpURLConnection openSingleConnection(
            @NonNull URL url,
            @HttpMethod int httpMethod,
            @Nullable byte[] httpBody,
            long position,
            long length,
            boolean allowGzip,
            Map<String, String> specHeaders,
            boolean useRangeParam,
            boolean useYoutubePostAndRn) throws IOException {
        String requestUrl = url.toString();
        boolean isVideoPlaybackUrl = isVideoPlaybackUrl(url);

        if (useYoutubePostAndRn && isVideoPlaybackUrl && rnParameterEnabled && !requestUrl.contains(RN_PARAMETER)) {
            requestUrl += (requestUrl.contains("?") ? "&" : "?") + "rn=" + requestNumber;
            ++requestNumber;
        }
        if (useRangeParam && isVideoPlaybackUrl && !requestUrl.contains("&range=")) {
            String rangeParam = buildRangeParameter(position, length);
            if (rangeParam != null) {
                requestUrl += (requestUrl.contains("?") ? "&" : "?") + rangeParam;
            }
        }

        HttpURLConnection conn = (HttpURLConnection) new URL(requestUrl).openConnection();
        conn.setConnectTimeout(connectTimeoutMillis);
        conn.setReadTimeout(readTimeoutMillis);
        conn.setInstanceFollowRedirects(false);

        Map<String, String> headers = new HashMap<>();
        if (defaultRequestProperties != null) {
            headers.putAll(defaultRequestProperties.getSnapshot());
        }
        headers.putAll(requestProperties.getSnapshot());
        if (specHeaders != null) {
            headers.putAll(specHeaders);
        }

        for (Map.Entry<String, String> entry : headers.entrySet()) {
            conn.setRequestProperty(entry.getKey(), entry.getValue());
        }

        if (!useRangeParam) {
            String rangeHeader = buildRangeRequestHeader(position, length);
            if (rangeHeader != null) {
                conn.setRequestProperty("Range", rangeHeader);
            }
        }

        if (isWebOrTvStreamingUrl(requestUrl)) {
            if (!headers.containsKey("Origin")) {
                conn.setRequestProperty("Origin", YOUTUBE_BASE_URL);
            }
            if (!headers.containsKey("Referer")) {
                conn.setRequestProperty("Referer", YOUTUBE_BASE_URL + "/");
            }
            conn.setRequestProperty("Sec-Fetch-Dest", "empty");
            conn.setRequestProperty("Sec-Fetch-Mode", "cors");
            conn.setRequestProperty("Sec-Fetch-Site", "cross-site");
        }

        conn.setRequestProperty("TE", "trailers");
        conn.setRequestProperty("User-Agent", resolveUserAgentForUrl(requestUrl));
        conn.setRequestProperty("Accept-Encoding", allowGzip ? "gzip" : "identity");

        if (useYoutubePostAndRn && isVideoPlaybackUrl) {
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(POST_BODY.length);
            conn.connect();
            try (OutputStream os = conn.getOutputStream()) {
                os.write(POST_BODY);
            }
        } else {
            conn.setRequestMethod(DataSpec.getStringForHttpMethod(httpMethod));
            if (httpBody != null) {
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(httpBody.length);
            }
            conn.connect();
            if (httpBody != null) {
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(httpBody);
                }
            }
        }
        return conn;
    }

    private URL resolveRedirect(URL originalUrl, @Nullable String location, DataSpec spec)
            throws HttpDataSourceException {
        if (location == null) {
            throw new HttpDataSourceException(
                    "Null redirect location", spec,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    HttpDataSourceException.TYPE_OPEN);
        }
        URL target;
        try {
            target = new URL(originalUrl, location);
        } catch (MalformedURLException e) {
            throw new HttpDataSourceException(
                    e, spec,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    HttpDataSourceException.TYPE_OPEN);
        }
        String protocol = target.getProtocol();
        if (!"https".equals(protocol) && !"http".equals(protocol)) {
            throw new HttpDataSourceException(
                    "Unsupported protocol redirect: " + protocol, spec,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    HttpDataSourceException.TYPE_OPEN);
        }
        if (!allowCrossProtocolRedirects && !protocol.equals(originalUrl.getProtocol())) {
            throw new HttpDataSourceException(
                    "Disallowed cross-protocol redirect", spec,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    HttpDataSourceException.TYPE_OPEN);
        }
        return target;
    }

    private void skipFully(long bytesToSkip, DataSpec spec) throws IOException {
        if (bytesToSkip <= 0) {
            return;
        }
        byte[] buffer = new byte[4096];
        long remaining = bytesToSkip;
        while (remaining > 0) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException();
            }
            int toRead = (int) Math.min(remaining, buffer.length);
            int read = Util.castNonNull(inputStream).read(buffer, 0, toRead);
            if (read == -1) {
                throw new DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE);
            }
            remaining -= read;
            bytesTransferred(read);
        }
    }

    private void closeConnectionQuietly() {
        if (connection != null) {
            try {
                connection.disconnect();
            } catch (Exception ignored) { }
            connection = null;
        }
    }

    @Nullable
    private static String buildRangeParameter(long position, long length) {
        if (position == 0 && length == C.LENGTH_UNSET) {
            return null;
        }
        StringBuilder sb = new StringBuilder("range=").append(position).append('-');
        if (length != C.LENGTH_UNSET) {
            sb.append(position + length - 1);
        }
        return sb.toString();
    }

    public static boolean isVideoPlaybackUrl(@NonNull URL url) {
        String path = url.getPath();
        return path != null && path.contains("/videoplayback");
    }

    @NonNull
    public static String resolveUserAgentForUrl(@Nullable String requestUrl) {
        String client = extractClientParam(requestUrl);
        if (client.isEmpty()) {
            return OkHttpDownloader.USER_AGENT;
        }
        if (client.contains("SAFARI")) {
            return SAFARI_USER_AGENT;
        }
        if (client.contains("VISION")) {
            return VISION_OS_USER_AGENT;
        }
        if (client.startsWith("ANDROID_VR")) {
            return InnerTubeFallbackExtractor.ANDROID_VR_USER_AGENT;
        }
        if (client.startsWith("ANDROID")) {
            return InnerTubeFallbackExtractor.ANDROID_YOUTUBE_USER_AGENT;
        }
        if (client.startsWith("IOS")) {
            return InnerTubeFallbackExtractor.IOS_YOUTUBE_USER_AGENT;
        }
        if (client.startsWith("TV")) {
            return InnerTubeFallbackExtractor.TV_YOUTUBE_USER_AGENT;
        }
        if (client.startsWith("MWEB")) {
            return InnerTubeFallbackExtractor.MWEB_USER_AGENT;
        }
        return OkHttpDownloader.USER_AGENT;
    }

    public static boolean isWebOrTvStreamingUrl(@Nullable String requestUrl) {
        String client = extractClientParam(requestUrl);
        return client.startsWith("WEB")
                || client.startsWith("MWEB")
                || client.startsWith("TVHTML5");
    }

    @NonNull
    private static String extractClientParam(@Nullable String requestUrl) {
        if (requestUrl == null || requestUrl.isEmpty()) {
            return "";
        }
        try {
            URL url = new URL(requestUrl);
            String query = url.getQuery();
            if (query != null) {
                for (String pair : query.split("&")) {
                    int sep = pair.indexOf('=');
                    if (sep > 0 && "c".equalsIgnoreCase(pair.substring(0, sep))) {
                        return pair.substring(sep + 1).toUpperCase(Locale.ROOT);
                    }
                }
            }
            String path = url.getPath();
            if (path != null) {
                String[] segments = path.split("/");
                for (int i = 0; i + 1 < segments.length; i++) {
                    if ("c".equalsIgnoreCase(segments[i])) {
                        return segments[i + 1].toUpperCase(Locale.ROOT);
                    }
                }
            }
        } catch (MalformedURLException ignored) { }
        return "";
    }
}
