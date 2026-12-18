package org.schabi.newpipe.player.musicless;

import android.content.Context;
import android.graphics.Color;
import android.view.View;
import android.widget.Toast;
import org.schabi.newpipe.R;
import org.schabi.newpipe.databinding.PlayerBinding;
import org.schabi.newpipe.player.Player;

/** Loading overlay for model downloads and window preparation. */
public final class MusiclessVideoUiHooks {
    private final Player player;
    private final PlayerBinding binding;
    private final Context context;
    private boolean holding;
    private final MusiclessHold.Listener holdListener = new MusiclessHold.Listener() {
        @Override public void changed(boolean value) {
            holding = value;
            update();
        }

        @Override public void slow() {
            if (player.getPlayWhenReady()) {
                Toast.makeText(context, R.string.musicless_slow_playback, Toast.LENGTH_LONG).show();
            }
        }
    };
    private final MusiclessModels.Listener modelListener = this::update;

    public MusiclessVideoUiHooks(Player player, PlayerBinding binding) {
        this.player = player;
        this.binding = binding;
        this.context = player.getContext();
    }

    public void attach() {
        MusiclessHold.addListener(holdListener);
        MusiclessModels.get(context).addListener(modelListener);
    }

    public void detach() {
        MusiclessHold.removeListener(holdListener);
        MusiclessModels.get(context).removeListener(modelListener);
    }

    public void update() {
        if ((holding || player.getMusiclessWaiting() || player.getCoverWaiting())
                && player.getPlayWhenReady()) {
            binding.loadingPanel.setBackgroundColor(Color.TRANSPARENT);
            binding.loadingPanel.setContentDescription(context.getString(
                    player.getMusiclessWaiting() ? R.string.musicless_download_size
                            : player.getCoverWaiting() ? R.string.modesty_checking_picture
                            : R.string.musicless_preparing));
            binding.loadingPanel.setVisibility(View.VISIBLE);
        } else {
            binding.loadingPanel.setContentDescription(null);
            if (player.getCurrentState() == Player.STATE_PLAYING
                    || player.getCurrentState() == Player.STATE_PAUSED
                    || player.getCurrentState() == Player.STATE_COMPLETED) {
                binding.loadingPanel.setVisibility(View.GONE);
            }
        }
    }
}
