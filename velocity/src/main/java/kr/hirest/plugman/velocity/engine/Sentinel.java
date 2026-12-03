package kr.hirest.plugman.velocity.engine;

import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.AccessFlag;

/**
 * Stands in for the plugin object of a plugin whose constructor failed. The cleaners recognise a plugin by its container, an
 * object and the class loader of that object, so an object of an empty class is made that is defined next to the main class,
 * in the plugin's own class loader. Nothing of the plugin is initialised.
 */
final class Sentinel {
    private static final String NAME = "PlugManXNoInstance";

    private Sentinel() {
    }

    static Object in(Class<?> main) throws ReflectiveOperationException {
        var name = main.getPackageName().isEmpty() ? NAME : main.getPackageName() + "." + NAME;
        var bytes = ClassFile.of().build(ClassDesc.of(name), builder -> {
            builder.withFlags(AccessFlag.PUBLIC, AccessFlag.FINAL);
            builder.withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC,
                code -> code.aload(0).invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void).return_());
        });
        return MethodHandles.privateLookupIn(main, MethodHandles.lookup()).defineClass(bytes).getDeclaredConstructor().newInstance();
    }
}
