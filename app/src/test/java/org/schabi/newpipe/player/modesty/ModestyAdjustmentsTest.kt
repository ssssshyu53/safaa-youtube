package org.schabi.newpipe.player.modesty

import androidx.media3.common.Effect
import androidx.media3.exoplayer.ExoPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.anyList
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.schabi.newpipe.player.video.VideoAdjustmentController
import org.schabi.newpipe.player.video.VideoAdjustmentState

class ModestyAdjustmentsTest {
    @Test
    fun coverSuppressesEffectsAndEditsUntilNextUncoveredEngine() {
        val engine = mock(ExoPlayer::class.java)
        val effect = mock(Effect::class.java)
        var restarts = 0
        val controller = VideoAdjustmentController(VideoAdjustmentState(), {}, { restarts++ }, {}, { listOf(effect) })
        controller.attach(engine, coverOn = true)
        controller.update(VideoAdjustmentState(enabled = true, brightness = 30))
        controller.update(controller.state.copy(contrast = 20))
        assertEquals(0, restarts)
        assertFalse(controller.pipelineActive)
        assertFalse(controller.effectsPipelinePrepared)
        verify(engine, never()).setVideoEffects(anyList())
        assertEquals(30, controller.state.brightness)
        controller.detach()
        controller.attach(engine, coverOn = false)
        verify(engine).setVideoEffects(listOf(effect))
        assertTrue(controller.pipelineActive)
    }
}
