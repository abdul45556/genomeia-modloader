package genomeia.modloader;

import genomeia.modloader.api.ClassTransformer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** ASM helpers shared by mods through ModContext.registerMethodEntryHook. */
final class AsmHooks {

    static ClassTransformer methodEntryHookFor(String methodName, String methodDesc,
                                               String callbackInternalName, String callbackName, String callbackDesc) {
        return (className, classBytes) -> {
            try {
                ClassReader reader = new ClassReader(classBytes);
                ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
                ClassVisitor visitor = new ClassVisitor(Opcodes.ASM9, writer) {
                    @Override
                    public MethodVisitor visitMethod(int access, String name, String desc,
                                                     String signature, String[] exceptions) {
                        MethodVisitor mv = super.visitMethod(access, name, desc, signature, exceptions);
                        if (mv == null || !name.equals(methodName) || !desc.equals(methodDesc)) return mv;
                        if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) return mv;
                        return new MethodVisitor(Opcodes.ASM9, mv) {
                            @Override
                            public void visitCode() {
                                super.visitCode();
                                mv.visitMethodInsn(Opcodes.INVOKESTATIC, callbackInternalName, callbackName, callbackDesc, false);
                            }
                        };
                    }
                };
                reader.accept(visitor, 0);
                return writer.toByteArray();
            } catch (RuntimeException e) {
                LoaderLog.warn("asm", "hook transform failed for " + className + ": " + e);
                return classBytes;
            }
        };
    }

    /**
     * Entry hook passing `this` plus all method arguments to the callback.
     * Callback descriptor must be "(Ljava/lang/Object;<method args>)<return>".
     */
    static ClassTransformer methodEntryHookForThisWithArgs(String methodName, String methodDesc,
                                                           String callbackInternalName, String callbackName, String callbackDesc) {
        return (className, classBytes) -> {
            try {
                ClassReader reader = new ClassReader(classBytes);
                ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
                ClassVisitor visitor = new ClassVisitor(Opcodes.ASM9, writer) {
                    @Override
                    public MethodVisitor visitMethod(int access, String name, String desc,
                                                     String signature, String[] exceptions) {
                        MethodVisitor mv = super.visitMethod(access, name, desc, signature, exceptions);
                        if (mv == null || !name.equals(methodName) || !desc.equals(methodDesc)) return mv;
                        if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) return mv;
                        return new MethodVisitor(Opcodes.ASM9, mv) {
                            @Override
                            public void visitCode() {
                                super.visitCode();
                                mv.visitVarInsn(Opcodes.ALOAD, 0);
                                int slot = 1;
                                for (Type argType : Type.getArgumentTypes(methodDesc)) {
                                    mv.visitVarInsn(loadOpcode(argType), slot);
                                    slot += argType.getSize();
                                }
                                mv.visitMethodInsn(Opcodes.INVOKESTATIC, callbackInternalName, callbackName, callbackDesc, false);
                            }
                        };
                    }
                };
                reader.accept(visitor, 0);
                return writer.toByteArray();
            } catch (RuntimeException e) {
                LoaderLog.warn("asm", "entry-this hook transform failed for " + className + ": " + e);
                return classBytes;
            }
        };
    }

    /**
     * Exit hook for int-returning methods: before every IRETURN, calls the callback
     * with (`this`, result). Callback descriptor: "(Ljava/lang/Object;I)V".
     */
    static ClassTransformer methodReturnHookForThisInt(String methodName, String methodDesc,
                                                       String callbackInternalName, String callbackName, String callbackDesc) {
        return (className, classBytes) -> {
            try {
                ClassReader reader = new ClassReader(classBytes);
                ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
                ClassVisitor visitor = new ClassVisitor(Opcodes.ASM9, writer) {
                    @Override
                    public MethodVisitor visitMethod(int access, String name, String desc,
                                                     String signature, String[] exceptions) {
                        MethodVisitor mv = super.visitMethod(access, name, desc, signature, exceptions);
                        if (mv == null || !name.equals(methodName) || !desc.equals(methodDesc)) return mv;
                        if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) return mv;
                        return new MethodVisitor(Opcodes.ASM9, mv) {
                            @Override
                            public void visitInsn(int opcode) {
                                if (opcode == Opcodes.IRETURN) {
                                    mv.visitInsn(Opcodes.DUP);             // [result, result]
                                    mv.visitVarInsn(Opcodes.ALOAD, 0);     // [result, result, this]
                                    mv.visitInsn(Opcodes.SWAP);            // [result, this, result]
                                    mv.visitMethodInsn(Opcodes.INVOKESTATIC, callbackInternalName, callbackName, callbackDesc, false);
                                }
                                super.visitInsn(opcode);
                            }
                        };
                    }
                };
                reader.accept(visitor, 0);
                return writer.toByteArray();
            } catch (RuntimeException e) {
                LoaderLog.warn("asm", "return hook transform failed for " + className + ": " + e);
                return classBytes;
            }
        };
    }

    private static int loadOpcode(Type type) {
        return switch (type.getSort()) {
            case Type.BOOLEAN, Type.BYTE, Type.CHAR, Type.SHORT, Type.INT -> Opcodes.ILOAD;
            case Type.LONG -> Opcodes.LLOAD;
            case Type.FLOAT -> Opcodes.FLOAD;
            case Type.DOUBLE -> Opcodes.DLOAD;
            default -> Opcodes.ALOAD;
        };
    }

    /** Like methodExitHookFor, but also loads `this` (ALOAD 0) before the callback: desc must start with Ljava/lang/Object;. */
    static ClassTransformer methodExitHookForThis(String methodName, String methodDesc,
                                                  String callbackInternalName, String callbackName, String callbackDesc) {
        return methodExitHook(methodName, methodDesc, callbackInternalName, callbackName, callbackDesc, true);
    }

    /** Inserts the callback before every RETURN of the target void method (stack is empty there). */
    static ClassTransformer methodExitHookFor(String methodName, String methodDesc,
                                              String callbackInternalName, String callbackName, String callbackDesc) {
        return methodExitHook(methodName, methodDesc, callbackInternalName, callbackName, callbackDesc, false);
    }

    private static ClassTransformer methodExitHook(String methodName, String methodDesc,
                                                   String callbackInternalName, String callbackName, String callbackDesc,
                                                   boolean passThis) {
        return (className, classBytes) -> {
            try {
                ClassReader reader = new ClassReader(classBytes);
                ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
                ClassVisitor visitor = new ClassVisitor(Opcodes.ASM9, writer) {
                    @Override
                    public MethodVisitor visitMethod(int access, String name, String desc,
                                                     String signature, String[] exceptions) {
                        MethodVisitor mv = super.visitMethod(access, name, desc, signature, exceptions);
                        if (mv == null || !name.equals(methodName) || !desc.equals(methodDesc)) return mv;
                        if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) return mv;
                        return new MethodVisitor(Opcodes.ASM9, mv) {
                            @Override
                            public void visitInsn(int opcode) {
                                if (opcode == Opcodes.RETURN) {
                                    if (passThis) mv.visitVarInsn(Opcodes.ALOAD, 0);
                                    mv.visitMethodInsn(Opcodes.INVOKESTATIC, callbackInternalName, callbackName, callbackDesc, false);
                                }
                                super.visitInsn(opcode);
                            }
                        };
                    }
                };
                reader.accept(visitor, 0);
                return writer.toByteArray();
            } catch (RuntimeException e) {
                LoaderLog.warn("asm", "exit hook transform failed for " + className + ": " + e);
                return classBytes;
            }
        };
    }
}
