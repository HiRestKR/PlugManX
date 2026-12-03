package kr.hirest.plugman.velocity.testkit;

import com.velocitypowered.api.plugin.PluginDescription;
import com.velocitypowered.api.plugin.meta.PluginDependency;

import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** A description with a display name, which the proxy uses for the threads of the plugin's executor. */
public record NamedDescription(Fakes.Description base, String name) implements PluginDescription {
    @Override
    public String getId() {
        return base.getId();
    }

    @Override
    public Optional<String> getName() {
        return Optional.of(name);
    }

    @Override
    public Optional<String> getVersion() {
        return base.getVersion();
    }

    @Override
    public Optional<String> getDescription() {
        return base.getDescription();
    }

    @Override
    public List<String> getAuthors() {
        return base.getAuthors();
    }

    @Override
    public Collection<PluginDependency> getDependencies() {
        return base.getDependencies();
    }

    @Override
    public Collection<String> getProvidedIds() {
        return base.getProvidedIds();
    }

    @Override
    public Optional<Path> getSource() {
        return base.getSource();
    }
}
