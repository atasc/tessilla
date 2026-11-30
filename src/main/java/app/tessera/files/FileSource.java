package app.tessera.files;

import java.io.IOException;

/** Opens channels to the files of a host, on a connection that is already authenticated. */
@FunctionalInterface
public interface FileSource {

    /** Opens a new channel, independent of the others. It may block. */
    RemoteFiles open() throws IOException;
}
