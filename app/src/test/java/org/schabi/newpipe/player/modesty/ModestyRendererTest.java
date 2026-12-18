package org.schabi.newpipe.player.modesty;

import android.app.Application;
import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.os.Handler;
import android.os.Looper;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class ModestyRendererTest {
    @Test public void clearPausedFramesStillPollForRevokedGenderVerdicts() {
        CensorRenderer renderer = mock(CensorRenderer.class, CALLS_REAL_METHODS);
        Handler handler = mock(Handler.class);
        Runnable redraw = mock(Runnable.class);
        ReflectionHelpers.setField(renderer, "gl", handler);
        ReflectionHelpers.setField(renderer, "redraw", redraw);
        ReflectionHelpers.setField(renderer, "haveFrame", true);
        ReflectionHelpers.setField(renderer, "texMatrix", new float[16]);
        ReflectionHelpers.setField(renderer, "boxes", new float[32]);
        ReflectionHelpers.setField(renderer, "quad", java.nio.FloatBuffer.allocate(8));
        // Supply an analyzed, empty frame so the old conditional polling stops here.
        FaceTimeline timeline = new FaceTimeline(FaceTimeline.WOMEN, FaceTimeline.FACE, false, "paused");
        timeline.restart(0);
        timeline.add(0, FaceTimeline.NONE);
        timeline.add(FaceTimeline.SPAN_US, FaceTimeline.NONE);
        ReflectionHelpers.setField(renderer, "lastMediaUs", 0L);
        ReflectionHelpers.setField(renderer, "lastSource", new ModestySource.Token("paused"));
        try (org.mockito.MockedStatic<ModestyFilter> filter = mockStatic(ModestyFilter.class);
             org.mockito.MockedStatic<EGL14> egl = mockStatic(EGL14.class, call -> call.getMethod().getReturnType() == boolean.class ? true : RETURNS_DEFAULTS.answer(call))) {
            filter.when(() -> ModestyFilter.timelineFor(any())).thenReturn(timeline);
            ReflectionHelpers.callInstanceMethod(renderer, "draw",
                    ReflectionHelpers.ClassParameter.from(boolean.class, false));
        }
        verify(handler).postDelayed(redraw, 250L);
    }

    @Test public void lostTextureReportsFailureWithoutKillingTheGlHandler() {
        CensorRenderer renderer = mock(CensorRenderer.class, CALLS_REAL_METHODS);
        Handler handler = mock(Handler.class);
        Runnable failure = mock(Runnable.class);
        SurfaceTexture texture = mock(SurfaceTexture.class);
        ReflectionHelpers.setField(renderer, "gl", handler);
        ReflectionHelpers.setField(renderer, "input", texture);
        ReflectionHelpers.setField(renderer, "onFailure", failure);
        doThrow(new IllegalStateException("lost context")).when(texture).updateTexImage();
        renderer.onFrameAvailable(texture);
        shadowOf(Looper.getMainLooper()).idle();
        verify(failure).run();
        renderer.onFrameAvailable(texture);
        verify(texture, times(1)).updateTexImage();
        assertTrue(ReflectionHelpers.getField(renderer, "failed"));
    }
}
