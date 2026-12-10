package app.tessilla.ssh;

import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.digest.BuiltinDigests;

import java.security.PublicKey;
import java.util.List;

import static app.tessilla.i18n.Texts.tr;

/** The host showed a key that is not one of the known ones. The connection was closed. */
final class HostKeyChanged extends SshFailure {

    private final transient PublicKey key;
    private final transient List<PublicKey> known;

    HostKeyChanged(SshHost host, PublicKey key, List<PublicKey> known) {
        super(tr("hostKeyChanged.blocked", host.address(), KeyUtils.getKeyType(key), fingerprint(key)));
        this.key = key;
        this.known = List.copyOf(known);
    }

    PublicKey key() {
        return key;
    }

    List<PublicKey> known() {
        return known;
    }

    static String fingerprint(PublicKey key) {
        return KeyUtils.getFingerPrint(BuiltinDigests.sha256, key);
    }
}
