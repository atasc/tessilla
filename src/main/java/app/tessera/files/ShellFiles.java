package app.tessera.files;

import org.apache.sshd.client.channel.ChannelExec;
import org.apache.sshd.client.channel.ClientChannelEvent;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.core.CoreModuleProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Files handled by the commands of a remote shell, and transferred with {@code scp} inside that same
 * shell. A command like {@code sudo su -} can start the shell as another user, which is not possible
 * with a separate {@code scp} or with SFTP. Needs GNU find and coreutils, and {@code scp}.
 *
 * <p>The shell has no terminal. Every command is sent as one unit that the shell reads before it
 * runs anything, and data for {@code scp} is sent only after {@code scp} has the input for itself:
 * some shells read ahead, and would otherwise take that data. Each answer ends with a random
 * token, so neither a welcome text nor a file name can be taken for the end of an answer.
 *
 * <p>A command that receives data always ends with {@code || exit}. If it stopped before the end,
 * the shell would otherwise run the rest of the data as commands, possibly as root.
 */
final class ShellFiles implements RemoteFiles {

    private static final Logger LOG = LoggerFactory.getLogger(ShellFiles.class);
    private static final Duration OPEN_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration START_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration CLOSE_TIMEOUT = Duration.ofSeconds(2);
    private static final int MAX_ANSWER_BYTES = 64 * 1024 * 1024;
    private static final int MAX_LINE_BYTES = 64 * 1024;
    private static final int MAX_DETAIL = 300;
    /** Names checked with one command, so it does not become too long. */
    private static final int MAX_NAMES = 200;
    static final int COMMAND_NOT_FOUND = 127;
    /** Only a limit for what is forgotten. The program is needed to stop everything that a script started. */
    private static final String WITH_LIMIT = "timeout 604800 sh -c ";
    private static final int READ_CHUNK_BYTES = 4 * 1024 * 1024;
    private static final String STOP_IF_FAILED = " || exit 1";

    /** Type, permissions, size, time, owner and name. The name is last, since it can contain tabs. */
    private static final String FORMAT = "'%y\\t%m\\t%s\\t%T@\\t%u\\t%f\\0'";
    private static final int FIELDS = 6;

    private record Answer(byte[] output, int status) {

        boolean succeeded() {
            return status == 0;
        }

        String text() {
            return new String(output, UTF_8).strip();
        }

        /** For answers that are not a message. */
        Answer withoutOutput() {
            return new Answer(new byte[0], status);
        }
    }

    private record Entry(String type, int permissions, long size, Instant modified, String owner, String name) {
    }

    private final ChannelExec channel;
    private final InputStream input;
    private final OutputStream output;
    private final AtomicBoolean closed = new AtomicBoolean();
    /** Whether scp is using the shell. */
    private boolean transferring;

    private ShellFiles(ChannelExec channel) {
        this.channel = channel;
        this.input = new BufferedInputStream(channel.getInvertedOut(), 64 * 1024);
        this.output = channel.getInvertedIn();
    }

    /** @param command starts the shell, or an empty string for the usual one */
    static ShellFiles open(ClientSession session, String command) throws IOException {
        var files = start(session, command);
        try {
            files.checkCommands();
            return files;
        } catch (IOException | RuntimeException e) {
            files.close();
            throw e;
        }
    }

    /**
     * Opens a shell only for commands, which needs less from the server.
     *
     * @param sharesPaths whether the file operations use the same shell
     */
    static ServerShell openShell(ClientSession session, String command, boolean sharesPaths) throws IOException {
        var shell = start(session, command);
        return new ServerShell() {
            @Override
            public Output run(String script, List<String> arguments) throws IOException {
                return shell.runScript(script, arguments);
            }

            @Override
            public boolean sharesPaths() {
                return sharesPaths;
            }

            @Override
            public void close() {
                shell.close();
            }
        };
    }

    private static ShellFiles start(ClientSession session, String command) throws IOException {
        var channel = session.createExecChannel(command.isEmpty() ? "/bin/sh" : command);
        try {
            channel.setAgentForwarding(false);
            // Without an answer, a server that refuses would look like one that is only slow.
            CoreModuleProperties.REQUEST_EXEC_REPLY.set(channel, true);
            channel.open().verify(OPEN_TIMEOUT);
        } catch (IOException | RuntimeException e) {
            channel.close(true);
            throw new FilesException("Il server non ha aperto la shell per i file: " + e.getMessage(), e);
        }
        var files = new ShellFiles(channel);
        try {
            files.start(command);
            return files;
        } catch (IOException | RuntimeException e) {
            files.close();
            throw e;
        }
    }

