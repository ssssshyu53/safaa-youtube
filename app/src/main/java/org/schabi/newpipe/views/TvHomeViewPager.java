package org.schabi.newpipe.views;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.navigationrail.NavigationRailView;

import org.schabi.newpipe.R;
import org.schabi.newpipe.util.DeviceUtils;

/** Keep remote focus within the current home tab, then return it to the navigation rail. */
public final class TvHomeViewPager extends RtlViewPager {
    public TvHomeViewPager(@NonNull final Context context) {
        super(context);
    }

    public TvHomeViewPager(@NonNull final Context context, @Nullable final AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    public void setCurrentItem(final int item) {
        if (HomeTabTransition.shouldJump(
                getCurrentItem(), item, getOffscreenPageLimit())) {
            super.setCurrentItem(item, false);
        } else {
            super.setCurrentItem(item);
        }
    }

    @Override
    public void setCurrentItem(final int item, final boolean smoothScroll) {
        super.setCurrentItem(item, smoothScroll
                && !HomeTabTransition.shouldJump(
                        getCurrentItem(), item, getOffscreenPageLimit()));
    }

    @Override
    public boolean arrowScroll(final int direction) {
        final View navigation = getRootView().findViewById(R.id.main_navigation_rail);
        if (!DeviceUtils.isTv(getContext())
                || !(navigation instanceof NavigationRailView)
                || !navigation.isShown()
                || (direction != FOCUS_LEFT && direction != FOCUS_RIGHT)) {
            return super.arrowScroll(direction);
        }

        if (isPagingRtl() ? super.arrowScroll(direction) : moveFocusWithinPage(direction)) {
            return true;
        }

        if (direction == (isPagingRtl() ? FOCUS_RIGHT : FOCUS_LEFT)) {
            final NavigationRailView rail = (NavigationRailView) navigation;
            final View selected = rail.findViewById(rail.getSelectedItemId());
            return selected != null && selected.requestFocus();
        }
        return false;
    }

}
