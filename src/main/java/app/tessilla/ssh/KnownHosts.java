package app.tessilla.ssh;

import app.tessilla.storage.OwnerOnly;
import app.tessilla.storage.PrivateFile;
import org.apache.sshd.client.config.hosts.KnownHostHashValue;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.config.keys.PublicKeyEntry;
import org.apache.sshd.common.config.keys.PublicKeyEntryResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.util.*;
import java.util.regex.Pattern;

import static app.tessilla.i18n.Texts.tr;

/**
 * Host keys in OpenSSH format. Only the user's file is changed; the others are only read.
 * Host certificates are not supported, so {@code @cert-authority} lines are ignored.
 */
public final class KnownHosts {

  /**
   * What is known about the key shown by a host.
   */
  public enum Verdict {
    TRUSTED,
    /**
     * Nothing is known about the host.
     */
    UNKNOWN,
    /**
     * The host is known, but with other keys. A key of a new type counts as different too.
     */
    CHANGED,
    REVOKED
  }

  private record Entry(PublicKey key, boolean revoked) {
  }

  /**
   * A line about some hosts. Names are compared as OpenSSH does. SSHD does it in another way, and
   * for example it does not apply {@code @revoked *} to ports other than the default one.
   */
  private record Line(String names, String key, boolean revoked) {

    /**
     * Empty for comments, for lines that are not valid and for the ones that are not supported.
     */
    private static Optional<Line> parse(String text) {
      var fields = text.strip().split("\\s+", 2);
      boolean marked = fields[0].startsWith("@");
      if (fields[0].startsWith("#") || marked && !fields[0].equals("@revoked")) {
        return Optional.empty();
      }
      var parts = (marked ? fields.length < 2 ? "" : fields[1] : text.strip()).split("\\s+", 2);
      return parts.length < 2 || !parts[1].matches("\\S+\\s+\\S.*")
          ? Optional.empty()
          : Optional.of(new Line(parts[0], parts[1], marked));
    }

    private boolean isFor(SshHost host) {
      if (names.startsWith("|")) {
        return KnownHostHashValue.parse(names).isHostMatch(host.host(), host.port());
      }
      boolean found = false;
      for (var name : names.split(",")) {
        boolean excluded = name.startsWith("!");
        if (matches(excluded ? name.substring(1) : name, host.address())) {
          if (excluded) {
            return false;
          }
          found = true;
        }
      }
      return found;
    }

    private static boolean matches(String pattern, String address) {
      if (pattern.indexOf('*') < 0 && pattern.indexOf('?') < 0) {
        // Almost every name is like this one, and then no expression is built nor compiled.
        return equalsAsciiIgnoreCase(pattern, address);
      }
      var expression = new StringBuilder();
      for (int index = 0; index < pattern.length(); index++) {
        var character = pattern.charAt(index);
        switch (character) {
          case '*' -> expression.append(".*");
          case '?' -> expression.append('.');
          default -> expression.append(Pattern.quote(String.valueOf(character)));
        }
      }
      return Pattern.compile(expression.toString(), Pattern.CASE_INSENSITIVE).matcher(address).matches();
    }

    /**
     * As the expression above, which folds the case of ASCII letters only, like OpenSSH.
     * {@link String#equalsIgnoreCase} would also fold others, such as the Kelvin sign and "k",
     * and would accept a name that the expression refuses.
     */
    private static boolean equalsAsciiIgnoreCase(String pattern, String address) {
      if (pattern.length() != address.length()) {
        return false;
      }
      for (int index = 0; index < pattern.length(); index++) {
        if (asciiLower(pattern.charAt(index)) != asciiLower(address.charAt(index))) {
          return false;
        }
      }
      return true;
    }

    private static char asciiLower(char character) {
      return character >= 'A' && character <= 'Z' ? (char) (character - 'A' + 'a') : character;
    }
  }

  private static final Logger LOG = LoggerFactory.getLogger(KnownHosts.class);

