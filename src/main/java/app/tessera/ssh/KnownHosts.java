package app.tessera.ssh;

import org.apache.sshd.client.config.hosts.KnownHostEntry;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.config.keys.PublicKeyEntry;
import org.apache.sshd.common.config.keys.PublicKeyEntryResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Host keys in OpenSSH format. New keys are added to the user's file; the others are only read.
 * Host certificates are not supported, so {@code @cert-authority} lines are ignored.
 */
public final class KnownHosts {

    /** What is known about the key shown by a host. */
    public enum Verdict {
        TRUSTED,
        /** Nothing is known about the host. */
        UNKNOWN,
        /** The host is known, but with other keys. A key of a new type counts as different too. */
        CHANGED,
        REVOKED
    }

    private record Entry(KnownHostEntry host, PublicKey key) {

        private boolean revoked() {
            return "revoked".equals(host.getMarker());
        }
    }

    private static final Logger LOG = LoggerFactory.getLogger(KnownHosts.class);

    private final Path userFile;
    private final List<Path> readOnlyFiles;

    public KnownHosts(Path userFile, List<Path> readOnlyFiles) {
        this.userFile = userFile;
        this.readOnlyFiles = List.copyOf(readOnlyFiles);
    }

    public Path userFile() {
        return userFile;
    }

    public synchronized Verdict check(SshHost host, PublicKey key) throws IOException {
        var entries = entriesFor(host);
        if (entries.stream().anyMatch(entry -> entry.revoked() && KeyUtils.compareKeys(entry.key(), key))) {
            return Verdict.REVOKED;
        }
        var valid = entries.stream().filter(entry -> !entry.revoked()).toList();
        if (valid.isEmpty()) {
            return Verdict.UNKNOWN;
        }
        return valid.stream().anyMatch(entry -> KeyUtils.compareKeys(entry.key(), key))
                ? Verdict.TRUSTED
                : Verdict.CHANGED;
    }

    /** Types of the valid keys known for a host, used to ask the server for one of them. */
    public synchronized Set<String> keyTypes(SshHost host) throws IOException {
        var types = new HashSet<String>();
        for (var entry : entriesFor(host)) {
            if (!entry.revoked()) {
                types.add(KeyUtils.getCanonicalKeyType(KeyUtils.getKeyType(entry.key())));
            }
        }
        return types;
    }

    /** Trusts a key. Fails if the host got a different key in the meantime. */
    public synchronized void add(SshHost host, PublicKey key) throws IOException {
        switch (check(host, key)) {
            case TRUSTED -> { }
            case CHANGED, REVOKED -> throw new IOException("The host key changed while waiting for an answer");
            case UNKNOWN -> append(host.address() + " " + PublicKeyEntry.toString(key) + "\n");
        }
    }

    private void append(String line) throws IOException {
        var directory = userFile.toAbsolutePath().getParent();
        if (!Files.exists(directory)) {
            Files.createDirectories(directory,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        }
        try (var file = FileChannel.open(userFile,
                Set.of(StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
             var _ = file.lock()) {
            long size = file.size();
            var last = ByteBuffer.allocate(1);
            boolean endsWithNewline = size == 0 || (file.read(last, size - 1) == 1 && last.get(0) == '\n');
            var bytes = ByteBuffer.wrap((endsWithNewline ? line : "\n" + line).getBytes(StandardCharsets.UTF_8));
            file.position(size);
            while (bytes.hasRemaining()) {
                file.write(bytes);
            }
            file.force(true);
        }
    }

    private List<Entry> entriesFor(SshHost host) throws IOException {
        var entries = new ArrayList<Entry>();
        readInto(entries, userFile, host);
        for (var file : readOnlyFiles) {
            readInto(entries, file, host);
        }
        return entries;
    }

    private static void readInto(List<Entry> entries, Path file, SshHost host) throws IOException {
        if (!Files.exists(file)) {
            return;
        }
        int number = 0;
        // Comments may use any encoding, and a decoding error must not hide the other lines.
        for (var line : Files.readAllLines(file, StandardCharsets.ISO_8859_1)) {
            number++;
            if (line.isBlank() || line.stripLeading().startsWith("#")) {
                continue;
            }
            try {
                var entry = KnownHostEntry.parseKnownHostEntry(line.strip());
                if (entry == null || "cert-authority".equals(entry.getMarker())
                        || !entry.isHostMatch(host.host(), host.port())) {
                    continue;
                }
                var key = entry.getKeyEntry().resolvePublicKey(null, Map.of(), PublicKeyEntryResolver.FAILING);
                entries.add(new Entry(entry, key));
            } catch (IOException | GeneralSecurityException | RuntimeException e) {
                LOG.warn("Ignoring line {} of {}: {}", number, file, e.getClass().getSimpleName());
            }
        }
    }
}
