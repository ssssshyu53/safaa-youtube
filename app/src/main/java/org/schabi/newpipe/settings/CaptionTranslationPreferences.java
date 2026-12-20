package org.schabi.newpipe.settings;

import android.content.Context;
import androidx.annotation.Nullable;

public final class CaptionTranslationPreferences {
    @Nullable
    private static volatile String targetLanguage;

    private CaptionTranslationPreferences() {
    }

    @Nullable
    public static String getTargetLanguage() {
        return targetLanguage;
    }

    @Nullable
    public static String getTargetLanguage(@Nullable final Context context) {
        return targetLanguage;
    }

    public static void setTargetLanguage(@Nullable final String language) {
        targetLanguage = language;
    }
}
