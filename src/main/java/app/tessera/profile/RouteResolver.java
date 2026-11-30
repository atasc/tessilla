package app.tessera.profile;

import app.tessera.ssh.SshFailure;
import app.tessera.ssh.SshHost;
import app.tessera.ssh.SshRoute;
import app.tessera.terminal.UserPrompts;
import app.tessera.terminal.UserPrompts.Field;
import app.tessera.terminal.UserPrompts.Prompt;
import app.tessera.vault.Credential;
import app.tessera.vault.Vault;
import app.tessera.vault.VaultException;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

/** Adds the credentials in the vault to saved hosts, unlocking the vault only if it is needed. */
public final class RouteResolver {

    private static final int UNLOCK_ATTEMPTS = 3;

    private final Vault vault;

    public RouteResolver(Vault vault) {
        this.vault = vault;
    }

    /** May ask for the master password. Call it on a background thread. */
    public SshRoute resolve(HostProfile destination, Optional<HostProfile> jump, UserPrompts prompts)
            throws IOException {
        boolean needsVault = destination.credential() != null
                || jump.map(HostProfile::credential).isPresent();
        var credentials = needsVault ? unlock(prompts) : List.<Credential>of();
        // Both hosts use the same snapshot, even if the vault is locked in the meantime.
        return new SshRoute(
                host(destination, credentials),
                jump.isPresent() ? Optional.of(host(jump.get(), credentials)) : Optional.empty());
    }

    private static SshHost host(HostProfile profile, List<Credential> credentials) throws SshFailure {
        if (profile.credential() == null) {
            return profile.toSshHost();
        }
        return credentials.stream()
                .filter(credential -> credential.id().equals(profile.credential()))
                .findFirst()
                .map(profile::toSshHost)
                .orElseThrow(() -> new SshFailure(
                        "La credenziale di " + profile.name() + " non esiste più: scegline un'altra"));
    }

    private List<Credential> unlock(UserPrompts prompts) throws IOException {
        var problem = "";
        for (int attempt = 0; attempt < UNLOCK_ATTEMPTS; ) {
            var credentials = vault.credentials();
            if (credentials.isPresent()) {
                return credentials.get();
            }
            if (vault.state() == Vault.State.MISSING) {
                throw new SshFailure("Il vault con le credenziali di questo host non esiste");
            }
            var password = askPassword(prompts, problem);
            if (password.isEmpty()) {
                continue;
            }
            try {
                vault.unlock(password.get());
            } catch (VaultException e) {
                problem = e.getMessage() + ".\n";
                attempt++;
            }
        }
        return vault.credentials().orElseThrow(() -> new SshFailure("Vault non sbloccato"));
    }

    /** Empty if the vault was unlocked elsewhere while waiting. */
    private Optional<String> askPassword(UserPrompts prompts, String problem) throws SshFailure {
        var answer = prompts.ask(new Prompt("Sblocca il vault",
                problem + "Le credenziali di questo host sono nel vault.",
                List.of(new Field("Password principale", true)), "Sblocca"));
        try (var _ = vault.onChange(() -> dismissIfUnlocked(answer))) {
            // It may have been unlocked just before the subscription.
            dismissIfUnlocked(answer);
            return Optional.of(answer.get()
                    .orElseThrow(() -> new SshFailure("Connessione annullata"))
                    .getFirst());
        } catch (InterruptedException _) {
            answer.cancel(false);
            Thread.currentThread().interrupt();
            throw new SshFailure("Connessione annullata");
        } catch (CancellationException | ExecutionException _) {
            if (vault.state() == Vault.State.UNLOCKED) {
                return Optional.empty();
            }
            throw new SshFailure("Connessione annullata");
        }
    }

    private void dismissIfUnlocked(CompletableFuture<?> answer) {
        if (vault.state() == Vault.State.UNLOCKED) {
            answer.cancel(false);
        }
    }
}
