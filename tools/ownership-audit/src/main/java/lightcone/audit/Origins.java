package lightcone.audit;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * 找出陣列寫入與方法呼叫的對象來自哪個欄位，例如 {@code this.items.set(..)} 的 {@code items}。
 *
 * <p>依指令順序走一遍。分支匯合時，堆疊只保留每個來源都相同的部分，區域變數只保留整個方法只指定過一次的。
 * 類別檔必須以 {@code EXPAND_FRAMES} 讀入。
 */
final class Origins {

    /**
     * @param field 讀出欄位的指令
     * @param ownerLocal 欄位所屬物件的區域變數；-1 代表不是直接來自區域變數
     */
    record Origin(FieldInsnNode field, int ownerLocal) {}

    /** 區域變數裡的物件；用來查欄位所屬物件從哪裡來。 */
    private record Local(int index) {}

    private final MethodNode method;
    private final Map<AbstractInsnNode, Origin> receivers = new IdentityHashMap<>();
    private final ArrayList<Object> stack = new ArrayList<>();
    private final Object[] locals;
    private final boolean[] valid;
    private final int[] stores;
    /** 往後跳的目標與跳過去時的堆疊。 */
    private final Map<LabelNode, List<Object>> jumps = new IdentityHashMap<>();
    /** 上一個指令之後遇到的標籤，都指向接下來的 frame。 */
    private final List<LabelNode> labels = new ArrayList<>();
    private boolean reachable = true;

    private Origins(final MethodNode method) {
        this.method = method;
        this.locals = new Object[method.maxLocals + 2];
        this.valid = new boolean[method.maxLocals + 2];
        this.stores = new int[method.maxLocals + 2];
    }

    /** 陣列寫入與非 static 方法呼叫的指令，對應到對象的來源；不知道的不列入。 */
    static Map<AbstractInsnNode, Origin> find(final MethodNode method) {
        final Origins origins = new Origins(method);
        origins.run();
        return origins.receivers;
    }

    private void run() {
        for (final AbstractInsnNode insn : this.method.instructions) {
            if (insn instanceof VarInsnNode store && store.getOpcode() >= Opcodes.ISTORE && store.getOpcode() <= Opcodes.ASTORE) {
                ++this.stores[store.var];
            }
        }
        int slot = (this.method.access & Opcodes.ACC_STATIC) == 0 ? 1 : 0;
        Arrays.fill(this.valid, 0, slot, true);
        for (final Type type : Type.getArgumentTypes(this.method.desc)) {
            this.valid[slot] = type.getSort() >= Type.ARRAY;
            slot += type.getSize();
        }
        for (final AbstractInsnNode insn : this.method.instructions) {
            this.execute(insn);
        }
    }

    /** 內容固定的區域變數：參數沒有重新指定過，或只指定過一次。 */
    private boolean isStable(final int local) {
        int parameters = (this.method.access & Opcodes.ACC_STATIC) == 0 ? 1 : 0;
        for (final Type type : Type.getArgumentTypes(this.method.desc)) {
            parameters += type.getSize();
        }
        return this.stores[local] <= (local < parameters ? 0 : 1);
    }

    private void push(final int size) {
        for (int i = 0; i < size; ++i) {
            this.stack.add(null);
        }
    }

    private Object pop() {
        // 跳躍之後、下一個 frame 之前的指令走不到，堆疊可能是空的
        return this.stack.isEmpty() ? null : this.stack.removeLast();
    }

    private void pop(final int size) {
        for (int i = 0; i < size; ++i) {
            this.pop();
        }
    }

    private void replace(final int popped, final int pushed) {
        this.pop(popped);
        this.push(pushed);
    }

    private Object peek(final int depth) {
        final int index = this.stack.size() - 1 - depth;
        return index < 0 ? null : this.stack.get(index);
    }

    private void receiver(final AbstractInsnNode insn, final int depth) {
        if (this.peek(depth) instanceof Origin origin) {
            final int local = origin.ownerLocal;
            this.receivers.put(insn, local >= 0 && this.valid[local] && this.isStable(local) ? origin : new Origin(origin.field, -1));
        }
    }

    private void frame(final FrameNode frame) {
        List<Object> merged = this.reachable ? new ArrayList<>(this.stack) : null;
        for (final LabelNode label : this.labels) {
            merged = merge(merged, this.jumps.get(label));
        }
        this.stack.clear();
        for (final Object type : frame.stack == null ? List.of() : frame.stack) {
            this.push(size(type));
        }
        if (merged != null && merged.size() == this.stack.size()) {
            this.stack.clear();
            this.stack.addAll(merged);
        }
        this.reachable = true;
        Arrays.fill(this.valid, false);
        int slot = 0;
        for (final Object type : frame.local == null ? List.of() : frame.local) {
            this.valid[slot] = type instanceof String;
            slot += size(type);
        }
        for (int i = 0; i < this.locals.length; ++i) {
            if (this.locals[i] != null && !this.isStable(i)) {
                this.locals[i] = null;
            }
        }
    }

