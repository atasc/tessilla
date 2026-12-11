package app.tessilla.s3;

import app.tessilla.plugin.api.FileItem;
import app.tessilla.testing.Fx;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.time.Clock;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The buckets as folders, against a fake S3 that checks every signature.
 */
@Timeout(60)
class S3ConnectionTest {

  private FakeS3 s3;
  private S3Connection connection;

  @BeforeEach
  void start() throws IOException {
    s3 = new FakeS3();
    s3.bucket("dati");
    s3.put("dati", "leggimi.txt", "ciao");
    s3.put("dati", "foto/mare.jpg", "onde");
    s3.put("dati", "foto/2024/neve.jpg", "fiocchi");
    s3.put("dati", "vuota/", "");
    s3.bucket("archivio");
    connection = connect(FakeS3.SECRET_KEY, "");
  }

  @AfterEach
  void stop() {
    connection.close();
    s3.close();
  }

  private S3Connection connect(String secret, String bucket) {
    var account = new Account("", "Prova", s3.endpoint(), FakeS3.REGION, "", FakeS3.ACCESS_KEY, secret, bucket, true);
    return new S3Connection(new S3Client(account.endpoint(), true, new Credentials(FakeS3.ACCESS_KEY, secret, ""),
        FakeS3.REGION, new ConcurrentHashMap<>(), Clock.systemUTC()), account);
  }

  private static List<String> names(List<FileItem> items) {
    return items.stream().map(item -> item.name() + (item.folder() ? "/" : "")).toList();
  }

  @Test
  void showsBucketsFoldersAndFiles() throws IOException {
    assertEquals("/", connection.home());
    assertEquals(List.of("archivio/", "dati/"), names(connection.list("/")));
    assertEquals(List.of("foto/", "vuota/", "leggimi.txt"), names(connection.list("/dati")));
    var photos = connection.list("/dati/foto/");
    assertEquals(List.of("2024/", "mare.jpg"), names(photos));
    assertEquals("/dati/foto/mare.jpg", photos.get(1).path());
    assertEquals(4, photos.get(1).size());
    // The object that keeps an empty folder is not shown inside it.
    assertEquals(List.of(), connection.list("/dati/vuota"));
    assertThrows(IOException.class, () -> connection.list("/dati/nessuna"));
  }

  @Test
  void readsEveryPage() throws IOException {
    s3.pageSize = 2;
    for (int i = 0; i < 7; i++) {
      s3.put("archivio", "f" + i, "x");
    }
    assertEquals(7, connection.list("/archivio").size());
    assertTrue(s3.requests.stream().filter(request -> request.startsWith("GET bucket")).count() >= 4);
  }

  @Test
  void findsFilesFoldersAndBuckets() throws IOException {
    var file = connection.find("/dati/foto/mare.jpg").orElseThrow();
    assertFalse(file.folder());
    assertEquals(4, file.size());
    assertTrue(connection.find("/dati/foto").orElseThrow().folder());
    assertTrue(connection.find("/dati/vuota").orElseThrow().folder());
    assertTrue(connection.find("/dati").orElseThrow().folder());
    assertTrue(connection.find("/dati/niente").isEmpty());
    assertTrue(connection.find("/inesistente").isEmpty());
    assertTrue(connection.find("/").isEmpty());
  }

  @Test
  void keysWithAnyCharacter() throws IOException {
    var name = "una cartella/è+più & <altro>%20.txt";
    s3.put("dati", name, "strano");
    assertEquals(List.of("è+più & <altro>%20.txt"), names(connection.list("/dati/una cartella")));
    try (var input = connection.read("/dati/" + name, 0)) {
      assertEquals("strano", new String(input.readAllBytes(), UTF_8));
    }
    connection.move(connection.find("/dati/" + name).orElseThrow(), "/dati/una cartella/semplice.txt");
    assertEquals(Set.of("una cartella/semplice.txt"), filter(s3.keys("dati"), "una cartella/"));
    connection.delete(connection.find("/dati/una cartella").orElseThrow());
    assertEquals(Set.of(), filter(s3.keys("dati"), "una cartella/"));
  }

  private static Set<String> filter(Set<String> keys, String prefix) {
    return Set.copyOf(keys.stream().filter(key -> key.startsWith(prefix)).toList());
  }

  @Test
  void readsFromAPosition() throws IOException {
    try (var input = connection.read("/dati/leggimi.txt", 2)) {
      assertEquals("ao", new String(input.readAllBytes(), UTF_8));
    }
    var missing = assertThrows(IOException.class, () -> connection.read("/dati/niente", 0).close());
    assertTrue(missing.getMessage().contains("/dati/niente"), missing.getMessage());
  }

