package app.tessilla.ui;

import app.tessilla.files.BatchRename;
import app.tessilla.files.LocalPrograms;
import app.tessilla.files.Places.Favorites;
import app.tessilla.files.Transfer.Conflict;
import app.tessilla.files.WebSite;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Answers given to the pane, and the questions it asked. */
final class FakeFileDialogs implements FileDialogs {

    final List<String> questions = new ArrayList<>();
    final List<String> initials = new ArrayList<>();
    final List<String> renamed = new ArrayList<>();
    final List<String> shown = new ArrayList<>();
    Optional<String> text = Optional.empty();
    Optional<BatchRename> rename = Optional.empty();
    Optional<WebSite> site = Optional.empty();
    Optional<WebSite> lastSite = Optional.empty();
    Optional<String> printer = Optional.empty();
    LocalPrograms.Printers printers;
    List<Path> files = List.of();
    Optional<Path> folder = Optional.empty();
    WindowFileDialogs real;
    Optional<String> name = Optional.empty();
    Optional<Conflict> conflict = Optional.empty();
    /** What happens while the question about existing files is open. */
    Runnable whileAsking = () -> { };
    boolean confirmed;
    java.util.function.UnaryOperator<Favorites> favorites = current -> current;
    Optional<String> toOpen = Optional.empty();
    Optional<Path> copy = Optional.empty();
    Optional<AttributeChange> attributes = Optional.empty();

    @Override
    public Optional<Path> chooseSaveFile(String name) {
        return copy;
    }

    @Override
    public Optional<AttributeChange> askAttributes(List<app.tessilla.files.RemoteFile> files) {
        return attributes;
    }

    @Override
    public List<Path> chooseFiles() {
        return files;
    }

    @Override
    public Optional<Path> chooseFolder(String title) {
        return folder;
    }

    @Override
    public Optional<String> askName(String title, String current) {
        if (real != null) {
            return real.askName(title, current);
        }
        return name;
    }

    @Override
    public Optional<String> editFavorites(Favorites current, boolean onThisComputer, String here,
                                          SaveFavorites save) {
        try {
            save.save(favorites.apply(current));
            return toOpen;
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @Override
    public Optional<String> askText(String title, String explanation, String initial) {
        initials.add(initial);
        return text;
    }

    @Override
    public Optional<BatchRename> askRenames(List<String> names, java.util.Collection<String> all) {
        renamed.addAll(names);
        return rename;
    }

    @Override
    public Optional<WebSite> askWebSite(Optional<WebSite> last) {
        lastSite = last;
        return site;
    }

    @Override
    public Optional<String> askPrinter(String question, LocalPrograms.Printers available) {
        questions.add(question);
        printers = available;
        return printer;
    }

    @Override
    public void showText(String title, String text) {
        shown.add(title + "\n" + text);
    }

    @Override
    public boolean confirm(String question, String action) {
        questions.add(question);
        return confirmed;
    }

    @Override
    public Optional<Conflict> askConflict(String message) {
        questions.add(message);
        whileAsking.run();
        return conflict;
    }
}
