package kr.hirest.plugman.paper.testkit;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;

/**
 * Class files made on the spot, for tests of what reads class headers: abstract classes and interfaces of the given
 * names, optionally with the static {@code getHandlerList} of a Bukkit event. Names are internal ({@code a/B}).
 */
public final class ClassFactory {
    private static final ClassDesc HANDLERS = ClassDesc.of("org.bukkit.event.HandlerList");
    private static final MethodTypeDesc NO_ARGS = MethodTypeDesc.of(ConstantDescs.CD_void);
    private static final MethodTypeDesc ACCESSOR = MethodTypeDesc.of(HANDLERS);
    private static final int ABSTRACT_CLASS = ClassFile.ACC_PUBLIC | ClassFile.ACC_ABSTRACT | ClassFile.ACC_SUPER;
    private static final int PUBLIC_STATIC = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;

    private ClassFactory() {
    }

    /** An abstract class with nothing in it. */
    public static byte[] plain(String name, String parent, String... interfaces) {
        return ClassFile.of().build(desc(name), builder -> {
            builder.withFlags(ABSTRACT_CLASS).withSuperclass(desc(parent));
            for (var type : interfaces) builder.withInterfaceSymbols(desc(type));
        });
    }

    /** An abstract class that keeps a handler list in a static field and hands it out with a static {@code getHandlerList}. */
    public static byte[] withList(String name, String parent) {
        var self = desc(name);
        return ClassFile.of().build(self, builder -> {
            builder.withFlags(ABSTRACT_CLASS).withSuperclass(desc(parent));
            builder.withField("HANDLERS", HANDLERS, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC);
            builder.withMethodBody("<clinit>", NO_ARGS, ClassFile.ACC_STATIC, code -> code.new_(HANDLERS).dup()
                .invokespecial(HANDLERS, "<init>", NO_ARGS).putstatic(self, "HANDLERS", HANDLERS).return_());
            builder.withMethodBody("getHandlerList", ACCESSOR, PUBLIC_STATIC, code -> code.getstatic(self, "HANDLERS", HANDLERS).areturn());
        });
    }

    /** A class or interface whose static {@code getHandlerList} returns nothing: the header says what a scan looks at. */
    public static byte[] accessorOnly(String name, String parent, boolean asInterface) {
        return ClassFile.of().build(desc(name), builder -> {
            builder.withFlags(asInterface ? ClassFile.ACC_PUBLIC | ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT : ABSTRACT_CLASS)
                .withSuperclass(desc(parent));
            builder.withMethodBody("getHandlerList", ACCESSOR, PUBLIC_STATIC, code -> code.aconst_null().areturn());
        });
    }

    /** A jar with these files; the keys are entry names. */
    public static Path jar(Path file, Map<String, byte[]> entries) throws IOException {
        try (var out = new JarOutputStream(Files.newOutputStream(file))) {
            for (var entry : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        return file;
    }

    private static ClassDesc desc(String internal) {
        return ClassDesc.ofInternalName(internal);
    }
}