  @Test
  void writesSmallFilesOnlyWhenCommitted() throws IOException {
    try (var upload = connection.write("/dati/nuovo.txt", 5)) {
      upload.write("nuovo".getBytes(UTF_8));
    }
    assertTrue(s3.get("dati", "nuovo.txt").isEmpty());
    try (var upload = connection.write("/dati/nuovo.txt", 5)) {
      upload.write("nuovo".getBytes(UTF_8));
      upload.commit();
    }
    assertEquals("nuovo", new String(s3.get("dati", "nuovo.txt").orElseThrow(), UTF_8));
    try (var upload = connection.write("/dati/vuoto", 0)) {
      upload.commit();
    }
    assertEquals(0, s3.get("dati", "vuoto").orElseThrow().length);
    try (var upload = connection.write("/dati/corto", 5)) {
      upload.write("no".getBytes(UTF_8));
      assertThrows(IOException.class, upload::commit);
      assertThrows(IOException.class, () -> upload.write("troppo".getBytes(UTF_8)));
    }
    assertTrue(s3.get("dati", "corto").isEmpty());
  }

  @Test
  void writesLargeFilesInParts() throws IOException {
    var bytes = new byte[S3Upload.SINGLE_LIMIT + S3Upload.MIN_PART + 12345];
    new Random(7).nextBytes(bytes);
    try (var upload = connection.write("/dati/grande.bin", bytes.length)) {
      for (int offset = 0; offset < bytes.length; offset += 100_000) {
        upload.write(bytes, offset, Math.min(100_000, bytes.length - offset));
      }
      upload.commit();
    }
    assertArrayEquals(bytes, s3.get("dati", "grande.bin").orElseThrow());
    // Three whole parts of 8 MiB, and the rest.
    assertEquals(4, s3.requests.stream().filter(request -> request.contains("partNumber")).count());
    assertEquals(0, s3.openUploads());

    // Interrupted after the first parts: nothing changes, and the parts are deleted.
    try (var upload = connection.write("/dati/grande.bin", bytes.length)) {
      upload.write(new byte[S3Upload.MIN_PART * 2]);
      assertEquals(1, s3.openUploads());
    }
    assertEquals(0, s3.openUploads());
    assertArrayEquals(bytes, s3.get("dati", "grande.bin").orElseThrow());
  }

  @Test
  void abortsAlsoAfterTheConnectionWasClosedToCancel() throws IOException {
    var upload = connection.write("/dati/annullato.bin", S3Upload.SINGLE_LIMIT + 1);
    upload.write(new byte[S3Upload.MIN_PART + 10]);
    assertEquals(1, s3.openUploads());
    connection.close();
    assertThrows(IOException.class, () -> upload.write(new byte[S3Upload.MIN_PART]));
    upload.close();
    assertEquals(0, s3.openUploads());
  }

