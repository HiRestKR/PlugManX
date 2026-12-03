package kr.hirest.plugman.paper.testkit;

import org.bukkit.configuration.serialization.ConfigurationSerializable;

import java.util.Map;

/** A serializable class of a plugin. */
public class OwnedSerializable implements ConfigurationSerializable {
    @Override
    public Map<String, Object> serialize() {
        return Map.of();
    }
}
