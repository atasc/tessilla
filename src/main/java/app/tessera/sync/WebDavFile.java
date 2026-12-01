package app.tessera.sync;

import app.tessera.sync.SyncException.Kind;
import app.tessera.vault.Secret;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * A small file on a WebDAV server. It never follows redirects, so the password is never sent to
 * another server. Every method waits for the server.
 */
final class WebDavFile implements AutoCloseable {

    /** @param tag version given by the server, if it can be used to check for changes */
    record Content(byte[] bytes, Optional<String> tag) {

        boolean sameBytes(Content other) {
            return Arrays.equals(bytes, other.bytes);
        }
    }

    private static final int MAX_BYTES = 1024 * 1024;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    /** For a whole request, including the contents. */
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    private final URI file;
    private final List<URI> folders;
    private final String authorization;
    private final HttpClient client = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(CONNECT_TIMEOUT)
            .build();

    /** @param folders folders that contain the file, from the outer one */
    WebDavFile(URI file, List<URI> folders, String user, Secret password) {
        this.file = file;
        this.folders = folders;
        authorization = "Basic " + Base64.getEncoder().encodeToString(
                (user + ":" + password.reveal()).getBytes(StandardCharsets.UTF_8));
    }

    Optional<Content> read() throws IOException {
        // Otherwise a proxy could answer with an old copy.
        var response = send(HttpRequest.newBuilder(file).GET().header("Cache-Control", "no-cache"));
        return switch (response.statusCode()) {
            case 200 -> Optional.of(new Content(response.body(), response.headers().firstValue("ETag")
                    // Weak tags cannot be used to check for changes.
                    .filter(tag -> tag.startsWith("\""))));
            // The second one is for servers that answer so when the folder does not exist.
            case 404, 409 -> Optional.empty();
            default -> throw unexpected(response);
        };
    }

    /**
     * Replaces the file, if it is still the expected one.
     *
     * @param expected the last contents that were read, or empty if there was no file
     */
    void write(byte[] bytes, Optional<Content> expected) throws IOException {
        // Some servers ignore the conditions below. This leaves them only a very short time for a conflict.
        var current = read();
        if (current.isPresent() != expected.isPresent()
                || current.isPresent() && !current.get().sameBytes(expected.get())) {
            throw changed();
        }
        var response = put(bytes, current);
        if (current.isEmpty() && (response.statusCode() == 404 || response.statusCode() == 409)) {
            createFolders();
            response = put(bytes, current);
        }
        switch (response.statusCode()) {
            case 200, 201, 204 -> { }
            case 412 -> throw changed();
            default -> throw unexpected(response);
        }
        if (!read().map(saved -> Arrays.equals(saved.bytes(), bytes)).orElse(false)) {
            throw new SyncException(Kind.TEMPORARY, "Il server non ha salvato correttamente le preferenze");
        }
    }

    private HttpResponse<byte[]> put(byte[] bytes, Optional<Content> current) throws IOException {
        var request = HttpRequest.newBuilder(file).PUT(BodyPublishers.ofByteArray(bytes))
                .header("Content-Type", "application/json");
        if (current.isEmpty()) {
            request.header("If-None-Match", "*");
        } else {
            current.get().tag().ifPresent(tag -> request.header("If-Match", tag));
        }
        return send(request);
    }

    private void createFolders() throws IOException {
        for (var folder : folders) {
            var response = send(HttpRequest.newBuilder(folder).method("MKCOL", noBody()));
            switch (response.statusCode()) {
                // The second one means that it already exists.
                case 201, 405 -> { }
                // Some servers do not let anyone change the outer folders. Creating the file will tell.
                case 403 -> { }
                default -> throw unexpected(response);
            }
        }
    }

    private static BodyPublisher noBody() {
        return BodyPublishers.noBody();
    }

    private HttpResponse<byte[]> send(HttpRequest.Builder request) throws IOException {
        var answer = client.sendAsync(
                request.header("Authorization", authorization).timeout(TIMEOUT).build(),
                BodyHandlers.limiting(BodyHandlers.ofByteArray(), MAX_BYTES));
        try {
            return answer.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            answer.cancel(true);
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        } catch (TimeoutException e) {
            answer.cancel(true);
            throw new SyncException(Kind.TEMPORARY, "Il server non risponde in tempo");
        } catch (ExecutionException e) {
            throw explain(e.getCause());
        }
    }

    private SyncException explain(Throwable error) {
        for (var cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SSLException) {
                return new SyncException(Kind.TEMPORARY,
                        "La connessione sicura con " + file.getHost() + " non è riuscita: controlla l'indirizzo e "
                                + "il certificato del server");
            }
        }
        return new SyncException(Kind.TEMPORARY, "Il server " + file.getHost()
                + " non è raggiungibile o ha dato una risposta non valida");
    }

    private static SyncException changed() {
        return new SyncException(Kind.CHANGED, "Le preferenze nel cloud sono cambiate nel frattempo");
    }

    private static SyncException unexpected(HttpResponse<?> response) {
        int status = response.statusCode();
        return switch (status) {
            case 401 -> new SyncException(Kind.REFUSED, "Il server ha rifiutato utente o password");
            case 403 -> new SyncException(Kind.REFUSED, "Il server non permette di usare questa cartella");
            case 507 -> new SyncException(Kind.TEMPORARY, "Nel cloud non c'è più spazio");
            default -> new SyncException(Kind.TEMPORARY, status / 100 == 3
                    ? "Il server rimanda a un altro indirizzo, a cui la password non viene inviata: correggi "
                    + "l'indirizzo"
                    : "Risposta del server non prevista (" + status + ")");
        };
    }

    @Override
    public void close() {
        client.shutdownNow();
    }
}
