package org.schabi.newpipe.views;

import android.content.Context;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.FocusFinder;
import android.view.KeyEvent;
import android.view.SoundEffectConstants;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.viewpager.widget.ViewPager;

/** A legacy pager with a mirrored viewport in RTL, for use with a separate tab bar. */
public class RtlViewPager extends ViewPager {
    public RtlViewPager(@NonNull final Context context) {
        super(context);
    }

    public RtlViewPager(@NonNull final Context context, @Nullable final AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    public void onRtlPropertiesChanged(final int layoutDirection) {
        super.onRtlPropertiesChanged(layoutDirection);
        // Mirror layout and touch together, but keep page contents and adapter positions intact.
        final float scale = layoutDirection == LAYOUT_DIRECTION_RTL ? -1f : 1f;
        setScaleX(scale);
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).setScaleX(scale);
        }
    }

    @Override
    public void onViewAdded(final View child) {
        super.onViewAdded(child);
        child.setScaleX(isPagingRtl() ? -1f : 1f);
    }

    @Override
    protected boolean canScroll(final View view, final boolean checkView, final int dx,
                                final int x, final int y) {
        // ViewPager's nested scroll hit testing doesn't account for the page's transform.
        if (isPagingRtl() && view.getParent() == this) {
            return super.canScroll(view, checkView, -dx, view.getWidth() - 1 - x, y);
        }
        return super.canScroll(view, checkView, dx, x, y);
    }

    @Override
    public boolean executeKeyEvent(@NonNull final KeyEvent event) {
        if (isPagingRtl() && event.getAction() == KeyEvent.ACTION_DOWN
                && event.hasModifiers(KeyEvent.META_ALT_ON)) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT) {
                return pageInVisualDirection(FOCUS_LEFT);
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT) {
                return pageInVisualDirection(FOCUS_RIGHT);
            }
        }
        return super.executeKeyEvent(event);
    }

    @Override
    public boolean arrowScroll(final int direction) {
        if (!isPagingRtl() || (direction != FOCUS_LEFT && direction != FOCUS_RIGHT)) {
            return super.arrowScroll(direction);
        }
        if (moveFocusWithinPage(direction) || pageInVisualDirection(direction)) {
            playSoundEffect(SoundEffectConstants.getContantForFocusDirection(direction));
            return true;
        }
        return false;
    }

    protected final boolean isPagingRtl() {
        return getLayoutDirection() == LAYOUT_DIRECTION_RTL;
    }

    protected final boolean moveFocusWithinPage(final int direction) {
        final View focused = findFocus();
        final View next = FocusFinder.getInstance().findNextFocus(this,
                focused == this ? null : focused, direction);
        return next != null && next != this && next != focused
                && (focused == null || focused == this || isInDirection(focused, next, direction))
                && next.requestFocus();
    }

    private boolean pageInVisualDirection(final int direction) {
        final int next = getCurrentItem() + (direction == FOCUS_LEFT ? 1 : -1);
        if (getAdapter() == null || next < 0 || next >= getAdapter().getCount()) {
            return false;
        }
        setCurrentItem(next, true);
        return true;
    }

    private boolean isInDirection(final View current, final View next, final int direction) {
        final Rect currentRect = new Rect();
        final Rect nextRect = new Rect();
        current.getDrawingRect(currentRect);
        next.getDrawingRect(nextRect);
        offsetDescendantRectToMyCoords(current, currentRect);
        offsetDescendantRectToMyCoords(next, nextRect);
        return direction == FOCUS_LEFT
                ? nextRect.left < currentRect.left : nextRect.left > currentRect.left;
    }
}
