package kr.hirest.plugman.velocity.clean;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.velocity.internals.PluginHandles;
import kr.hirest.plugman.velocity.internals.VelocityInternals;

import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.util.function.ToIntFunction;

/**
 * Deregisters the JDBC drivers that the target's class loader defined. {@code DriverManager} lets only a caller whose own
 * class loader can see the driver class deregister it, and it checks that with {@code Class.forName(name, true, loader)} for
 * every registered driver, which would load and initialise a copy of an other plugin's driver in the target and run its
 * static initialiser. So a small class, written here with the class file API, is defined in a throwaway class loader that
 * answers only with JDK classes and with classes the target's loader has already loaded (never loading one): drivers of
 * the target that are loaded are seen and deregistered, a driver that another plugin registered is not allowed and skipped,
 * and nothing of the target runs. A driver class that the target loaded but did not initialise is initialised by the check when
 * another plugin has registered a driver of the same name (limit); an error from that is survived by hiding the class and
 * walking again. A driver that a child loader of the target defined is not seen (limit). PlugManX itself
 * never calls {@code DriverManager.getDrivers()}. Engine thread; idempotent; a failure is recorded.
 */
public final class JdbcDrivers {
    private static final String HELPER = "PlugManXJdbcSweep";
    private static final int RETRIES = 8;

    private final PluginHandles plugins;

    public JdbcDrivers(VelocityInternals internals) {
        plugins = internals.plugins();
    }

    /** @return how many drivers were deregistered */
    public int deregister(CleanTarget target, CleanLog log) {
        var n = new int[1];
        log.guard(MessageKey.CLEAN_JDBC_DRIVERS, () -> n[0] = sweep(target));
        log.count(MessageKey.CLEAN_JDBC_DRIVERS, n[0]);
        return n[0];
    }

    /** A class loader that knows the JDK, the helper it defined, and what the target's loader has loaded already. */
    private static final class Sweeper extends ClassLoader {
        private final PluginHandles plugins;
        private final ClassLoader target;
        private final java.util.Set<String> hidden;
        private volatile String last;

        Sweeper(PluginHandles plugins, ClassLoader target, java.util.Set<String> hidden) {
            super(ClassLoader.getPlatformClassLoader());
            this.plugins = plugins;
            this.target = target;
            this.hidden = hidden;
        }

        Class<?> define(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }

        /** The last class of the target that this loader answered with. */
        String last() {
            return last;
        }


        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                var defined = findLoadedClass(name);
                if (defined != null) return defined;
                if (name.startsWith("java.")) return getParent().loadClass(name);
                if (hidden.contains(name)) throw new ClassNotFoundException(name);
                var loaded = plugins.isPluginLoader(target) ? plugins.findLoadedClass(target, name) : null;
                if (loaded != null) {
                    last = name;
                    return loaded;
                }
                throw new ClassNotFoundException(name);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private int sweep(CleanTarget target) throws ReflectiveOperationException {
        var hidden = new java.util.HashSet<String>();
        for (var attempt = 0; ; attempt++) {
            // a new loader for every walk: the JVM remembers which class a loader answered for a name and would not ask again
            var sweeper = new Sweeper(plugins, target.loader(), hidden);
            var helper = sweeper.define(HELPER, helperBytes());
            try {
                return ((ToIntFunction<Object>) helper.getDeclaredConstructor().newInstance()).applyAsInt(target.loader());
            } catch (LinkageError broken) {
                // the proxy checks a driver with Class.forName(name, true, ...) and catches only Exception: a class of the target
                // that fails to initialise there ends the walk. That class is hidden and the walk starts again.
                var culprit = sweeper.last();
                if (attempt >= RETRIES || culprit == null || !hidden.add(culprit)) throw broken;
            }
        }
    }

    /** {@code public final class PlugManXJdbcSweep implements ToIntFunction}: deregisters the drivers whose loader is the argument. */
    private static byte[] helperBytes() {
        var manager = ClassDesc.of("java.sql.DriverManager");
        var driver = ClassDesc.of("java.sql.Driver");
        var enumeration = ClassDesc.of("java.util.Enumeration");
        var loaderType = ClassDesc.of("java.lang.ClassLoader");
        var getClass = MethodTypeDesc.of(ConstantDescs.CD_Class);
        var getLoader = MethodTypeDesc.of(loaderType);
        return ClassFile.of().build(ClassDesc.of(HELPER), cb -> {
            cb.withFlags(AccessFlag.PUBLIC, AccessFlag.FINAL);
            cb.withInterfaceSymbols(ClassDesc.of("java.util.function.ToIntFunction"));
            cb.withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC,
                code -> code.aload(0).invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void).return_());
            cb.withMethodBody("applyAsInt", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_Object), ClassFile.ACC_PUBLIC, code -> {
                var loop = code.newLabel();
                var done = code.newLabel();
                code.invokestatic(manager, "getDrivers", MethodTypeDesc.of(enumeration)).astore(2);
                code.iconst_0().istore(3);
                code.labelBinding(loop);
                code.aload(2).invokeinterface(enumeration, "hasMoreElements", MethodTypeDesc.of(ConstantDescs.CD_boolean)).ifeq(done);
                code.aload(2).invokeinterface(enumeration, "nextElement", MethodTypeDesc.of(ConstantDescs.CD_Object)).checkcast(driver).astore(4);
                code.aload(4).invokevirtual(ConstantDescs.CD_Object, "getClass", getClass).invokevirtual(ConstantDescs.CD_Class, "getClassLoader", getLoader);
                code.aload(1);
                code.if_acmpne(loop);
                code.aload(4).invokestatic(manager, "deregisterDriver", MethodTypeDesc.of(ConstantDescs.CD_void, driver));
                code.iinc(3, 1).goto_(loop);
                code.labelBinding(done);
                code.iload(3).ireturn();
            });
        });
    }
}
