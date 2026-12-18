package org.schabi.newpipe.player.musicless;

import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.HandlerThread;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.Effects;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.Transformer;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.File;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Exercises the real Transformer driver with deliberately asynchronous window completion. */
@RunWith(AndroidJUnit4.class)
public class MusiclessTransformerTest {
    @Test public void drainsAsyncWindowsAndTransmuxesVideoOnBackgroundLooper() throws Exception {
        android.content.Context context = ApplicationProvider.getApplicationContext();
        File input = new File(context.getCacheDir(), "musicless-spike.mp4");
        File output = new File(context.getCacheDir(), "musicless-spike-output.mp4");
        try (java.io.InputStream source = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                .getContext().getAssets().open("musicless-spike.mp4");
                java.io.OutputStream destination = new java.io.FileOutputStream(input)) {
            byte[] bytes = new byte[8192];
            for (int count; (count = source.read(bytes)) != -1;) destination.write(bytes, 0, count);
        }
        output.delete();
        MusiclessAudioProcessor processor = new MusiclessAudioProcessor(
                new MusiclessAudioProcessor.Worker() {
                    @Override float[] infer(float[] block) throws Exception {
                        Thread.sleep(40);
                        return block.clone();
                    }
                }, Executors.newSingleThreadExecutor());
        HandlerThread thread = new HandlerThread("musicless-spike");
        thread.start();
        Handler handler = new Handler(thread.getLooper());
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<ExportResult> result = new AtomicReference<>();
        Transformer[] transformer = {null};
        handler.post(() -> {
            try {
                EditedMediaItem edit = new EditedMediaItem.Builder(MediaItem.fromUri(input.toURI().toString()))
                        .setEffects(new Effects(Collections.singletonList(processor), Collections.emptyList())).build();
                transformer[0] = new Transformer.Builder(context).setLooper(thread.getLooper())
                        .setAudioMimeType(MimeTypes.AUDIO_AAC)
                        .addListener(new Transformer.Listener() {
                            @Override public void onCompleted(Composition composition, ExportResult exported) {
                                result.set(exported); done.countDown();
                            }
                            @Override public void onError(Composition composition, ExportResult exported, ExportException error) {
                                failure.set(error); done.countDown();
                            }
                        }).build();
                transformer[0].start(edit, output.getPath());
            } catch (Throwable error) { failure.set(error); done.countDown(); }
        });
        try {
            assertTrue("Transformer hung draining async windows", done.await(90, TimeUnit.SECONDS));
            if (failure.get() != null) throw new AssertionError("Transformer failed", failure.get());
            assertEquals("Video must be copied, not encoded", ExportResult.CONVERSION_PROCESS_TRANSMUXED,
                    result.get().videoConversionProcess);
            MediaMetadataRetriever metadata = new MediaMetadataRetriever();
            try {
                metadata.setDataSource(output.getPath());
                long duration = Long.parseLong(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
                assertTrue("Expected 3 seconds, got " + duration, duration >= 2900 && duration <= 3200);
                assertEquals("yes", metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO));
                assertEquals("yes", metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO));
            } finally { metadata.release(); }
        } finally {
            CountDownLatch released = new CountDownLatch(1);
            handler.post(() -> {
                if (transformer[0] != null) transformer[0].cancel();
                processor.reset();
                thread.quitSafely(); released.countDown();
            });
            released.await(10, TimeUnit.SECONDS);
            input.delete(); output.delete();
        }
    }
}
