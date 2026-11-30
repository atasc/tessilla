package app.tessera.files;

import java.io.IOException;

/** Opens channels to the files of a host, on a connection that is already authenticated. */
@FunctionalInterface
public interface FileSource {

    /** Opens a new channel, independent of the others. It may block. */
    RemoteFiles open() throws IOException;

    /**
     * Identifies the server and the user, so that incomplete files of different hosts are never
     * mixed. If it is an empty string, they are not kept after a transfer ends.
     */
    default String id() {
        return "";
    }
}
