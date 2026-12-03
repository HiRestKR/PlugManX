package kr.hirest.plugman.paper.check;

import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import org.bukkit.conversations.Conversation;
import org.bukkit.craftbukkit.command.CraftConsoleCommandSender;
import org.bukkit.craftbukkit.conversations.ConversationTracker;
import org.bukkit.craftbukkit.entity.CraftHumanEntity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Entity;
import org.bukkit.permissions.PermissibleBase;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.plugin.Plugin;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.lang.ref.WeakReference;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Per-player and per-mob state that the server keeps private and that a plugin can leave behind: hidden entities,
 * conversations, permission attachments, mob goals. All required except the table of plugin references. Main thread.
 */
@SuppressWarnings("removal")
public final class EntityInternals {
    private static final String PLAYER = "org.bukkit.craftbukkit.entity.CraftPlayer";
    private static final String CONSOLE = "org.bukkit.craftbukkit.command.CraftConsoleCommandSender";
    private static final String TRACKER = "org.bukkit.craftbukkit.conversations.ConversationTracker";
    private static final String HUMAN = "org.bukkit.craftbukkit.entity.CraftHumanEntity";
    private static final String PERMISSIBLE = "org.bukkit.permissions.PermissibleBase";
    private static final String MOB = "net.minecraft.world.entity.Mob";

    private final VarHandle inverted;
    private final VarHandle playerTracker;
    private final VarHandle consoleTracker;
    private final VarHandle queue;
    private final VarHandle humanPermissible;
    private final VarHandle attachments;
    private final VarHandle goals;
    private final VarHandle pluginReferences;
    private final MethodHandle hideEntity0;

    EntityInternals(Handles h) {
        inverted = h.field(PLAYER, "invertedVisibilityEntities", true);
        playerTracker = h.field(PLAYER, "conversationTracker", true);
        consoleTracker = h.field(CONSOLE, "conversationTracker", true);
        queue = h.field(TRACKER, "conversationQueue", true);
        humanPermissible = h.field(HUMAN, "perm", true);
        attachments = h.field(PERMISSIBLE, "attachments", true);
        goals = h.field(MOB, "goalSelector", true);
        pluginReferences = h.field(PLAYER, "pluginWeakReferences", false);
        hideEntity0 = h.method(PLAYER, "hideEntity0", true, Plugin.class, Entity.class);
    }

    /** Entities that plugins hid from this player: entity id to the plugins that hid it. */
    @SuppressWarnings("unchecked")
    public Map<UUID, Set<WeakReference<Plugin>>> hiddenEntities(CraftPlayer player) {
        return (Map<UUID, Set<WeakReference<Plugin>>>) inverted.get(player);
    }

    /**
     * Optional: the server's static table of one weak reference per plugin name; its keys compare by name, so the
     * reference of an old instance is shared with a new instance of the same name.
     *
     * @throws MissingInternalException when this server has no such table
     */
    @SuppressWarnings("unchecked")
    public Map<Plugin, WeakReference<Plugin>> pluginReferences() {
        return (Map<Plugin, WeakReference<Plugin>>) Handles.need(pluginReferences, PLAYER + "#pluginWeakReferences").get();
    }

    /** Hides an entity for one plugin without the check that the plugin is enabled. */
    public void hideEntity(CraftPlayer player, Plugin plugin, Entity entity) {
        try {
            hideEntity0.invoke(player, plugin, entity);
        } catch (Throwable e) {
            throw Handles.unwrap(e);
        }
    }

    public ConversationTracker conversations(CraftPlayer player) {
        return (ConversationTracker) playerTracker.get(player);
    }

    public ConversationTracker conversations(CraftConsoleCommandSender console) {
        return (ConversationTracker) consoleTracker.get(console);
    }

    public LinkedList<Conversation> conversationQueue(ConversationTracker tracker) {
        @SuppressWarnings("unchecked")
        var list = (LinkedList<Conversation>) queue.get(tracker);
        return list;
    }

    /** The permissions of a player. The console's is the public field {@code ServerCommandSender.perm}. */
    public PermissibleBase permissible(CraftHumanEntity human) {
        return (PermissibleBase) humanPermissible.get(human);
    }

    /** Permission attachments of any plugin, live. */
    @SuppressWarnings("unchecked")
    public List<PermissionAttachment> attachments(PermissibleBase permissible) {
        return (List<PermissionAttachment>) attachments.get(permissible);
    }

    /** The goal selector of a mob; its target selector is the public field {@code targetSelector}. */
    public GoalSelector goalSelector(Mob mob) {
        return (GoalSelector) goals.get(mob);
    }
}
