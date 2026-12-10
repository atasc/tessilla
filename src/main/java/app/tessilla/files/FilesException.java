package app.tessilla.files;

import java.io.IOException;

/** A problem with files, with a message meant for the user. */
public final class FilesException extends IOException {

    public FilesException(String message) {
        super(message);
    }

    FilesException(String message, Throwable cause) {
        super(message, cause);
    }
}
