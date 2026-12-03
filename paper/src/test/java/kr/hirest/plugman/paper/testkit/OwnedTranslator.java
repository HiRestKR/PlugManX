package kr.hirest.plugman.paper.testkit;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.translation.Translator;

import java.text.MessageFormat;
import java.util.Locale;

/** A translator source of a plugin, under a namespace that is not the plugin's. */
public class OwnedTranslator implements Translator {
    @Override
    public Key name() {
        return Key.key("elsewhere", "owned");
    }

    @Override
    public MessageFormat translate(String key, Locale locale) {
        return null;
    }
}
