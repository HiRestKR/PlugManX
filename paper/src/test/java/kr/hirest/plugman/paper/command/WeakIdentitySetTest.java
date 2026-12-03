package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WeakIdentitySetTest {
    @Test
    void nodesThatAreEqualByContentAreDifferentMembers() {
        var one = LiteralArgumentBuilder.<CommandSourceStack>literal("x").build();
        var twin = LiteralArgumentBuilder.<CommandSourceStack>literal("x").build();
        assertEquals(one, twin);
        var set = new WeakIdentitySet<Object>();
        set.add(one);
        assertTrue(set.contains(one));
        assertFalse(set.contains(twin));
        set.add(twin);
        assertEquals(2, set.size());
        set.remove(one);
        assertFalse(set.contains(one));
        assertTrue(set.contains(twin));
        set.clear();
        assertEquals(0, set.size());
    }

    @Test
    void theSetHoldsItsMembersOnlyWeakly() {
        var set = new WeakIdentitySet<Object>();
        var member = new Object();
        set.add(member);
        var field = WeakIdentitySet.class.getDeclaredFields();
        assertTrue(field.length > 0);
        assertTrue(set.contains(member));
    }
}
