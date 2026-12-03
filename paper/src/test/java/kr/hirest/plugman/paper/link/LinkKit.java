package kr.hirest.plugman.paper.link;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.platform.Tasks;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.reflect.AccessFlag;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.time.Duration;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Real class loaders over small generated jars, and the fakes that stand in for the server. */
final class LinkKit {
    private LinkKit() {
    }

    /** A loader that can say what it has recorded, like the server's {@code findLoadedClass} access does. */
    static class Probe extends URLClassLoader {
        Probe(Path jar, ClassLoader parent) throws IOException {
            super(new URL[] {jar.toUri().toURL()}, parent);
        }

        Class<?> loaded(String name) {
            return findLoadedClass(name);
        }
    }

    /** A loader that defines the classes of its own jar before it asks the parent, as shaded code does. */
    static final class OwnFirst extends Probe {
        OwnFirst(Path jar, ClassLoader parent) throws IOException {
            super(jar, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                var loaded = findLoadedClass(name);
                if (loaded == null) {
                    try {
                        loaded = findClass(name);
                    } catch (ClassNotFoundException e) {
                        return super.loadClass(name, resolve);
                    }
                }
                return loaded;
            }
        }
    }

    /** Reads what the probes recorded; the library loaders are registered by hand. */
    static class ProbeClasses implements LoadedClasses {
        final Map<ClassLoader, ClassLoader> libraries = new IdentityHashMap<>();
        boolean available = true;

        @Override
        public boolean available() {
            return available;
        }

        @Override
        public Class<?> find(ClassLoader loader, String name) {
            return ((Probe) loader).loaded(name);
        }

        @Override
        public ClassLoader libraries(ClassLoader pluginLoader) {
            return libraries.get(pluginLoader);
        }
    }

    /** Runs every task on one extra thread and counts them. */
    static class Pool implements Tasks, AutoCloseable {
        private final ExecutorService thread;
        final AtomicInteger asyncTasks = new AtomicInteger();
        final AtomicInteger running = new AtomicInteger();
        final AtomicInteger maxRunning = new AtomicInteger();

        Pool() {
            this(1);
        }

        Pool(int threads) {
            thread = Executors.newFixedThreadPool(threads);
        }

        @Override
        public void main(Runnable r) {
            throw new UnsupportedOperationException("the linkage never uses the main thread");
        }

        @Override
        public void async(Runnable r) {
            asyncTasks.incrementAndGet();
            thread.execute(() -> {
                maxRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
                try {
                    r.run();
                } finally {
                    running.decrementAndGet();
                }
            });
        }

        @Override
        public void asyncLater(Duration d, Runnable r) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean onMain() {
            return false;
        }

        @Override
        public void close() throws InterruptedException {
            thread.shutdown();
            thread.awaitTermination(60, TimeUnit.SECONDS);
        }
    }

    /** Defines classes from bytes, so that a class can be unloaded together with its loader. */
    static final class Definer extends ClassLoader {
        Definer() {
            super(LinkKit.class.getClassLoader());
        }

        Class<?> define(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }
    }

    /** A public class that extends URLClassLoader and has a public constructor without arguments. */
    static byte[] urlLoaderClass(String name) {
        var loader = ClassDesc.of("java.net.URLClassLoader");
        return ClassFile.of().build(ClassDesc.of(name), cb -> {
            cb.withFlags(AccessFlag.PUBLIC);
            cb.withSuperclass(loader);
            cb.withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, code -> code.aload(0).iconst_0()
                .anewarray(ClassDesc.of("java.net.URL")).aconst_null().invokespecial(loader, ConstantDescs.INIT_NAME,
                    java.lang.constant.MethodTypeDesc.ofDescriptor("([Ljava/net/URL;Ljava/lang/ClassLoader;)V")).return_());
        });
    }

    static PluginInfo info(String name) {
        return new PluginInfo(new PluginId(name), "1.0", PluginKind.PAPER, PluginState.ENABLED, false, List.of(), "", Path.of(name + ".jar"),
            Set.of(), Set.of(), Set.of(), Set.of(), List.of());
    }

    /** A public class with the default constructor, and nothing else. */
    static byte[] plain(String name) {
        return ClassFile.of().build(ClassDesc.of(name), cb -> {
            cb.withFlags(AccessFlag.PUBLIC);
            cb.withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC,
                code -> code.aload(0).invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void).return_());
        });
    }

    /** A public class whose static initialiser throws: it can be loaded, but initialising it fails. */
    static byte[] booby(String name) {
        return ClassFile.of().build(ClassDesc.of(name), cb -> {
            cb.withFlags(AccessFlag.PUBLIC);
            var failure = ClassDesc.of("java.lang.IllegalStateException");
            cb.withMethodBody(ConstantDescs.CLASS_INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_STATIC,
                code -> code.new_(failure).dup().invokespecial(failure, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void).athrow());
        });
    }

    /** Makes the loader resolve the class by name, without initialising it, as the VM does when plugin code uses it. */
    static Class<?> resolve(String name, ClassLoader loader) throws ClassNotFoundException {
        return Class.forName(name, false, loader);
    }
}
