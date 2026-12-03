package kr.hirest.plugman.core.command;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The words after the subcommand, with the flags and the {@code confirm} of an operation taken out. What is left is one
 * name, which may have spaces.
 *
 * @param typed       the words as they were given, without the confirm
 * @param unknownFlag the first flag that the subcommand does not have
 */
record Args(List<String> words, Set<String> flags, boolean confirm, String typed, Optional<String> unknownFlag) {
    static final String DATA = "--data";
    static final String FORCE = "--force";
    static final String FILE = "-f";
    static final String CONFIRM = "confirm";

    static Args parse(Sub sub, List<String> given) {
        var words = new ArrayList<String>();
        var flags = new LinkedHashSet<String>();
        Optional<String> unknown = Optional.empty();
        for (var word : given) {
            if (word.isBlank()) continue;
            if (!isFlag(word)) {
                words.add(word);
                continue;
            }
            var flag = word.toLowerCase(Locale.ROOT);
            if (sub.flags().contains(flag)) flags.add(flag);
            else if (unknown.isEmpty()) unknown = Optional.of(word);
        }
        // alone it can only be a plugin of that name
        var confirm = (sub.op().isPresent() || sub == Sub.DRYRUN) && words.size() > 1 && words.getLast().equalsIgnoreCase(CONFIRM);
        if (confirm) words.removeLast();
        return new Args(List.copyOf(words), Set.copyOf(flags), confirm, typed(given, confirm), unknown);
    }

    private static String typed(List<String> given, boolean confirm) {
        var words = new ArrayList<>(given);
        words.removeIf(String::isBlank);
        // flags may follow it
        if (confirm) words.remove(words.stream().map(word -> word.toLowerCase(Locale.ROOT)).toList().lastIndexOf(CONFIRM));
        return String.join(" ", words);
    }

    static boolean isFlag(String word) {
        return word.length() > 1 && word.startsWith("-");
    }

    static boolean isAll(List<String> words) {
        return words.size() == 1 && (words.getFirst().equalsIgnoreCase("all") || words.getFirst().equals("*"));
    }

    String text() {
        return String.join(" ", words);
    }

    boolean all() {
        return isAll(words);
    }

    boolean has(String flag) {
        return flags.contains(flag);
    }
}
