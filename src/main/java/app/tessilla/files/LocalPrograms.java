package app.tessilla.files;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static app.tessilla.i18n.Texts.tr;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Programs of this computer. They receive the remote files as their input, so no copies of them are
 * left on the disk.
 *
 * @param diff   compares files
 * @param lp     prints
 * @param lpstat lists the printers
 */
public record LocalPrograms(String diff, String lp, String lpstat) {

    private static final int MAX_OUTPUT_BYTES = 8 * 1024 * 1024;
    private static final long TIMEOUT_SECONDS = 60;

    /** @param usual name of the usual printer, or an empty string */
    public record Printers(List<String> names, String usual) {
    }

    private record Output(String text, int status) {
    }

    public static LocalPrograms installed() {
        return new LocalPrograms("diff", "lp", "lpstat");
    }

    /** Returns the differences from the remote file to the local one, or empty if they are equal. */
    public Optional<String> compare(String remoteLabel, byte[] remote, Path local) throws IOException {
        var output = run(List.of(diff, "-u", "--label", RemoteFile.visible(remoteLabel), "--label",
                RemoteFile.visible(local.toString()), "--", "-", local.toAbsolutePath().toString()), remote);
        return switch (output.status()) {
            case 0 -> Optional.empty();
            case 1 -> Optional.of(output.text());
            default -> throw failed(diff, output);
        };
    }

    public Printers printers() throws IOException {
        var list = run(List.of(lpstat, "-e"), new byte[0]);
        if (list.status() != 0 || list.text().isBlank()) {
            throw new FilesException(tr("localPrograms.noPrinters"));
        }
        var names = list.text().lines().map(String::strip).filter(name -> !name.isEmpty()).toList();
        var text = run(List.of(lpstat, "-d"), new byte[0]).text();
        var usual = text.substring(text.lastIndexOf(':') + 1).strip();
        return new Printers(names, names.contains(usual) ? usual : "");
    }

    /** Adds a document to the queue of a printer. */
    public void print(String printer, String title, byte[] contents) throws IOException {
        var output = run(List.of(lp, "-d", printer, "-t", RemoteFile.visible(title), "-"), contents);
        if (output.status() != 0) {
            throw failed(lp, output);
        }
    }

    private static FilesException failed(String program, Output output) {
        return new FilesException(tr("localPrograms.failed", program,
                ShellFiles.shorten(output.text().strip())));
    }

    private static Output run(List<String> command, byte[] input) throws IOException {
        var builder = new ProcessBuilder(command).redirectErrorStream(true);
        builder.environment().put("LC_ALL", "C.UTF-8");
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new FilesException(tr("localPrograms.missing", command.getFirst()), e);
        }
        // The program can write before it has read everything, so both must happen together.
        var writer = Thread.ofVirtual().start(() -> {
            try (var output = process.getOutputStream()) {
                output.write(input);
            } catch (IOException _) {
                // It ended without reading everything. Its status says whether this is a problem.
            }
        });
        var timer = Thread.ofVirtual().start(() -> {
            try {
                if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                }
            } catch (InterruptedException _) {
                // It has ended.
            }
        });
        try (var stream = process.getInputStream()) {
            var text = new ByteArrayOutputStream();
            text.write(stream.readNBytes(MAX_OUTPUT_BYTES));
            if (stream.read() >= 0) {
                throw new FilesException(tr("localPrograms.tooLong"));
            }
            int status = process.waitFor();
            writer.join();
            return new Output(text.toString(UTF_8), status);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new FilesException(tr("localPrograms.interrupted"), e);
        } finally {
            process.destroyForcibly();
            timer.interrupt();
        }
    }
}
