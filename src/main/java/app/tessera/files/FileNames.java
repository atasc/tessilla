package app.tessera.files;

import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Texts made from the names of files, to use them somewhere else. */
public final class FileNames {

    private static final Pattern PLAIN = Pattern.compile("[A-Za-z0-9_./@%+:,-]+");
    private static final String UNRESERVED = "-._~";

    private FileNames() {
    }

    /**
     * The texts, quoted if needed, for the command line of a shell. A line break, or another control
     * character, could run a command, so it is refused.
     */
    public static String forShell(List<String> texts) throws FilesException {
        checkPlain(texts);
        return texts.stream().map(text -> PLAIN.matcher(text).matches() ? text : ShellFiles.quote(text))
                .collect(Collectors.joining(" "));
    }

    /** One text for each line. They may be pasted in a terminal, so here too control characters are refused. */
    public static String lines(List<String> texts) throws FilesException {
        checkPlain(texts);
        return String.join("\n", texts);
    }

    private static void checkPlain(List<String> texts) throws FilesException {
        for (var text : texts) {
            if (text.chars().anyMatch(Character::isISOControl)) {
                throw new FilesException("Il nome contiene caratteri di controllo, che in un terminale potrebbero "
                        + "eseguire comandi: " + RemoteFile.visible(text));
            }
        }
    }

    /** Encodes an absolute path for a URL. */
    public static String encodePath(String path) {
        return encode(path, "/");
    }

    /** Encodes one part of a URL. */
    public static String encode(String text) {
        return encode(text, "");
    }

    private static String encode(String text, String kept) {
        var result = new StringBuilder();
        for (byte value : text.getBytes(UTF_8)) {
            char c = (char) (value & 0xFF);
            if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9'
                    || UNRESERVED.indexOf(c) >= 0 || kept.indexOf(c) >= 0) {
                result.append(c);
            } else {
                result.append("%%%02X".formatted((int) c));
            }
        }
        return result.toString();
    }
}
