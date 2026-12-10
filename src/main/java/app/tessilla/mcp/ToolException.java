package app.tessilla.mcp;

/** A problem that the client of a tool can understand and fix, shown to it as the result. */
public final class ToolException extends Exception {

    public ToolException(String message) {
        super(message);
    }

    public ToolException(String message, Throwable cause) {
        super(message, cause);
    }
}