    private void start(String command) throws IOException {
        var timedOut = new AtomicBoolean();
        var timer = Thread.ofVirtual().start(() -> {
            try {
                Thread.sleep(START_TIMEOUT);
                timedOut.set(true);
                channel.close(true);
            } catch (InterruptedException _) {
                // The shell has started.
            }
        });
        try {
            var token = token();
            // Whatever the shell is, from here on there is a standard one. Errors are part of the answers.
            send("echo " + token + "; exec /bin/sh 2>/dev/null\n");
            // The login scripts can write something first, even without ending the line.
            while (!readLine().endsWith(token)) {
                LOG.debug("Skipped a line written while the shell was starting");
            }
            perform("", "LC_ALL=C; export LC_ALL");
        } catch (IOException e) {
            throw startProblem(command, timedOut.get(), e);
        } finally {
            timer.interrupt();
        }
    }

    private void checkCommands() throws IOException {
        if (!run("command -v scp >/dev/null").succeeded()) {
            throw new FilesException("Sul server manca il comando scp: installalo, oppure usa SFTP per questo host");
        }
        if (!run("find / -maxdepth 0 -printf '' && command -v readlink >/dev/null").succeeded()) {
            throw new FilesException("Con SCP, sul server servono i comandi GNU (find e coreutils). "
                    + "Usa SFTP per questo host");
        }
    }