  /**
   * Comments may use any encoding. This one keeps every byte, and no decoding error can hide a line.
   */
  private static final Charset ENCODING = StandardCharsets.ISO_8859_1;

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
    if (isRevoked(entries, key)) {
      return Verdict.REVOKED;
    }
    var valid = validKeys(entries);
    if (valid.isEmpty()) {
      return Verdict.UNKNOWN;
    }
    return valid.stream().anyMatch(known -> KeyUtils.compareKeys(known, key))
        ? Verdict.TRUSTED
        : Verdict.CHANGED;
  }

  /**
   * Types of the valid keys known for a host, used to ask the server for one of them.
   */
  public synchronized Set<String> keyTypes(SshHost host) throws IOException {
    var types = new HashSet<String>();
    for (var entry : entriesFor(host)) {
      if (!entry.revoked()) {
        types.add(KeyUtils.getCanonicalKeyType(KeyUtils.getKeyType(entry.key())));
      }
    }
    return types;
  }

  /**
   * Trusts a key. Fails if the host got a different key in the meantime.
   */
  public synchronized void add(SshHost host, PublicKey key) throws IOException {
    switch (check(host, key)) {
      case TRUSTED -> {
      }
      case CHANGED, REVOKED -> throw new IOException("The host key changed while waiting for an answer");
      case UNKNOWN -> append(line(host, key));
    }
  }

  private void append(String line) throws IOException {
    var directory = userFile.toAbsolutePath().getParent();
    if (!Files.exists(directory)) {
      Files.createDirectories(directory,
          OwnerOnly.directory());
    }
    try (var file = FileChannel.open(userFile,
        Set.of(StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE),
        OwnerOnly.file());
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

  /**
   * Valid keys known for a host.
   */
  public synchronized List<PublicKey> keys(SshHost host) throws IOException {
    return validKeys(entriesFor(host));
  }

  /**
   * Where {@link #replace} saves the previous contents. Not the name used by {@code ssh-keygen}.
   */
  public Path backupFile() {
    return userFile.resolveSibling(userFile.getFileName() + ".tessilla-backup");
  }

  /**
   * Explains to the user why {@link #replace} cannot change the keys of a host, if so.
   */
  public synchronized Optional<String> replaceProblem(SshHost host) throws IOException {
    for (var file : readOnlyFiles) {
      int number = 0;
      for (var line : lines(read(file))) {
        number++;
        if (isValidFor(line, host)) {
          return Optional.of(tr("knownHosts.systemFile", number, file));
        }
      }
    }
    try {
      without(read(userFile), host);
      return Optional.empty();
    } catch (SharedLineException e) {
      return Optional.of(e.getMessage());
    }
  }

  /**
   * Replaces every key of a host, at its port only, with one that the user checked. The other
   * lines do not change. Fails, without changing the file, if the result would not be certain.
   *
   * @param expected the keys that the user saw as the known ones
   */
  public synchronized void replace(SshHost host, List<PublicKey> expected, PublicKey key) throws IOException {
    var problem = replaceProblem(host);
    if (problem.isPresent()) {
      throw new IOException(problem.get());
    }
    try (var file = FileChannel.open(userFile, StandardOpenOption.READ, StandardOpenOption.WRITE);
         var _ = file.lock()) {
      // Opening and closing the file again would release the lock, so it is read from here.
      var before = readAll(file);
      var entries = parse(before, userFile, host);
      for (var other : readOnlyFiles) {
        entries.addAll(parse(read(other), other, host));
      }
      if (isRevoked(entries, key)) {
        throw new IOException(tr("knownHosts.revoked"));
      }
      var current = validKeys(entries);
      if (!current.isEmpty() && current.stream().allMatch(known -> KeyUtils.compareKeys(known, key))) {
        // Already replaced, for example from another pane.
        return;
      }
      if (!sameKeys(current, expected)) {
        throw new IOException(tr("knownHosts.keysChanged"));
      }
      var kept = without(before, host);
      var after = kept + (kept.isEmpty() || kept.endsWith("\n") ? "" : "\n") + line(host, key);
      var result = validKeys(parse(after, userFile, host));
      if (result.size() != 1 || !KeyUtils.compareKeys(result.getFirst(), key)) {
        throw new IOException(tr("knownHosts.wrongResult"));
      }
      PrivateFile.replace(backupFile(), before.getBytes(ENCODING));
      // OpenSSH does not use locks.
      if (!read(userFile).equals(before)) {
        throw new IOException(tr("knownHosts.fileChanged"));
      }
      PrivateFile.replace(userFile, after.getBytes(ENCODING));
    }
  }

  /**
   * Removes every key of a host, at its port only, so that the next connection asks to trust the key
   * it receives, like {@code ssh-keygen -R}. The other lines do not change, and the previous contents
   * are saved in the {@linkplain #backupFile() backup}. Fails, without changing the file, if the
   * result would not be certain.
   *
   * @param expected the keys that the user saw as the known ones
   */
  public synchronized void remove(SshHost host, List<PublicKey> expected) throws IOException {
    var problem = replaceProblem(host);
    if (problem.isPresent()) {
      throw new IOException(problem.get());
    }
    try (var file = FileChannel.open(userFile, StandardOpenOption.READ, StandardOpenOption.WRITE);
         var _ = file.lock()) {
      var before = readAll(file);
      var current = validKeys(parse(before, userFile, host));
      if (current.isEmpty()) {
        // Already removed, for example from another pane.
        return;
      }
      if (!sameKeys(current, expected)) {
        throw new IOException(tr("knownHosts.keysChanged"));
      }
      var after = without(before, host);
      if (!parse(after, userFile, host).stream().filter(entry -> !entry.revoked()).toList().isEmpty()) {
        throw new IOException(tr("knownHosts.wrongResult"));
      }
      PrivateFile.replace(backupFile(), before.getBytes(ENCODING));
      if (!read(userFile).equals(before)) {
        throw new IOException(tr("knownHosts.fileChanged"));
      }
      PrivateFile.replace(userFile, after.getBytes(ENCODING));
    }
  }

  /**
   * The command of OpenSSH that removes the keys of a host from this file.
   */
  public String removeCommand(SshHost host) {
    var address = host.address();
    var name = address.matches("[A-Za-z0-9._:-]+") ? address : "'" + address + "'";
    var standard = Path.of(System.getProperty("user.home"), ".ssh", "known_hosts");
    return "ssh-keygen -R " + name + (userFile.toAbsolutePath().equals(standard) ? ""
        : " -f '" + userFile.toAbsolutePath() + "'");
  }

  /**
   * A line that also applies to hosts that cannot be listed.
   */
  private static final class SharedLineException extends IOException {

    private SharedLineException(String message) {
      super(message);
    }
  }

  /**
   * Removes a host, at its port only, from the lines of valid keys. Also when the type of key is not supported.
   */
  private String without(String contents, SshHost host) throws SharedLineException {
    var result = new StringBuilder();
    int number = 0;
    for (var line : lines(contents)) {
      number++;
      if (!isValidFor(line, host)) {
        result.append(line);
        continue;
      }
      var start = line.length() - line.stripLeading().length();
      var names = line.stripLeading().split("\\s", 2)[0];
      if (names.startsWith("|")) {
        // A hashed line has only one name.
        continue;
      }
      var all = List.of(names.split(","));
      var others = all.stream().filter(name -> !name.equalsIgnoreCase(host.address())).toList();
      if (others.size() == all.size() || all.stream().anyMatch(name -> name.matches(".*[*?!].*"))) {
        throw new SharedLineException(tr("knownHosts.sharedLine", number, userFile));
      }
      if (!others.isEmpty()) {
        result.append(line, 0, start).append(String.join(",", others))
            .append(line.substring(start + names.length()));
      }
    }
    return result.toString();
  }

  private static String line(SshHost host, PublicKey key) {
    return host.address() + " " + PublicKeyEntry.toString(key) + "\n";
  }

  private static boolean isRevoked(List<Entry> entries, PublicKey key) {
    return entries.stream().anyMatch(entry -> entry.revoked() && KeyUtils.compareKeys(entry.key(), key));
  }

  private static List<PublicKey> validKeys(List<Entry> entries) {
    return entries.stream().filter(entry -> !entry.revoked()).map(Entry::key).toList();
  }

  private static boolean sameKeys(List<PublicKey> first, List<PublicKey> second) {
    return containsAll(first, second) && containsAll(second, first);
  }

  private static boolean containsAll(List<PublicKey> keys, List<PublicKey> others) {
    return others.stream().allMatch(other -> keys.stream().anyMatch(key -> KeyUtils.compareKeys(key, other)));
  }

  private List<Entry> entriesFor(SshHost host) throws IOException {
    var entries = parse(read(userFile), userFile, host);
    for (var file : readOnlyFiles) {
      entries.addAll(parse(read(file), file, host));
    }
    return entries;
  }

  private static String read(Path file) throws IOException {
    return Files.exists(file) ? new String(Files.readAllBytes(file), ENCODING) : "";
  }

  private static String readAll(FileChannel file) throws IOException {
    var bytes = ByteBuffer.allocate(Math.toIntExact(file.size()));
    while (bytes.hasRemaining()) {
      if (file.read(bytes, bytes.position()) < 0) {
        throw new IOException(tr("knownHosts.fileChanged"));
      }
    }
    return new String(bytes.array(), ENCODING);
  }

  /**
   * The lines, each with its own ending.
   */
  private static List<String> lines(String contents) {
    return contents.isEmpty() ? List.of() : List.of(contents.split("(?<=\n)"));
  }

  private static List<Entry> parse(String contents, Path file, SshHost host) {
    var entries = new ArrayList<Entry>();
    int number = 0;
    for (var text : lines(contents)) {
      number++;
      try {
        var line = Line.parse(text).filter(found -> found.isFor(host));
        if (line.isPresent()) {
          var key = PublicKeyEntry.parsePublicKeyEntry(line.get().key())
              .resolvePublicKey(null, Map.of(), PublicKeyEntryResolver.FAILING);
          entries.add(new Entry(key, line.get().revoked()));
        }
      } catch (IOException | GeneralSecurityException | RuntimeException e) {
        LOG.warn("Ignoring line {} of {}: {}", number, file, e.getClass().getSimpleName());
      }
    }
    return entries;
  }

  /**
   * Whether a line trusts a key for this host, even if the type of the key is not supported.
   */
  private static boolean isValidFor(String text, SshHost host) {
    try {
      return Line.parse(text).filter(line -> !line.revoked() && line.isFor(host)).isPresent();
    } catch (RuntimeException _) {
      // The hash is not valid.
      return false;
    }
  }
}
