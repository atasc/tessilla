package app.tessilla.importing;

import java.util.List;

/**
 * What was found in another program. Nothing is saved until the user chooses the hosts.
 *
 * @param warnings what was left out, and why
 */
public record ImportResult(List<ImportedHost> hosts, List<String> warnings) {

    public ImportResult {
        hosts = List.copyOf(hosts);
        warnings = List.copyOf(warnings);
    }
}
