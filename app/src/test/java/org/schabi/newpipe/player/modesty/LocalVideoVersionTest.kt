package org.schabi.newpipe.player.modesty

import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalVideoVersionTest {
    private val original = LocalVideoVersion.Identity(1, 2, 3, 4, 5, 0, -1, null, null)
    private val version = LocalVideoVersion()
    private val timeline = FaceTimeline(FaceTimeline.EVERYONE, FaceTimeline.FACE, false, "local", version)

    @Test
    fun identicalVersionAllowsSelectiveAnalysis() {
        version.playerOpened(original)
        assertTrue(version.verify(original.copy()))
        timeline.add(0, floatArrayOf(.2f, .2f, .4f, .4f))
        assertTrue(timeline.analyzed(0))
        assertTrue(timeline.boxesAt(0).size == 4)
    }

    @Test
    fun sizeMtimeOrInodeChangeRevokesSamplesForTheRestOfPlayback() {
        for (replacement in listOf(original.copy(size = 9), original.copy(modified = 9), original.copy(inode = 9))) {
            for (changedAtPlayer in listOf(false, true)) {
                val binding = LocalVideoVersion()
                val samples = FaceTimeline(FaceTimeline.EVERYONE, FaceTimeline.FACE, false, "local", binding)
                binding.playerOpened(original)
                assertTrue(binding.verify(original))
                samples.add(0, FaceTimeline.NONE)
                assertSame(FaceTimeline.NONE, samples.boxesAt(0))
                if (changedAtPlayer) binding.playerOpened(replacement) else assertFalse(binding.verify(replacement))
                assertFalse(binding.verify(original))
                assertFalse(samples.analyzed(0))
                assertSame(FaceTimeline.ALL, samples.boxesAt(0))
            }
        }
    }

    @Test
    fun missingIdentityStaysFullyCovered() {
        assertSame(FaceTimeline.ALL, timeline.boxesAt(0))
        version.playerOpened(null)
        assertFalse(version.verify(original))
        timeline.add(0, FaceTimeline.NONE)
        assertFalse(timeline.analyzed(0))
        assertSame(FaceTimeline.ALL, timeline.boxesAt(0))
    }
}
