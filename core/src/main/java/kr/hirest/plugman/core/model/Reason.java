package kr.hirest.plugman.core.model;

import kr.hirest.plugman.core.util.Copies;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * A message that is formatted later. The number of arguments is fixed by the key. Each argument is a String (plain text),
 * a {@link MessageKey} without arguments, or a Reason.
 */
public record Reason(MessageKey key, List<Object> args) {
    public Reason {
        Objects.requireNonNull(key, "key");
        args = Copies.list(args, "args");
        if (args.size() != key.argCount())
            throw new IllegalArgumentException(key.path() + " takes " + key.argCount() + " arguments, got " + args);
        for (var arg : args) {
            switch (arg) {
                case String text -> {
                }
                case Reason reason -> {
                }
                case MessageKey name -> {
                    if (name.argCount() > 0) throw new IllegalArgumentException(name.path() + " takes arguments, use a Reason");
                }
                default -> throw new IllegalArgumentException(key.path() + " cannot take a " + arg.getClass().getName());
            }
        }
    }

    public static Reason of(MessageKey key, Object... args) {
        return new Reason(key, Arrays.asList(args));
    }
}
