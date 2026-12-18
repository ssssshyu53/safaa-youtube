package org.schabi.newpipe.player.musicless;

/** Permanent separation failure, never an AudioTrack or network recovery candidate. */
public final class MusiclessSeparationException extends RuntimeException {
    public MusiclessSeparationException(Throwable cause) {
        this(cause, true);
    }

    public MusiclessSeparationException(Throwable cause, boolean removeMusic) {
        super(removeMusic ? "Couldn't remove the music" : "Couldn't process the audio", cause);
    }
}
