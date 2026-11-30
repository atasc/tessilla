package app.tessera.ssh;

import app.tessera.terminal.UserPrompts.Field;
import app.tessera.terminal.UserPrompts.Prompt;
import app.tessera.vault.Secret;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.auth.UserAuthFactory;
import org.apache.sshd.client.auth.keyboard.UserAuthKeyboardInteractiveFactory;
import org.apache.sshd.client.auth.keyboard.UserInteraction;
import org.apache.sshd.client.auth.password.UserAuthPasswordFactory;
import org.apache.sshd.client.auth.pubkey.UserAuthPublicKeyFactory;
import org.apache.sshd.client.config.hosts.HostConfigEntryResolver;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.NamedResource;
import org.apache.sshd.common.config.keys.FilePasswordProvider;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.session.SessionContext;
import org.apache.sshd.common.signature.Signature;
import org.apache.sshd.common.NamedFactory;
import org.apache.sshd.common.util.security.SecurityUtils;
import org.apache.sshd.core.CoreModuleProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.nio.channels.UnresolvedAddressException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.PublicKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * An authenticated connection to one host. Each hop has its own client, so host keys and
 * credentials of a host can never be used for another one.
 */
final class SshHop implements AutoCloseable {

    /** Longest wait for the address of a name. The system can take much longer, for example without a VPN. */
    private static final Duration LOOKUP_TIMEOUT = Duration.ofSeconds(10);
    /** Enough for the system to try four times. A host that is off never answers. */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    /** Longest wait for a single answer on an open connection. */
    static final Duration ANSWER_TIMEOUT = Duration.ofSeconds(15);
    /** Longest wait for the server. Time spent waiting for the user does not count. */
    static final Duration SERVER_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration AUTH_LIMIT = Duration.ofMinutes(15);
    private static final Duration HEARTBEAT = Duration.ofSeconds(15);
    private static final int MISSED_HEARTBEATS = 3;
    private static final int PASSPHRASE_ATTEMPTS = 3;
    private static final int MAX_SERVER_TEXT = 1_000;

    /** Only a plain request for the password. A request for a code, such as "One-time password:", must not match. */
    private static final Pattern PASSWORD_PROMPT =
            Pattern.compile("(?:\\S+'s )?password(?: for \\S+)?\\s*:?", Pattern.CASE_INSENSITIVE);

    private static final Logger LOG = LoggerFactory.getLogger(SshHop.class);

    private final SshHost host;
    private final SshEnvironment environment;
    private final PromptGate prompts;
    private final SshClient client = SshClient.setUpDefaultClient();
    private final IncomingFilter incoming = new IncomingFilter();

    private ClientSession session;
    /** The first problem found by a callback. It explains more than the error SSHD reports later. */
    private volatile SshFailure failure;
    private volatile boolean hostVerified;

    /** The only key to accept, if the user has just checked it, or null. */
    private final PublicKey checkedKey;

    private SshHop(SshHost host, SshEnvironment environment, PromptGate prompts, PublicKey checkedKey) {
        this.checkedKey = checkedKey;
        this.host = host;
        this.environment = environment;
        this.prompts = prompts;
    }

    /**
     * Connects and authenticates. If the key of the host has changed, closes the connection and lets
     * the user check the new key, then connects again and accepts only that key.
     *
     * @param address where to connect, which is a local tunnel when there is a jump host
     */
    static SshHop open(SshHost host, String address, int port, SshEnvironment environment, PromptGate prompts)
            throws IOException {
        try {
            return open(host, address, port, environment, prompts, null);
        } catch (HostKeyChanged change) {
            HostKeyReview.confirm(host, change, environment.knownHosts(), prompts);
            return open(host, address, port, environment, prompts, change.key());
        }
    }

    private static SshHop open(SshHost host, String address, int port, SshEnvironment environment,
                               PromptGate prompts, PublicKey checkedKey) throws IOException {
        var hop = new SshHop(host, environment, prompts, checkedKey);
        try {
            hop.connect(address, port);
            return hop;
        } catch (IOException | RuntimeException e) {
            hop.close();
            throw hop.explain(e);
        }
    }

    ClientSession session() {
        return session;
    }

    IncomingFilter incoming() {
        return incoming;
    }

    @Override
    public void close() {
        if (session != null) {
            session.close(true);
        }
        client.stop();
    }

