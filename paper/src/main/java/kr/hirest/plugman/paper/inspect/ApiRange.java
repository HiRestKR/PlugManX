package kr.hirest.plugman.paper.inspect;

import java.util.Optional;

/**
 * The plugin API versions that this server accepts for a plugin.yml plugin, as the server checks them when it creates the
 * plugin ({@code CraftMagicNumbers.checkSupported}): not newer than the version of the server, not older than the
 * configured minimum. Supplied by the engine package from the server; the server's own version class is not used here,
 * because it keeps all versions in a plain map that the main thread also writes. A plugin without an {@code api-version} is
 * the oldest of all.
 *
 * @param minimum the configured minimum, {@code none} or blank for no minimum
 * @param current the API version of the server, for example {@code 26.3}
 */
public record ApiRange(String minimum, String current) {
    /**
     * @param apiVersion the {@code api-version} of the descriptor, null when it has none
     * @return the text of the server's refusal, empty when the plugin is accepted
     */
    Optional<String> problem(String apiVersion) {
        try {
            var wanted = parse(apiVersion);
            if (compare(wanted, parse(current)) > 0) return Optional.of("Unsupported API version " + apiVersion);
            if (compare(wanted, parse(minimum)) < 0) {
                return Optional.of("Plugin API version " + apiVersion + " is lower than the minimum allowed version. Please update or replace it.");
            }
            return Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.of("api-version '" + apiVersion + "' is not of the format major.minor or major.minor.patch");
        }
    }

    private static int[] parse(String version) {
        if (version == null || version.isBlank() || version.equalsIgnoreCase("none")) {
            return new int[] {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        }
        var parts = version.split("\\.");
        if (parts.length != 2 && parts.length != 3) throw new IllegalArgumentException(version);
        var numbers = new int[3];
        for (var i = 0; i < parts.length; i++) numbers[i] = Integer.parseInt(parts[i]);
        return numbers;
    }

    private static int compare(int[] a, int[] b) {
        for (var i = 0; i < 3; i++) {
            var result = Integer.compare(a[i], b[i]);
            if (result != 0) return result;
        }
        return 0;
    }
}
