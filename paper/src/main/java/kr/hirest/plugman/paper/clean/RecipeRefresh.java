package kr.hirest.plugman.paper.clean;

import net.minecraft.server.MinecraftServer;

import java.util.Objects;

/**
 * After recipes left the table the server has to make what it derives from it again and send it to every player, which
 * costs more than the rest of a removal together. A plugin that is reloaded registers its recipes again, and the server
 * does all that for each of them; so the removal only notes that it is due, and the end of the operation does it when
 * nobody has done it since (06 A17: at most once). Until then the table itself is right: nothing can be crafted from a
 * removed recipe, only the recipe book still shows it. Main thread.
 */
public final class RecipeRefresh {
    /** The recipe manager. */
    interface Table {
        /** Which manager there is; a data reload makes another one, with everything derived. */
        Object manager();

        /** What the manager derives last known; another object after every time it has done so. */
        Object derived();

        void refresh();
    }

    private final Table table;
    /** Null while nothing is due. */
    private Object manager;
    private Object derived;

    RecipeRefresh(Table table) {
        this.table = Objects.requireNonNull(table, "table");
    }

    /** The manager of the running server. Its no-argument call also sends the recipes, so nothing else has to. */
    public static RecipeRefresh live() {
        return new RecipeRefresh(new Table() {
            @Override
            public Object manager() {
                return MinecraftServer.getServer().getRecipeManager();
            }

            @Override
            public Object derived() {
                try {
                    return MinecraftServer.getServer().getRecipeManager().getLearnableRecipes();
                } catch (LinkageError optional) {
                    // not known on this server: then it counts as not done
                    return null;
                }
            }

            @Override
            public void refresh() {
                MinecraftServer.getServer().getRecipeManager().finalizeRecipeLoading();
            }
        });
    }

    /** Recipes were just removed. */
    void removed() {
        manager = table.manager();
        derived = table.derived();
    }

    /**
     * The operation is over.
     *
     * @return whether it was still to be done
     */
    public boolean finish() {
        if (manager == null) return false;
        var needed = table.manager() == manager && table.derived() == derived;
        manager = null;
        derived = null;
        if (needed) table.refresh();
        return needed;
    }
}
