package kr.hirest.plugman.paper.leak;

import java.lang.ref.WeakReference;
import java.net.URL;
import java.net.URLClassLoader;

/**
 * Two plugins as the review of finding 1 built them: class {@code B} has a field of the type {@code A}, which belongs to
 * another loader, and never uses it. Loader B asks loader A for that one name, as a server's plugin loader group does.
 */
public final class Links {
    private Links() {
    }

    /** The class that the other plugin owns. */
    public static class A {
    }

    /** Has a field of a class of another plugin that nothing has ever resolved. */
    public static class B {
        private A hook;

        public Object marker() {
            return "b";
        }
    }

    /** A class of a plugin with a static singleton, as plugins keep them. */
    public static class D {
        public static Object cache;
        public Object own;
    }

    /** Has fields of the JDK only. */
    public static class C {
        private String name;
        private java.util.List<Object> list;
        private int[] numbers;
    }

    /** A plugin loader of the test: defines everything itself, except one name that it asks another loader for. */
    public static final class PluginLoader extends URLClassLoader {
        private final String delegated;
        private final WeakReference<ClassLoader> other;

        PluginLoader(URL[] urls, String delegated, ClassLoader other) {
            super(urls, ClassLoader.getPlatformClassLoader());
            this.delegated = delegated;
            this.other = new WeakReference<>(other);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.equals(delegated)) return other.get().loadClass(name);
            return super.loadClass(name, resolve);
        }

        /** What this loader has recorded under the name, without loading anything. */
        public Class<?> recorded(String name) {
            return findLoadedClass(name);
        }
    }

    /** Where the compiled classes of the test are, to be used as the class path of the two loaders. */
    static URL[] classes() {
        return new URL[]{Links.class.getProtectionDomain().getCodeSource().getLocation()};
    }

    /** The plugin B, with an instance of B made inside it and the loader of plugin A held only weakly. */
    record Pair(PluginLoader pluginB, Object instance, WeakReference<ClassLoader> pluginA) {
    }

    static Pair pair() throws ReflectiveOperationException {
        var a = new URLClassLoader(classes(), ClassLoader.getPlatformClassLoader());
        var b = new PluginLoader(classes(), A.class.getName(), a);
        var instance = b.loadClass(B.class.getName()).getDeclaredConstructor().newInstance();
        return new Pair(b, instance, new WeakReference<>(a));
    }
}