    private void connect(String address, int port) throws IOException {
        // Never read ~/.ssh/config or the default keys behind our back.
        client.setHostConfigEntryResolver(HostConfigEntryResolver.EMPTY);
        client.setForwardingFilter(incoming);
        client.setServerKeyVerifier((current, _, key) -> {
            boolean accepted = verify(key);
            if (!accepted) {
                // The reason is already known. Closing now keeps SSHD from reporting it as an error of its own.
                current.close(true);
            }
            return accepted;
        });
        var signatures = plainSignatures();
        client.setUserAuthFactories(authFactories(signatures));
        client.setSignatureFactories(hostSignatures(signatures));
        client.setKeyIdentityProvider(current -> () -> lazyKeys(current));
        client.setUserInteraction(new Interaction());
        if (host.auth() == AuthMethod.AUTO || host.auth() == AuthMethod.AGENT) {
            configureAgent();
        }
        CoreModuleProperties.AUTH_TIMEOUT.set(client, AUTH_LIMIT);
        CoreModuleProperties.HEARTBEAT_INTERVAL.set(client, HEARTBEAT);
        CoreModuleProperties.HEARTBEAT_NO_REPLY_MAX.set(client, MISSED_HEARTBEATS);
        client.start();

        session = client.connect(host.user(), new InetSocketAddress(lookUp(address), port))
                .verify(CONNECT_TIMEOUT).getSession();
        var authentication = session.auth();
        long deadline = System.nanoTime() + SERVER_TIMEOUT.toNanos();
        while (!authentication.await(Duration.ofMillis(100))) {
            if (failure != null) {
                throw failure;
            }
            if (prompts.isWaiting()) {
                deadline = System.nanoTime() + SERVER_TIMEOUT.toNanos();
            } else if (System.nanoTime() - deadline > 0) {
                throw silent(null);
            }
        }
        authentication.verify(ANSWER_TIMEOUT);
    }

