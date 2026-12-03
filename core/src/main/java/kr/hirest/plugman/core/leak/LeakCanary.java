package kr.hirest.plugman.core.leak;

import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * A pool of throwaway class loaders that behave like plugin loaders: each one defines and initialises one tiny class, so
 * a dead one is freed only by a collection that unloads classes, never by a young collection. They are made at start,
 * when PlugManX is enabled, and wait in the pool; {@link #release} hands out the oldest ones and makes new ones.
 * A released canary is referred to weakly only, and the pool holds nothing of it. Any thread.
 */
public final class LeakCanary implements CanarySource, AutoCloseable {
    public static final int POOL = 4;
    static final String CLASS_NAME = "plugman.canary.Canary";
    private static final ClassDesc CANARY = ClassDesc.of(CLASS_NAME);

    private final Deque<ClassLoader> pool = new ArrayDeque<>();
    private boolean closed;

    public LeakCanary() {
        synchronized (this) {
            fill();
        }
    }

    @Override
    public synchronized List<WeakReference<ClassLoader>> release(int count) {
        var released = new ArrayList<WeakReference<ClassLoader>>();
        while (!closed && released.size() < count && !pool.isEmpty()) released.add(new WeakReference<>(pool.removeFirst()));
        if (!closed) fill();
        return List.copyOf(released);
    }

    /**
     * Canaries waiting in the pool.
     */
    synchronized int pooled() {
        return pool.size();
    }

    /**
     * Drops the pool. Later releases give nothing.
     */
    @Override
    public synchronized void close() {
        closed = true;
        pool.clear();
    }

    private void fill() {
        while (pool.size() < POOL) pool.addLast(newCanary());
    }

    private static ClassLoader newCanary() {
        var loader = new Loader();
        loader.defineAndInitialise(canaryClass());
        return loader;
    }

    private static byte[] canaryClass() {
        return ClassFile.of().build(CANARY, builder -> builder
            .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER)
            .withField("initialised", ConstantDescs.CD_int, ClassFile.ACC_STATIC)
            .withMethodBody(ConstantDescs.CLASS_INIT_NAME, MethodTypeDesc.of(ConstantDescs.CD_void), ClassFile.ACC_STATIC,
                code -> code.iconst_1().putstatic(CANARY, "initialised", ConstantDescs.CD_int).return_()));
    }

    private static final class Loader extends ClassLoader {
        private Loader() {
            super("plugman-canary", ClassLoader.getPlatformClassLoader());
        }

        private void defineAndInitialise(byte[] bytes) {
            defineClass(CLASS_NAME, bytes, 0, bytes.length);
            try {
                Class.forName(CLASS_NAME, true, this);
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException("the canary class was not defined", e);
            }
        }
    }
}
