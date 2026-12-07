package app.tessera.plugin.api;

/** Something a plugin added to Tessera, which it can take away again. */
public interface Registration extends AutoCloseable {

    /** Takes it away. Calling it again does nothing. */
    @Override
    void close();
}
