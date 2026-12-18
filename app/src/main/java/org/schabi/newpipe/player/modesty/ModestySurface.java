package org.schabi.newpipe.player.modesty;

import android.content.Context;
import android.util.Log;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;

import androidx.media3.exoplayer.ExoPlayer;

import org.schabi.newpipe.player.playback.SurfaceHolderCallback;

/** Retains the normal placeholder/recovery path, replacing only the decoder's live output. */
public final class ModestySurface extends SurfaceHolderCallback {
    private final ExoPlayer player;
    private final SurfaceView view;
    private boolean released;
    private android.view.Surface output;
    private final android.graphics.drawable.ColorDrawable curtain =
            new android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK);

    private ModestySurface(Context context, ExoPlayer player, SurfaceView view) {
        super(context, player);
        this.player = player;
        this.view = view;
    }

    public static SurfaceHolderCallback create(Context context, ExoPlayer player, SurfaceView view) {
        return ModestyFilter.isOn(context) ? new ModestySurface(context, player, view)
                : new SurfaceHolderCallback(context, player);
    }

    @Override
    protected void bindVideoSurface(SurfaceHolder holder) {
        final android.view.Surface surface = holder.getSurface();
        if (released || !surface.isValid()) return;
        curtain.setBounds(0, 0, view.getWidth(), view.getHeight());
        if (surface == output) return;
        output = surface;
        view.getOverlay().add(curtain);
        try {
            ModestyFilter.connectSurface(player, surface, this::hideFailedOutput,
                    () -> view.getOverlay().remove(curtain));
        } catch (RuntimeException failure) {
            // Never fall back to the unfiltered surface if EGL cannot be created.
            Log.e("Modesty", "Cover output failed; leaving video disconnected", failure);
            hideFailedOutput();
        }
    }

    private void hideFailedOutput() {
        view.setVisibility(View.INVISIBLE); // A disconnected SurfaceView can retain an old clear buffer.
        player.clearVideoSurface();
        ModestyFilter.releaseRenderer(player);
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        output = null;
        view.getOverlay().remove(curtain);
        try {
            player.clearVideoSurface();
        } finally {
            ModestyFilter.releaseRenderer(player);
        }
    }

    @Override
    public void release() {
        released = true;
        view.getOverlay().remove(curtain);
        try {
            super.release();
        } finally {
            ModestyFilter.releaseRenderer(player);
        }
    }
}
