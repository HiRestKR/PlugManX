package kr.hirest.plugman.core.config;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.representer.Representer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.IntStream;

/**
 * Reads and writes YAML without ever guessing: what is not a clean map is {@link Broken}.
 */
final class YamlText {
    /**
     * The text is no YAML map. Line and column count from 1; both are 0 when the place is not known.
     */
    static final class Broken extends Exception {
        private final int line;
        private final int column;

        private Broken(String message, int line, int column) {
            super(message);
            this.line = line;
            this.column = column;
        }

        int line() {
            return line;
        }

        int column() {
            return column;
        }
    }

    private YamlText() {
    }

    static String read(Path file) throws IOException, Broken {
        var bytes = Files.readAllBytes(file);
        try {
            var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            return text.startsWith("\uFEFF") ? text.substring(1) : text;
        } catch (CharacterCodingException e) {
            throw new Broken("UTF-8이 아닌 글자가 있음", 0, 0);
        }
    }

    static Map<Object, Object> parse(String text) throws Broken {
        Object root;
        try {
            root = new Yaml(new SafeConstructor(new LoaderOptions())).load(text);
            // runs out of stack when the map contains itself
            Objects.hashCode(root);
        } catch (MarkedYAMLException e) {
            var mark = e.getProblemMark();
            throw new Broken(String.valueOf(e.getProblem()), mark == null ? 0 : mark.getLine() + 1, mark == null ? 0 : mark.getColumn() + 1);
        } catch (StackOverflowError e) {
            throw new Broken("너무 깊거나 자기 자신을 가리킴", 0, 0);
        } catch (RuntimeException e) {
            throw new Broken(String.valueOf(e.getMessage()).lines().findFirst().orElse(""), 0, 0);
        }
        if (root instanceof Map<?, ?> map) return new LinkedHashMap<>(map);
        throw new Broken("키가 없음", 1, 1);
    }

    /**
     * Equal, with bytes compared by content.
     */
    static boolean same(Object one, Object other) {
        if (one instanceof Map<?, ?> a && other instanceof Map<?, ?> b)
            return a.size() == b.size() && a.entrySet().stream().allMatch(e -> b.containsKey(e.getKey()) && same(e.getValue(), b.get(e.getKey())));
        if (one instanceof List<?> a && other instanceof List<?> b)
            return a.size() == b.size() && IntStream.range(0, a.size()).allMatch(i -> same(a.get(i), b.get(i)));
        return Objects.deepEquals(one, other);
    }

    /**
     * A value on one line.
     */
    static String inline(Object value) {
        var options = options(DumperOptions.FlowStyle.FLOW);
        options.setWidth(Integer.MAX_VALUE);
        options.setSplitLines(false);
        return new Yaml(new OneLineStrings(options), options).dump(value).strip();
    }

    static String block(Map<?, ?> values) {
        return new Yaml(options(DumperOptions.FlowStyle.BLOCK)).dump(values);
    }

    private static DumperOptions options(DumperOptions.FlowStyle style) {
        var options = new DumperOptions();
        options.setDefaultFlowStyle(style);
        options.setLineBreak(DumperOptions.LineBreak.UNIX);
        options.setAllowUnicode(true);
        options.setNonPrintableStyle(DumperOptions.NonPrintableStyle.ESCAPE);
        return options;
    }

    private static final class OneLineStrings extends Representer {
        private OneLineStrings(DumperOptions options) {
            super(options);
        }

        @Override
        protected Node representScalar(Tag tag, String value, DumperOptions.ScalarStyle style) {
            var lines = tag.equals(Tag.BINARY) || value.chars().anyMatch(c -> "\n\r\u0085\u2028\u2029".indexOf(c) >= 0);
            return super.representScalar(tag, value, lines ? DumperOptions.ScalarStyle.DOUBLE_QUOTED : style);
        }
    }
}
