package com.example.audio;

/** Thrown when on-device Spleeter music separation fails rather than leaking music. */
public final class MusiclessSeparationException extends RuntimeException {
    public MusiclessSeparationException(Throwable cause) {
        super(cause);
    }
}
