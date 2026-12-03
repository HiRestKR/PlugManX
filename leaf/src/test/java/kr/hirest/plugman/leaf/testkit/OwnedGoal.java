package kr.hirest.plugman.leaf.testkit;

import net.minecraft.world.entity.ai.goal.Goal;

/** A mob goal of a plugin. */
public class OwnedGoal extends Goal {
    @Override
    public boolean canUse() {
        return false;
    }
}
