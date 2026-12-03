package kr.hirest.plugman.velocity.internals;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Reads what a lambda has captured, one level deep: the values of the instance fields of its hidden class. The proxy wraps
 * the simple and raw commands of a plugin in such lambdas, so this is the only way to see whose command a node runs when
 * its meta names no plugin. It reads the fields by enumeration, never by name, and calls no method of a captured value.
 * Any thread.
 */
public final class CapturedValues {
    private CapturedValues() {
    }

    /**
     * @return the captured values (an empty list for a lambda that captured nothing), or empty when a field cannot be read
     */
    public static Optional<List<Object>> read(Object lambda) {
        var values = new ArrayList<>();
        for (var field : lambda.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) continue;
            try {
                field.setAccessible(true);
                values.add(field.get(lambda));
            } catch (RuntimeException | IllegalAccessException unreadable) {
                return Optional.empty();
            }
        }
        return Optional.of(values);
    }
}
