package com.wallbannon2.game;

import android.content.Context;
import android.content.SharedPreferences;

public final class SaveManager {
    private static final String FILE_NAME = "wallbannon2_progress";
    private final SharedPreferences preferences;

    public SaveManager(Context context) {
        preferences = context.getSharedPreferences(FILE_NAME, 0);
    }

    public int getLevel(int levelCount) {
        int saved = preferences.getInt("level", 0);
        return Math.max(0, Math.min(Math.max(0, levelCount - 1), saved));
    }

    public int getNotes() {
        return Math.max(0, preferences.getInt("notes", 0));
    }

    public int getBestiaryMask() {
        return preferences.getInt("bestiary", 0) & 0x7ff;
    }

    public int getPhotos() {
        return Math.max(0, preferences.getInt("photos", 0));
    }

    public void save(int level, int notes, int bestiaryMask, int photos) {
        preferences.edit()
                .putInt("level", Math.max(0, level))
                .putInt("notes", Math.max(0, notes))
                .putInt("bestiary", bestiaryMask & 0x7ff)
                .putInt("photos", Math.max(0, photos))
                .apply();
    }

    public void clear() {
        preferences.edit().clear().apply();
    }
}
