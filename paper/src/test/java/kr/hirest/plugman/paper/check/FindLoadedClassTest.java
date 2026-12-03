package kr.hirest.plugman.paper.check;

import kr.hirest.plugman.paper.testkit.IsolatedLoader;
import kr.hirest.plugman.paper.testkit.Marker;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandle;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The way the two plugin loaders are asked (06 A27), proved on a class loader of our own, which is legal in the same way:
 * the lookup class is a subclass of {@code ClassLoader} in the open unnamed module. The real plugin loaders need a jar with
 * a plugin main class and are checked on a server.
 */
class FindLoadedClassTest {
    @Test
    void aProtectedMethodOfClassLoaderIsReachedThroughAnInheritedHandle() throws Throwable {
        var handles = new Handles();
        MethodHandle find = handles.inherited(IsolatedLoader.class, "findLoadedClass", true, Class.class, String.class);
        var loader = new IsolatedLoader(Marker.class);
        assertNull((Class<?>) find.invoke(loader, Marker.class.getName()), "not loaded yet");
        var loaded = loader.loadClass(Marker.class.getName());
        assertSame(loaded, (Class<?>) find.invoke(loader, Marker.class.getName()));
        assertNull((Class<?>) find.invoke(loader, "does.not.Exist"));
        assertTrue(handles.asked().containsKey(IsolatedLoader.class.getName() + "#findLoadedClass"));
    }

    @Test
    void anAbsentInheritedMemberIsOptionalOrAnError() {
        var handles = new Handles();
        assertNull(handles.inherited(IsolatedLoader.class, "noSuchMethod", false, Class.class, String.class));
        assertTrue(handles.absent().contains(IsolatedLoader.class.getName() + "#noSuchMethod"));
        assertThrows(MissingInternalException.class, () -> handles.inherited(IsolatedLoader.class, "noSuchMethod", true, Class.class, String.class));
    }

    @Test
    void onlyPluginLoadersCanBeAsked() {
        var loaders = Internals.resolve().classLoaders();
        var plain = new IsolatedLoader();
        assertFalse(loaders.canFindLoaded(plain));
        assertThrows(IllegalArgumentException.class, () -> loaders.findLoadedClass(plain, "x.Y"));
        assertNotNull(loaders);
    }
}