    /** Explains a failed start with what the command wrote among the errors. */
    private FilesException startProblem(String command, boolean timedOut, IOException cause) {
        var text = "";
        try {
            channel.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), CLOSE_TIMEOUT);
            var errors = channel.getInvertedErr();
            text = new String(errors.readNBytes(Math.min(errors.available(), MAX_LINE_BYTES)), UTF_8).strip();
        } catch (IOException | RuntimeException e) {
            LOG.debug("Could not read the errors of the shell", e);
        }
        var message = timedOut
                ? "La shell per i file non ha risposto in tempo"
                : "La shell per i file non si è avviata";
        if (!command.isEmpty()) {
            message += " (" + RemoteFile.visible(command) + ")";
        }
        if (!text.isEmpty()) {
            message += ": " + shorten(text.replace('\n', ' '));
        }
        if (text.contains("password is required") || text.contains("terminal is required")
                || text.contains("must have a tty")) {
            message += ". Qui sudo non può chiedere la password: sul server deve essere permesso senza (NOPASSWD)";
        }
        return new FilesException(message, cause);
    }

    // --- Commands ---

    @Override
    public String resolve(String path) throws IOException {
        var answer = run("readlink -evz -- " + quote(path));
        if (!answer.succeeded()) {
            throw explain(path, answer);
        }
        var bytes = answer.output();
        int end = bytes.length > 0 && bytes[bytes.length - 1] == 0 ? bytes.length - 1 : bytes.length;
        var resolved = decode(bytes, 0, end).orElseThrow(() -> new FilesException("Il percorso non è in UTF-8"));
        if (!resolved.startsWith("/")) {
            throw new FilesException("Il server ha dato un percorso non valido");
        }
        return resolved;
    }

    @Override
    public List<RemoteFile> list(String folder) throws IOException {
        // With the dot, the folder can also be a link.
        var start = quote(RemoteFiles.join(absolute(folder), "."));
        // The second list has the targets of the links. A broken link is still a link there.
        var command = "find " + start + " -mindepth 1 -maxdepth 1 -printf " + FORMAT + " 2>/dev/null; s=$?; "
                + "printf '\\0'; find -L " + start + " -mindepth 1 -maxdepth 1 -xtype l -printf " + FORMAT
                + " 2>/dev/null; (exit $s)";
        var answer = run(command);
        if (!answer.succeeded()) {
            // A file deleted in the meantime is also an error, so a second attempt can work. An
            // incomplete list is never used: a download would silently leave files out.
            answer = run(command);
        }
        if (!answer.succeeded()) {
            var problem = run("ls -a -- " + start + " >/dev/null");
            throw explain(folder, problem.succeeded() ? answer.withoutOutput() : problem);
        }
        return describe(answer.output(), folder);
    }

    @Override
    public Optional<RemoteFile> find(String path) throws IOException {
        var target = quote(absolute(path));
        var answer = run("find " + target + " -maxdepth 0 -printf " + FORMAT + " && printf '\\0' && find -L "
                + target + " -maxdepth 0 -xtype l -printf " + FORMAT);
        if (!answer.succeeded()) {
            if (answer.text().endsWith("No such file or directory")) {
                return Optional.empty();
            }
            throw explain(path, answer);
        }
        var found = describe(answer.output(), RemoteFiles.parentOf(path));
        if (found.size() != 1) {
            throw new FilesException("Nome non valido: " + RemoteFile.visible(path));
        }
        return Optional.of(found.getFirst());
    }

    @Override
    public List<String> findExisting(String folder, List<String> names) throws IOException {
        var existing = new ArrayList<String>();
        for (int start = 0; start < names.size(); start += MAX_NAMES) {
            findTogether(folder, names.subList(start, Math.min(names.size(), start + MAX_NAMES)), existing);
        }
        return existing;
    }

    private void findTogether(String folder, List<String> names, List<String> existing) throws IOException {
        // Inside the folder, or a folder that cannot be opened would look empty. The second test is
        // for broken links. All this is part of the shell, so the length of the command has no limit.
        var command = new StringBuilder("(cd -- " + quote(absolute(folder)) + " && for f in");
        for (var name : names) {
            command.append(' ').append(quote("./" + name));
        }
        var answer = run(command + "; do if [ -e \"$f\" ] || [ -L \"$f\" ]; then printf 1; else printf 0; fi; done)");
        var found = answer.text();
        if (answer.succeeded() && found.length() == names.size()) {
            for (int i = 0; i < names.size(); i++) {
                if (found.charAt(i) == '1') {
                    existing.add(names.get(i));
                }
            }
            return;
        }
        // One at a time, which also explains the problem.
        for (var name : names) {
            if (find(RemoteFiles.join(folder, name)).isPresent()) {
                existing.add(name);
            }
        }
    }

    @Override
    public void makeFolder(String path) throws IOException {
        perform(path, "mkdir -- " + quote(absolute(path)));
    }

    @Override
    public void makeFile(String path) throws IOException {
        var target = quote(absolute(path));
        // Even with -C, some shells open what is not a regular file: with a pipe, they would wait forever.
        perform(path, "if [ -e " + target + " ] || [ -L " + target + " ]; then echo ': File exists'; (exit 1); "
                + "else (set -C; : > " + target + "); fi");
    }

    @Override
    public void move(RemoteFile file, String target) throws IOException {
        if (target.equals(file.path())) {
            return;
        }
        if (find(target).isPresent()) {
            throw new FilesException("Esiste già: " + RemoteFile.visible(target));
        }
        var source = quote(absolute(file.path()));
        // Some versions report a success even when they leave an existing file alone.
        perform(file.path(), "mv -nT -- " + source + " " + quote(absolute(target))
                + " && [ ! -e " + source + " ] && [ ! -L " + source + " ]");
    }

    @Override
    public void delete(RemoteFile file) throws IOException {
        var path = absolute(file.path());
        if (!path.endsWith("/" + file.name())) {
            throw new FilesException("Nome non valido: " + file.label());
        }
        perform(path, (file.folder() && !file.link() ? "rm -rf -- " : "rm -f -- ") + quote(path));
    }

    @Override
    public void setPermissions(String path, int permissions) throws IOException {
        perform(path, "chmod " + Integer.toOctalString(permissions & PERMISSION_BITS) + " -- " + quote(absolute(path)));
    }

    @Override
    public void setModified(String path, Instant modified) throws IOException {
        if (!run("touch -c -m -d @" + modified.getEpochSecond() + " -- " + quote(absolute(path))).succeeded()) {
            LOG.debug("The server did not set the time of a file");
        }
    }

    @Override
    public void changePermissions(RemoteFile file, int permissions, boolean contents) throws IOException {
        RemoteFiles.checkNotLink(file);
        var path = quote(absolute(file.path()));
        var wanted = Integer.toOctalString(permissions & PERMISSION_BITS);
        if (!contents || !file.folder()) {
            // Five digits set exactly these bits, so the special ones must be read first.
            perform(file.path(), "m=$(stat -c %a -- " + path + ") && chmod $(printf '%05o' $(( (0$m & 07000) | 0"
                    + wanted + " ))) -- " + path);
            return;
        }
        // Contents first, so the change can also close a folder. find does not follow links.
        perform(file.path(), "find " + path + " -depth -type f -exec chmod " + wanted + " {} + && find " + path
                + " -depth -type d -exec chmod "
                + Integer.toOctalString(RemoteFiles.forFolder(permissions & PERMISSION_BITS)) + " {} +");
    }

    @Override
    public void changeOwner(RemoteFile file, String owner, String group, boolean contents) throws IOException {
        RemoteFiles.checkNotLink(file);
        // With an empty group, "owner:" would mean the main group of that owner.
        var wanted = group.isEmpty() ? owner : owner + ":" + group;
        var answer = run("chown -h " + (contents && file.folder() ? "-R -P " : "") + "-- " + quote(wanted) + " "
                + quote(absolute(file.path())));
        if (!answer.succeeded()) {
            throw answer.text().contains("invalid user") || answer.text().contains("invalid group")
                    ? new FilesException("Sul server non esiste questo utente o gruppo: " + RemoteFile.visible(wanted))
                    : explain(file.path(), answer);
        }
    }

    @Override
    public void removeFolder(String path) throws IOException {
        perform(path, "rmdir -- " + quote(absolute(path)));
    }

    @Override
    public void remove(String path) throws IOException {
        perform(path, "rm -f -- " + quote(absolute(path)));
    }

    /** A hard link never replaces a file. Where links are not supported, a move must do. */
    @Override
    public void publish(String temporary, String target) throws IOException {
        var from = quote(absolute(temporary));
        var to = quote(absolute(target));
        perform(target, "if ln -T -- " + from + " " + to + " 2>/dev/null; then rm -f -- " + from
                + "; elif [ -e " + to + " ] || [ -L " + to + " ]; then echo 'File exists'; false"
                + "; else mv -nT -- " + from + " " + to + " && [ ! -e " + from + " ]; fi");
    }

    @Override
    public boolean canReplace() {
        return true;
    }

    /**
     * Keeps the owner if possible: a file replaced by root must still belong to, for example, the
     * user of a web server.
     */
    @Override
    public void publishOver(String temporary, String target) throws IOException {
        var from = quote(absolute(temporary));
        var to = quote(absolute(target));
        perform(target, "chown --reference=" + to + " -- " + from + " 2>/dev/null; mv -fT -- " + from + " " + to);
    }

    private List<RemoteFile> describe(byte[] output, String folder) throws FilesException {
        var own = new ArrayList<Entry>();
        var targets = new HashMap<String, Entry>();
        boolean links = false;
        for (int start = 0; start < output.length; ) {
            int end = start;
            while (end < output.length && output[end] != 0) {
                end++;
            }
            if (end == start) {
                links = true;
            } else {
                var entry = parse(output, start, end);
                if (entry.isPresent() && links) {
                    targets.put(entry.get().name(), entry.get());
                } else {
                    entry.ifPresent(own::add);
                }
            }
            start = end + 1;
        }
        return own.stream().map(entry -> {
            boolean link = entry.type().equals("l");
            var target = link ? targets.getOrDefault(entry.name(), entry) : entry;
            return new RemoteFile(entry.name(), RemoteFiles.join(folder, entry.name()), target.type().equals("d"),
                    link, target.type().equals("f"), target.size(), entry.modified(), target.permissions(),
                    entry.owner());
        }).toList();
    }

    /** Returns empty if the name is not safe, or could not be sent back as it is. */
    private static Optional<Entry> parse(byte[] output, int start, int end) throws FilesException {
        var text = decode(output, start, end);
        if (text.isEmpty()) {
            LOG.warn("The server sent a file name that is not in UTF-8, so it was left out");
            return Optional.empty();
        }
        var fields = text.get().split("\t", FIELDS);
        try {
            if (fields.length < FIELDS) {
                throw new NumberFormatException("Missing fields");
            }
            // The time has more decimals than Java can read.
            var seconds = fields[3].split("\\.", 2)[0];
            var entry = new Entry(fields[0], Integer.parseInt(fields[1], 8) & PERMISSION_BITS,
                    Long.parseLong(fields[2]), Instant.ofEpochSecond(Long.parseLong(seconds)), fields[4], fields[5]);
            RemoteFile.checkName(entry.name());
            return Optional.of(entry);
        } catch (NumberFormatException | java.time.DateTimeException e) {
            throw new FilesException("Il server ha risposto in un modo non previsto", e);
        } catch (IllegalArgumentException _) {
            LOG.warn("The server sent a file name that is not safe, so it was left out");
            return Optional.empty();
        }
    }

    // --- scp ---

    @Override
    public InputStream read(String path) throws IOException {
        var token = startTransfer("scp -f " + quote(absolute(path)));
        acknowledge();
        int type = peek();
        if (type != 'C') {
            throw scpProblem(path, token, type);
        }
        // C, permissions, size and name. The name was chosen here.
        var fields = readLine().split(" ", 3);
        long size;
        try {
            size = Long.parseLong(fields[1]);
            if (size < 0) {
                throw new NumberFormatException("Negative size");
            }
        } catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
            throw broken("Risposta di scp non valida", e);
        }
        acknowledge();
        return new Download(path, token, size);
    }

    @Override
    public OutputStream create(String path, long size) throws IOException {
        var target = quote(absolute(path));
        // With -C, the shell never opens a file that exists. scp then keeps these permissions.
        perform(path, "(umask 077; set -C; : > " + target + ")");
        var token = startTransfer("scp -t " + target + STOP_IF_FAILED);
        expectAcknowledgement(path, token);
        send("C0600 " + size + " file\n");
        expectAcknowledgement(path, token);
        return new Upload(path, token, size, true);
    }

    /** Returns when the shell has read the whole command, which then gets everything sent later. */
    private String startTransfer(String command) throws IOException {
        checkIdle();
        transferring = true;
        var ready = token();
        var token = token();
        send("echo " + ready + "; " + command + "; printf '\\n%s %s\\n' " + token + " $?\n");
        if (!readLine().equals(ready)) {
            throw broken("La shell per i file ha risposto in un modo non previsto", null);
        }
        return token;
    }

    /** scp cannot start from the middle of a file, so this reads it with one command for each piece. */
    @Override
    public InputStream read(String path, long offset) throws IOException {
        return new Pieces(absolute(path), offset);
    }

    private final class Pieces extends InputStream {

        private final String path;
        private long offset;
        private byte[] piece = new byte[0];
        private int position;

        private Pieces(String path, long offset) {
            this.path = path;
            this.offset = offset;
        }

        @Override
        public int read() throws IOException {
            var one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] bytes, int start, int length) throws IOException {
            if (length == 0) {
                return 0;
            }
            if (position == piece.length) {
                var answer = run("dd if=" + quote(path) + " bs=65536 iflag=skip_bytes,count_bytes,fullblock skip="
                        + offset + " count=" + READ_CHUNK_BYTES + " status=none 2>/dev/null");
                if (!answer.succeeded()) {
                    throw new FilesException("Impossibile leggere " + RemoteFile.visible(path));
                }
                piece = answer.output();
                position = 0;
                offset += piece.length;
                if (piece.length == 0) {
                    return -1;
                }
            }
            int count = Math.min(length, piece.length - position);
            System.arraycopy(piece, position, bytes, start, count);
            position += count;
            return count;
        }
    }

    @Override
    public OutputStream append(String path, long offset, long size) throws IOException {
        // head reads exactly this number of bytes, and never what comes next.
        var token = startTransfer("head -c " + size + " >> " + quote(absolute(path)) + STOP_IF_FAILED);
        return new Upload(path, token, size, false);
    }

    private void acknowledge() throws IOException {
        output.write(0);
        output.flush();
    }

    private void expectAcknowledgement(String path, String token) throws IOException {
        int type = peek();
        if (type != 0) {
            throw scpProblem(path, token, type);
        }
        input.read();
    }

    /** After an error the state of scp is not certain, so the channel is not used any more. */
    private FilesException scpProblem(String path, String token, int type) throws IOException {
        FilesException problem;
        if (type == 1 || type == 2) {
            input.read();
            problem = explain(path, new Answer(readLine().getBytes(UTF_8), 1));
        } else {
            problem = explain(path, type == '\n' ? readAnswer(token) : new Answer(new byte[0], 1));
        }
        abort();
        return problem;
    }

    /** Reads the end of the command that started scp. */
    private void finishScp(String path, String token) throws IOException {
        var answer = readAnswer(token);
        transferring = false;
        if (!answer.succeeded()) {
            throw explain(path, answer);
        }
    }

    private final class Download extends InputStream {

        private final String path;
        private final String token;
        private long remaining;
        private boolean finished;

        private Download(String path, String token, long size) {
            this.path = path;
            this.token = token;
            remaining = size;
        }

        @Override
        public int read() throws IOException {
            var one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            if (length == 0) {
                return 0;
            }
            if (remaining == 0) {
                finish();
                return -1;
            }
            int count = input.read(bytes, offset, (int) Math.min(length, remaining));
            if (count < 0) {
                throw lost();
            }
            remaining -= count;
            return count;
        }

        /** scp says only now if it could read the whole file. */
        private void finish() throws IOException {
            if (!finished) {
                expectAcknowledgement(path, token);
                acknowledge();
                finishScp(path, token);
                finished = true;
            }
        }

        @Override
        public void close() {
            if (!finished) {
                abort();
            }
        }
    }

    private final class Upload extends OutputStream {

        private final String path;
        private final String token;
        private final boolean scp;
        private long remaining;
        private boolean finished;

        private Upload(String path, String token, long size, boolean scp) {
            this.scp = scp;
            this.path = path;
            this.token = token;
            remaining = size;
        }

        @Override
        public void write(int value) throws IOException {
            write(new byte[]{(byte) value}, 0, 1);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            if (length > remaining) {
                throw changed();
            }
            output.write(bytes, offset, length);
            remaining -= length;
        }

        @Override
        public void close() throws IOException {
            if (finished) {
                return;
            }
            finished = true;
            if (remaining > 0) {
                throw changed();
            }
            output.flush();
            if (scp) {
                acknowledge();
                expectAcknowledgement(path, token);
                // Without this, scp would wait for another file, and the shell for scp.
                send("E\n");
                expectAcknowledgement(path, token);
            }
            finishScp(path, token);
        }

        /** scp waits for exactly the number of bytes it was told. */
        private IOException changed() {
            finished = true;
            abort();
            return new IOException("il file è cambiato, oppure l'invio si è fermato prima della fine");
        }
    }

    // --- Shell ---

    private void perform(String path, String command) throws IOException {
        var answer = run(command);
        if (!answer.succeeded()) {
            throw explain(path, answer);
        }
    }

    /** Runs a command without input, and returns everything it writes. */
    private Answer run(String command) throws IOException {
        checkIdle();
        var token = token();
        send("{ " + command + "; } </dev/null 2>&1; printf '\\n%s %s\\n' " + token + " $?\n");
        return readAnswer(token);
    }

    /**
     * Runs a script that stops if this channel closes. Nothing tells a script that nobody is waiting
     * for it any more, so another process waits for the end of the input, and then stops it together
     * with everything it started. That process must end before the next command is sent.
     */
    private ServerShell.Output runScript(String script, List<String> arguments) throws IOException {
        checkIdle();
        var token = token();
        var command = new StringBuilder("exec 3<&0; ").append(WITH_LIMIT).append(quote(script)).append(" sh");
        for (var argument : arguments) {
            command.append(' ').append(quote(argument));
        }
        send(command + " </dev/null 2>&1 3<&- & p=$!; (read -r x; kill $p) <&3 >/dev/null 2>&1 3<&- & w=$!; "
                + "exec 3<&-; wait $p; s=$?; kill $w 2>/dev/null; wait $w 2>/dev/null; "
                + "printf '\\n%s %s\\n' " + token + " $s\n");
        var answer = readAnswer(token);
        return new ServerShell.Output(answer.text(), answer.status());
    }

    private void checkIdle() {
        if (transferring) {
            throw new IllegalStateException("A transfer is using this channel");
        }
    }

    private void send(String text) throws IOException {
        output.write(text.getBytes(UTF_8));
        output.flush();
    }

    private int peek() throws IOException {
        input.mark(1);
        int value = input.read();
        if (value < 0) {
            throw lost();
        }
        input.reset();
        return value;
    }

    private String readLine() throws IOException {
        var line = new ByteArrayOutputStream();
        for (int value = input.read(); value != '\n'; value = input.read()) {
            if (value < 0) {
                throw lost();
            }
            if (line.size() >= MAX_LINE_BYTES) {
                throw broken("Il server ha inviato una riga troppo lunga", null);
            }
            line.write(value);
        }
        return line.toString(UTF_8);
    }

    /** Reads up to the line with the token and the status. */
    private Answer readAnswer(String token) throws IOException {
        var prefix = (token + " ").getBytes(UTF_8);
        var answer = new AnswerBuffer();
        while (true) {
            int value = input.read();
            if (value < 0) {
                throw lost();
            }
            if (value == '\n' && answer.lineStartsWith(prefix)) {
                return answer.toAnswer(prefix.length);
            }
            if (answer.size() >= MAX_ANSWER_BYTES) {
                throw broken("La risposta del server è troppo lunga", null);
            }
            answer.write(value);
        }
    }

    private static final class AnswerBuffer extends ByteArrayOutputStream {

        private int line;

        @Override
        public void write(int value) {
            super.write(value);
            if (value == '\n') {
                line = count;
            }
        }

        private boolean lineStartsWith(byte[] prefix) {
            return count - line > prefix.length
                    && Arrays.equals(buf, line, line + prefix.length, prefix, 0, prefix.length);
        }

        private Answer toAnswer(int prefix) throws FilesException {
            try {
                int status = Integer.parseInt(new String(buf, line + prefix, count - line - prefix, UTF_8));
                // The line with the token starts with its own line break.
                return new Answer(Arrays.copyOf(buf, Math.max(0, line - 1)), status);
            } catch (NumberFormatException e) {
                throw new FilesException("Il server ha risposto in un modo non previsto", e);
            }
        }
    }

    private IOException lost() {
        abort();
        return new FilesException("La shell per i file si è chiusa, oppure la connessione è stata persa");
    }

    private IOException broken(String message, Exception cause) {
        abort();
        return new FilesException(message, cause);
    }

    /** Ends at once. The shell and scp end too, because their input does. */
    private void abort() {
        closed.set(true);
        channel.close(false);
    }

    @Override
    public boolean isOpen() {
        return !closed.get() && channel.isOpen();
    }

    /** Tells the server first, so that the shell ends there too, but does not wait for it for long. */
    @Override
    public void close() {
        closed.set(true);
        channel.close(false);
        channel.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), CLOSE_TIMEOUT);
        channel.close(true);
    }

    // --- Text ---

    private static String token() {
        return "tessera-" + UUID.randomUUID();
    }

    /** Between single quotes, a shell leaves everything as it is. */
    static String quote(String text) {
        if (text.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Nome non valido");
        }
        return "'" + text.replace("'", "'\\''") + "'";
    }

    /** A relative path could look like an option. */
    private static String absolute(String path) throws FilesException {
        if (!path.startsWith("/")) {
            throw new FilesException("Il percorso deve iniziare con /: " + RemoteFile.visible(path));
        }
        return path;
    }

    private static Optional<String> decode(byte[] bytes, int start, int end) {
        try {
            return Optional.of(UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, start, end - start)).toString());
        } catch (CharacterCodingException _) {
            return Optional.empty();
        }
    }

    private static FilesException explain(String path, Answer answer) {
        return explain(path, new ServerShell.Output(answer.text(), answer.status()));
    }

    static FilesException explain(String path, ServerShell.Output answer) {
        var name = RemoteFile.visible(path);
        var text = answer.text();
        if (answer.status() == COMMAND_NOT_FOUND) {
            return new FilesException("Sul server manca un comando necessario: " + shorten(text));
        }
        // The shell was told to use English, and the reason is at the end.
        var reason = text.substring(text.lastIndexOf(':') + 1).strip();
        return new FilesException(switch (reason) {
            case "Permission denied", "Operation not permitted" -> "Permesso negato: " + name;
            case "No such file or directory" -> "Non esiste: " + name;
            case "File exists", "cannot overwrite existing file" -> "Esiste già: " + name;
            case "Directory not empty" -> "La cartella non è vuota: " + name;
            case "Not a directory" -> "Non è una cartella: " + name;
            case "No space left on device", "Disk quota exceeded" -> "Spazio esaurito sul server: " + name;
            case "Read-only file system" -> "Sul server questo disco è in sola lettura: " + name;
            default -> "Operazione non riuscita sul server: " + name
                    + (reason.isEmpty() ? "" : " (" + shorten(reason) + ")");
        });
    }

    static String shorten(String text) {
        var visible = RemoteFile.visible(text);
        return visible.length() <= MAX_DETAIL ? visible : visible.substring(0, MAX_DETAIL) + "…";
    }
}
