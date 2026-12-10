package app.tessilla.files;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import static app.tessilla.i18n.Texts.tr;

/**
 * Changes the same part of several names.
 *
 * @param regex whether {@code find} is a regular expression; the replacement can then use its groups,
 *              like {@code $1}
 */
public record BatchRename(String find, String replacement, boolean regex, boolean ignoreCase) {

    /** @param problem why it cannot be renamed, or an empty string */
    public record Change(String before, String after, String problem) {

        public boolean changes() {
            return !before.equals(after);
        }
    }

    /**
     * Returns what would happen to each name. Throws an exception, with a message for the user, if the
     * expression is not valid.
     *
     * @param names those to change
     * @param all   every name in the folder
     */
    public List<Change> preview(List<String> names, Collection<String> all) {
        var renamed = names.stream().map(this::apply).toList();
        var count = new HashMap<String, Integer>();
        renamed.forEach(name -> count.merge(name, 1, Integer::sum));
        // Also those that will be renamed, because the changes are made one at a time.
        var taken = new HashSet<>(all);
        var changes = new ArrayList<Change>();
        for (int i = 0; i < names.size(); i++) {
            var before = names.get(i);
            var after = renamed.get(i);
            changes.add(new Change(before, after, before.equals(after) ? "" : problem(after, count, taken)));
        }
        return changes;
    }

    private static String problem(String name, HashMap<String, Integer> count, HashSet<String> taken) {
        try {
            RemoteFile.checkName(name);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        return count.get(name) > 1 ? tr("batchRename.sameName")
                : taken.contains(name) ? tr("batchRename.exists") : "";
    }

    private String apply(String name) {
        if (find.isEmpty()) {
            return name;
        }
        try {
            int flags = (regex ? 0 : Pattern.LITERAL)
                    | (ignoreCase ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0);
            return Pattern.compile(find, flags).matcher(name)
                    .replaceAll(regex ? replacement : Matcher.quoteReplacement(replacement));
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException(tr("batchRename.invalidExpression"), e);
        } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
            throw new IllegalArgumentException(tr("batchRename.invalidReplacement"), e);
        }
    }
}