    /** Looks up a name on another thread, because the system cannot be interrupted while it does. */
    private InetAddress lookUp(String address) throws IOException {
        var result = new CompletableFuture<InetAddress>();
        Thread.ofPlatform().daemon().name("ssh-lookup").start(() -> {
            try {
                result.complete(InetAddress.getByName(address));
            } catch (IOException | RuntimeException e) {
                result.completeExceptionally(e);
            }
        });
        try {
            return result.get(LOOKUP_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            throw new SshCancelled();
        } catch (TimeoutException e) {
            throw new SshUnreachable("L'indirizzo di " + host.host() + " non è stato trovato in tempo. "
                    + "Controlla la rete, il DNS e l'eventuale VPN", e);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof IOException known ? known : new IOException(e.getCause());
        }
    }

    private SshUnreachable silent(Throwable cause) {
        return new SshUnreachable("Il server " + host.address() + " non risponde. Controlla che sia acceso, "
                + "che indirizzo e porta siano giusti e che rete ed eventuale VPN funzionino", cause);
    }

    // --- Host key ---

    private boolean verify(PublicKey key) {
        try {
            var fingerprint = HostKeyChanged.fingerprint(key);
            if (checkedKey != null && !KeyUtils.compareKeys(checkedKey, key)) {
                // Whatever the file says now, the user has checked another key.
                throw new HostKeyChanged(host, key, List.of(checkedKey));
            }
            var type = KeyUtils.getKeyType(key);
            switch (environment.knownHosts().check(host, key)) {
                case TRUSTED -> { }
                case UNKNOWN -> {
                    prompts.ask(new Prompt("Host sconosciuto: " + host.address(),
                            "Non ti sei mai collegato a questo host. Controlla che l'impronta sia quella giusta, "
                                    + "per esempio chiedendola a chi lo gestisce.\n\n" + type + "\n" + fingerprint,
                            List.of(), "Considera affidabile"));
                    environment.knownHosts().add(host, key);
                }
                case CHANGED -> throw new HostKeyChanged(host, key, environment.knownHosts().keys(host));
                case REVOKED -> throw new SshFailure("CHIAVE DELL'HOST REVOCATA: connessione a " + host.address()
                        + " bloccata. Impronta: " + fingerprint);
            }
            hostVerified = true;
            return true;
        } catch (IOException e) {
            fail(e instanceof SshFailure known ? known
                    : new SshFailure("Impossibile verificare la chiave di " + host.address(), e));
            return false;
        }
    }

    /** Host certificates are not supported. */
    private List<NamedFactory<Signature>> plainSignatures() {
        return client.getSignatureFactories().stream()
                .filter(factory -> !factory.getName().contains("-cert-"))
                .toList();
    }

    /** Asks the server for a key of a type we already know. */
    private List<NamedFactory<Signature>> hostSignatures(List<NamedFactory<Signature>> plain) throws IOException {
        var known = environment.knownHosts().keyTypes(host);
        var preferred = plain.stream()
                .filter(factory -> known.contains(KeyUtils.getCanonicalKeyType(factory.getName())))
                .toList();
        return preferred.isEmpty() ? plain : preferred;
    }

    // --- Authentication ---

    /** User keys need their own list: by default SSHD reuses the one limited to the known host keys. */
    private List<UserAuthFactory> authFactories(List<NamedFactory<Signature>> signatures) {
        var key = new UserAuthPublicKeyFactory(signatures);
        var interactive = UserAuthKeyboardInteractiveFactory.INSTANCE;
        var password = UserAuthPasswordFactory.INSTANCE;
        return switch (host.auth()) {
            case AUTO -> List.of(key, interactive, password);
            case AGENT, KEY -> List.of(key);
            case KEYBOARD_INTERACTIVE -> List.of(interactive);
            // Many servers ask for the password with the interactive method.
            case PASSWORD -> host.secret().isPresent() ? List.of(password, interactive) : List.of(password);
        };
    }

    private void configureAgent() throws SshFailure {
        var socket = environment.agentSocket().filter(Files::exists);
        if (socket.isPresent()) {
            client.setAgentFactory(UnixAgent.factory(socket.get()));
        } else if (host.auth() == AuthMethod.AGENT) {
            throw new SshFailure("Nessun agent SSH attivo: SSH_AUTH_SOCK non indica un socket esistente");
        }
    }

    /** Reads key files only when the agent was not enough, so no passphrase is asked in vain. */
    private Iterator<KeyPair> lazyKeys(SessionContext context) {
        return new Iterator<>() {
            private Iterator<KeyPair> keys;

            @Override
            public boolean hasNext() {
                if (keys == null) {
                    keys = loadKeys(context).iterator();
                }
                return keys.hasNext();
            }

            @Override
            public KeyPair next() {
                return hasNext() ? keys.next() : Collections.<KeyPair>emptyIterator().next();
            }
        };
    }

    private List<KeyPair> loadKeys(SessionContext context) {
        if (failure != null || host.auth() != AuthMethod.AUTO && host.auth() != AuthMethod.KEY) {
            return List.of();
        }
        if (host.keyFile().isPresent()) {
            try {
                return loadChosenKey(context, host.keyFile().get());
            } catch (SshFailure e) {
                fail(e);
                return List.of();
            }
        }
        var keys = new ArrayList<KeyPair>();
        for (var file : environment.defaultKeys()) {
            if (Files.isReadable(file)) {
                try {
                    keys.addAll(read(context, file, FilePasswordProvider.EMPTY));
                } catch (IOException | GeneralSecurityException | RuntimeException e) {
                    LOG.debug("Skipping default key {}: {}", file, e.getClass().getSimpleName());
                }
            }
        }
        return keys;
    }

    private List<KeyPair> loadChosenKey(SessionContext context, Path file) throws SshFailure {
        if (!Files.isReadable(file)) {
            throw new SshFailure("Impossibile leggere la chiave " + file);
        }
        var saved = host.secret().filter(secret -> !secret.isEmpty());
        var passphrase = saved.map(Secret::reveal).orElse(null);
        for (int attempt = 0; attempt <= PASSPHRASE_ATTEMPTS; attempt++) {
            var current = passphrase;
            var encrypted = new boolean[1];
            try {
                var keys = read(context, file, (_, _, _) -> {
                    encrypted[0] = true;
                    return current;
                });
                if (!keys.isEmpty()) {
                    return keys;
                }
            } catch (IOException | GeneralSecurityException | RuntimeException e) {
                // SSHD reports a wrong passphrase as a corrupted file: what matters is whether it asked for one.
                if (!encrypted[0]) {
                    throw new SshFailure("Formato della chiave " + file + " non supportato", e);
                }
            }
            if (!encrypted[0]) {
                throw new SshFailure("Il file " + file + " non contiene una chiave privata");
            }
            if (attempt < PASSPHRASE_ATTEMPTS) {
                passphrase = prompts.ask(new Prompt("Passphrase della chiave",
                        (attempt > 0 ? "Passphrase errata, riprova.\n"
                                : saved.isPresent() ? "La passphrase salvata non è corretta.\n" : "")
                                + "Chiave: " + file,
                        List.of(new Field("Passphrase", true)), "Sblocca")).getFirst();
            }
        }
        throw new SshFailure("Passphrase errata per la chiave " + file);
    }

    private static List<KeyPair> read(SessionContext context, Path file, FilePasswordProvider passwords)
            throws IOException, GeneralSecurityException {
        try (var input = Files.newInputStream(file)) {
            var keys = new ArrayList<KeyPair>();
            var found = SecurityUtils.loadKeyPairIdentities(
                    context, NamedResource.ofName(file.toString()), input, passwords);
            if (found != null) {
                found.forEach(keys::add);
            }
            return keys;
        }
    }

    private final class Interaction implements UserInteraction {

        private int passwordAttempts;
        private boolean savedPasswordUsed;

        /** Returns the saved password the first time, so a wrong one cannot lock the account. */
        private Optional<String> takeSavedPassword() {
            if (failure != null || savedPasswordUsed || host.auth() != AuthMethod.PASSWORD
                    || host.secret().isEmpty()) {
                return Optional.empty();
            }
            savedPasswordUsed = true;
            return host.secret().map(Secret::reveal);
        }

        @Override
        public String resolveAuthPasswordAttempt(ClientSession current) {
            var saved = takeSavedPassword();
            if (saved.isPresent()) {
                return saved.get();
            }
            return ask(new Prompt("Password per " + host.label(), passwordProblem(),
                    List.of(new Field("Password", true)), "Accedi")).map(List::getFirst).orElse(null);
        }

        @Override
        public String[] interactive(ClientSession current, String name, String instruction, String language,
                                    String[] prompt, boolean[] echo) {
            if (prompt.length == 0) {
                return new String[0];
            }
            var problem = "";
            if (prompt.length == 1 && !echo[0] && PASSWORD_PROMPT.matcher(clean(prompt[0])).matches()) {
                var saved = takeSavedPassword();
                if (saved.isPresent()) {
                    return new String[]{saved.get()};
                }
                problem = passwordProblem();
            }
            var fields = IntStream.range(0, prompt.length)
                    .mapToObj(i -> new Field(clean(prompt[i]), !echo[i]))
                    .toList();
            var text = (clean(name) + "\n" + clean(instruction)).strip();
            var message = text.isEmpty() ? problem : (problem + "\n\nMessaggio del server:\n" + text).strip();
            return ask(new Prompt("Richiesta di " + host.label(), message, fields, "Invia"))
                    .map(answers -> answers.toArray(String[]::new))
                    .orElse(null);
        }

        @Override
        public String getUpdatedPassword(ClientSession current, String prompt, String language) {
            fail(new SshFailure("Password scaduta su " + host.address()
                    + ": cambiala con un altro client SSH, poi riprova"));
            return null;
        }

        /** Explains why a password is needed again. The server never says why it refused one. */
        private String passwordProblem() {
            boolean root = host.user().equals("root");
            if (passwordAttempts++ > 0) {
                return "Password errata, riprova." + (root
                        ? " Il server potrebbe anche non permettere a root di accedere con la password." : "");
            }
            if (!savedPasswordUsed) {
                return "";
            }
            return "Il server ha rifiutato la password salvata. Potrebbe essere errata" + (root
                    ? ", oppure il server potrebbe non permettere a root di accedere con la password." : ".");
        }

        /** Empty after a refusal. Throwing here would make SSHD log the user's choice as an error. */
        private Optional<List<String>> ask(Prompt prompt) {
            if (failure != null) {
                return Optional.empty();
            }
            try {
                return Optional.of(prompts.ask(prompt));
            } catch (SshFailure e) {
                fail(e);
                return Optional.empty();
            }
        }
    }

    /** Server text is not trusted: drop characters that could disguise it, and limit its length. */
    private static String clean(String text) {
        if (text == null) {
            return "";
        }
        var cleaned = new StringBuilder();
        text.codePoints()
                .filter(c -> c == '\n' || (Character.getType(c) != Character.CONTROL
                        && Character.getType(c) != Character.FORMAT))
                .limit(MAX_SERVER_TEXT)
                .forEach(cleaned::appendCodePoint);
        return cleaned.toString().strip();
    }

    // --- Errors ---

    private void fail(SshFailure problem) {
        if (failure == null) {
            failure = problem;
        }
    }

    private SshFailure explain(Exception error) {
        if (failure != null) {
            return failure;
        }
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            switch (cause) {
                case SshFailure known -> {
                    return known;
                }
                case InterruptedIOException _ -> {
                    return new SshCancelled();
                }
                case UnknownHostException _ -> {
                    return new SshUnreachable("Host " + host.host() + " non trovato", error);
                }
                case UnresolvedAddressException _ -> {
                    return new SshUnreachable("Host " + host.host() + " non trovato", error);
                }
                case ConnectException _ -> {
                    return new SshUnreachable("Connessione a " + host.address() + " rifiutata", error);
                }
                case NoRouteToHostException _ -> {
                    return new SshUnreachable("Host " + host.address() + " non raggiungibile. Controlla che sia "
                            + "acceso e che rete ed eventuale VPN funzionino", error);
                }
                case TimeoutException _ -> {
                    return silent(error);
                }
                default -> { }
            }
        }
        if (hostVerified) {
            return new SshFailure("Accesso rifiutato per " + host.label(), error);
        }
        return new SshFailure("Connessione a " + host.address() + " non riuscita: " + error.getMessage(), error);
    }
}
