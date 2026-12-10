package app.tessilla.layout;

/** An area in layout coordinates. */
public record Rect(double x, double y, double width, double height) {

    public double right() {
        return x + width;
    }

    public double bottom() {
        return y + height;
    }

    public double start(Axis axis) {
        return axis == Axis.HORIZONTAL ? x : y;
    }

    public double length(Axis axis) {
        return axis == Axis.HORIZONTAL ? width : height;
    }

    public boolean contains(double px, double py) {
        return px >= x && px < right() && py >= y && py < bottom();
    }

    /** Returns the part of this area that begins at {@code start} and spans {@code length} along an axis. */
    Rect slice(Axis axis, double start, double length) {
        return axis == Axis.HORIZONTAL
                ? new Rect(start, y, length, height)
                : new Rect(x, start, width, length);
    }
}
