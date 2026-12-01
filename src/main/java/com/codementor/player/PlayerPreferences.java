package com.codementor.player;

import com.intellij.ide.util.PropertiesComponent;

import java.util.Locale;

/** Floating-player preferences in application-level {@link PropertiesComponent}. EDT only. */
public final class PlayerPreferences {
    public enum PinMode {
        FOLLOW_IDE("跟随 IDEA 前台"), ALWAYS("始终置顶"), NEVER("从不置顶");

        public final String label;

        PinMode(String label) { this.label = label; }
    }

    public record Snapshot(PlayerGeometry.Rect bounds, PinMode pin, int notesWidth, boolean notesOpen,
                           boolean translucent, boolean cleanMode, boolean pauseWhileNotes) {
        public Snapshot withBounds(PlayerGeometry.Rect value) {
            return new Snapshot(value, pin, notesWidth, notesOpen, translucent, cleanMode, pauseWhileNotes);
        }
    }

    static final String PREFIX = "CodeMentor.player.";
    static final int DEFAULT_NOTES_WIDTH = 340;

    private PlayerPreferences() {}

    public static Snapshot load() {
        PropertiesComponent properties = PropertiesComponent.getInstance();
        PinMode pin;
        try {
            pin = PinMode.valueOf(properties.getValue(PREFIX + "pin", PinMode.FOLLOW_IDE.name()).toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            pin = PinMode.FOLLOW_IDE;
        }
        return new Snapshot(parseBounds(properties.getValue(PREFIX + "bounds")), pin,
                Math.max(220, Math.min(900, properties.getInt(PREFIX + "notesWidth", DEFAULT_NOTES_WIDTH))),
                properties.getBoolean(PREFIX + "notesOpen", false),
                properties.getBoolean(PREFIX + "translucent", false),
                properties.getBoolean(PREFIX + "cleanMode", true),
                properties.getBoolean(PREFIX + "pauseWhileNotes", false));
    }

    public static void save(Snapshot snapshot) {
        PropertiesComponent properties = PropertiesComponent.getInstance();
        if (snapshot.bounds() != null) properties.setValue(PREFIX + "bounds", formatBounds(snapshot.bounds()));
        properties.setValue(PREFIX + "pin", snapshot.pin().name(), PinMode.FOLLOW_IDE.name());
        properties.setValue(PREFIX + "notesWidth", snapshot.notesWidth(), DEFAULT_NOTES_WIDTH);
        properties.setValue(PREFIX + "notesOpen", snapshot.notesOpen(), false);
        properties.setValue(PREFIX + "translucent", snapshot.translucent(), false);
        properties.setValue(PREFIX + "cleanMode", snapshot.cleanMode(), true);
        properties.setValue(PREFIX + "pauseWhileNotes", snapshot.pauseWhileNotes(), false);
    }

    static PlayerGeometry.Rect parseBounds(String value) {
        if (value == null) return null;
        String[] parts = value.split(",");
        if (parts.length != 4) return null;
        try {
            int x = Integer.parseInt(parts[0].strip());
            int y = Integer.parseInt(parts[1].strip());
            int w = Integer.parseInt(parts[2].strip());
            int h = Integer.parseInt(parts[3].strip());
            if (w < 100 || h < 100 || w > 20_000 || h > 20_000 || Math.abs(x) > 100_000 || Math.abs(y) > 100_000) return null;
            return new PlayerGeometry.Rect(x, y, w, h);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    static String formatBounds(PlayerGeometry.Rect rect) {
        return rect.x() + "," + rect.y() + "," + rect.width() + "," + rect.height();
    }
}