    private static List<Object> merge(final List<Object> first, final List<Object> second) {
        if (first == null || second == null) {
            return first == null ? second : first;
        }
        final List<Object> merged = new ArrayList<>();
        for (int i = 0; i < Math.min(first.size(), second.size()); ++i) {
            merged.add(Objects.equals(first.get(i), second.get(i)) ? first.get(i) : null);
        }
        return merged;
    }

    private void jumpTo(final LabelNode label) {
        final List<Object> state = new ArrayList<>(this.stack);
        this.jumps.merge(label, state, Origins::merge);
    }

    private static int size(final Object frameType) {
        return frameType == Opcodes.LONG || frameType == Opcodes.DOUBLE ? 2 : 1;
    }

    private void store(final int local, final Object value, final boolean object) {
        this.locals[local] = value;
        this.valid[local] = object;
    }

    private void duplicate(final int count, final int skip) {
        final List<Object> top = new ArrayList<>();
        for (int i = 0; i < count; ++i) {
            top.addFirst(this.pop());
        }
        final List<Object> below = new ArrayList<>();
        for (int i = 0; i < skip; ++i) {
            below.addFirst(this.pop());
        }
        this.stack.addAll(top);
        this.stack.addAll(below);
        this.stack.addAll(top);
    }

    private void execute(final AbstractInsnNode insn) {
        if (insn instanceof FrameNode frame) {
            this.frame(frame);
            return;
        }
        if (insn instanceof LabelNode label) {
            this.labels.add(label);
            return;
        }
        final int op = insn.getOpcode();
        if (op == -1) {
            return;
        }
        this.labels.clear();
        this.apply(insn, op);
        switch (insn) {
            case JumpInsnNode jump -> this.jumpTo(jump.label);
            case TableSwitchInsnNode table -> {
                table.labels.forEach(this::jumpTo);
                this.jumpTo(table.dflt);
            }
            case LookupSwitchInsnNode lookup -> {
                lookup.labels.forEach(this::jumpTo);
                this.jumpTo(lookup.dflt);
            }
            default -> {}
        }
        if (op == Opcodes.GOTO || op == Opcodes.TABLESWITCH || op == Opcodes.LOOKUPSWITCH || op == Opcodes.ATHROW
            || op >= Opcodes.IRETURN && op <= Opcodes.RETURN) {
            this.stack.clear();
            this.reachable = false;
        }
    }

