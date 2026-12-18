package org.schabi.newpipe.player.ui

import android.app.Activity
import android.view.View
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.schabi.newpipe.R

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SecondaryControlsScrollViewTest {
    @Test
    fun rtlStartFollowsReorderAndRangeChangesUntilScrolled() {
        with(Row(View.LAYOUT_DIRECTION_RTL)) {
            // First layout fits; playback then inserts the two filter actions and sorts the row.
            layout()
            val music = addAction(R.id.removeMusicButton)
            addAction(R.id.coverPeopleButton)
            PortraitPlayerActions.apply(scroll)
            layout()
            assertEquals(music.right, scroll.scrollX + scroll.width)
            layout(250)
            assertEquals(music.right, scroll.scrollX + scroll.width)

            scroll.scrollTo(25, 0)
            layout()
            assertEquals(25, scroll.scrollX)

            parent.visibility = View.INVISIBLE
            parent.visibility = View.VISIBLE
            layout()
            assertEquals(music.right, scroll.scrollX + scroll.width)
        }
    }

    @Test
    fun reopeningMoreResetsLtrScroll() {
        with(Row(View.LAYOUT_DIRECTION_LTR)) {
            addAction(R.id.removeMusicButton)
            addAction(R.id.coverPeopleButton)
            layout()
            scroll.scrollTo(50, 0)
            layout(250)
            assertEquals(50, scroll.scrollX)

            scroll.visibility = View.INVISIBLE
            scroll.visibility = View.VISIBLE
            layout()
            assertEquals(0, scroll.scrollX)
        }
    }

    private class Row(direction: Int) {
        private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val parent = FrameLayout(activity)
        val scroll = SecondaryControlsScrollView(activity).apply { layoutDirection = direction }
        private val actions = LinearLayout(activity)

        init {
            activity.setContentView(parent)
            parent.addView(scroll)
            scroll.addView(actions)
            addAction(R.id.videoAdjustmentsButton)
            addAction(R.id.volumeBoostButton)
        }

        fun addAction(actionId: Int): View = View(activity).apply {
            id = actionId
            actions.addView(this, LinearLayout.LayoutParams(100, 48))
        }

        fun layout(width: Int = 200) {
            parent.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(48, MeasureSpec.EXACTLY))
            parent.layout(0, 0, width, 48)
        }
    }
}
