package app.tessilla.files;

import app.tessilla.files.Transfer.Conflict;
import app.tessilla.files.Transfer.Direction;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** What to transfer, and what is already done. All the attempts of a transfer share it. Thread-safe. */
final class TransferJob {

    /** One file or folder. Folders always come before their contents. */
    sealed interface Step {

        boolean folder();

        long size();

        /** Where it goes, as a text that is different for each step. */
        String place();
    }

    record Upload(Path source, String target, boolean folder, long size, Expected expected) implements Step {

        @Override
        public String place() {
            return target;
        }
    }

    /** Folders that only exist to hold other files do not need a description. */
    record Download(RemoteFile source, Path target, boolean folder, Expected expected) implements Step {

        @Override
        public long size() {
            return folder ? 0 : source.size();
        }

        @Override
        public String place() {
            return target.toString();
        }
    }

    /** @param ignored links and special files that were left out */
    record Plan(List<Step> steps, int ignored) {
    }

    interface Planner {
        Plan plan(RemoteFiles remote, Transfer transfer) throws IOException;
    }

    /** Work done only after everything was transferred. */
    interface Finish {
        void run(RemoteFiles remote, Transfer transfer) throws IOException;
    }

    private final Direction direction;
    private final String name;
    private final Conflict conflict;
    private final Planner planner;
    private final Finish finish;
    private final Set<String> done = new HashSet<>();
    /** Time taken by the attempts that have ended. */
    private Duration elapsed = Duration.ZERO;
    private final List<PartialFiles.Partial> partials = new ArrayList<>();

    TransferJob(Direction direction, String name, Conflict conflict, Planner planner, Finish finish) {
        this.direction = direction;
        this.name = name;
        this.conflict = conflict;
        this.planner = planner;
        this.finish = finish;
    }

    Direction direction() {
        return direction;
    }

    String name() {
        return name;
    }

    Conflict conflict() {
        return conflict;
    }

    Planner planner() {
        return planner;
    }

    Finish finish() {
        return finish;
    }

    synchronized Duration elapsed() {
        return elapsed;
    }

    synchronized void addElapsed(Duration attempt) {
        elapsed = elapsed.plus(attempt);
    }

    synchronized boolean isDone(Step step) {
        return done.contains(step.place());
    }

    synchronized void markDone(Step step) {
        done.add(step.place());
    }

    /** Remembers an incomplete file, so it can be removed if the user gives up. */
    synchronized void keep(PartialFiles.Partial partial) {
        partials.add(partial);
    }

    synchronized List<PartialFiles.Partial> takePartials() {
        var taken = List.copyOf(partials);
        partials.clear();
        return taken;
    }
}
