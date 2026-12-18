package org.schabi.newpipe.player.modesty;

import android.app.Application;
import android.net.Uri;

import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.io.EOFException;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class)
public class DashAnalysisTest {
    private static VideoStream format(int height, String codec, DeliveryMethod delivery, int index) {
        return new VideoStream.Builder().setId("test").setContent("https://example.org/video", true)
                .setIsVideoOnly(true).setResolution(height + "p").setHeight(height).setCodec(codec)
                .setMediaFormat(MediaFormat.MPEG_4).setDeliveryMethod(delivery).setIndexEnd(index).build();
    }

    @Test
    public void choosesIndexedAvcNearest360() {
        VideoStream low = format(144, "avc1.4d401e", DeliveryMethod.PROGRESSIVE_HTTP, 100);
        VideoStream target = format(360, "avc1.4d401e", DeliveryMethod.PROGRESSIVE_HTTP, 100);
        VideoStream high = format(720, "avc1.4d401e", DeliveryMethod.PROGRESSIVE_HTTP, 100);
        assertSame(target, ModestyFilter.analysisFormat(Arrays.asList(high, low, target)));
        assertSame(low, ModestyFilter.analysisFormat(Arrays.asList(high, low)));
    }

    @Test
    public void unsupportedCopiesStayCovered() {
        assertNull(ModestyFilter.analysisFormat(null));
        assertNull(ModestyFilter.analysisFormat(Collections.emptyList()));
        assertNull(ModestyFilter.analysisFormat(Arrays.asList(
                format(360, "vp09", DeliveryMethod.PROGRESSIVE_HTTP, 100),
                format(360, "avc1", DeliveryMethod.DASH, 100),
                format(360, "avc1", DeliveryMethod.PROGRESSIVE_HTTP, 0),
                format(360, "avc1", DeliveryMethod.HLS, 100))));
    }

    @Test
    public void assemblesPartialReadsAndCloses() throws Exception {
        DataSource source = mock(DataSource.class);
        when(source.read(any(), anyInt(), anyInt())).thenAnswer(call -> {
            byte[] buffer = call.getArgument(0);
            int at = call.getArgument(1);
            buffer[at] = (byte) (at + 7);
            return 1;
        });
        Uri uri = Uri.parse("https://example.org/video");
        assertArrayEquals(new byte[] {7, 8, 9}, DashRanges.read(() -> source, uri, null, 20, 22));
        verify(source).open(argThat((DataSpec spec) -> spec.position == 20 && spec.length == 3 && spec.uri.equals(uri)));
        verify(source).close();
    }

    @Test
    public void nativeYoutubeKeepsPostBodyAndQueryRangesWithHttp200() throws Exception {
        org.schabi.newpipe.extractor.services.youtube.invidious.InvidiousBackend.configure(false, "");
        java.net.HttpURLConnection connection = mock(java.net.HttpURLConnection.class);
        when(connection.getResponseCode()).thenReturn(200);
        when(connection.getHeaderField("Content-Length")).thenReturn("3");
        when(connection.getInputStream()).thenReturn(new java.io.ByteArrayInputStream(new byte[] {1, 2, 3}));
        java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
        when(connection.getOutputStream()).thenReturn(body);
        try (var connections = mockStatic(org.schabi.newpipe.network.AppProxySelector.class)) {
            connections.when(() -> org.schabi.newpipe.network.AppProxySelector.openConnection(any(java.net.URL.class))).thenAnswer(call -> {
                when(connection.getURL()).thenReturn(call.getArgument(0));
                return connection;
            });
            var factory = DashRanges.factory();
            assertArrayEquals(new byte[] {1, 2, 3}, DashRanges.read(factory,
                    Uri.parse("https://rr1.googlevideo.com/videoplayback?itag=134&c=ANDROID"), null, 100, 102));
            connections.verify(() -> org.schabi.newpipe.network.AppProxySelector.openConnection(
                    argThat((java.net.URL url) -> url.getQuery().contains("range=100-102"))));
            verify(connection).setRequestMethod("POST");
            assertArrayEquals(new byte[] {0x78, 0}, body.toByteArray());
            clearInvocations(connection);
            when(connection.getHeaderField("Content-Length")).thenReturn("300");
            assertThrows(IOException.class, () -> DashRanges.read(factory,
                    Uri.parse("https://rr1.googlevideo.com/videoplayback?itag=134&c=ANDROID"), null, 100, 102));
            verify(connection, never()).getInputStream();
        }
    }

    @Test
    public void invidiousAnalysisRequiresPartialResponseWithoutSkippingAPrefix() throws Exception {
        org.schabi.newpipe.extractor.services.youtube.invidious.InvidiousBackend.configure(true, "https://example.org");
        java.net.URL url = new java.net.URL("https://example.org/videoplayback?itag=134");
        try (var connections = mockStatic(org.schabi.newpipe.network.AppProxySelector.class)) {
            for (int status : new int[] {200, 403, 205, 206}) {
                java.net.HttpURLConnection connection = mock(java.net.HttpURLConnection.class);
                when(connection.getURL()).thenReturn(url);
                when(connection.getResponseCode()).thenReturn(status == 205 ? 206 : status);
                when(connection.getHeaderField("Content-Range")).thenReturn(status == 205
                        ? "bytes 0-2/300000000" : "bytes 200000000-200000002/300000000");
                when(connection.getContentType()).thenReturn("video/mp4");
                when(connection.getInputStream()).thenReturn(new java.io.ByteArrayInputStream(new byte[] {1, 2, 3}));
                connections.when(() -> org.schabi.newpipe.network.AppProxySelector.openConnection(url)).thenReturn(connection);
                var factory = DashRanges.factory();
                if (status != 206) {
                    assertThrows(IOException.class, () -> DashRanges.read(factory, Uri.parse(url.toString()), null, 200_000_000, 200_000_002));
                    verify(connection, never()).getInputStream();
                    verify(connection, never()).getErrorStream();
                } else {
                    assertArrayEquals(new byte[] {1, 2, 3}, DashRanges.read(factory, Uri.parse(url.toString()), null, 200_000_000, 200_000_002));
                }
                verify(connection).setRequestProperty("Range", "bytes=200000000-200000002");
                verify(connection).setRequestMethod("GET");
                verify(connection).disconnect();
            }
        } finally {
            org.schabi.newpipe.extractor.services.youtube.invidious.InvidiousBackend.configure(false, "");
        }
    }

    @Test
    public void shortReadFailsClosedAndCloses() throws Exception {
        DataSource source = mock(DataSource.class);
        when(source.read(any(), anyInt(), anyInt())).thenReturn(-1);
        assertThrows(EOFException.class, () -> DashRanges.read(() -> source,
                Uri.parse("http://localhost/video"), null, 0, 10));
        verify(source).close();
        assertThrows(IOException.class, () -> DashRanges.read(() -> source,
                Uri.EMPTY, null, 0, DashRanges.MAX_BYTES));
        assertThrows(IOException.class, () -> DashRanges.read(() -> source, Uri.EMPTY, null, -1, 0));
    }
}
