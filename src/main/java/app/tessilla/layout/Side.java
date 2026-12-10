package app.tessilla.layout;

/** A side of a pane. */
public enum Side {
    LEFT(Axis.HORIZONTAL, true),
    RIGHT(Axis.HORIZONTAL, false),
    TOP(Axis.VERTICAL, true),
    BOTTOM(Axis.VERTICAL, false);

    private final Axis axis;
    private final boolean leading;

    Side(Axis axis, boolean leading) {
        this.axis = axis;
        this.leading = leading;
    }

    public Axis axis() {
        return axis;
    }

    /** Whether this side comes first along its axis. */
    public boolean leading() {
        return leading;
    }
}
