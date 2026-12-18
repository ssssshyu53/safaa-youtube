package org.schabi.newpipe.player.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.HorizontalScrollView

/** Keep the action row at its logical start until it is scrolled in this showing. */
class SecondaryControlsScrollView(context: Context, attrs: AttributeSet? = null) : HorizontalScrollView(context, attrs) {
    private var scrolled = false
    private var layingOut = false

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            scrolled = false
        } else if (isShown && !scrolled) {
            requestLayout()
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        layingOut = true
        try {
            super.onLayout(changed, left, top, right, bottom)
            if (!scrolled) {
                // The RTL start depends on the new scroll range, not the previous layout's.
                val viewport = width - paddingLeft - paddingRight
                val range = ((getChildAt(0)?.width ?: 0) - viewport).coerceAtLeast(0)
                scrollTo(if (layoutDirection == LAYOUT_DIRECTION_RTL) range else 0, 0)
            }
        } finally {
            layingOut = false
        }
    }

    override fun onScrollChanged(x: Int, y: Int, oldX: Int, oldY: Int) {
        super.onScrollChanged(x, y, oldX, oldY)
        if (x != oldX && !layingOut && isShown) {
            scrolled = true
        }
    }
}
