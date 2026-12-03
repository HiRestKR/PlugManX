package kr.hirest.plugman.core.config;

import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.Support;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessageCatalogueTest {
    private static final Pattern ARGUMENT = Pattern.compile("\\{(\\d+)}");
    /** A particle right after an argument is wrong for half of all names. */
    private static final Pattern PARTICLE = Pattern.compile("\\d}(을|를|은|는|이|가|과|와|으로)(?![가-힣])");
    private static Map<String, String> texts;

    @BeforeAll
    static void read() throws Exception {
        var options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        try (var in = MessageKey.class.getResourceAsStream("/messages.yml")) {
            Map<String, Object> root = new Yaml(new SafeConstructor(options)).load(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            assertEquals(100, root.remove("messages-version"));
            texts = new LinkedHashMap<>();
            flatten("", root);
        }
    }

    private static void flatten(String path, Map<?, ?> section) {
        section.forEach((key, value) -> {
            var full = path + assertInstanceOf(String.class, key, "key under " + path);
            if (value instanceof Map<?, ?> inner) flatten(full + ".", inner);
            else texts.put(full, assertInstanceOf(String.class, value, full));
        });
    }

    @Test
    void keysAndTextsMatch() {
        var keys = Arrays.stream(MessageKey.values()).map(MessageKey::path).collect(Collectors.toCollection(TreeSet::new));
        assertEquals(MessageKey.values().length, keys.size());
        assertEquals(keys, new TreeSet<>(texts.keySet()));
    }

    @Test
    void constantsAreNamedAfterTheirPath() {
        for (var key : MessageKey.values()) assertEquals(key.path().replaceAll("[.-]", "_").toUpperCase(Locale.ROOT), key.name());
    }

    @Test
    void textsUseExactlyTheArgumentsOfTheirKey() {
        for (var key : MessageKey.values()) {
            var used = ARGUMENT.matcher(texts.get(key.path())).results().map(match -> Integer.valueOf(match.group(1)))
                .collect(Collectors.toCollection(TreeSet::new));
            assertEquals(IntStream.range(0, key.argCount()).boxed().collect(Collectors.toCollection(TreeSet::new)), used, key.path());
        }
    }

    @Test
    void textsFollowTheStyle() {
        texts.forEach((path, text) -> {
            assertFalse(text.isBlank(), path);
            assertFalse(text.contains("!") || text.contains("\n"), path);
            assertFalse(PARTICLE.matcher(text).find(), path + ": " + text);
            if (!path.equals("prefix")) assertEquals(text.strip(), text, path);
        });
        assertEquals("&7[&aPlugMan&7] ", texts.get("prefix"));
    }

    @Test
    void everyValueHasAName() {
        check("feature", Feature.values());
        check("support", Support.values());
        check("step", Step.values());
        check("outcome", Outcome.values());
        check("operation", Op.values());
        check("status", PluginState.values());
        check("kind", PluginKind.values());
        check("mode", DependentsMode.values());
        assertTrue(texts.containsKey("status.protected"));
    }

    private static void check(String section, Enum<?>[] values) {
        for (var value : values) {
            var path = section + "." + value.name().toLowerCase(Locale.ROOT).replace('_', '-');
            assertTrue(texts.containsKey(path), path);
        }
    }
}
