package kr.hirest.plugman.paper.testkit;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.translation.Translator;

import java.text.MessageFormat;
import java.util.Locale;

/** A translator source of the server's own class loader, known by its key. */
public record NamedTranslator(Key name) implements Translator {
    @Override
    public MessageFormat translate(String key, Locale locale) {
        return null;
    }
}
