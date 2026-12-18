package org.schabi.newpipe.player.musicless

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import androidx.preference.PreferenceManager
import java.util.Optional
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import org.schabi.newpipe.R
import org.schabi.newpipe.databinding.DialogPlaybackParameterBinding
import org.schabi.newpipe.databinding.PlayerBinding
import org.schabi.newpipe.player.modesty.ModestyFilter
import org.schabi.newpipe.player.ui.PlayerActionIcons
import org.schabi.newpipe.player.ui.PlayerActionImageButton
import org.schabi.newpipe.player.ui.PlayerActionVisibility
import org.schabi.newpipe.player.ui.PortraitPlayerActions

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, qualifiers = "port")
class MusiclessPlayerButtonsTest {
    private val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.DarkTheme)
    private val inflater = LayoutInflater.from(context)
    private val binding = PlayerBinding.inflate(inflater)
    private val row = binding.secondaryControls.getChildAt(0) as LinearLayout
    private val music get() = row.findViewById<PlayerActionImageButton>(R.id.removeMusicButton)
    private val cover get() = row.findViewById<PlayerActionImageButton>(R.id.coverPeopleButton)

    @Test
    fun defaultPositionsVisibilityAndPortraitOrder() {
        MusiclessPlayerButtons(binding) { Optional.empty() }.use {
            assertEquals(row.indexOfChild(binding.volumeBoostButton) + 1, row.indexOfChild(music))
            assertEquals(row.indexOfChild(binding.videoAdjustmentsButton) + 1, row.indexOfChild(cover))
            assertEquals(View.VISIBLE, music.visibility)
            assertEquals(View.VISIBLE, cover.visibility)
            assertTrue(music.isFocusable)
            assertTrue(cover.isFocusable)
            assertEquals(R.drawable.ic_music_off, PlayerActionIcons.drawableId("remove_music"))
            assertEquals(R.drawable.ic_person_off, PlayerActionIcons.drawableId("cover_people"))
            PortraitPlayerActions.save(context, listOf("cover_people", "remove_music"))
            PortraitPlayerActions.apply(binding.secondaryControls)
            assertEquals(cover, row.getChildAt(0))
            assertEquals(music, row.getChildAt(1))
        }
        PlayerActionVisibility.save(context, setOf("remove_music", "cover_people"))
        MusiclessPlayerButtons(binding) { Optional.empty() }.use {
            assertEquals(View.GONE, music.visibility)
            assertEquals(View.GONE, cover.visibility)
        }
    }

    @Test
    fun actionTogglesMusicAndTracksSharedPreferencesUntilClosed() {
        val models = MusiclessModels.get(context)
        val oldStatus = models.status
        models.status = MusiclessModels.Status.READY
        try {
            val buttons = MusiclessPlayerButtons(binding) { Optional.empty() }
            val detached = music
            buttons.use {
                assertFalse(music.isActivated)
                music.performClick()
                assertTrue(MusiclessPrefs.isOn(context))
                assertTrue(music.isActivated)
                assertEquals(1f, music.alpha)
                music.performClick()
                assertFalse(MusiclessPrefs.isOn(context))
                assertFalse(music.isActivated)
                ModestyFilter.prefs(context).edit().putBoolean("cover_nsfw", true).commit()
                assertTrue(cover.isActivated)
                ModestyFilter.prefs(context).edit().remove("cover_nsfw").commit()
                assertFalse(cover.isActivated)
            }
            assertNull(row.findViewById<View>(R.id.removeMusicButton))
            MusiclessPrefs.setOn(context, true)
            assertFalse(detached.isActivated)
        } finally {
            PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
            models.status = oldStatus
        }
    }

    @Test
    fun downloadingShowsProgressAndDimsTheAction() {
        val models = MusiclessModels.get(context)
        val oldStatus = models.status
        val oldProgress = models.progress
        models.status = MusiclessModels.Status.READY
        MusiclessPrefs.setOn(context, true)
        models.status = MusiclessModels.Status.DOWNLOADING
        models.progress = 42
        try {
            MusiclessPlayerButtons(binding) { Optional.empty() }.use {
                assertTrue(music.isActivated)
                assertEquals(0.7f, music.alpha)
                music.performClick()
                assertEquals(context.getString(R.string.musicless_downloading, 42), ShadowToast.getTextOfLatestToast())
                assertFalse(MusiclessPrefs.isOn(context))
            }
        } finally {
            MusiclessPrefs.setOn(context, false)
            models.status = oldStatus
            models.progress = oldProgress
        }
    }

    @Test
    @Config(sdk = [23])
    fun oldAndroidDisablesRemoveMusicAndExplainsWhy() {
        MusiclessPlayerButtons(binding) { Optional.empty() }.use {
            assertFalse(music.isEnabled)
            assertTrue(music.contentDescription.contains(context.getString(R.string.musicless_requires_android7)))
            assertTrue(cover.isEnabled)
        }
    }

    @Test
    fun speedDialogHasNoFilterControls() {
        val root = DialogPlaybackParameterBinding.inflate(inflater).root
        val oldId = context.resources.getIdentifier("removeMusicCheckbox", "id", context.packageName)
        assertNull(root.findViewById<View>(oldId))
        assertNull(root.findViewById<View>(R.id.removeMusicButton))
        assertNull(root.findViewById<View>(R.id.coverPeopleButton))
    }
}
