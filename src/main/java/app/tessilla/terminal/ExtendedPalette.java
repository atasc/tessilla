package app.tessilla.terminal;

import javafx.scene.paint.Color;

import java.util.ArrayList;
import java.util.List;

/**
 * Makes the 256 colors of a terminal from its 16 basic ones. The 6×6×6 cube has the background, the
 * six main colors and the text at its corners. The colors between them are mixed in CIELAB, where
 * equal steps look equal.
 */
final class ExtendedPalette {

    private static final int BASIC = 16;
    private static final int SIDE = 6;
    private static final int GRAYS = 24;
    /** White point D65. */
    private static final double[] WHITE = {0.95047, 1, 1.08883};
    private static final double EPSILON = 216.0 / 24389;
    private static final double KAPPA = 24389.0 / 27;

    private record Lab(double l, double a, double b) {

        private Lab mix(Lab other, double amount) {
            return new Lab(l + (other.l - l) * amount, a + (other.a - a) * amount, b + (other.b - b) * amount);
        }

        private static Lab of(Color color) {
            double red = linear(color.getRed());
            double green = linear(color.getGreen());
            double blue = linear(color.getBlue());
            double x = compress((0.4124564 * red + 0.3575761 * green + 0.1804375 * blue) / WHITE[0]);
            double y = compress((0.2126729 * red + 0.7151522 * green + 0.0721750 * blue) / WHITE[1]);
            double z = compress((0.0193339 * red + 0.1191920 * green + 0.9503041 * blue) / WHITE[2]);
            return new Lab(116 * y - 16, 500 * (x - y), 200 * (y - z));
        }

        private Color toColor() {
            double fy = (l + 16) / 116;
            double x = expand(fy + a / 500) * WHITE[0];
            double y = expand(fy) * WHITE[1];
            double z = expand(fy - b / 200) * WHITE[2];
            return Color.color(
                    gamma(3.2404542 * x - 1.5371385 * y - 0.4985314 * z),
                    gamma(-0.9692660 * x + 1.8760108 * y + 0.0415560 * z),
                    gamma(0.0556434 * x - 0.2040259 * y + 1.0572252 * z));
        }

        private static double linear(double channel) {
            return channel <= 0.04045 ? channel / 12.92 : Math.pow((channel + 0.055) / 1.055, 2.4);
        }

        private static double gamma(double channel) {
            double encoded = channel <= 0.0031308 ? channel * 12.92 : 1.055 * Math.pow(channel, 1 / 2.4) - 0.055;
            return Math.clamp(encoded, 0, 1);
        }

        private static double compress(double value) {
            return value > EPSILON ? Math.cbrt(value) : (KAPPA * value + 16) / 116;
        }

        private static double expand(double value) {
            double cube = value * value * value;
            return cube > EPSILON ? cube : (116 * value - 16) / KAPPA;
        }
    }

    private ExtendedPalette() {
    }

    static List<Color> of(List<Color> basic, Color background, Color foreground, boolean harmonious) {
        var dark = Lab.of(background);
        var light = Lab.of(foreground);
        if (dark.l() > light.l() && !harmonious) {
            var swapped = dark;
            dark = light;
            light = swapped;
        }
        // In the index, the highest bit is red, then green and blue.
        var corners = new Lab[8];
        corners[0] = dark;
        corners[7] = light;
        for (int i = 1; i < 7; i++) {
            // The basic colors have red in the lowest bit, the cube has blue there.
            int red = i >> 2 & 1;
            int green = i >> 1 & 1;
            int blue = i & 1;
            corners[i] = Lab.of(basic.get(red | green << 1 | blue << 2));
        }
        var palette = new ArrayList<>(basic.subList(0, BASIC));
        for (int red = 0; red < SIDE; red++) {
            for (int green = 0; green < SIDE; green++) {
                for (int blue = 0; blue < SIDE; blue++) {
                    palette.add(inside(corners, step(red), step(green), step(blue)).toColor());
                }
            }
        }
        for (int i = 1; i <= GRAYS; i++) {
            palette.add(dark.mix(light, i / (GRAYS + 1.0)).toColor());
        }
        return List.copyOf(palette);
    }

    private static double step(int index) {
        return index / (SIDE - 1.0);
    }

    private static Lab inside(Lab[] corners, double red, double green, double blue) {
        var edges = new Lab[4];
        for (int i = 0; i < edges.length; i++) {
            edges[i] = corners[i * 2].mix(corners[i * 2 + 1], blue);
        }
        return edges[0].mix(edges[1], green).mix(edges[2].mix(edges[3], green), red);
    }
}
