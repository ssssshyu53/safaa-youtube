package org.schabi.newpipe.player.modesty;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.net.Uri;
import android.view.Surface;

import androidx.annotation.Nullable;
import androidx.media3.exoplayer.ExoPlayer;

import org.schabi.newpipe.player.musicless.MusiclessModels;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.VideoStream;

/** Cover people: local files and indexed YouTube VOD; unknown frames stay fully covered. */
public final class ModestyFilter {
    static final String KEY_WHO = "cover_who", KEY_STYLE = "cover_style", KEY_NSFW = "cover_nsfw";
    public static final int OFF = 0;
    private static volatile FaceTimeline timeline = new FaceTimeline();
    @Nullable private static FaceAnalyzer analyzer;
    @Nullable private static CensorRenderer renderer; // main thread only
    static final String MODEL_BASE_URL =
            "https://github.com/yshalsager/newtube-musicless/releases/download/musicless-models-v1";
    static final String[] MODELS = {"yunet.onnx", "genderage.onnx", "yolo11n-seg.onnx", "nsfw_mnv2_140_int8.onnx"};
    static final String[] HASHES = {
            "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4",
            "4fde69b1c810857b88c64a335084f1c3fe8f01246c9a191b48c7bb756d6652fb",
            "8689867958005c6e8a0362524f1bcfb8029f0e5e5b16ef83d37e66eea4513b68",
            "6070dd6da875025b4c8df960a3a46dff583fb2bf8a499e214f98a8984674bba9"};
    @Nullable static MusiclessModels models; // tests substitute a store with no network URL

    private ModestyFilter() { }

    public static int who(Context context) {
        int value = prefs(context).getInt(KEY_WHO, OFF);
        // An unknown value covers everyone rather than nobody.
        return value >= OFF && value <= FaceTimeline.MEN ? value : FaceTimeline.EVERYONE;
    }

    public static int style(Context context) {
        int value = prefs(context).getInt(KEY_STYLE, FaceTimeline.FACE);
        return value >= FaceTimeline.FACE && value <= FaceTimeline.FRAME ? value : FaceTimeline.FRAME;
    }

    public static void setWho(Context context, int who) {
        if (who < OFF || who > FaceTimeline.MEN) throw new IllegalArgumentException("Unsupported cover mode");
        prefs(context).edit().putInt(KEY_WHO, who).apply();
        settingsChanged(context);
    }

    public static void setStyle(Context context, int style) {
        if (style < FaceTimeline.FACE || style > FaceTimeline.FRAME) throw new IllegalArgumentException("Invalid cover style");
        prefs(context).edit().putInt(KEY_STYLE, style).apply();
        settingsChanged(context);
    }

    public static boolean nsfw(Context context) {
        return prefs(context).getBoolean(KEY_NSFW, false);
    }

