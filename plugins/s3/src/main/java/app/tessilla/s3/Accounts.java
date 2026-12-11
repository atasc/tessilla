package app.tessilla.s3;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The accounts, in a file that only its owner can read, because it can hold secret keys. Use on one
 * thread at a time.
 */
final class Accounts {

  /**
   * Writes the file so that only its owner can read it.
   */
  interface Writer {
    void write(Path file, byte[] contents) throws IOException;
  }

  private static final Logger LOG = LoggerFactory.getLogger(Accounts.class);
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private final Path file;
  private final Writer writer;
  private List<Account> accounts;

  Accounts(Path file, Writer writer) {
    this.file = file;
    this.writer = writer;
  }

  /**
   * The accounts in the order the user left them. A file that cannot be read gives none.
   */
  synchronized List<Account> all() {
    if (accounts == null) {
      accounts = read();
    }
    return List.copyOf(accounts);
  }

  synchronized Optional<Account> find(String id) {
    return all().stream().filter(account -> account.id().equals(id)).findFirst();
  }

  synchronized void save(List<Account> changed) throws IOException {
    var root = MAPPER.createObjectNode();
    root.put("version", 1);
    var list = root.putArray("accounts");
    for (var account : changed) {
      list.addObject()
          .put("id", account.id())
          .put("name", account.name())
          .put("endpoint", account.endpoint())
          .put("region", account.region())
          .put("profile", account.profile())
          .put("accessKey", account.accessKey())
          .put("secretKey", account.secretKey())
          .put("bucket", account.bucket())
          .put("pathStyle", account.pathStyle());
    }
    writer.write(file, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root)
        .getBytes(StandardCharsets.UTF_8));
    accounts = new ArrayList<>(changed);
  }

  private List<Account> read() {
    var read = new ArrayList<Account>();
    if (!Files.exists(file)) {
      return read;
    }
    try {
      for (var node : MAPPER.readTree(Files.readString(file)).path("accounts")) {
        read.add(new Account(text(node, "id"), text(node, "name"), text(node, "endpoint"), text(node, "region"),
            text(node, "profile"), text(node, "accessKey"), text(node, "secretKey"), text(node, "bucket"),
            node.path("pathStyle").asBoolean(false)));
      }
    } catch (IOException | JacksonException e) {
      LOG.warn("Could not read the accounts of S3", e);
    }
    return read;
  }

  private static String text(JsonNode node, String name) {
    var value = node.path(name);
    return value.isString() ? value.asString() : "";
  }
}
