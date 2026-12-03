package kr.hirest.plugman.paper.inspect;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicCallSiteDesc;
import java.lang.constant.MethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Builds small plugin jars and class files with the class file API: nothing is compiled and nothing is ever loaded. */
public final class Jars {
    private Jars() {
    }

    /** A server that accepts every plugin API version up to 26.3. */
    public static final ApiRange API = new ApiRange("none", "26.3");
    public static final String LIFECYCLE = "io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents";
    public static final String REGISTRY_EVENTS = "io.papermc.paper.registry.event.RegistryEvents";
    public static final String PROVIDER = "io.papermc.paper.registry.event.RegistryEventProvider";

    /** A jar of the given entries, in order; text entries are given as strings through {@link #text}. */
    public static Path jar(Path file, Map<String, byte[]> entries) throws IOException {
        try (OutputStream out = Files.newOutputStream(file); var zip = new ZipOutputStream(out)) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return file;
    }

    public static byte[] text(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    public static String entry(String className) {
        return className.replace('.', '/') + ".class";
    }

    /** Entries of classes, by their dotted names, in a map ready for {@link #jar}. */
    public static Map<String, byte[]> with(Map<String, byte[]> base, Cls... classes) {
        var all = new LinkedHashMap<>(base);
        for (var cls : classes) all.put(entry(cls.name), cls.bytes());
        return all;
    }

    public static Map<String, byte[]> plugin(String name, String main, String extraYaml) {
        var all = new LinkedHashMap<String, byte[]>();
        all.put("plugin.yml", text("name: " + name + "\nversion: '1.0'\nmain: " + main + "\n" + extraYaml));
        return all;
    }

    /** A paper-plugin.yml; {@code bootstrapper} may be null. */
    public static Map<String, byte[]> paper(String name, String main, String bootstrapper, String extraYaml) {
        var all = new LinkedHashMap<String, byte[]>();
        all.put("paper-plugin.yml", text("name: " + name + "\nversion: '1.0'\nmain: " + main + "\napi-version: '1.21'\n"
            + (bootstrapper == null ? "" : "bootstrapper: " + bootstrapper + "\n") + extraYaml));
        return all;
    }

    /** A class made of the calls and references that are added to it, all in one static method {@code run()}. */
    public static final class Cls {
        public final String name;
        private String superName = "java.lang.Object";
        private final List<String> interfaces = new ArrayList<>();
        private final List<Consumer<CodeBuilder>> body = new ArrayList<>();
        private int major = ClassFile.latestMajorVersion();

        private Cls(String name) {
            this.name = name;
        }

        public static Cls of(String name) {
            return new Cls(name);
        }

        public Cls extending(String type) {
            superName = type;
            return this;
        }

        public Cls implementing(String type) {
            interfaces.add(type);
            return this;
        }

        public Cls version(int value) {
            major = value;
            return this;
        }

        /** {@code owner.method()} as a static call. */
        public Cls call(String owner, String method) {
            return call(owner, method, "()V", Kind.STATIC);
        }

        public Cls call(String owner, String method, String descriptor, Kind kind) {
            body.add(code -> {
                var type = MethodTypeDesc.ofDescriptor(descriptor);
                if (kind != Kind.STATIC) code.aconst_null();
                for (var i = 0; i < type.parameterCount(); i++) {
                    if (type.parameterType(i).isPrimitive()) code.iconst_0();
                    else code.aconst_null();
                }
                var target = ClassDesc.of(owner);
                switch (kind) {
                    case STATIC -> code.invokestatic(target, method, type);
                    case VIRTUAL -> code.invokevirtual(target, method, type);
                    case INTERFACE -> code.invokeinterface(target, method, type);
                    case SPECIAL -> code.invokespecial(target, method, type);
                }
                var returned = type.returnType().descriptorString();
                if (returned.equals("J") || returned.equals("D")) code.pop2();
                else if (!returned.equals("V")) code.pop();
            });
            return this;
        }

        /** {@code new type()}, the constructor is called and the object dropped. */
        public Cls construct(String type) {
            body.add(code -> code.new_(ClassDesc.of(type)).dup().invokespecial(ClassDesc.of(type), "<init>", ConstantDescs.MTD_void).pop());
            return this;
        }

        /** {@code getstatic owner.field}, the value dropped. */
        public Cls field(String owner, String field, String type) {
            body.add(code -> code.getstatic(ClassDesc.of(owner), field, ClassDesc.of(type)).pop());
            return this;
        }

        public Cls string(String text) {
            body.add(code -> code.ldc(text).pop());
            return this;
        }

        /** A lambda {@code Runnable} that calls {@code owner.method()}. */
        public Cls lambdaTo(String owner, String method) {
            body.add(code -> code.invokedynamic(DynamicCallSiteDesc.of(
                MethodHandleDesc.ofMethod(DirectMethodHandleDesc.Kind.STATIC, ClassDesc.of("java.lang.invoke.LambdaMetafactory"), "metafactory",
                    MethodTypeDesc.ofDescriptor("(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
                        + "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;")),
                "run", MethodTypeDesc.of(ClassDesc.of("java.lang.Runnable")), ConstantDescs.MTD_void,
                MethodHandleDesc.ofMethod(DirectMethodHandleDesc.Kind.STATIC, ClassDesc.of(owner), method, ConstantDescs.MTD_void),
                ConstantDescs.MTD_void)).pop());
            return this;
        }

        /** A method handle constant for {@code owner::method}, as a method reference compiles to when it is not a lambda. */
        public Cls methodHandle(String owner, String method) {
            body.add(code -> code.ldc(MethodHandleDesc.ofMethod(DirectMethodHandleDesc.Kind.STATIC, ClassDesc.of(owner), method,
                ConstantDescs.MTD_void)).pop());
            return this;
        }

        public byte[] bytes() {
            return ClassFile.of(ClassFile.StackMapsOption.DROP_STACK_MAPS).build(ClassDesc.of(name), cb -> {
                cb.withVersion(major, 0);
                cb.withFlags(AccessFlag.PUBLIC);
                cb.withSuperclass(ClassDesc.of(superName));
                cb.withInterfaceSymbols(interfaces.stream().map(ClassDesc::of).toList());
                cb.withMethodBody("run", ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> {
                    body.forEach(step -> step.accept(code));
                    code.return_();
                });
            });
        }
    }

    /**
     * A jar of the entries plus one entry that inflates to {@code actual} zero bytes while its central directory says
     * {@code declared}: what a hostile jar does to a scan that trusts the header.
     */
    public static Path lying(Path file, Map<String, byte[]> entries, String name, int actual, int declared) throws IOException {
        try (OutputStream out = Files.newOutputStream(file); var zip = new ZipOutputStream(out)) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
            zip.putNextEntry(new ZipEntry(name));
            var chunk = new byte[1 << 20];
            for (var written = 0; written < actual; written += chunk.length) zip.write(chunk, 0, Math.min(chunk.length, actual - written));
            zip.closeEntry();
        }
        var bytes = Files.readAllBytes(file);
        for (var at = 0; at + 46 < bytes.length; at++) {
            if (bytes[at] != 'P' || bytes[at + 1] != 'K' || bytes[at + 2] != 1 || bytes[at + 3] != 2) continue;
            var length = (bytes[at + 28] & 0xFF) | (bytes[at + 29] & 0xFF) << 8;
            if (!new String(bytes, at + 46, length, StandardCharsets.UTF_8).equals(name)) continue;
            for (var i = 0; i < 4; i++) bytes[at + 24 + i] = (byte) (declared >>> (8 * i));
        }
        Files.write(file, bytes);
        return file;
    }

    public enum Kind { STATIC, VIRTUAL, INTERFACE, SPECIAL }
}
