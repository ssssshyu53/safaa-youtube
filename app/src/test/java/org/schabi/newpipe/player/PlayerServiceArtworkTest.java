package org.schabi.newpipe.player;

import android.graphics.Bitmap;
import android.net.Uri;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = android.app.Application.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class PlayerServiceArtworkTest {
    @Test
    public void samplesLargeArtworkFromMetadataBytesAndUri() throws Exception {
        final var context = RuntimeEnvironment.getApplication();
        final var loader = PlayerService.sessionArtworkLoader(context);
        final var data = new ByteArrayOutputStream();
        final Bitmap source = Bitmap.createBitmap(4096, 2048, Bitmap.Config.ARGB_8888);
        source.compress(Bitmap.CompressFormat.PNG, 100, data);
        source.recycle();
        final File file = File.createTempFile("session-artwork", ".png", context.getCacheDir());
        try {
            final byte[] bytes = data.toByteArray();
            Files.write(file.toPath(), bytes);
            for (final Bitmap bitmap : new Bitmap[] {
                loader.decodeBitmap(bytes).get(5, TimeUnit.SECONDS),
                loader.loadBitmap(Uri.fromFile(file)).get(5, TimeUnit.SECONDS)
            }) {
                assertEquals(1024, bitmap.getWidth());
                assertEquals(512, bitmap.getHeight());
                bitmap.recycle();
            }
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }
}
