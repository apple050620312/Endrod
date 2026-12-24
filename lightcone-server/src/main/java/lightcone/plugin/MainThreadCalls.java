package lightcone.plugin;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** 把外掛類別裡和執行緒身分有關的呼叫換成 {@link MainThread} 與 {@link MainThreadLocal} 的版本，方法參照也算。 */
final class MainThreadCalls extends ClassVisitor {

    private static final String THREAD = "java/lang/Thread";
    private static final String PARKING = "java/util/concurrent/locks/LockSupport";
    private static final String LOCAL = "java/lang/ThreadLocal";
    private static final String LOADER = "java/net/URLClassLoader";
    private static final String MAIN = "lightcone/plugin/MainThread";
    /** 換成子類別：建立、繼承與子類別對父類別的呼叫都要一起換。 */
    private static final Map<String, String> TYPES = Map.of(
        LOCAL, "lightcone/plugin/MainThreadLocal",
        "java/lang/InheritableThreadLocal", "lightcone/plugin/MainThreadLocal$Inheritable",
        LOADER, "lightcone/plugin/RewritingLoader"
    );
    /** 換成靜態方法，執行緒變成第一個參數。 */
    private static final Set<String> THREAD_METHODS = Set.of(
        "interrupt()V",
        "isInterrupted()Z",
        "getState()Ljava/lang/Thread$State;",
        "getStackTrace()[Ljava/lang/StackTraceElement;",
        "getContextClassLoader()Ljava/lang/ClassLoader;",
        "setContextClassLoader(Ljava/lang/ClassLoader;)V"
    );
    private static final Set<String> PARKING_METHODS = Set.of("park", "parkNanos", "parkUntil", "unpark", "getBlocker");
    private static final byte[][] MARKS = {ascii(THREAD), ascii("java/lang/InheritableThreadLocal"), ascii(PARKING), ascii(LOADER)};

    private final boolean[] changed;

    MainThreadCalls(final ClassVisitor next, final boolean[] changed) {
        super(Opcodes.ASM9, next);
        this.changed = changed;
    }

    private static byte[] ascii(final String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    static boolean mayUse(final byte[] bytecode) {
        for (final byte[] mark : MARKS) {
            if (PaperView.contains(bytecode, mark)) {
                return true;
            }
        }
        return false;
    }

    /** @return 不需要改寫時是同一個物件 */
    private static Handle replace(final Handle call) {
        final String owner = call.getOwner();
        final String name = call.getName();
        final String descriptor = call.getDesc();
        switch (call.getTag()) {
            case Opcodes.H_INVOKESTATIC -> {
                if (owner.equals(THREAD) && name.equals("currentThread") || owner.equals(PARKING) && PARKING_METHODS.contains(name)) {
                    return new Handle(Opcodes.H_INVOKESTATIC, MAIN, name, descriptor, false);
                }
                if (owner.equals(LOCAL) && name.equals("withInitial") || owner.equals(LOADER) && name.equals("newInstance")) {
                    return new Handle(Opcodes.H_INVOKESTATIC, TYPES.get(owner), name, descriptor, false);
                }
            }
            case Opcodes.H_INVOKEVIRTUAL -> {
                if (owner.equals(THREAD) && THREAD_METHODS.contains(name + descriptor)) {
                    return new Handle(Opcodes.H_INVOKESTATIC, MAIN, name, "(L" + THREAD + ";" + descriptor.substring(1), false);
                }
            }
            case Opcodes.H_NEWINVOKESPECIAL, Opcodes.H_INVOKESPECIAL -> {
                if (TYPES.containsKey(owner)) {
                    return new Handle(call.getTag(), TYPES.get(owner), name, descriptor, false);
                }
            }
            default -> {}
        }
        return call;
    }

    @Override
    public void visit(final int version, final int access, final String name, final String signature, final String superName, final String[] interfaces) {
        final String replaced = superName == null ? null : TYPES.get(superName);
        this.changed[0] |= replaced != null;
        super.visit(version, access, name, signature, replaced == null ? superName : replaced, interfaces);
    }

    @Override
    public MethodVisitor visitMethod(final int access, final String name, final String descriptor, final String signature, final String[] exceptions) {
        final boolean[] changed = this.changed;
        return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, descriptor, signature, exceptions)) {
            @Override
            public void visitTypeInsn(final int opcode, final String type) {
                final String replaced = opcode == Opcodes.NEW ? TYPES.get(type) : null;
                changed[0] |= replaced != null;
                super.visitTypeInsn(opcode, replaced == null ? type : replaced);
            }

            @Override
            public void visitMethodInsn(final int opcode, final String owner, final String name, final String descriptor, final boolean isInterface) {
                final int tag = switch (opcode) {
                    case Opcodes.INVOKESTATIC -> Opcodes.H_INVOKESTATIC;
                    case Opcodes.INVOKEVIRTUAL -> Opcodes.H_INVOKEVIRTUAL;
                    case Opcodes.INVOKESPECIAL -> Opcodes.H_INVOKESPECIAL;
                    default -> 0;
                };
                if (tag != 0 && (owner.equals(THREAD) || owner.equals(PARKING) || TYPES.containsKey(owner))) {
                    final Handle call = new Handle(tag, owner, name, descriptor, isInterface);
                    final Handle replaced = replace(call);
                    if (replaced != call) {
                        changed[0] = true;
                        super.visitMethodInsn(replaced.getTag() == Opcodes.H_INVOKESTATIC ? Opcodes.INVOKESTATIC : opcode,
                            replaced.getOwner(), name, replaced.getDesc(), false);
                        return;
                    }
                }
                super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
            }

            @Override
            public void visitInvokeDynamicInsn(final String name, final String descriptor, final Handle bootstrap, final Object... arguments) {
                final Object[] replaced = arguments.clone();
                for (int i = 0; i < replaced.length; ++i) {
                    if (replaced[i] instanceof final Handle call) {
                        replaced[i] = replace(call);
                        changed[0] |= replaced[i] != call;
                    }
                }
                super.visitInvokeDynamicInsn(name, descriptor, bootstrap, replaced);
            }
        };
    }
}
