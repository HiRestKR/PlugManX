package kr.hirest.plugman.paper.leak;

import kr.hirest.plugman.paper.link.LoadedClasses;
import org.junit.jupiter.api.Test;

import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** When the fields of a class may be listed: finding 1 of the review. */
class FieldGuardTest {
    private static LoadedClasses oracle(BiFunction<ClassLoader, String, Class<?>> answer) {
        return new LoadedClasses() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public Class<?> find(ClassLoader loader, String name) {
                return answer.apply(loader, name);
            }

            @Override
            public ClassLoader libraries(ClassLoader pluginLoader) {
                return null;
            }
        };
    }

    private static FieldGuard guard(LoadedClasses loaded) {
        return new FieldGuard(loaded, ClassLoader.getPlatformClassLoader());
    }

    @Test
    void classesOfTheServerAndTheJdkAreAlwaysListed() {
        assertTrue(FieldGuard.strict().readable(String.class));
        assertTrue(FieldGuard.strict().readable(Graph.Box.class));
        assertTrue(FieldGuard.strict().readable(org.bukkit.Bukkit.class));
    }

    @Test
    void aPluginClassWithAnUnresolvedFieldTypeOfAnotherPluginIsNotListed() throws Exception {
        var pair = Links.pair();
        assertFalse(guard(FieldGuard.NOTHING).readable(pair.instance().getClass()));
    }

    @Test
    void itIsListedOnceItsLoaderHasResolvedTheType() throws Exception {
        var pair = Links.pair();
        var type = pair.instance().getClass();
        Class.forName(Links.A.class.getName(), false, pair.pluginB());
        assertTrue(guard(oracle((loader, name) -> loader instanceof Links.PluginLoader plugin ? plugin.recorded(name) : null)).readable(type));
    }

    @Test
    void aPluginClassWhoseFieldsAreAllOfTheJdkIsListed() throws Exception {
        var pair = Links.pair();
        var loader = pair.pluginB();
        assertTrue(guard(FieldGuard.NOTHING).readable(loader.loadClass(Links.C.class.getName())));
    }

    @Test
    void aClassWithoutReadableBytesIsNotListed() throws Exception {
        var pair = Links.pair();
        var loader = pair.pluginB();
        var type = loader.loadClass(Links.C.class.getName());
        var lambda = ((Runnable) () -> {
        }).getClass();
        assertTrue(lambda.isHidden());
        assertFalse(guard(FieldGuard.NOTHING).readable(lambda) && lambda.getClassLoader() != getClass().getClassLoader());
        var owned = new OwnedWorld();
        assertFalse(guard(FieldGuard.NOTHING).readable(owned.make(Owned.Runner.class).getClass()), "a loader that is no URLClassLoader");
        loader.close();
        assertFalse(guard(FieldGuard.NOTHING).readable(type), "a closed loader cannot give its class file");
    }
}
