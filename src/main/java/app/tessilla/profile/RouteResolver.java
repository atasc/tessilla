package app.tessilla.profile;

import app.tessilla.ssh.SshCancelled;
import app.tessilla.ssh.SshFailure;
import app.tessilla.ssh.SshHost;
import app.tessilla.ssh.SshRoute;
import app.tessilla.terminal.UserPrompts;
import app.tessilla.terminal.UserPrompts.Field;
import app.tessilla.terminal.UserPrompts.Prompt;
import app.tessilla.vault.Credential;
import app.tessilla.vault.QuickUnlock;
import app.tessilla.vault.Vault;
import app.tessilla.vault.VaultException;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import static app.tessilla.i18n.Texts.tr;

/** Adds the credentials in the vault to saved hosts, unlocking the vault only if it is needed. */
public final class RouteResolver {

    private static final int UNLOCK_ATTEMPTS = 3;

    private final Vault vault;
    /** Null without the fingerprint. */
    private final QuickUnlock quick;

    public RouteResolver(Vault vault) {
        this(vault, null);
    }

    /** @param quick lets a finger unlock the vault while the password is asked; null to leave it out */
    public RouteResolver(Vault vault, QuickUnlock quick) {
        this.vault = vault;
        this.quick = quick;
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
                        tr("routeResolver.noCredential", profile.name())));
    }

    private List<Credential> unlock(UserPrompts prompts) throws IOException {
        var problem = "";
        for (int attempt = 0; attempt < UNLOCK_ATTEMPTS; ) {
            var credentials = vault.credentials();
            if (credentials.isPresent()) {
                return credentials.get();
            }
            if (vault.state() == Vault.State.MISSING) {
                throw new SshFailure(tr("routeResolver.noVault"));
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
        return vault.credentials().orElseThrow(() -> new SshFailure(tr("routeResolver.locked")));
    }

    /** Empty if the vault was unlocked elsewhere while waiting. */
    private Optional<String> askPassword(UserPrompts prompts, String problem) throws SshFailure {
        // Only if the reader is connected now: it may have been unplugged.
        boolean finger = quick != null && quick.isAvailable() && quick.readerReady();
        var question = new Prompt(tr("routeResolver.title"), problem + tr("routeResolver.message"),
                List.of(new Field(tr("routeResolver.password"), true)), tr("routeResolver.unlock"));
        var answer = prompts.ask(finger ? question.withFinger(tr("routeResolver.finger")) : question);
        // A finger unlocks the vault, which closes the question.
        try (var _ = vault.onChange(() -> dismissIfUnlocked(answer));
             var _ = finger ? quick.waitForFinger(_ -> { }) : (Vault.Subscription) () -> { }) {
            // It may have been unlocked just before the subscription.
            dismissIfUnlocked(answer);
            return Optional.of(answer.get()
                    .orElseThrow(SshCancelled::new)
                    .getFirst());
        } catch (InterruptedException _) {
            answer.cancel(false);
            Thread.currentThread().interrupt();
            throw new SshCancelled();
        } catch (CancellationException | ExecutionException _) {
            if (vault.state() == Vault.State.UNLOCKED) {
                return Optional.empty();
            }
            throw new SshCancelled();
        }
    }

    private void dismissIfUnlocked(CompletableFuture<?> answer) {
        if (vault.state() == Vault.State.UNLOCKED) {
            answer.cancel(false);
        }
    }
}
