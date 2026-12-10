package app.tessilla.testing;

import javafx.scene.paint.Color;

/** Contrast ratio between two colors, as defined by WCAG. */
public final class Contrast {

    /** Minimum for normal text. */
    public static final double READABLE = 4.5;

    private Contrast() {
    }

    public static double between(Color a, Color b) {
        double first = luminance(a);
        double second = luminance(b);
        return (Math.max(first, second) + 0.05) / (Math.min(first, second) + 0.05);
    }

    private static double luminance(Color color) {
        return 0.2126 * linear(color.getRed()) + 0.7152 * linear(color.getGreen()) + 0.0722 * linear(color.getBlue());
    }

    private static double linear(double channel) {
        return channel <= 0.04045 ? channel / 12.92 : Math.pow((channel + 0.055) / 1.055, 2.4);
    }
}
