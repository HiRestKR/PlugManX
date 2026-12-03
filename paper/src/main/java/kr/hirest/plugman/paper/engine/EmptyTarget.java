package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.configuration.PluginMeta;
import kr.hirest.plugman.core.model.PluginId;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.PluginLoadOrder;

import java.util.List;

/**
 * A target that nothing on the server belongs to: no instance, no class loaders, a meta object of its own, and a name
 * with characters that neither kind of plugin file accepts. What goes by identity finds nothing of it, and what goes by
 * name or namespace finds nothing either. Any thread.
 */
public final class EmptyTarget {
    public static final PluginId ID = new PluginId("*warm-up*");

    private EmptyTarget() {
    }

    /** A new one; its meta is the meta of nothing before. */
    public static TargetRef make() {
        return new TargetRef(new NoPlugin(), null, List.of());
    }

    /** Answers every question with the least a plugin file can say. */
    private static final class NoPlugin implements PluginMeta {
        @Override
        public String getName() {
            return ID.name();
        }

        @Override
        public String getMainClass() {
            return ID.name();
        }

        @Override
        public PluginLoadOrder getLoadOrder() {
            return PluginLoadOrder.POSTWORLD;
        }

        @Override
        public String getVersion() {
            return "0";
        }

        @Override
        public String getLoggerPrefix() {
            return null;
        }

        @Override
        public List<String> getPluginDependencies() {
            return List.of();
        }

        @Override
        public List<String> getPluginSoftDependencies() {
            return List.of();
        }

        @Override
        public List<String> getLoadBeforePlugins() {
            return List.of();
        }

        @Override
        public List<String> getProvidedPlugins() {
            return List.of();
        }

        @Override
        public List<String> getAuthors() {
            return List.of();
        }

        @Override
        public List<String> getContributors() {
            return List.of();
        }

        @Override
        public String getDescription() {
            return null;
        }

        @Override
        public String getWebsite() {
            return null;
        }

        @Override
        public List<Permission> getPermissions() {
            return List.of();
        }

        @Override
        public PermissionDefault getPermissionDefault() {
            return PermissionDefault.OP;
        }

        @Override
        public String getAPIVersion() {
            return null;
        }
    }
}