  /**
   * The service started the upload, but the answer with its identifier never arrived.
   */
  @Test
  void abortsAnUploadWhoseStartWasLost() throws Exception {
    var upload = connection.write("/dati/perso.bin", S3Upload.SINGLE_LIMIT + 1);
    var started = new java.util.concurrent.CountDownLatch(1);
    s3.beforeAnswer = operation -> {
      if (operation.equals("POST object uploads")) {
        started.countDown();
        try {
          Thread.sleep(2_000);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
    };
    var writer = Thread.ofVirtual().start(() -> {
      try {
        upload.write(new byte[S3Upload.MIN_PART]);
      } catch (IOException _) {
        // Expected: the connection is closed.
      }
    });
    assertTrue(started.await(10, java.util.concurrent.TimeUnit.SECONDS));
    connection.close();
    writer.join();
    s3.beforeAnswer = _ -> {
    };
    // The fake started it anyway, after the client gave up.
    assertTrue(Fx.waitUntil(() -> s3.openUploads() == 1, 5_000));
    upload.close();
    assertTrue(Fx.waitUntil(() -> s3.openUploads() == 0, 10_000), "parts left");
  }

  @Test
  void linksLetAnyoneDownloadWithoutSigningIn() throws Exception {
    var upload = connection.write("/dati/condiviso con spazi.txt", 5);
    upload.write("ciao!".getBytes());
    upload.commit();
    upload.close();
    var item = connection.find("/dati/condiviso con spazi.txt").orElseThrow();
    var link = connection.link(item, java.time.Duration.ofHours(1));
    assertTrue(link.contains("X-Amz-Expires=3600"), link);
    try (var http = java.net.http.HttpClient.newHttpClient()) {
      var answer = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(link)).build(),
          java.net.http.HttpResponse.BodyHandlers.ofString());
      assertEquals(200, answer.statusCode(), answer.body());
      assertEquals("ciao!", answer.body());
      // A link changed by hand opens nothing.
      var forged = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(
          link.replace("X-Amz-Expires=3600", "X-Amz-Expires=7200"))).build(),
          java.net.http.HttpResponse.BodyHandlers.ofString());
      assertEquals(403, forged.statusCode());
    }
    assertThrows(IOException.class, () -> connection.link(
        new app.tessilla.plugin.api.FileItem("manca", "/dati/manca", false, 0, java.time.Instant.EPOCH),
        java.time.Duration.ofHours(1)));
    assertThrows(IllegalArgumentException.class, () -> connection.link(item, java.time.Duration.ofDays(8)));
  }

  @Test
  void makesFoldersAndBuckets() throws IOException {
    connection.makeFolder("/dati/nuova");
    assertTrue(s3.get("dati", "nuova/").isPresent());
    assertTrue(connection.find("/dati/nuova").orElseThrow().folder());
    assertThrows(IOException.class, () -> connection.makeFolder("/dati/nuova"));
    assertThrows(IOException.class, () -> connection.makeFolder("/dati/leggimi.txt"));
    connection.makeFolder("/secchio");
    assertTrue(s3.hasBucket("secchio"));
    var exists = assertThrows(S3Exception.class, () -> connection.makeFolder("/dati"));
    assertEquals("BucketAlreadyOwnedByYou", exists.code());
  }

  @Test
  void movesFilesAndFolders() throws IOException {
    connection.move(connection.find("/dati/leggimi.txt").orElseThrow(), "/archivio/letto.txt");
    assertEquals("ciao", new String(s3.get("archivio", "letto.txt").orElseThrow(), UTF_8));
    assertTrue(s3.get("dati", "leggimi.txt").isEmpty());

    connection.move(connection.find("/dati/foto").orElseThrow(), "/dati/immagini");
    assertEquals(Set.of("immagini/mare.jpg", "immagini/2024/neve.jpg", "vuota/"), s3.keys("dati"));

    var folder = connection.find("/dati/immagini").orElseThrow();
    assertThrows(IOException.class, () -> connection.move(folder, "/dati/immagini/dentro"));
    assertThrows(IOException.class, () -> connection.move(folder, "/dati/vuota"));
    assertThrows(IOException.class, () -> connection.move(connection.find("/dati").orElseThrow(), "/altro"));
  }

  @Test
  void deletesFilesFoldersAndBuckets() throws IOException {
    connection.delete(connection.find("/dati/foto").orElseThrow());
    assertEquals(Set.of("leggimi.txt", "vuota/"), s3.keys("dati"));
    connection.delete(connection.find("/dati/leggimi.txt").orElseThrow());
    connection.delete(connection.find("/dati").orElseThrow());
    assertFalse(s3.hasBucket("dati"));
  }

  @Test
  void learnsTheRegionOfABucket() throws IOException {
    s3.bucket("lontano", "ap-southeast-2");
    s3.put("lontano", "file", "da lontano");
    try (var input = connection.read("/lontano/file", 0)) {
      assertEquals("da lontano", new String(input.readAllBytes(), UTF_8));
    }
    assertTrue(connection.find("/lontano/file").isPresent());
    // Only the first request went to the wrong region.
    assertEquals(3, s3.requests.stream().filter(request -> request.contains("object")).count());
  }

  @Test
  void explainsWrongKeys() {
    try (var wrong = connect("sbagliato", "")) {
      var problem = assertThrows(S3Exception.class, () -> wrong.list("/"));
      assertEquals("SignatureDoesNotMatch", problem.code());
      assertTrue(problem.getMessage().contains("SignatureDoesNotMatch"), problem.getMessage());
    }
  }

  @Test
  void startsInTheBucketOfTheAccount() throws IOException {
    try (var own = connect(FakeS3.SECRET_KEY, "dati/foto")) {
      assertEquals("/dati/foto", own.home());
    }
  }

  @Test
  void addressesOfAmazonS3() {
    var client = new S3Client("", false, new Credentials("a", "b", ""), "eu-south-1",
        new ConcurrentHashMap<>(), Clock.systemUTC());
    assertEquals("https://dati.s3.eu-south-1.amazonaws.com/una%20cartella/x?list-type=2",
        client.address("dati", "una cartella/x", java.util.Map.of("list-type", "2")).toString());
    // A dot would not match the certificate.
    assertEquals("https://s3.eu-south-1.amazonaws.com/dati.it/x",
        client.address("dati.it", "x", java.util.Map.of()).toString());
    assertEquals("https://s3.eu-south-1.amazonaws.com/", client.address("", "", java.util.Map.of()).toString());
    var other = new S3Client("https://minio.example.com:9000/", false, new Credentials("a", "b", ""), "us-east-1",
        new ConcurrentHashMap<>(), Clock.systemUTC());
    assertEquals("https://dati.minio.example.com:9000/x", other.address("dati", "x", java.util.Map.of()).toString());
  }
}