    public static void setNsfw(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_NSFW, on).apply();
        settingsChanged(context);
    }

    static void setPlaybackOptions(final Context context, final int who, final int style,
                                   final boolean nsfw) {
        prefs(context).edit().putInt(KEY_WHO, who).putInt(KEY_STYLE, style)
                .putBoolean(KEY_NSFW, nsfw).apply();
        settingsChanged(context);
    }

    public static boolean isOn(Context context) {
        return who(context) != OFF || nsfw(context);
    }

    @Nullable
    public static Bitmap playerPicture(Context context, @Nullable Bitmap picture) {
        return isOn(context) ? null : picture;
    }

    static FaceTimeline timeline() { return timeline; }

    @Nullable static FaceTimeline timelineFor(Object token) {
        FaceTimeline current = timeline;
        return current.matches(token) ? current : null;
    }

    @Nullable static synchronized FaceTimeline activeAnalysisFor(String sourceId) {
        return analyzer != null && analyzer.available()
                ? timelineFor(new ModestySource.Token(sourceId)) : null;
    }

    public static synchronized MusiclessModels models(Context context) {
        if (models == null) {
            models = new MusiclessModels(new File(context.getApplicationContext().getNoBackupFilesDir(), "modesty"),
                    MODEL_BASE_URL, MODELS, HASHES, "Cover models");
        }
        return models;
    }

    static String model(Context context, String name) throws IOException {
        MusiclessModels m = models(context);
        if (m.status != MusiclessModels.Status.READY) throw new IOException("Cover models aren't downloaded");
        int index = Arrays.asList(MODELS).indexOf(name);
        if (index < 0) throw new IOException("Unknown Cover model");
        return m.path(index);
    }

    static boolean isLocal(@Nullable Uri uri) {
        return uri != null && ("file".equals(uri.getScheme()) || "content".equals(uri.getScheme()));
    }

    public static void onSourceOpened(Context context, @Nullable Uri uri, @Nullable String sourceId) {
        onSourceOpened(context, uri, sourceId, null);
    }

    public static synchronized void onSourceOpened(Context context, @Nullable Uri uri, @Nullable String sourceId,
                                                    @Nullable List<VideoStream> formats) {
        stop();
        final boolean local = isLocal(uri);
        final LocalVideoVersion version = local && sourceId != null ? ModestySource.version(sourceId) : null;
        timeline = new FaceTimeline(who(context), style(context), nsfw(context), sourceId, version);
        if (!isOn(context) || android.os.Build.VERSION.SDK_INT < 24) return;
        models(context).start();
        if (sourceId == null) return;
        final FaceAnalyzer.Source source;
        if (local) {
            if (version == null) return;
            source = new FaceAnalyzer.LocalSource(context.getApplicationContext(), uri, version);
        } else {
            final VideoStream format = analysisFormat(formats);
            if (format == null) return;
            final androidx.media3.datasource.DataSource.Factory factory = DashRanges.factory();
            source = new DashSource((start, end) -> DashRanges.read(
                    factory, Uri.parse(format.getContent()),
                    format.getRequestHeaders(), start, end), format.getIndexEnd());
        }
        analyzer = new FaceAnalyzer(context.getApplicationContext(), source, timeline);
        analyzer.start();
    }

    /** Indexed MP4 AVC video-only copy nearest 360p; OTF and manifests have no usable index. */
    @Nullable
    static VideoStream analysisFormat(@Nullable List<VideoStream> formats) {
        VideoStream best = null;
        if (formats == null) return null;
        for (VideoStream f : formats) {
            if (!f.isVideoOnly() || !f.isUrl() || f.getFormat() != MediaFormat.MPEG_4
                    || f.getDeliveryMethod() != DeliveryMethod.PROGRESSIVE_HTTP || f.getIndexEnd() <= 0
                    || f.getHeight() <= 0 || f.getCodec() == null || !f.getCodec().startsWith("avc1")) continue;
            if (best == null || Math.abs(f.getHeight() - 360) < Math.abs(best.getHeight() - 360)) best = f;
        }
        return best;
    }

    public static void connectSurface(ExoPlayer player, Surface output, Runnable onFailure,
                                      Runnable onReady) {
        if (renderer != null && renderer.output() == output) return;
        player.clearVideoSurface();
        releaseRenderer(player);
        final CensorRenderer next = new CensorRenderer(output, onFailure);
        renderer = next;
        next.connect(input -> {
            if (renderer != next || !output.isValid()) return;
            player.setVideoFrameMetadataListener(next);
            player.setVideoSurface(input);
            onReady.run();
        });
    }

    public static void releaseRenderer(ExoPlayer player) {
        if (renderer != null) {
            player.clearVideoFrameMetadataListener(renderer);
            renderer.release();
            renderer = null;
        }
    }

    public static synchronized void stop() {
        if (analyzer != null) {
            analyzer.stop();
            analyzer = null;
        }
        timeline = new FaceTimeline();
    }

    private static void settingsChanged(Context context) {
        if (isOn(context) && android.os.Build.VERSION.SDK_INT >= 24) models(context).start();
    }

    public static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("wizestream_modesty", Context.MODE_PRIVATE);
    }
}
