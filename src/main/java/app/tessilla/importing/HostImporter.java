package app.tessilla.importing;

import app.tessilla.files.FileAccess;
import app.tessilla.profile.HostProfile;
import app.tessilla.profile.ProfileStore;
import app.tessilla.vault.Credential;
import app.tessilla.vault.Credential.PasswordCredential;
import app.tessilla.vault.Secret;
import app.tessilla.vault.Vault;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import static app.tessilla.i18n.Texts.tr;

/** Saves the hosts chosen by the user. Passwords only go to the vault. */
public final class HostImporter {

    /** @param jumps hosts added because the chosen ones need them */
    public record Summary(int hosts, int jumps, int credentials) {
    }

    private record Login(String user, Secret password) {
    }

    private final ProfileStore store;
    private final Vault vault;

    public HostImporter(ProfileStore store, Vault vault) {
        this.store = store;
        this.vault = vault;
    }

    /** Whether a host with the same name, group and address is already saved. */
    public boolean isSaved(ImportedHost host) {
        return findSaved(host).isPresent();
    }

    private Optional<HostProfile> findSaved(ImportedHost host) {
        return store.hosts().stream()
                .filter(saved -> saved.name().equalsIgnoreCase(host.name())
                        && saved.group().equalsIgnoreCase(host.group())
                        && saved.host().equalsIgnoreCase(host.host()) && saved.port() == host.port())
                .findFirst();
    }

    /**
     * Saves the chosen hosts, and the jump hosts they need. Either everything is saved, or nothing.
     *
     * @param available     every host found, where the jump hosts are looked for
     * @param withPasswords whether to save the passwords; the vault must be unlocked
     */
    public Summary save(List<ImportedHost> chosen, List<ImportedHost> available, boolean withPasswords)
            throws IOException {
        var byKey = available.stream().collect(Collectors.toMap(ImportedHost::key, host -> host));
        var hosts = new LinkedHashMap<String, ImportedHost>();
        var ids = new HashMap<String, UUID>();
        chosen.forEach(host -> hosts.put(host.key(), host));
        for (var host : chosen) {
            if (host.jumpKey().isEmpty() || hosts.containsKey(host.jumpKey())) {
                continue;
            }
            var jump = Optional.ofNullable(byKey.get(host.jumpKey()))
                    .orElseThrow(() -> new IllegalArgumentException(tr("hostImporter.missingJump", host.name())));
            var saved = findSaved(jump).filter(existing -> isSameLogin(existing, jump));
            if (saved.isPresent()) {
                ids.put(jump.key(), saved.get().id());
            } else {
                hosts.put(jump.key(), jump);
            }
        }
        hosts.keySet().forEach(key -> ids.put(key, UUID.randomUUID()));

        Map<Login, Credential> credentials = withPasswords ? credentials(hosts.values().stream().toList()) : Map.of();
        var profiles = new ArrayList<HostProfile>();
        for (var host : hosts.values()) {
            var credential = host.password().map(password -> credentials.get(new Login(host.user(), password)));
            profiles.add(new HostProfile(ids.get(host.key()), host.name(), host.group(), host.host(), host.port(),
                    host.user(), host.auth(), host.keyFile(), ids.get(host.jumpKey()),
                    credential.map(Credential::id).orElse(null), host.forwards(), host.reuse(),
                    FileAccess.SFTP, "", host.colors().orElse(null)));
        }
        saveAll(profiles, List.copyOf(credentials.values()));
        return new Summary(chosen.size(), hosts.size() - chosen.size(), credentials.size());
    }

    /** A saved host can be used as a jump host only if it is reached in the same way. */
    private static boolean isSameLogin(HostProfile saved, ImportedHost jump) {
        return saved.jump() == null && saved.credential() == null && saved.user().equals(jump.user())
                && saved.auth() == jump.auth() && saved.keyFile().equals(jump.keyFile());
    }

    /** Hosts with the same user and password share one credential. */
    private static Map<Login, Credential> credentials(List<ImportedHost> hosts) {
        var credentials = new LinkedHashMap<Login, Credential>();
        for (var host : hosts) {
            host.password().ifPresent(password -> credentials.computeIfAbsent(new Login(host.user(), password),
                    login -> new PasswordCredential(UUID.randomUUID(), login.user() + " - " + host.name(),
                            login.user(), login.password())));
        }
        return credentials;
    }

    /** Saves the credentials first, so that no host can refer to one that does not exist. */
    private void saveAll(List<HostProfile> profiles, List<Credential> credentials) throws IOException {
        if (credentials.isEmpty()) {
            store.addAll(profiles);
            return;
        }
        vault.addAll(credentials);
        try {
            store.addAll(profiles);
        } catch (IOException | RuntimeException e) {
            try {
                vault.deleteAll(credentials.stream().map(Credential::id).collect(Collectors.toSet()));
            } catch (IOException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }
}
