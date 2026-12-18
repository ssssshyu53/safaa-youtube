package org.schabi.newpipe.player.modesty;

import android.app.Application;
import android.content.Context;
import android.net.Uri;
import android.os.Looper;

import androidx.media3.common.MediaItem;
import androidx.media3.exoplayer.ExoPlayer;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.schabi.newpipe.player.musicless.MusiclessModels;

import java.io.File;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class ModestyWiringTest {
    private final Context context = RuntimeEnvironment.getApplication();

    @Before public void setup() throws Exception {
        ModestyFilter.prefs(context).edit().clear().commit();
        File dir = Files.createTempDirectory("modesty-models-test").toFile();
        ModestyFilter.models = new MusiclessModels(dir, "", ModestyFilter.MODELS, ModestyFilter.HASHES);
    }

    @After public void cleanup() {
        ModestyFilter.stop();
        ModestyFilter.models = null;
        ModestyFilter.prefs(context).edit().clear().commit();
    }

    @Test public void defaultsOffAndSettingsKeepIntegerModesAndAllFourStyles() {
        assertEquals(0, ModestyFilter.who(context));
        assertFalse(ModestyFilter.nsfw(context));
        assertFalse(ModestyFilter.isOn(context));
        assertEquals(FaceTimeline.FACE, ModestyFilter.style(context));
        for (int i = 0; i <= 3; i++) {
            ModestyFilter.setStyle(context, i);
            assertEquals(i, ModestyFilter.style(context));
        }
        ModestyFilter.setWho(context, 1);
        assertEquals(Integer.valueOf(1), ModestyFilter.prefs(context).getAll().get("cover_who"));
        assertTrue(ModestyFilter.isOn(context));
        ModestyFilter.setWho(context, 0);
        ModestyFilter.setNsfw(context, true);
        assertTrue(ModestyFilter.isOn(context));
        ModestyFilter.setNsfw(context, false);
        assertFalse(ModestyFilter.isOn(context));
        ModestyFilter.setWho(context, FaceTimeline.WOMEN);
        assertEquals(FaceTimeline.WOMEN, ModestyFilter.who(context));
        ModestyFilter.setWho(context, FaceTimeline.MEN);
        assertEquals(FaceTimeline.MEN, ModestyFilter.who(context));
        // Unknown modes must not silently turn filtering off.
        ModestyFilter.prefs(context).edit().putInt("cover_who", 99).putInt("cover_style", 99).commit();
        assertEquals(FaceTimeline.EVERYONE, ModestyFilter.who(context));
        assertEquals(FaceTimeline.FRAME, ModestyFilter.style(context));
    }

    @Test @Config(sdk = 23) public void unsupportedAndroidNeverStartsNativeAnalysisOrUncoversVideo() {
        ModestyFilter.setWho(context, 1);
        ModestyFilter.onSourceOpened(context, Uri.parse("file:///phone.mp4"), "local");
        assertTrue(ModestyFilter.isOn(context));
        assertEquals(MusiclessModels.Status.NOT_DOWNLOADED, ModestyFilter.models(context).status);
        assertSame(FaceTimeline.ALL, ModestyFilter.timeline().boxesAt(0));
    }

    @Test public void modelsUseTheSharedDownloaderAndVersionedNoBackupPaths() throws Exception {
        ModestyFilter.models = null;
        MusiclessModels models = ModestyFilter.models(context);
        assertEquals(4, ModestyFilter.MODELS.length);
        assertEquals(4, ModestyFilter.HASHES.length);
        assertTrue(ModestyFilter.MODEL_BASE_URL.endsWith("/musicless-models-v1"));
        for (int i = 0; i < 4; i++) {
            assertTrue(ModestyFilter.HASHES[i].matches("[0-9a-f]{64}"));
            assertEquals(new File(new File(context.getNoBackupFilesDir(), "modesty"),
                    ModestyFilter.HASHES[i] + "-" + ModestyFilter.MODELS[i]).getAbsolutePath(), models.path(i));
        }
        assertEquals("genderage.onnx", ModestyFilter.MODELS[1]);
        try {
            ModestyFilter.model(context, "yunet.onnx");
            fail("Not ready models must not be used");
        } catch (java.io.IOException expected) { }
        for (String file : new String[] {"YuNet", "genderage", "yolo11n-seg", "nsfw"}) {
            try (java.io.InputStream in = context.getAssets().open("modesty/LICENSE-" + file)) {
                assertTrue(in.read() >= 0);
            }
        }
    }

    @Test public void onlyPhoneFilesAreAnalysisSourcesAndStreamsStayCovered() {
        assertTrue(ModestyFilter.isLocal(Uri.parse("file:///storage/emulated/0/Download/video.mp4")));
        assertTrue(ModestyFilter.isLocal(Uri.parse("content://media/external/video/media/1")));
        for (String uri : new String[] {"https://example.org/a.mp4", "http://example.org/a", "rtsp://example.org/a", ""}) {
            assertFalse(ModestyFilter.isLocal(Uri.parse(uri)));
        }
        ModestyFilter.setWho(context, 1);
        ModestyFilter.onSourceOpened(context, Uri.parse("https://example.org/video.mp4"), null);
        for (long us : new long[] {0, 100_000, 30_000_000, 60_000_000}) {
            assertSame(FaceTimeline.ALL, ModestyFilter.timeline().boxesAt(us));
        }
    }

    @Test public void playerPicturesStayHiddenWithNsfwOnly() {
        var picture = android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888);
        assertSame(picture, ModestyFilter.playerPicture(context, picture));
        ModestyFilter.setNsfw(context, true);
        assertNull(ModestyFilter.playerPicture(context, picture));
        picture.recycle();
    }

    @Test public void failedEglOutputHidesRetainedBuffersRatherThanShowingRawVideo() {
        ModestyFilter.setWho(context, 1);
        ExoPlayer engine = mock(ExoPlayer.class);
        android.view.SurfaceView view = mock(android.view.SurfaceView.class);
        android.view.Surface surface = mock(android.view.Surface.class);
        android.view.SurfaceHolder holder = mock(android.view.SurfaceHolder.class);
        when(holder.getSurface()).thenReturn(surface);
        when(surface.isValid()).thenReturn(true);
        when(view.getOverlay()).thenReturn(mock(android.view.ViewOverlay.class));
        try (org.mockito.MockedStatic<ModestyFilter> filter = mockStatic(ModestyFilter.class, CALLS_REAL_METHODS)) {
            filter.when(() -> ModestyFilter.connectSurface(eq(engine), eq(surface), any(), any())).thenThrow(new IllegalStateException("EGL failed"));
            ModestySurface.create(context, engine, view).surfaceCreated(holder);
        }
        verify(view).setVisibility(android.view.View.INVISIBLE);
        verify(engine).clearVideoSurface();
        verify(engine, never()).setVideoSurface(any());
    }

    @Test public void coverAndVoiceModelErrorsKeepTheirOwnLabels() throws Exception {
        File dir = Files.createTempDirectory("model-labels").toFile();
        MusiclessModels cover = new MusiclessModels(dir, "", ModestyFilter.MODELS, ModestyFilter.HASHES, "Cover models");
        cover.start();
        assertEquals("Cover models download is not configured in this build", cover.error);
        assertEquals(cover.error, cover.summary(context));
        ModestyFilter.models(context).start();
        assertEquals("Voice model download is not configured in this build", ModestyFilter.models(context).error);
    }

    @Test public void settingsRestartActivePlayerAndDetachRemovesListener() {
        ExoPlayer engine = mock(ExoPlayer.class);
        when(engine.getCurrentMediaItem()).thenReturn(MediaItem.fromUri("https://example.org/stream"));
        AtomicInteger restarts = new AtomicInteger();
        ModestyPlayerHooks hooks = new ModestyPlayerHooks(context, () -> engine, () -> {
            restarts.incrementAndGet();
            return kotlin.Unit.INSTANCE;
        }, hold -> kotlin.Unit.INSTANCE);
        hooks.attach();
        ModestyFilter.setWho(context, 1);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, restarts.get());
        hooks.detach();
        ModestyFilter.setStyle(context, FaceTimeline.BODY);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, restarts.get());
    }
}
