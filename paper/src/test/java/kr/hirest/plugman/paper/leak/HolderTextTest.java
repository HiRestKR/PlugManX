package kr.hirest.plugman.paper.leak;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The texts are what the platform maps to message keys, so their arguments must match their names. */
class HolderTextTest {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\d)}");

    private static TreeSet<Integer> used(String template) {
        var out = new TreeSet<Integer>();
        if (template == null) return out;
        var matcher = PLACEHOLDER.matcher(template);
        while (matcher.find()) out.add(Integer.parseInt(matcher.group(1)));
        return out;
    }

    @Test
    void everyPlaceholderHasAnArgumentNameAndEveryArgumentNameIsUsed() {
        for (var text : HolderText.values()) {
            var all = used(text.whereTemplate());
            all.addAll(used(text.detailTemplate()));
            var expected = new TreeSet<Integer>();
            for (var i = 0; i < text.argumentNames().size(); i++) expected.add(i);
            assertEquals(expected, all, text.name());
        }
    }

    @Test
    void holdersHaveAWhereAndFragmentsDoNot() {
        for (var text : HolderText.values()) {
            var args = new Object[text.argumentNames().size()];
            Arrays.fill(args, "x");
            if (text.fragment()) {
                assertFalse(text.text(args).isEmpty(), text.name());
                assertThrows(IllegalStateException.class, () -> text.holder(true, args), text.name());
            } else {
                var holder = text.holder(false, args);
                assertFalse(holder.where().isEmpty(), text.name());
                assertFalse(holder.detail().contains("{"), text.name());
                assertFalse(holder.certain());
            }
        }
    }

    @Test
    void anArgumentThatIsATextIsRenderedAndBracesInArgumentsStayAsTheyAre() {
        assertEquals("of the console, plugin {1}", HolderText.ATTACHMENT.holder(true, HolderText.WHO_CONSOLE, "{1}").detail());
        assertTrue(HolderText.values().length > 60);
    }
}
