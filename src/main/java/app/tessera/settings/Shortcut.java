package app.tessera.settings;

import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;

import java.util.Set;

/**
 * A key combination that Tessera may take from the programs in the terminal. Combinations that
 * shells and the terminal itself need are refused.
 */
public record Shortcut(KeyCode key, boolean ctrl, boolean alt, boolean shift) {

    /** Used by the terminal view (search, selection and scrolling) or by shells to move by words. */
    private static final Set<String> RESERVED = Set.of(
            "Ctrl+Shift+A", "Ctrl+Shift+F", "Ctrl+Shift+UP", "Ctrl+Shift+DOWN", "Ctrl+LEFT", "Ctrl+RIGHT");

    public Shortcut {
        boolean character = key.isLetterKey() || key.isDigitKey();
        if (!character && !key.isFunctionKey() && !key.isNavigationKey()) {
            throw new IllegalArgumentException("Usa una lettera, un numero, una freccia o un tasto funzione");
        }
        if (!ctrl && !alt) {
            throw new IllegalArgumentException("La combinazione deve contenere Ctrl o Alt");
        }
        if (character && (ctrl ? 1 : 0) + (alt ? 1 : 0) + (shift ? 1 : 0) < 2) {
            throw new IllegalArgumentException("Con lettere e numeri servono due tasti tra Ctrl, Alt e Maiusc: "
                    + "le altre combinazioni servono alla shell");
        }
        if (RESERVED.contains(text(key, ctrl, alt, shift))) {
            throw new IllegalArgumentException("Questa combinazione serve al terminale o alla shell");
        }
    }

    /** Reads the text written by {@link #toString}. */
    public static Shortcut parse(String text) {
        boolean ctrl = false;
        boolean alt = false;
        boolean shift = false;
        var parts = text.split("\\+", -1);
        for (int i = 0; i < parts.length - 1; i++) {
            switch (parts[i]) {
                case "Ctrl" -> ctrl = true;
                case "Alt" -> alt = true;
                case "Shift" -> shift = true;
                default -> throw new IllegalArgumentException("Scorciatoia non valida: " + text);
            }
        }
        KeyCode key;
        try {
            key = KeyCode.valueOf(parts[parts.length - 1]);
        } catch (IllegalArgumentException _) {
            throw new IllegalArgumentException("Scorciatoia non valida: " + text);
        }
        return new Shortcut(key, ctrl, alt, shift);
    }

    /** Reads a combination typed by the user. */
    public static Shortcut of(KeyEvent event) {
        if (event.isMetaDown()) {
            throw new IllegalArgumentException("Il tasto Super serve al desktop");
        }
        return new Shortcut(event.getCode(), event.isControlDown(), event.isAltDown(), event.isShiftDown());
    }

    public boolean matches(KeyEvent event) {
        return event.getCode() == key && event.isControlDown() == ctrl && event.isAltDown() == alt
                && event.isShiftDown() == shift && !event.isMetaDown();
    }

    /** Text for the user. */
    public String label() {
        return modifiers(ctrl, alt, shift) + key.getName();
    }

    /** Stable text for files. */
    @Override
    public String toString() {
        return text(key, ctrl, alt, shift);
    }

    private static String text(KeyCode key, boolean ctrl, boolean alt, boolean shift) {
        return modifiers(ctrl, alt, shift) + key.name();
    }

    private static String modifiers(boolean ctrl, boolean alt, boolean shift) {
        return (ctrl ? "Ctrl+" : "") + (alt ? "Alt+" : "") + (shift ? "Shift+" : "");
    }
}
