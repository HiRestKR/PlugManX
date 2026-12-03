package kr.hirest.plugman.paper;

import kr.hirest.plugman.core.platform.Encoded;
import kr.hirest.plugman.core.platform.StateTypes;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BlockVector;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * The server types a plugin may hand to its next instance, each as a value made of JDK types only: Location (world key
 * and numbers), Vector, BlockVector, BoundingBox, NamespacedKey, Key, Color, ItemStack (its NBT bytes) and Component
 * (Gson JSON, click and hover callbacks are lost). Worlds, entities, players and inventories are not on the list.
 * Main thread.
 */
public final class PaperStateTypes implements StateTypes {
    private static final GsonComponentSerializer GSON = GsonComponentSerializer.gson();

    private final ClassLoader server = Server.class.getClassLoader();
    private final Function<NamespacedKey, World> worlds;

    public PaperStateTypes() {
        this(Bukkit::getWorld);
    }

    PaperStateTypes(Function<NamespacedKey, World> worlds) {
        this.worlds = worlds;
    }

    /** True for classes of the server, its libraries and the JDK: the class loader of the Bukkit API or one above it. */
    @Override
    public boolean isServerClass(Class<?> c) {
        var target = c.getClassLoader();
        if (target == null) return true;
        for (var loader = server; loader != null; loader = loader.getParent()) {
            if (loader == target) return true;
        }
        return false;
    }

    /**
     * @throws IllegalArgumentException when a listed type cannot be turned into a value (for example an empty ItemStack)
     */
    @Override
    public Optional<Encoded> encode(Object o) {
        if (o == null || !isServerClass(o.getClass())) return Optional.empty();
        return Optional.ofNullable(switch (o) {
            case Location l -> new Encoded("location", location(l));
            case BlockVector v -> new Encoded("block-vector", vector(v));
            case Vector v -> new Encoded("vector", vector(v));
            case BoundingBox b -> new Encoded("bounding-box", box(b));
            case NamespacedKey k -> new Encoded("namespaced-key", k.asString());
            case Key k -> new Encoded("key", k.asString());
            case Color c -> new Encoded("color", c.asARGB());
            case ItemStack s -> new Encoded("item-stack", s.serializeAsBytes());
            case Component c -> new Encoded("component", GSON.serialize(c));
            default -> null;
        });
    }

    /**
     * @throws IllegalArgumentException for an unknown type or a payload of the wrong shape
     * @throws IllegalStateException    for a Location whose world is not loaded
     */
    @Override
    public Object decode(Encoded e) {
        try {
            return switch (e.type()) {
                case "location" -> location(map(e));
                case "vector" -> new Vector(number(map(e), "x"), number(map(e), "y"), number(map(e), "z"));
                case "block-vector" -> new BlockVector(number(map(e), "x"), number(map(e), "y"), number(map(e), "z"));
                case "bounding-box" -> box(map(e));
                case "namespaced-key" -> key(e);
                case "key" -> Key.key((String) e.payload());
                case "color" -> Color.fromARGB((Integer) e.payload());
                case "item-stack" -> ItemStack.deserializeBytes((byte[]) e.payload());
                case "component" -> GSON.deserialize((String) e.payload());
                default -> throw new IllegalArgumentException("unknown state type " + e.type());
            };
        } catch (ClassCastException | NullPointerException bad) {
            throw new IllegalArgumentException("payload does not fit state type " + e.type(), bad);
        }
    }

    private static Map<String, Object> location(Location l) {
        var values = new LinkedHashMap<String, Object>();
        if (l.getWorld() != null) values.put("world", l.getWorld().getKey().asString());
        values.put("x", l.getX());
        values.put("y", l.getY());
        values.put("z", l.getZ());
        values.put("yaw", l.getYaw());
        values.put("pitch", l.getPitch());
        return values;
    }

    private Location location(Map<?, ?> values) {
        World world = null;
        if (values.get("world") instanceof String name) {
            world = worlds.apply(NamespacedKey.fromString(name));
            if (world == null) throw new IllegalStateException("world " + name + " is not loaded");
        }
        return new Location(world, number(values, "x"), number(values, "y"), number(values, "z"),
            (float) number(values, "yaw"), (float) number(values, "pitch"));
    }

    private static Map<String, Object> vector(Vector v) {
        var values = new LinkedHashMap<String, Object>();
        values.put("x", v.getX());
        values.put("y", v.getY());
        values.put("z", v.getZ());
        return values;
    }

    private static Map<String, Object> box(BoundingBox b) {
        var values = new LinkedHashMap<String, Object>();
        values.put("minX", b.getMinX());
        values.put("minY", b.getMinY());
        values.put("minZ", b.getMinZ());
        values.put("maxX", b.getMaxX());
        values.put("maxY", b.getMaxY());
        values.put("maxZ", b.getMaxZ());
        return values;
    }

    private static BoundingBox box(Map<?, ?> v) {
        return new BoundingBox(number(v, "minX"), number(v, "minY"), number(v, "minZ"),
            number(v, "maxX"), number(v, "maxY"), number(v, "maxZ"));
    }

    private static NamespacedKey key(Encoded e) {
        var key = NamespacedKey.fromString((String) e.payload());
        if (key == null) throw new IllegalArgumentException("not a key: " + e.payload());
        return key;
    }

    private static Map<?, ?> map(Encoded e) {
        return (Map<?, ?>) e.payload();
    }

    private static double number(Map<?, ?> values, String name) {
        return ((Number) values.get(name)).doubleValue();
    }
}
