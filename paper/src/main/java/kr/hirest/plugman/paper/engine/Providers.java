package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.bootstrap.PluginBootstrap;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.PluginProvider;
import org.bukkit.plugin.Plugin;

import java.util.Objects;

/**
 * The server's providers of one jar.
 *
 * @param bootstrap null without a bootstrapper
 * @param loader    the loader of a paper plugin, which its provider makes; null for a plugin.yml plugin, whose loader is
 *                  made together with the instance
 */
record Providers(PluginProvider<? extends Plugin> plugin, PluginProvider<? extends PluginBootstrap> bootstrap, ClassLoader loader) {
    Providers {
        Objects.requireNonNull(plugin, "plugin");
    }

    PluginMeta meta() {
        return plugin.getMeta();
    }
}
