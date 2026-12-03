package kr.hirest.plugman.velocity.testkit;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.classfile.Annotation;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Builds small plugin jars and class files with the class file API, so no plugin class has to be compiled. */
public final class TestJars {
    private TestJars() {
    }

    /** A jar with a {@code velocity-plugin.json} of this id and main class, and the given extra entries. */
    public static Path plugin(Path dir, String file, String id, String main, Map<String, byte[]> entries) throws IOException {
        var all = new LinkedHashMap<String, byte[]>();
        all.put("velocity-plugin.json", ("{\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"version\":\"1.0\",\"main\":\"" + main + "\"}")
            .getBytes(StandardCharsets.UTF_8));
        all.putAll(entries);
        return jar(dir.resolve(file), all);
    }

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

    /** A public class with a public no-argument constructor and no other member. */
    public static byte[] empty(String name) {
        return ClassFile.of().build(ClassDesc.of(name), cb -> {
            cb.withFlags(AccessFlag.PUBLIC);
            cb.withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC,
                code -> code.aload(0).invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void).return_());
        });
    }

    /**
     * A class with a public no-argument constructor and one method {@code m()} that refers to {@code owner.method}
     * (as a static call, never run), so that the constant pool has the reference.
     */
    public static byte[] calling(String name, String owner, String method) {
        return ClassFile.of().build(ClassDesc.of(name), cb -> {
            cb.withFlags(AccessFlag.PUBLIC);
            cb.withMethodBody("m", ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC,
                code -> code.invokestatic(ClassDesc.of(owner), method, ConstantDescs.MTD_void).return_());
        });
    }

    /** A class that implements {@code java.sql.Driver} by name only (no method), never loaded. */
    public static byte[] implementing(String name, String iface) {
        return ClassFile.of().build(ClassDesc.of(name), cb -> {
            cb.withFlags(AccessFlag.PUBLIC);
            cb.withInterfaceSymbols(ClassDesc.of(iface));
        });
    }

    /**
     * A class with one method {@code handler(param, extra)} marked {@code @Subscribe} (or not).
     *
     * @param returns the return type, or {@code void}
     */
    public static byte[] listener(String name, String param, String extra, String returns, boolean subscribe) {
        var event = ClassDesc.of(param);
        var ret = returns.equals("void") ? ConstantDescs.CD_void : ClassDesc.of(returns);
        var type = extra == null ? MethodTypeDesc.of(ret, event) : MethodTypeDesc.of(ret, event, ClassDesc.of(extra));
        return ClassFile.of().build(ClassDesc.of(name), cb -> {
            cb.withFlags(AccessFlag.PUBLIC);
            cb.withMethod("handler", type, ClassFile.ACC_PUBLIC, mb -> {
                if (subscribe) {
                    mb.with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(ClassDesc.of("com.velocitypowered.api.event.Subscribe"))));
                }
                mb.withCode(code -> {
                    if (ret.equals(ConstantDescs.CD_void)) code.return_();
                    else code.aconst_null().areturn();
                });
            });
        });
    }

    /**
     * A public class whose static method {@code run()} creates an instance of {@code uses} and asks for
     * {@code Class.forName(byName)}, so a class loader resolves both when it is called. Needs a no-argument constructor in
     * {@code uses}.
     */
    public static byte[] user(String name, String uses, String byName) {
        var thing = ClassDesc.of(uses);
        return ClassFile.of().build(ClassDesc.of(name), cb -> {
            cb.withFlags(AccessFlag.PUBLIC);
            cb.withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC,
                code -> code.aload(0).invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void).return_());
            cb.withMethodBody("run", ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> {
                code.new_(thing).dup().invokespecial(thing, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void).pop();
                if (byName != null) {
                    code.ldc(byName).invokestatic(ConstantDescs.CD_Class, "forName", MethodTypeDesc.of(ConstantDescs.CD_Class, ConstantDescs.CD_String)).pop();
                }
                code.return_();
            });
        });
    }

    /** The entry name of a class. */
    public static String entry(String className) {
        return className.replace('.', '/') + ".class";
    }
}
