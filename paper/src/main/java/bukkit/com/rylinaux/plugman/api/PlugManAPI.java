package bukkit.com.rylinaux.plugman.api;

/*-
 * #%L
 * PlugManX Core
 * %%
 * Copyright (C) 2010 - 2025 plugman-core
 * %%
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 * #L%
 */

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

public final class PlugManAPI {
    private static final int API_VERSION = 2;
    private static final Map<Plugin, GentleUnload> gentleUnloads = PlugManBridge.GENTLE;

    private PlugManAPI() {
    }

    /**
     * @return = Returns all plugins which should be unloaded gently
     */
    public static Map<Plugin, GentleUnload> getGentleUnloads() {
        return new HashMap<>(PlugManAPI.gentleUnloads);
    }

    /**
     * A gentle unload is when a plugin wants to unload itself, so PlugMan doesn't break stuff
     *
     * @param plugin       = Plugin which wants a gentle unload
     * @param gentleUnload = The class which will handle the gentle unload
     * @return = If the plugin is allowed to be unloaded gently
     */
    public static boolean pleaseAddMeToGentleUnload(Plugin plugin, GentleUnload gentleUnload) {
        if (plugin == null) return false;
        if (gentleUnload == null) return false;

        return PlugManBridge.GENTLE.add(plugin, gentleUnload);
    }

    /**
     * If you don't want your plugin to be un-/reloaded, you can use this method to add it to the list of ignored plugins
     *
     * @param plugin = The plugin that should be ignored
     * @return = Whether the method was executed successfully
     */
    public static boolean iDoNotWantToBeUnOrReloaded(String plugin) {
        return iDoNotWantToBeUnOrReloaded(Bukkit.getPluginManager().getPlugin(plugin));
    }

    public static boolean iDoNotWantToBeUnOrReloaded(Plugin plugin) {
        if (!PlugManBridge.isOn()) return false;
        if (plugin == null) return false;

        var gentleUnload = new DummyUnload();

        return pleaseAddMeToGentleUnload(plugin, gentleUnload);
    }

    /**
     * 2 for PlugManX 1.0.0.
     */
    public static int apiVersion() {
        return API_VERSION;
    }

    /**
     * True from PREPARE to TRACK. Any thread.
     *
     * <p>True while an operation of PlugManX has been accepted and has not ended; false while PlugManX is not running.
     */
    public static boolean isOperationRunning() {
        var backend = PlugManBridge.backend();
        return backend != null && backend.operationRunning();
    }

    /**
     * One keeper per plugin; dropped when it is disabled. False if null or taken.
     *
     * <p>The keeper is called on the main thread before anything is disabled, and only for a reload or restart of this
     * plugin. It must not keep the plugin alive after the plugin is disabled: PlugManX drops its reference then. Keepers are
     * dropped too when PlugManX itself is disabled, so register again after it was enabled.
     */
    public static boolean registerStateKeeper(Plugin plugin, StateKeeper keeper) {
        if (plugin == null) return false;
        if (keeper == null) return false;

        return PlugManBridge.KEEPERS.add(plugin, keeper);
    }

    /**
     * Values saved by the previous instance. Valid in onLoad, onEnable and the post event; empty afterwards. Main thread.
     *
     * <p>Empty as well when the plugin saved nothing, was not reloaded by PlugManX, or PlugManX is not running.
     *
     * @throws IllegalStateException when called on another thread than the main thread
     */
    public static Optional<HandedState> handedState(Plugin self) {
        var backend = PlugManBridge.backend();
        if (backend == null) return Optional.empty();
        if (!backend.onMainThread()) throw new IllegalStateException("handedState must be called on the main thread");
        if (self == null) return Optional.empty();

        return backend.handedState(self);
    }

    private static final class DummyUnload implements GentleUnload {
        @Override
        public boolean askingForGentleUnload() {
            return false;
        }
    }
}
