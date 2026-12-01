package app.tessera.files;

import java.io.IOException;
import java.util.List;

/** Something that takes time on the server, through channels of its own. It can be cancelled from any thread. */
public final class ServerJob {

    private static final int PATH_ATTEMPTS = 3;

    /** Uses a channel. */
    @FunctionalInterface
    public interface Work<C, T> {
        T run(C channel) throws IOException;
    }

    private final FileSource source;
    private AutoCloseable channel;
    private boolean cancelled;

    public ServerJob(FileSource source) {
        this.source = source;
    }

    public <T> T withFiles(Work<RemoteFiles, T> work) throws IOException {
        try (var files = source.open()) {
            return use(files, () -> work.run(files));
        }
    }

    /**
     * Runs commands. First it checks that a path means the same file for the commands and for the
     * file operations, which is not so if the server shows only a part of its files.
     *
     * @param known a file that exists
     */
    public <T> T withShell(String known, Work<ServerShell, T> work) throws IOException {
        checkCancelled();
        try (var shell = source.openShell()) {
            if (!shell.sharesPaths()) {
                withFiles(files -> use(shell, () -> {
                    checkPath(files, shell, known);
                    return true;
                }));
            }
            return use(shell, () -> work.run(shell));
        }
    }

    private static void checkPath(RemoteFiles files, ServerShell shell, String known) throws IOException {
        for (int i = 0; i < PATH_ATTEMPTS; i++) {
            var found = files.find(known).orElseThrow(() ->
                    new FilesException("Non esiste: " + RemoteFile.visible(known)));
            var seen = shell.run("stat -c '%Y %s' -- \"$1\"", List.of(known));
            if (seen.status() == ShellFiles.COMMAND_NOT_FOUND) {
                throw ShellFiles.explain(known, seen);
            }
            // The size of a link is that of its target for the file operations, but not for the command.
            var expected = found.modified().getEpochSecond() + " ";
            if (found.link() ? seen.text().startsWith(expected) : seen.text().equals(expected + found.size())) {
                return;
            }
            // It may have changed between the two answers, like the log of a program.
        }
        throw new FilesException("I percorsi di SFTP non corrispondono a quelli della shell del server, oppure il "
                + "file cambia di continuo. Il comando non è stato eseguito, per non agire su altri file");
    }

    private <T> T use(AutoCloseable used, OperationLog.Work<T, IOException> work) throws IOException {
        AutoCloseable before;
        synchronized (this) {
            checkCancelled();
            before = channel;
            channel = used;
        }
        try {
            return work.run();
        } finally {
            synchronized (this) {
                channel = before;
            }
            checkCancelled();
        }
    }

    private synchronized void checkCancelled() throws FilesException {
        if (cancelled) {
            throw new FilesException("Annullato");
        }
    }

    public synchronized boolean isCancelled() {
        return cancelled;
    }

    /** Stops everything. It may wait for the network. */
    public void cancel() {
        AutoCloseable open;
        synchronized (this) {
            cancelled = true;
            open = channel;
        }
        if (open != null) {
            try {
                open.close();
            } catch (Exception _) {
                // It is being abandoned in any case.
            }
        }
    }
}
