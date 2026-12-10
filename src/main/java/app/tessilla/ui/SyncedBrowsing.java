package app.tessilla.ui;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Synchronized browsing: a move from one folder to another, which the other list repeats from its own
 * folder. Local folders are paths of this computer; remote folders are absolute paths with {@code /}.
 */
final class SyncedBrowsing {

    /**
     * @param up   folders to go up first
     * @param down names of the folders to enter after
     */
    record Move(int up, List<String> down) {

        Move {
            down = List.copyOf(down);
        }
    }

    private SyncedBrowsing() {
    }

    /** Empty if the two folders do not have a common root, such as two drives on Windows. */
    static Optional<Move> between(Path from, Path to) {
        var start = from.normalize();
        var end = to.normalize();
        if (!Objects.equals(start.getRoot(), end.getRoot())) {
            return Optional.empty();
        }
        var startNames = names(start);
        return Optional.of(move(startNames, names(end)));
    }

    static Move between(String from, String to) {
        return move(names(from), names(to));
    }

    /** Empty if the move goes above the root, or enters a name this computer does not accept. */
    static Optional<Path> apply(Path start, Move move) {
        var result = start.normalize();
        for (int level = 0; level < move.up(); level++) {
            result = result.getParent();
            if (result == null) {
                return Optional.empty();
            }
        }
        try {
            for (var name : move.down()) {
                if (name.isEmpty() || name.equals(".") || name.equals("..")) {
                    return Optional.empty();
                }
                var next = result.resolve(name);
                // A name such as "a/b" or ".." would go somewhere else.
                if (!next.getParent().equals(result) || !next.getFileName().toString().equals(name)) {
                    return Optional.empty();
                }
                result = next;
            }
        } catch (InvalidPathException _) {
            return Optional.empty();
        }
        return Optional.of(result);
    }

    /** Empty if the move goes above the root. */
    static Optional<String> apply(String start, Move move) {
        var names = new ArrayList<>(names(start));
        if (move.up() > names.size()) {
            return Optional.empty();
        }
        names.subList(names.size() - move.up(), names.size()).clear();
        for (var name : move.down()) {
            if (name.contains("/") || name.equals("..") || name.equals(".")) {
                return Optional.empty();
            }
            names.add(name);
        }
        return Optional.of("/" + String.join("/", names));
    }

    private static Move move(List<String> from, List<String> to) {
        int common = 0;
        while (common < from.size() && common < to.size() && from.get(common).equals(to.get(common))) {
            common++;
        }
        return new Move(from.size() - common, to.subList(common, to.size()));
    }

    private static List<String> names(Path path) {
        var names = new ArrayList<String>();
        path.forEach(name -> names.add(name.toString()));
        return names;
    }

    private static List<String> names(String path) {
        return Arrays.stream(path.split("/")).filter(name -> !name.isEmpty() && !name.equals(".")).toList();
    }
}
