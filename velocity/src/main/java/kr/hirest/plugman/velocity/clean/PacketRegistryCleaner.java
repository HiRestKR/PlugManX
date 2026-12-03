package kr.hirest.plugman.velocity.clean;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.velocity.internals.PacketHandles;
import kr.hirest.plugman.velocity.internals.PluginHandles;
import kr.hirest.plugman.velocity.internals.VelocityInternals;

import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Takes the packets of the target out of the proxy's packet registries, and puts back what the target replaced. Netty
 * threads read the registry maps while they decode and encode, so a map is never changed in place: two new maps are built
 * without the target's entries, the proxy's own supplier comes back from the pristine copy only for an id whose supplier
 * the target had put there (never over the supplier of another plugin), and the maps are swapped in, the id to supplier map
 * first so that decoding stops before encoding. The engine calls this only for a forced operation. {@link #snapshot} takes
 * the pristine copy once, at the start of PlugManX, and keeps only entries that no plugin class loader defined. A proxy that
 * lacks one of the optional members this needs has the whole cleaner switched off ({@link #available()}); the start-up
 * report already named the member. Engine thread; idempotent; an error on one registry is recorded and the next runs.
 */
public final class PacketRegistryCleaner {
    private static final float LOAD_FACTOR = 0.5f;
    private static final int CAPACITY = 16;
    private static final String STATE = "com.velocitypowered.proxy.protocol.StateRegistry";
    private static final String PROTOCOL = STATE + "$PacketRegistry$ProtocolRegistry";
    private static final String CLASS_MAP = "it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap";
    private static final List<String> KEYS = List.of(STATE + "#clientbound", STATE + "#serverbound", STATE + "$PacketRegistry#versions",
        PROTOCOL + "#packetIdToSupplier", PROTOCOL + "#packetClassToId", PROTOCOL + "#packetIdToSupplier=", PROTOCOL + "#packetClassToId=",
        "io.netty.util.collection.IntObjectHashMap#<init>", CLASS_MAP + "#<init>", CLASS_MAP + "#defaultReturnValue");

    private record Pristine(Map<Integer, Object> suppliers, Map<Object, Integer> ids) {
    }

    /** The packet ids whose supplier the loader defined, and the ids of the classes it defined. */
    private record Owned(Set<Integer> suppliers, Set<Integer> classes) {
        Set<Integer> all() {
            var all = new LinkedHashSet<>(suppliers);
            all.addAll(classes);
            return all;
        }
    }

    private final PacketHandles packets;
    private final PluginHandles plugins;
    private final boolean off;
    private final Map<Object, Pristine> pristine = new IdentityHashMap<>();

    public PacketRegistryCleaner(VelocityInternals internals) {
        this(internals, internals.absentOptional());
    }

    /** @param absent the optional members to treat as missing; a test passes some */
    PacketRegistryCleaner(VelocityInternals internals, Set<String> absent) {
        packets = internals.packets();
        plugins = internals.plugins();
        off = KEYS.stream().anyMatch(absent::contains);
    }

    /** Whether the proxy has every member this cleaner needs. */
    public boolean available() {
        return !off;
    }

    /** Copies the entries of every protocol registry that the proxy itself made. */
    @SuppressWarnings("unchecked")
    public synchronized void snapshot(CleanLog log) {
        if (off) return;
        log.guard(MessageKey.CLEAN_PACKETS, () -> forEach(registry -> {
            var suppliers = new HashMap<Integer, Object>();
            var ids = new HashMap<Object, Integer>();
            ((Map<Integer, Object>) packets.packetIdToSupplier(registry)).forEach((id, supplier) -> {
                if (!pluginMade(supplier)) suppliers.put(id, supplier);
            });
            ((Map<Object, Integer>) packets.packetClassToId(registry)).forEach((type, id) -> {
                if (!pluginMade(type)) ids.put(type, id);
            });
            pristine.put(registry, new Pristine(suppliers, ids));
        }));
    }

    public int clean(CleanTarget target, CleanLog log) {
        return clean(target.loader(), log);
    }

    /** @return how many packet ids were taken out or restored */
    public synchronized int clean(ClassLoader loader, CleanLog log) {
        if (off) return 0;
        var total = new int[1];
        log.guard(MessageKey.CLEAN_PACKETS, () -> forEach(registry -> log.guard(MessageKey.CLEAN_PACKETS, () -> total[0] += cleanRegistry(registry, loader))));
        log.count(MessageKey.CLEAN_PACKETS, total[0]);
        return total[0];
    }

    /** How many packet ids of the registries still belong to the loader. */
    @SuppressWarnings("unchecked")
    public synchronized int remaining(ClassLoader loader) {
        if (off) return 0;
        var total = new int[1];
        forEach(registry -> total[0] += owned((Map<Integer, Object>) packets.packetIdToSupplier(registry),
            (Map<Object, Integer>) packets.packetClassToId(registry), loader).all().size());
        return total[0];
    }

    @SuppressWarnings("unchecked")
    private int cleanRegistry(Object registry, ClassLoader loader) {
        var oldIds = packets.packetClassToId(registry);
        var suppliers = (Map<Integer, Object>) packets.packetIdToSupplier(registry);
        var ids = (Map<Object, Integer>) oldIds;
        var owned = owned(suppliers, ids, loader);
        var affected = owned.all();
        if (affected.isEmpty()) return 0;
        var original = pristine.get(registry);
        var freshSuppliers = (Map<Integer, Object>) packets.newIdMap(CAPACITY, LOAD_FACTOR);
        var freshIds = (Map<Object, Integer>) packets.newClassMap(CAPACITY, LOAD_FACTOR);
        packets.setDefaultReturn(freshIds, packets.defaultReturn(oldIds));
        new HashMap<>(suppliers).forEach((id, supplier) -> {
            if (!CleanTarget.ownedBy(loader, supplier)) freshSuppliers.put(id, supplier);
        });
        new HashMap<>(ids).forEach((type, id) -> {
            if (!CleanTarget.ownedBy(loader, type)) freshIds.put(type, id);
        });
        if (original != null) {
            for (var id : owned.suppliers()) {
                if (original.suppliers().containsKey(id) && !freshSuppliers.containsKey(id)) freshSuppliers.put(id, original.suppliers().get(id));
            }
            original.ids().forEach((type, id) -> {
                if (affected.contains(id) && !freshIds.containsKey(type) && !pluginMade(freshSuppliers.get(id))) freshIds.put(type, id);
            });
        }
        VarHandle.releaseFence();
        packets.setPacketIdToSupplier(registry, freshSuppliers);
        packets.setPacketClassToId(registry, freshIds);
        return affected.size();
    }

    private static Owned owned(Map<Integer, Object> suppliers, Map<Object, Integer> ids, ClassLoader loader) {
        var bySupplier = new LinkedHashSet<Integer>();
        var byClass = new LinkedHashSet<Integer>();
        new HashMap<>(suppliers).forEach((id, supplier) -> {
            if (CleanTarget.ownedBy(loader, supplier)) bySupplier.add(id);
        });
        new HashMap<>(ids).forEach((type, id) -> {
            if (CleanTarget.ownedBy(loader, type)) byClass.add(id);
        });
        return new Owned(bySupplier, byClass);
    }

    /** Whether a supplier or class comes from a plugin class loader or from one below it. */
    private boolean pluginMade(Object supplierOrClass) {
        if (supplierOrClass == null) return false;
        var type = supplierOrClass instanceof Class<?> c ? c : supplierOrClass.getClass();
        for (var loader = type.getClassLoader(); loader != null; loader = loader.getParent()) {
            if (plugins.isPluginLoader(loader)) return true;
        }
        return false;
    }

    /** Every protocol registry: each state, both directions, each protocol version. */
    private void forEach(Consumer<Object> action) {
        for (var state : packets.states()) {
            List<Object> directions = new ArrayList<>();
            directions.add(packets.clientbound(state));
            directions.add(packets.serverbound(state));
            for (var direction : directions) {
                if (direction == null) continue;
                for (var registry : new ArrayList<>(packets.versions(direction).values())) action.accept(registry);
            }
        }
    }
}
