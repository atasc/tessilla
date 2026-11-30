package app.tessera.ssh;

import app.tessera.terminal.UserPrompts.Field;
import app.tessera.terminal.UserPrompts.Prompt;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.security.PublicKey;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Lets the user replace the known keys of a host, after checking the new one elsewhere. Tessera
 * cannot tell a new server from an intercepted connection. So a button is not enough: the user must
 * provide the fingerprint, which cannot be copied from the prompt.
 */
final class HostKeyReview {

    private static final int ATTEMPTS = 3;
    private static final String PREFIX = "SHA256:";
    /** Also found in the output of {@code ssh-keygen -l}, which can list several keys. */
    private static final Pattern FINGERPRINT =
            Pattern.compile("(?<![A-Za-z0-9+/=])" + PREFIX + "([A-Za-z0-9+/]{43})=?(?![A-Za-z0-9+/=])");
    private static final Logger LOG = LoggerFactory.getLogger(HostKeyReview.class);

    private HostKeyReview() {
    }

    /**
     * Returns only if the known keys were replaced with the one in {@code change}. Must be called with
     * the connection closed: the check can take much longer than servers wait for a login.
     */
    static void confirm(SshHost host, HostKeyChanged change, KnownHosts knownHosts, PromptGate prompts)
            throws SshFailure {
        try {
            var obstacle = knownHosts.replaceProblem(host);
            if (obstacle.isPresent()) {
                throw new SshFailure(change.getMessage() + ". " + obstacle.get()
                        + ". Verifica l'impronta con chi gestisce l'host; solo dopo, correggi il file", change);
            }
            var problem = "";
            for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
                var typed = prompts.ask(prompt(host, change, knownHosts, problem)).getFirst();
                if (matches(typed, HostKeyChanged.fingerprint(change.key()))) {
                    knownHosts.replace(host, change.known(), change.key());
                    LOG.info("Replaced the known keys of {} after a check by the user", host.address());
                    return;
                }
                problem = typed.isBlank()
                        ? "Incolla l'impronta che hai verificato.\n\n"
                        : "L'IMPRONTA NON COINCIDE. Se l'hai copiata dal server giusto, non collegarti: premi Annulla "
                        + "e avvisa chi lo gestisce.\n\n";
            }
        } catch (SshCancelled e) {
            if (Thread.currentThread().isInterrupted()) {
                throw e;
            }
            // Refusing is the right choice, but the pane must keep showing why the host is blocked.
        } catch (SshFailure e) {
            throw e;
        } catch (IOException e) {
            throw new SshFailure("La chiave di " + host.address() + " non è stata sostituita in "
                    + knownHosts.userFile() + ": " + e.getMessage(), e);
        }
        throw change;
    }

    private static Prompt prompt(SshHost host, HostKeyChanged change, KnownHosts knownHosts, String problem) {
        var type = KeyUtils.getKeyType(change.key());
        return new Prompt("Chiave cambiata: " + host.address(), problem
                + "La connessione è stata chiusa e a questo host non è stata inviata nessuna password. Il server "
                + "potrebbe essere stato reinstallato, oppure qualcuno sta intercettando la connessione.\n\n"
                + "Salvata:\n" + change.known().stream().map(HostKeyReview::describe).collect(Collectors.joining("\n"))
                + "\n\nRicevuta:\n" + describe(change.key())
                + "\n\nVerifica la chiave ricevuta da un'altra fonte, per esempio dalla console del fornitore. Non "
                + "usare ssh-keyscan: passa dalla stessa rete. Esegui il comando sul server e incolla qui il "
                + "risultato.\n\nSe coincide, Tessera sostituisce le chiavi di questo host e salva il file precedente "
                + "in " + knownHosts.backupFile().getFileName() + ".",
                List.of(new Field("Impronta verificata", false)), "Sostituisci la chiave", command(type));
    }

    private static String describe(PublicKey key) {
        return KeyUtils.getKeyType(key) + "\n" + HostKeyChanged.fingerprint(key);
    }

    /** Shows the fingerprint on the server, with the default location of its keys. */
    static String command(String keyType) {
        var name = keyType.startsWith("ecdsa-") ? "ecdsa"
                : keyType.equals("ssh-ed25519") ? "ed25519"
                : keyType.contains("rsa") ? "rsa"
                : "*";
        return "ssh-keygen -lf /etc/ssh/ssh_host_" + name + "_key.pub";
    }

    static boolean matches(String typed, String fingerprint) {
        var text = typed.strip();
        return fingerprint.startsWith(PREFIX)
                && (FINGERPRINT.matcher(text).results().anyMatch(found -> fingerprint.equals(PREFIX + found.group(1)))
                // Some tools, such as Tabby, do not show the prefix.
                || fingerprint.equals(PREFIX + (text.endsWith("=") ? text.substring(0, text.length() - 1) : text)));
    }
}
