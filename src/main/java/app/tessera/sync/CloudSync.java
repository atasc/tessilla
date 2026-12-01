package app.tessera.sync;

import app.tessera.settings.Settings;
import app.tessera.settings.SettingsStore;
import app.tessera.sync.SyncException.Kind;
import app.tessera.sync.WebDavFile.Content;
import app.tessera.vault.Credential.PasswordCredential;
import app.tessera.vault.Vault;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Executor;

/**
 * Keeps the preferences the same on several computers, through a file on a WebDAV server. It
 * compares the preferences here and there with the last ones that were the same. If only one side
 * has changed, it updates the other one. If both have, the user decides: nothing is ever merged or
 * replaced by itself. Use on one thread only, the one of the executor; only the server is contacted
 * on other threads.
 */
public final class CloudSync implements AutoCloseable {

    /** The preferences of the running application. */
    public interface Data {

        /** The saved preferences. Fails if their file is not valid. */
        Settings settings() throws IOException;

        /** Saves and applies the preferences. */
        void apply(Settings settings) throws IOException;

        /** Whether the user has changed the preferences without saving them yet. */
        boolean isEditing();
    }

    public enum State {
        /** Not configured, or never used since Tessera started. */
        IDLE,
        /** The password is in the vault, which is locked. */
        LOCKED,
        RUNNING, DONE, CONFLICT, FAILED
    }

    /**
     * @param message   text for the user
     * @param canUseRemote in a conflict, whether the preferences in the cloud can be used
     */
    public record Status(State state, String message, boolean canUseRemote) {

        private static Status of(State state, String message) {
            return new Status(state, message, false);
        }
    }

    /** What to do with preferences that are different. */
    enum Plan { NOTHING, UPLOAD, DOWNLOAD, CONFLICT }

    /** What the user chose in a conflict. */
    private enum Choice { NONE, KEEP_LOCAL, USE_REMOTE }

    /** @param settings the preferences in {@code content}, or empty if they are not valid */
    private record Remote(Content content, Optional<Settings> settings) {
    }

    private record Result(Plan plan, Optional<Remote> remote) {
    }

    private static final Logger LOG = LoggerFactory.getLogger(CloudSync.class);

    private final SyncStore store;
    private final Vault vault;
    private final Data data;
    private final Executor executor;

    private Runnable onChange = () -> { };
    private Optional<SyncSettings> config = Optional.empty();
    private Status status = Status.of(State.IDLE, "");
    /** What the server had when the conflict was shown. The choice of the user is only about that. */
    private Remote conflict;
    /** Changes with the configuration, so that older answers are ignored. */
    private int generation;
    private boolean running;
    /** After a refusal, only the user can try again. */
    private boolean refused;
    private boolean closed;
    private long lastRun;
    private boolean hasRun;

    /** @param executor runs tasks, in order, on the thread that uses this object */
    public CloudSync(SyncStore store, Vault vault, Data data, Executor executor) {
        this.store = store;
        this.vault = vault;
        this.data = data;
        this.executor = executor;
        try {
            config = store.load();
        } catch (IOException e) {
            LOG.warn("Could not read the synchronization settings", e);
            status = Status.of(State.FAILED, e.getMessage());
        }
    }

    public Optional<SyncSettings> config() {
        return config;
    }

    public Status status() {
        return status;
    }

    /** Where the previous preferences are saved before using the ones in the cloud. */
    public Path backupFile() {
        return store.backupFile();
    }

    /** Calls {@code action} after each change of the status. */
    public void setOnChange(Runnable action) {
        onChange = action;
    }

    public void configure(SyncSettings settings) throws IOException {
        store.save(settings);
        restart(Optional.of(settings));
    }

    /** Forgets how to synchronize. The preferences in the cloud stay there. */
    public void remove() throws IOException {
        store.remove();
        restart(Optional.empty());
    }

    private void restart(Optional<SyncSettings> settings) {
        generation++;
        config = settings;
        running = false;
        refused = false;
        hasRun = false;
        conflict = null;
        show(Status.of(State.IDLE, ""));
    }

    /**
     * Synchronizes if it is time to. Call it often.
     *
     * @param now current time, from any clock that never goes back
     */
    public void tick(Duration now) {
        if (config.isEmpty() || !config.get().enabled() || running || refused || conflict != null
                || hasRun && now.toNanos() - lastRun < Duration.ofSeconds(config.get().intervalSeconds()).toNanos()) {
            return;
        }
        if (vault.credentials().isEmpty()) {
            // As soon as it is unlocked, it will be time to synchronize.
            show(Status.of(State.LOCKED, "In attesa: sblocca il vault, che contiene la password"));
            return;
        }
        lastRun = now.toNanos();
        hasRun = true;
        run(Choice.NONE);
    }

    /** Synchronizes now, even if the automatic synchronization is off or has stopped. */
    public void syncNow() {
        conflict = null;
        run(Choice.NONE);
    }

    /** In a conflict, replaces the preferences in the cloud with the ones here. */
    public void keepLocal() {
        resolve(Choice.KEEP_LOCAL);
    }

    /** In a conflict, replaces the preferences here, after a backup. */
    public void useRemote() {
        if (status.canUseRemote()) {
            resolve(Choice.USE_REMOTE);
        }
    }

    private void resolve(Choice choice) {
        if (conflict != null) {
            run(choice);
        }
    }

