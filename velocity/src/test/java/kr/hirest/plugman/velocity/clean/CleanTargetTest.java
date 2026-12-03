package kr.hirest.plugman.velocity.clean;

import kr.hirest.plugman.velocity.testkit.Fakes;
import kr.hirest.plugman.velocity.testkit.TestJars;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Ownership by class loader, also for a plugin that runs its code in a child loader. */
class CleanTargetTest {
    /** A loader that defines one class from bytes. */
    private static final class Defining extends ClassLoader {
        Defining(ClassLoader parent) {
            super(parent);
        }

        Class<?> define(String name) {
            var bytes = TestJars.empty(name);
            return defineClass(name, bytes, 0, bytes.length);
        }
    }

    @Test
    void anObjectOfAChildLoaderOfTheTargetIsTheTargets() throws Exception {
        var targetLoader = new Defining(CleanTargetTest.class.getClassLoader());
        var main = targetLoader.define("t.Main").getConstructor().newInstance();
        var target = CleanTarget.of(new Fakes.Container("t", main));
        var child = new Defining(targetLoader);
        var sibling = new Defining(CleanTargetTest.class.getClassLoader());

        assertTrue(target.owns(child.define("t.Thing").getConstructor().newInstance()), "a jar-in-jar loader below the plugin loader");
        assertTrue(target.owns(child.define("t.Other")));
        assertTrue(target.owns(main));
        assertFalse(target.owns(sibling.define("t.Foreign").getConstructor().newInstance()));
        assertFalse(target.owns(new Object()));
    }
}
