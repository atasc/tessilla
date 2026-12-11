package app.tessilla.s3;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class AccountsTest {

  @TempDir
  Path directory;

  @Test
  void keepsTheAccounts() throws IOException {
    var file = directory.resolve("accounts.json");
    var accounts = new Accounts(file, Files::write);
    assertEquals(List.of(), accounts.all());
    var aws = new Account("", "Lavoro", "", "eu-south-1", "lavoro", "", "", "/dati/foto/", false);
    var minio = new Account("", "", "http://127.0.0.1:9000", "", "", "chiave", "segreto", "", true);
    accounts.save(List.of(aws, minio));
    var again = new Accounts(file, Files::write);
    assertEquals(List.of(aws, minio), again.all());
    assertEquals("dati/foto", again.all().getFirst().bucket());
    assertEquals(Optional.of(minio), again.find(minio.id()));
    assertEquals("127.0.0.1", minio.label());
    assertFalse(minio.toString().contains("segreto"));
  }

  @Test
  void checksWhatTheUserTyped() {
    assertEquals("", Account.create("x").problem());
    assertNotEquals("", new Account("", "", "ftp://x", "", "p", "", "", "", false).problem());
    assertNotEquals("", new Account("", "", "", "EU Sud", "p", "", "", "", false).problem());
    assertNotEquals("", new Account("", "", "", "", "", "chiave", "", "", false).problem());
  }

  @Test
  void readsTheProfilesOfTheAwsCli() throws IOException {
    var credentials = Files.writeString(directory.resolve("credentials"), """
        [default]
        aws_access_key_id = AKIADEFAULT
        aws_secret_access_key = segreto1

        [lavoro]
        aws_access_key_id=AKIALAVORO
        aws_secret_access_key=segreto2
        aws_session_token=gettone
        """);
    var config = Files.writeString(directory.resolve("config"), """
        [default]
        region = eu-west-1
        [profile lavoro]
        region=eu-south-1
        s3 =
          addressing_style = path
        [sso-session altro]
        sso_region = us-east-1
        [profile solo-sso]
        sso_session = altro
        """);
    var profiles = new AwsProfiles(credentials, config);
    assertEquals(List.of("default", "lavoro", "solo-sso"), profiles.names());
    var work = profiles.credentials("lavoro");
    assertEquals("AKIALAVORO", work.accessKey());
    assertEquals("gettone", work.sessionToken());
    assertEquals(Optional.of("eu-south-1"), profiles.region("lavoro"));
    assertEquals(Optional.of("eu-west-1"), profiles.region("default"));
    assertThrows(IOException.class, () -> profiles.credentials("solo-sso"));
    assertThrows(IOException.class, () -> new AwsProfiles(directory.resolve("no"), directory.resolve("no"))
        .credentials("default"));
  }
}