    private void run(Choice choice) {
        if (closed || running || config.isEmpty()) {
            return;
        }
        refused = false;
        var current = config.get();
        var credentials = vault.credentials();
        if (credentials.isEmpty()) {
            show(new Status(conflict == null ? State.LOCKED : State.CONFLICT,
                    "Sblocca il vault, che contiene la password, poi riprova", status.canUseRemote()));
            return;
        }
        var login = credentials.get().stream()
                .filter(credential -> credential.id().equals(current.credential())).findFirst();
        if (!(login.orElse(null) instanceof PasswordCredential(_, _, var user, var password))) {
            refused = true;
            show(Status.of(State.FAILED, "La credenziale non esiste più o non ha una password: scegline un'altra"));
            return;
        }
        Settings local;
        try {
            local = data.settings();
        } catch (IOException e) {
            show(Status.of(State.FAILED, e.getMessage()));
            return;
        }
        var last = store.last(current.place());
        var seen = Optional.ofNullable(conflict);
        int started = ++generation;
        running = true;
        show(Status.of(State.RUNNING, "Sincronizzazione in corso…"));
        Thread.ofVirtual().name("settings-sync").start(() -> {
            try (var file = new WebDavFile(current.file(), current.folders(), user, password)) {
                var result = contact(file, local, last, choice, seen);
                executor.execute(() -> finish(started, () -> complete(current, local, result)));
            } catch (IOException | RuntimeException e) {
                executor.execute(() -> finish(started, () -> fail(e)));
            }
        });
    }

    /** Compares the preferences, and uploads them if they have to be. */
    private static Result contact(WebDavFile file, Settings local, Optional<Settings> last, Choice choice,
                                  Optional<Remote> seen) throws IOException {
        var remote = file.read().map(content -> new Remote(content, parse(content)));
        Plan plan;
        if (choice != Choice.NONE && remote.isPresent() && seen.isPresent()
                && remote.get().content().sameBytes(seen.get().content())) {
            plan = choice == Choice.KEEP_LOCAL ? Plan.UPLOAD : Plan.DOWNLOAD;
        } else if (remote.isPresent() && remote.get().settings().isEmpty()) {
            plan = Plan.CONFLICT;
        } else {
            plan = plan(local, remote.flatMap(Remote::settings), last);
        }
        if (plan == Plan.UPLOAD) {
            file.write(SettingsStore.format(local), remote.map(Remote::content));
        }
        return new Result(plan, remote);
    }

    private static Optional<Settings> parse(Content content) {
        try {
            return Optional.of(SettingsStore.parse(content.bytes(), Path.of(SyncSettings.FILE_NAME)));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /** @param last the last preferences that were the same on both sides, if they are known */
    static Plan plan(Settings local, Optional<Settings> remote, Optional<Settings> last) {
        if (remote.isEmpty()) {
            return Plan.UPLOAD;
        }
        if (remote.get().equals(local)) {
            return Plan.NOTHING;
        }
        if (last.isPresent() && last.get().equals(remote.get())) {
            return Plan.UPLOAD;
        }
        if (last.isPresent() && last.get().equals(local)) {
            return Plan.DOWNLOAD;
        }
        return Plan.CONFLICT;
    }

    private void finish(int started, Runnable action) {
        if (!closed && started == generation) {
            running = false;
            action.run();
        }
    }

    private void complete(SyncSettings current, Settings local, Result result) {
        try {
            switch (result.plan()) {
                case NOTHING, UPLOAD -> {
                    store.setLast(current.place(), local);
                    done(result.plan() == Plan.UPLOAD
                            ? "Preferenze inviate al cloud" : "Le preferenze sono aggiornate");
                }
                case DOWNLOAD -> download(current, local, result.remote().orElseThrow().settings().orElseThrow());
                case CONFLICT -> {
                    conflict = result.remote().orElseThrow();
                    boolean valid = conflict.settings().isPresent();
                    show(new Status(State.CONFLICT, valid
                            ? "Le preferenze qui e nel cloud sono diverse. Scegli quali tenere."
                            : "Le preferenze nel cloud non sono valide, oppure vengono da una versione più recente di "
                            + "Tessera. Puoi sostituirle con quelle di questo computer.", valid));
                }
            }
        } catch (IOException e) {
            fail(e);
        }
    }

    private void download(SyncSettings current, Settings local, Settings remote) throws IOException {
        if (data.isEditing()) {
            conflict = null;
            show(Status.of(State.FAILED, "Ci sono preferenze nuove nel cloud. Per riceverle, salva o annulla le "
                    + "modifiche nelle schede Preferenze e Colori"));
            return;
        }
        if (!data.settings().equals(local)) {
            // The user changed them in the meantime. The next time, they will be compared again.
            conflict = null;
            show(Status.of(State.FAILED, "Le preferenze sono cambiate durante la sincronizzazione: verrà ripetuta"));
            return;
        }
        store.backUp(local);
        data.apply(remote);
        store.setLast(current.place(), remote);
        done("Preferenze ricevute dal cloud");
    }

    private void done(String message) {
        conflict = null;
        show(Status.of(State.DONE, message));
    }

    private void fail(Exception error) {
        // The cause could contain addresses, so only its type is logged.
        LOG.warn("Synchronization failed: {}", error.getClass().getSimpleName());
        conflict = null;
        refused = error instanceof SyncException known && known.kind() == Kind.REFUSED;
        var message = error instanceof IOException && error.getMessage() != null
                ? error.getMessage() : "Sincronizzazione non riuscita";
        show(Status.of(State.FAILED, message + (refused
                ? ". Per non bloccare l'account, la sincronizzazione automatica è sospesa" : "")));
    }

    private void show(Status changed) {
        if (!changed.equals(status)) {
            status = changed;
            onChange.run();
        }
    }

    @Override
    public void close() {
        closed = true;
        generation++;
    }
}