    private void apply(final AbstractInsnNode insn, final int op) {
        switch (op) {
            case Opcodes.GOTO, Opcodes.IRETURN, Opcodes.LRETURN, Opcodes.FRETURN, Opcodes.DRETURN, Opcodes.ARETURN, Opcodes.RETURN, Opcodes.ATHROW,
                 Opcodes.NOP, Opcodes.IINC, Opcodes.CHECKCAST, Opcodes.INEG, Opcodes.LNEG, Opcodes.FNEG, Opcodes.DNEG, Opcodes.I2F, Opcodes.F2I,
                 Opcodes.L2D, Opcodes.D2L, Opcodes.I2B, Opcodes.I2C, Opcodes.I2S -> {}
            case Opcodes.LCONST_0, Opcodes.LCONST_1, Opcodes.DCONST_0, Opcodes.DCONST_1, Opcodes.LLOAD, Opcodes.DLOAD -> this.push(2);
            case Opcodes.LDC -> {
                final Object constant = ((LdcInsnNode)insn).cst;
                final boolean wide = constant instanceof Long || constant instanceof Double
                    || constant instanceof org.objectweb.asm.ConstantDynamic dynamic && dynamic.getSize() == 2;
                this.push(wide ? 2 : 1);
            }
            case Opcodes.ILOAD, Opcodes.FLOAD, Opcodes.NEW -> this.push(1);
            case Opcodes.ALOAD -> {
                final int local = ((VarInsnNode)insn).var;
                final Object value = this.locals[local];
                this.stack.add(value instanceof Origin ? value : new Local(local));
            }
            case Opcodes.IALOAD, Opcodes.FALOAD, Opcodes.AALOAD, Opcodes.BALOAD, Opcodes.CALOAD, Opcodes.SALOAD -> this.replace(2, 1);
            case Opcodes.LALOAD, Opcodes.DALOAD -> this.replace(2, 2);
            case Opcodes.ISTORE, Opcodes.FSTORE -> {
                this.pop();
                this.store(((VarInsnNode)insn).var, null, false);
            }
            case Opcodes.LSTORE, Opcodes.DSTORE -> {
                this.pop(2);
                this.store(((VarInsnNode)insn).var, null, false);
                this.store(((VarInsnNode)insn).var + 1, null, false);
            }
            case Opcodes.ASTORE -> {
                final Object value = this.pop();
                this.store(((VarInsnNode)insn).var, value instanceof Origin ? value : null, true);
            }
            case Opcodes.IASTORE, Opcodes.FASTORE, Opcodes.AASTORE, Opcodes.BASTORE, Opcodes.CASTORE, Opcodes.SASTORE -> {
                this.receiver(insn, 2);
                this.pop(3);
            }
            case Opcodes.LASTORE, Opcodes.DASTORE -> {
                this.receiver(insn, 3);
                this.pop(4);
            }
            case Opcodes.POP, Opcodes.IFEQ, Opcodes.IFNE, Opcodes.IFLT, Opcodes.IFGE, Opcodes.IFGT, Opcodes.IFLE, Opcodes.IFNULL, Opcodes.IFNONNULL,
                 Opcodes.MONITORENTER, Opcodes.MONITOREXIT, Opcodes.TABLESWITCH, Opcodes.LOOKUPSWITCH -> this.pop();
            case Opcodes.POP2, Opcodes.IF_ICMPEQ, Opcodes.IF_ICMPNE, Opcodes.IF_ICMPLT, Opcodes.IF_ICMPGE, Opcodes.IF_ICMPGT, Opcodes.IF_ICMPLE,
                 Opcodes.IF_ACMPEQ, Opcodes.IF_ACMPNE -> this.pop(2);
            case Opcodes.DUP -> this.duplicate(1, 0);
            case Opcodes.DUP_X1 -> this.duplicate(1, 1);
            case Opcodes.DUP_X2 -> this.duplicate(1, 2);
            case Opcodes.DUP2 -> this.duplicate(2, 0);
            case Opcodes.DUP2_X1 -> this.duplicate(2, 1);
            case Opcodes.DUP2_X2 -> this.duplicate(2, 2);
            case Opcodes.SWAP -> {
                final Object top = this.pop();
                final Object below = this.pop();
                this.stack.add(top);
                this.stack.add(below);
            }
            case Opcodes.IADD, Opcodes.FADD, Opcodes.ISUB, Opcodes.FSUB, Opcodes.IMUL, Opcodes.FMUL, Opcodes.IDIV, Opcodes.FDIV, Opcodes.IREM, Opcodes.FREM,
                 Opcodes.ISHL, Opcodes.ISHR, Opcodes.IUSHR, Opcodes.IAND, Opcodes.IOR, Opcodes.IXOR, Opcodes.FCMPL, Opcodes.FCMPG -> this.replace(2, 1);
            case Opcodes.LADD, Opcodes.DADD, Opcodes.LSUB, Opcodes.DSUB, Opcodes.LMUL, Opcodes.DMUL, Opcodes.LDIV, Opcodes.DDIV, Opcodes.LREM, Opcodes.DREM,
                 Opcodes.LAND, Opcodes.LOR, Opcodes.LXOR -> this.replace(4, 2);
            case Opcodes.LSHL, Opcodes.LSHR, Opcodes.LUSHR -> this.replace(3, 2);
            case Opcodes.LCMP, Opcodes.DCMPL, Opcodes.DCMPG -> this.replace(4, 1);
            case Opcodes.I2L, Opcodes.I2D, Opcodes.F2L, Opcodes.F2D -> this.replace(1, 2);
            case Opcodes.L2I, Opcodes.L2F, Opcodes.D2I, Opcodes.D2F -> this.replace(2, 1);
            case Opcodes.INSTANCEOF, Opcodes.ARRAYLENGTH, Opcodes.NEWARRAY, Opcodes.ANEWARRAY -> this.replace(1, 1);
            case Opcodes.GETSTATIC -> this.push(Type.getType(((FieldInsnNode)insn).desc).getSize());
            case Opcodes.PUTSTATIC -> this.pop(Type.getType(((FieldInsnNode)insn).desc).getSize());
            case Opcodes.GETFIELD -> {
                final FieldInsnNode field = (FieldInsnNode)insn;
                final Object owner = this.pop();
                final Type type = Type.getType(field.desc);
                if (type.getSort() >= Type.ARRAY) {
                    this.stack.add(new Origin(field, owner instanceof Local local ? local.index : -1));
                } else {
                    this.push(type.getSize());
                }
            }
            case Opcodes.PUTFIELD -> this.pop(Type.getType(((FieldInsnNode)insn).desc).getSize() + 1);
            case Opcodes.INVOKEVIRTUAL, Opcodes.INVOKEINTERFACE, Opcodes.INVOKESPECIAL, Opcodes.INVOKESTATIC -> {
                final MethodInsnNode call = (MethodInsnNode)insn;
                final int sizes = Type.getArgumentsAndReturnSizes(call.desc);
                // 引數大小已經包含 this
                if (op == Opcodes.INVOKESTATIC) {
                    this.pop((sizes >> 2) - 1);
                } else {
                    this.receiver(insn, (sizes >> 2) - 1);
                    this.pop(sizes >> 2);
                }
                this.push(sizes & 3);
            }
            case Opcodes.INVOKEDYNAMIC -> {
                final int sizes = Type.getArgumentsAndReturnSizes(((InvokeDynamicInsnNode)insn).desc);
                this.replace((sizes >> 2) - 1, sizes & 3);
            }
            case Opcodes.MULTIANEWARRAY -> this.replace(((MultiANewArrayInsnNode)insn).dims, 1);
            default -> {
                if (op >= Opcodes.ACONST_NULL && op <= Opcodes.SIPUSH || insn instanceof IntInsnNode) {
                    this.push(1);
                } else {
                    throw new IllegalStateException("沒有處理的指令 " + op);
                }
            }
        }
    }
}
