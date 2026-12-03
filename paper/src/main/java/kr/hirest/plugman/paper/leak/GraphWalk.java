package kr.hirest.plugman.paper.leak;

import kr.hirest.plugman.core.platform.Holder;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * A bounded, breadth-first walk over the objects that other plugins and the server hold, looking for a strong path to
 * one of the old class loaders, a class or an instance of one. Breadth first, so the paths found are the shortest.
 *
 * <p>The roots whose depth is not limited (plugin instances and what the server holds for plugins) are walked to the end
 * before the server roots, which are limited in depth but hold almost everything: the object budget would be spent on the
 * server otherwise.
 *
 * <p>What it never does: initialise a class (static fields are read only for classes of which an instance was reached,
 * which is initialised by then), call a method of a plugin or server object, write, or follow a reference that is weak
 * or soft (the fields the JDK declares are not read at all). What it follows: the fields of plugin and server classes,
 * arrays, and the exact JDK collections of {@link Containers}. What it cannot see, and says so: thread locals, thread
 * stacks, JNI handles, JDK internal caches, the JDBC driver list, the contents of executors, and the JDK wrappers
 * {@code Collections.synchronized*} and {@code unmodifiable*}; also the elements of a plugin class that extends a JDK
 * collection.
 *
 * <p>One walk is run by one thread. Everything it holds lives in this object and is emptied when {@link #run} returns.
 */
final class GraphWalk implements Containers.Sink {
    static final int MAX_PATHS = 5;
    private static final int MAX_PATH_PARTS = 12;
    private static final int KEEP_AT_EACH_END = 5;
    private static final int CHECK_EVERY = 32;

    private record HitKey(int parent, int edge, Class<?> type) {
    }

    private final LoaderSet owned;
    private final WalkSettings settings;
    private final BooleanSupplier cancelled;
    private final LongSupplier nanos;
    private final ObjectTable table = new ObjectTable();
    private final Labels labels = new Labels();
    private final ClassKinds kinds;
    private final FieldCache fields;
    private final Set<FieldCache.ClassSlots> staticsRead = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<String, Holder> found = new LinkedHashMap<>();
    private final Set<HitKey> hits = new HashSet<>();
    private final List<String> rootLabels = new ArrayList<>();
    private int[] rootMax = new int[0];
    private int skipped;
    private HolderText limit;
    private boolean cancelledByCaller;
    private int childDepth;
    private int currentIndex;
    private int currentRoot;
    private int nextIndex;
    private boolean others;
    private long start;
    private Pacer pacer;
    private final Deque<Integer> revived = new ArrayDeque<>();

    GraphWalk(LoaderSet owned, WalkSettings settings, BooleanSupplier cancelled, LongSupplier nanos) {
        this(owned, settings, cancelled, nanos, FieldGuard.strict());
    }

    GraphWalk(LoaderSet owned, WalkSettings settings, BooleanSupplier cancelled, LongSupplier nanos, FieldGuard guard) {
        this.owned = owned;
        this.settings = settings;
        this.cancelled = cancelled;
        this.nanos = nanos;
        this.kinds = new ClassKinds(owned);
        this.fields = new FieldCache(labels, settings.transientFields(), guard);
    }

    /** Up to five paths, or one uncertain holder saying that none was found; plus one saying which limit stopped the walk. */
    List<Holder> run(List<WalkRoot> roots) {
        start = nanos.getAsLong();
        pacer = new Pacer(settings.chunkNanos(), settings.parkNanos(), nanos, cancelled);
        rootMax = new int[roots.size()];
        for (var i = 0; i < roots.size(); i++) {
            rootLabels.add(roots.get(i).label());
            rootMax[i] = roots.get(i).maxDepth();
        }
        if (settings.maxTime().toNanos() <= 0) limit = HolderText.LIMIT_TIME;
        // The roots that may look as deep as they like are walked to the end first; the server roots, which hold nearly
        // everything, get what is left of the budget.
        for (var unlimited : new boolean[]{true, false}) {
            for (var i = 0; i < roots.size() && !finished(); i++) {
                if ((rootMax[i] == WalkRoot.UNLIMITED) == unlimited) discover(roots.get(i).start(), -1, -1, 0, i);
            }
            drain();
        }
        return result();
    }

    /** Reads the objects that wait, until none is left or the walk is over. */
    private void drain() {
        var maxNanos = settings.maxTime().toNanos();
        var steps = 0;
        while (!finished() && (!revived.isEmpty() || nextIndex < table.size())) {
            expand(revived.isEmpty() ? nextIndex++ : revived.poll());
            if (++steps % CHECK_EVERY != 0) continue;
            var now = nanos.getAsLong();
            if (cancelled.getAsBoolean()) {
                cancelledByCaller = true;
            } else if (now - start >= maxNanos) {
                limit = HolderText.LIMIT_TIME;
            } else if (!pacer.step()) {
                cancelledByCaller = true;
            }
        }
    }

    /** The probe found holders of its own already: a walk that finds no path then does not say that no holder was found. */
    void othersFound() {
        others = true;
    }

    private boolean finished() {
        return cancelledByCaller || limit != null || found.size() >= MAX_PATHS;
    }

    private List<Holder> result() {
        var checked = table.size();
        var unread = skipped + fields.skipped();
        table.release();
        var out = new ArrayList<>(found.values());
        if (out.isEmpty() && !others && !cancelledByCaller) out.add(HolderText.WALK_NOT_FOUND.holder(false, checked, unread, HolderText.BLIND_SPOTS));
        if (limit != null) out.add(HolderText.WALK_LIMIT.holder(false, limit, checked, unread));
        return out;
    }

    private void expand(int index) {
        var object = table.object(index);
        var depth = table.depth(index);
        var root = table.root(index);
        if (depth >= rootMax[root]) return;
        currentIndex = index;
        childDepth = depth + 1;
        currentRoot = root;
        var info = kinds.of(object.getClass());
        if (isTarget(object, info)) return;
        switch (info.kind()) {
            case ARRAY -> expandArray((Object[]) object);
            case LISTED -> {
                var outcome = Containers.expand(object, this, settings.elementCap());
                if (outcome == Containers.Outcome.MODIFIED || outcome == Containers.Outcome.CAPPED) skipped++;
            }
            case OPAQUE -> skipped++;
            case FIELDS -> expandFields(object, info);
            default -> {
            }
        }
    }

    private void expandArray(Object[] array) {
        var label = labels.id(HolderText.EDGE_ARRAY.text());
        var count = Math.min(array.length, settings.elementCap());
        for (var i = 0; i < count; i++) {
            var element = array[i];
            if (element != null && !child(element, label)) return;
        }
        if (array.length > count) skipped++;
    }

    private void expandFields(Object object, ClassKinds.Info info) {
        if (info.inheritsContainer()) skipped++;
        for (var level : fields.chain(object.getClass())) {
            for (var slot : level.instance()) {
                if (!follow(slot, object)) return;
            }
            if (!staticsRead.add(level)) continue;
            for (var slot : level.statics()) {
                if (!follow(slot, null)) return;
            }
        }
    }

    /** Reads one field and offers its value to the walk; false when the walk is over. */
    private boolean follow(FieldCache.Slot slot, Object holder) {
        if (slot.blocked()) return true;
        Object value;
        try {
            value = slot.field().get(holder);
        } catch (IllegalAccessException | RuntimeException unreadable) {
            skipped++;
            return true;
        }
        return value == null || child(value, slot.label());
    }

    private boolean child(Object value, int label) {
        return discover(value, currentIndex, label, childDepth, currentRoot);
    }

    /** Looks at an object that a reference led to: a hit, a thing to look into later, or nothing. False when the walk is over. */
    private boolean discover(Object value, int parent, int edge, int depth, int root) {
        var info = kinds.of(value.getClass());
        var target = isTarget(value, info);
        if (target && !hits.add(new HitKey(parent, edge, value.getClass()))) return true;
        if (!target && (info.kind() == ClassKinds.Kind.LEAF || info.kind() == ClassKinds.Kind.CLASS)) return true;
        int index;
        try {
            index = table.add(value, parent, edge, depth, root);
        } catch (OutOfMemoryError full) {
            limit = HolderText.LIMIT_MEMORY;
            return false;
        }
        if (index < 0 && !target) revive(~index, parent, edge, depth, root);
        if (index >= 0 && target) hit(value, parent, edge, root);
        if (table.size() >= settings.maxObjects()) limit = HolderText.LIMIT_OBJECTS;
        return !finished();
    }

    /**
     * An object that one root had to leave unread at its depth limit is reached again from a root that may look deeper: it
     * is given the new way in and, when it was passed over already, read after all. Otherwise a server root that meets an
     * object at its limit first would hide its contents from every plugin root.
     */
    private void revive(int existing, int parent, int edge, int depth, int root) {
        var stopped = table.depth(existing) >= rootMax[table.root(existing)];
        if (!stopped || depth >= rootMax[root]) return;
        table.rewire(existing, parent, edge, depth, root);
        if (existing < nextIndex) revived.add(existing);
    }

    private boolean isTarget(Object value, ClassKinds.Info info) {
        if (info.target()) return true;
        if (info.loader() && owned.owns((ClassLoader) value)) return true;
        return info.kind() == ClassKinds.Kind.CLASS && owned.ownsClass((Class<?>) value);
    }

    private void hit(Object value, int parent, int edge, int root) {
        var parts = new ArrayList<String>();
        var label = edge;
        for (var node = parent; ; ) {
            if (label >= 0) parts.add(labels.name(label));
            if (node < 0) break;
            label = table.edge(node);
            node = table.parent(node);
        }
        Collections.reverse(parts);
        parts.add(terminal(value));
        var path = String.join(" → ", shorten(parts));
        found.computeIfAbsent(rootLabels.get(root) + "\u0000" + path, key -> HolderText.WALK_PATH.holder(true, rootLabels.get(root), path));
    }

    private static List<String> shorten(List<String> parts) {
        if (parts.size() <= MAX_PATH_PARTS) return parts;
        var out = new ArrayList<>(parts.subList(0, KEEP_AT_EACH_END));
        out.add(HolderText.PATH_ELIDED.text(parts.size() - 2 * KEEP_AT_EACH_END));
        out.addAll(parts.subList(parts.size() - KEEP_AT_EACH_END, parts.size()));
        return out;
    }

    private static String terminal(Object value) {
        if (value instanceof Class<?> type) return HolderText.END_CLASS.text(type.getName());
        if (value instanceof ClassLoader) return HolderText.END_LOADER.text();
        return value.getClass().getTypeName();
    }

    @Override
    public int label(HolderText text, Object arg) {
        return labels.id(arg == null ? text.text() : text.text(arg));
    }

    @Override
    public boolean take(Object child, int label) {
        return child == null || child(child, label);
    }
}
