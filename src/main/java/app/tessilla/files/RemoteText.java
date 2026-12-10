package app.tessilla.files;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.util.Optional;

import static app.tessilla.i18n.Texts.tr;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * A remote text file being edited. It exists only in memory: a copy on this computer could contain
 * secrets that only root can read on the server. Anything that could not be saved exactly as it
 * was, except for the changes of the user, is refused.
 */
public final class RemoteText {

    public static final int MAX_BYTES = 2 * 1024 * 1024;

    private static final String BYTE_ORDER_MARK = "﻿";

    private final RemoteCopy copy;
    private final String text;
    private final boolean marked;
    private final boolean windowsLines;

    private RemoteText(RemoteCopy copy) throws FilesException {
        this.copy = copy;
        var decoded = decode(copy.contents());
        marked = decoded.startsWith(BYTE_ORDER_MARK);
        if (marked) {
            decoded = decoded.substring(1);
        }
        if (decoded.indexOf('\0') >= 0) {
            throw new FilesException(tr("remoteText.notText"));
        }
        var unix = decoded.replace("\r\n", "\n");
        if (unix.indexOf('\r') >= 0 || unix.length() != decoded.length()
                && !unix.replace("\n", "\r\n").equals(decoded)) {
            throw new FilesException(tr("remoteText.mixedLines"));
        }
        windowsLines = unix.length() != decoded.length();
        text = unix;
    }

    /** Reads a file. Fails if it could not be saved safely later. */
    public static RemoteText load(RemoteFiles remote, RemoteFile file) throws IOException {
        return new RemoteText(RemoteCopy.load(remote, file, MAX_BYTES));
    }

    public String path() {
        return copy.path();
    }

    /** The text, where each line ends with a single {@code \n}. */
    public String text() {
        return text;
    }

    /** The text as it would be saved, also for a copy on this computer. */
    public byte[] encode(String changed) throws FilesException {
        var lines = windowsLines ? changed.replace("\n", "\r\n") : changed;
        var bytes = ((marked ? BYTE_ORDER_MARK : "") + lines).getBytes(UTF_8);
        if (!decode(bytes).equals((marked ? BYTE_ORDER_MARK : "") + lines)) {
            throw new FilesException(tr("remoteText.cannotEncode"));
        }
        return bytes;
    }

    /**
     * Saves another text in one step, and returns what is now on the server.
     *
     * @param anyway whether to also replace changes made by others
     * @return empty, without saving, if the file was changed or deleted by others
     */
    public Optional<RemoteText> save(RemoteFiles remote, String changed, boolean anyway) throws IOException {
        var saved = copy.save(remote, encode(changed), anyway);
        return saved.isEmpty() ? Optional.empty() : Optional.of(new RemoteText(saved.get()));
    }

    private static String decode(byte[] bytes) throws FilesException {
        try {
            return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new FilesException(tr("remoteText.notUtf8"), e);
        }
    }
}
