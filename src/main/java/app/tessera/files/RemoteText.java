package app.tessera.files;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.util.Arrays;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * A remote text file being edited. It exists only in memory: a copy on this computer could contain
 * secrets that only root can read on the server. Anything that could not be saved exactly as it
 * was, except for the changes of the user, is refused.
 */
public final class RemoteText {

    public static final int MAX_BYTES = 2 * 1024 * 1024;

    private static final String BYTE_ORDER_MARK = "﻿";

    private final String path;
    private final int permissions;
    private final byte[] contents;
    private final String text;
    private final boolean marked;
    private final boolean windowsLines;

    private RemoteText(String path, int permissions, byte[] contents) throws FilesException {
        this.path = path;
        this.permissions = permissions;
        this.contents = contents;
        var decoded = decode(contents);
        marked = decoded.startsWith(BYTE_ORDER_MARK);
        if (marked) {
            decoded = decoded.substring(1);
        }
        if (decoded.indexOf('\0') >= 0) {
            throw new FilesException("Non è un file di testo");
        }
        var unix = decoded.replace("\r\n", "\n");
        if (unix.indexOf('\r') >= 0 || unix.length() != decoded.length()
                && !unix.replace("\n", "\r\n").equals(decoded)) {
            throw new FilesException("Il file usa diversi tipi di fine riga, che l'editor non può conservare");
        }
        windowsLines = unix.length() != decoded.length();
        text = unix;
    }

    /** Reads a file. Fails if it could not be saved safely later. */
    public static RemoteText load(RemoteFiles remote, RemoteFile file) throws IOException {
        if (!remote.canReplace()) {
            throw new FilesException("Il server non può sostituire i file in modo sicuro, quindi non si possono "
                    + "modificare qui");
        }
        var found = remote.find(file.path()).filter(RemoteFile::regular)
                .orElseThrow(() -> new FilesException("Non è più un file: " + file.label()));
        if (found.size() > MAX_BYTES) {
            throw tooLarge();
        }
        // Later, the file must be replaced and not a link to it.
        var path = found.link() ? remote.resolve(file.path()) : file.path();
        return new RemoteText(path, found.permissions(), read(remote, path));
    }

    public String path() {
        return path;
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
            throw new FilesException("Il testo contiene caratteri che non si possono salvare");
        }
        return bytes;
    }

    /**
     * Saves another text in one step, and returns what is now on the server. Compares the whole
     * contents first, because size and time do not reveal every change.
     *
     * @param anyway whether to also replace changes made by others
     * @return empty, without saving, if the file was changed or deleted by others
     */
    public Optional<RemoteText> save(RemoteFiles remote, String changed, boolean anyway) throws IOException {
        var bytes = encode(changed);
        if (bytes.length > MAX_BYTES) {
            throw tooLarge();
        }
        var found = remote.find(path);
        boolean same = found.filter(file -> file.regular() && !file.link() && file.size() == contents.length)
                .isPresent() && Arrays.equals(read(remote, path), contents);
        if (!same && !anyway) {
            return Optional.empty();
        }
        if (found.isPresent() && (!found.get().regular() || found.get().link())) {
            throw new FilesException("Al posto del file ora c'è qualcos'altro: " + RemoteFile.visible(path));
        }
        int wanted = found.map(RemoteFile::permissions).orElse(permissions);
        var temporary = RemoteFiles.join(RemoteFiles.parentOf(path), PartialFiles.newName());
        try {
            try (var output = remote.create(temporary, bytes.length)) {
                output.write(bytes);
            }
            remote.setPermissions(temporary, wanted);
            if (found.isPresent()) {
                remote.publishOver(temporary, path);
            } else {
                remote.publish(temporary, path);
            }
        } catch (IOException | RuntimeException e) {
            remove(remote, temporary, e);
            throw e;
        }
        return Optional.of(new RemoteText(path, wanted, bytes));
    }

    private static void remove(RemoteFiles remote, String temporary, Exception problem) {
        try {
            if (remote.find(temporary).isPresent()) {
                remote.remove(temporary);
            }
        } catch (IOException | RuntimeException e) {
            problem.addSuppressed(e);
        }
    }

    private static byte[] read(RemoteFiles remote, String path) throws IOException {
        try (var input = remote.read(path)) {
            var bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) {
                throw tooLarge();
            }
            // Some protocols can only use the channel again after the end was read.
            if (input.read() >= 0) {
                throw tooLarge();
            }
            return bytes;
        }
    }

    private static FilesException tooLarge() {
        return new FilesException("L'editor apre file fino a " + MAX_BYTES / 1024 / 1024 + " MB");
    }

    private static String decode(byte[] bytes) throws FilesException {
        try {
            return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new FilesException("Non è un file di testo in UTF-8", e);
        }
    }
}
