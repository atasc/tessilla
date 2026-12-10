package app.tessilla.files;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static app.tessilla.i18n.Texts.tr;

/**
 * Operations that the server does by itself, without sending the files. What they make appears only
 * when it is complete, and never replaces anything.
 */
public final class ServerCommands {

    /** Longest result of a search. */
    static final int MAX_FOUND_BYTES = 1024 * 1024;

    private static final Pattern SHA256 = Pattern.compile("([0-9a-f]{64})\\b.*");

    /**
     * The first argument is a temporary path, and the second one is the final one. When it is stopped,
     * a script can receive the signal more than once: the others must not interrupt the cleaning. The
     * shell may also write that a program was stopped, when nobody reads it any more: without a trap
     * for that, it would end before the cleaning. The programs it starts are not affected.
     */
    static final String START = """
            t=$1; o=$2; shift 2
            if [ -e "$o" ] || [ -L "$o" ]; then echo ': File exists'; exit 1; fi
            trap : PIPE
            trap 'trap "" HUP INT TERM; rm -rf -- "$t"' EXIT
            trap 'trap "" HUP INT TERM; exit 143' HUP INT TERM
            """;
    /** Some versions of mv report a success even when they leave an existing file alone. */
    private static final String PUBLISH = """
            m=$(mv -nT -- "$t" "$o" 2>&1)
            if [ -e "$t" ] || [ -L "$t" ]; then
              if [ -e "$o" ] || [ -L "$o" ]; then echo ': File exists'; else echo "$m"; fi
              exit 1
            fi
            """;

    /** @param text one line for each result, or an empty string */
    public record Found(String text, boolean truncated) {
    }

    private ServerCommands() {
    }

    /** Copies a file, or a folder with its contents, with the same times and permissions. */
    public static void duplicate(ServerShell shell, RemoteFile file, String target) throws IOException {
        run(shell, target, START + "cp -a -T -- \"$1\" \"$t\" || exit $?\n" + PUBLISH,
                temporary(target), target, file.path());
    }

    /** Changes the time of the last change to now. Links are changed, but not followed. */
    public static void touch(ServerShell shell, List<RemoteFile> files) throws IOException {
        for (var file : files) {
            run(shell, file.path(), "touch -c -h -- \"$1\"", file.path());
        }
    }

    /** Makes a compressed archive with some files of a folder. */
    public static void compress(ServerShell shell, String folder, List<String> names, String target)
            throws IOException {
        var arguments = new ArrayList<>(List.of(temporary(target), target, folder));
        arguments.addAll(names);
        var output = shell.run(START + """
                d=$1; shift
                tar --force-local -czf "$t" -C "$d" -- "$@" || exit $?
                """ + PUBLISH, arguments);
        if (!output.succeeded()) {
            throw explainTar(target, output);
        }
    }

    /**
     * Extracts an archive into a folder, which is made if needed. Existing files are kept.
     *
     * @return whether something was kept
     */
    public static boolean extract(ServerShell shell, RemoteFile archive, String folder) throws IOException {
        var output = shell.run("""
                mkdir -p -- "$2" || exit 1
                tar --force-local -xf "$1" -k -C "$2"
                """, List.of(archive.path(), folder));
        if (output.succeeded()) {
            return false;
        }
        var problems = tarProblems(output);
        if (!problems.isEmpty() && problems.stream().allMatch(line ->
                line.startsWith("tar: ") && line.endsWith(": File exists"))) {
            return true;
        }
        throw explainTar(archive.path(), output);
    }

    private static List<String> tarProblems(ServerShell.Output output) {
        return output.text().lines().filter(line -> !line.isBlank() && !line.startsWith("tar: Exiting with failure")
                && !line.startsWith("tar: Error is not recoverable") && !line.startsWith("tar: Removing leading")
                && !line.startsWith("tar: Child returned status")).toList();
    }

    private static FilesException explainTar(String path, ServerShell.Output output) {
        // What was only kept does not explain a failure, and the last line of tar says nothing.
        var problems = tarProblems(output);
        var reason = problems.stream().filter(line -> !line.endsWith(": File exists")).findFirst()
                .or(() -> problems.stream().findFirst()).orElse("");
        return ShellFiles.explain(path, new ServerShell.Output(reason, output.status()));
    }

    /** Looks for a regular expression of grep in text files, and in those inside the folders. */
    public static Found search(ServerShell shell, String folder, List<String> names, String expression)
            throws IOException {
        var arguments = new ArrayList<>(List.of(expression, folder));
        // A name on its own could be an option, or the input of grep.
        names.forEach(name -> arguments.add("./" + name));
        var output = shell.run("""
                e=$1
                cd -- "$2" || exit 3
                shift 2
                grep -e "$e" </dev/null
                [ $? -le 1 ] || exit 2
                grep -rnIH -D skip -e "$e" -- "$@" | head -c %d
                """.formatted(MAX_FOUND_BYTES), arguments);
        if (output.status() == 2) {
            throw new FilesException(tr("serverCommands.invalidExpression", ShellFiles.shorten(output.text())));
        }
        if (!output.succeeded()) {
            throw ShellFiles.explain(folder, output);
        }
        return new Found(output.text(), output.text().getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                >= MAX_FOUND_BYTES - 1);
    }

    /** Returns the SHA-256 checksum, with lower case digits. */
    public static String checksum(ServerShell shell, RemoteFile file) throws IOException {
        // As its input, the name is not a part of the answer.
        var text = run(shell, file.path(), "sha256sum < \"$1\"", file.path());
        var matcher = SHA256.matcher(text);
        if (!matcher.matches()) {
            throw new FilesException(tr("serverCommands.unexpected"));
        }
        return matcher.group(1);
    }

    private static String run(ServerShell shell, String path, String script, String... arguments) throws IOException {
        var output = shell.run(script, List.of(arguments));
        if (!output.succeeded()) {
            throw ShellFiles.explain(path, output);
        }
        return output.text();
    }

    /** In the same folder, so the final step is immediate. */
    private static String temporary(String target) {
        return RemoteFiles.join(RemoteFiles.parentOf(target), PartialFiles.newName());
    }
}
