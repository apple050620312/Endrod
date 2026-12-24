package lightcone.audit;

import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/** 在類別載入時，把檢查插到每個寫入之前。 */
final class AuditTransformer implements ClassFileTransformer {

    private static final String PACKAGE = "lightcone/audit/";
    private static final String AUDITOR = PACKAGE + "Auditor";
    private static final String TRACKED = PACKAGE + "Tracked";
    private static final String STATE_HOLDER = PACKAGE + "StateHolder";
    private static final String OBJECT = "Ljava/lang/Object;";
    private static final int FIELD_ACCESS = Opcodes.ACC_PRIVATE | Opcodes.ACC_TRANSIENT | Opcodes.ACC_SYNTHETIC;

    /** 不會寫入世界資料的函式庫。不在這裡的都檢查，包含外掛。 */
    private static final List<String> SKIPPED = List.of(
        PACKAGE, "java/", "javax/", "jdk/", "sun/", "com/sun/", "com/google/", "com/mojang/", "io/netty/", "it/unimi/", "org/apache/", "org/objectweb/",
        "org/slf4j/", "org/jline/", "org/yaml/", "org/joml/", "org/spongepowered/", "net/kyori/", "net/minecrell/", "com/mysql/", "org/sqlite/",
        "kotlin/", "ca/spottedleaf/concurrentutil/", "me/lucko/", "oshi/", "joptsimple/", "org/codehaus/", "org/eclipse/"
    );
    private static final List<String> COLLECTIONS = List.of("java/util/", "it/unimi/dsi/fastutil/");
    private static final Set<String> COLLECTION_WRITES = Set.of(
        "add", "addAll", "addFirst", "addLast", "addTo", "clear", "compute", "computeIfAbsent", "computeIfPresent", "enqueue", "dequeue", "merge", "offer",
        "offerFirst", "offerLast", "poll", "pollFirst", "pollLast", "pop", "push", "put", "putAll", "putIfAbsent", "putAndMoveToFirst", "putAndMoveToLast",
        "rem", "remove", "removeAll", "removeAt", "removeBoolean", "removeByte", "removeDouble", "removeElements", "removeFirst", "removeFirstInt",
        "removeFirstLong", "removeFloat", "removeIf", "removeInt", "removeLast", "removeLong", "replaceAll", "retainAll", "set", "sort", "subTo"
    );

    private final Targets targets;
    private final Report report;
    private final boolean reads;
    /** 測試用：讓伺服器的擁有權判斷永遠回答是。 */
    private final boolean breakOwnership;
    private final Map<String, String> superClasses = new ConcurrentHashMap<>();
    /** 已經套用的掛勾，用來在關閉伺服器時指出沒有套用的。 */
    private final Set<Targets.Hook> applied = ConcurrentHashMap.newKeySet();
    private final Set<String> loaded = ConcurrentHashMap.newKeySet();
    /** 已經加上紀錄欄位的類別。 */
    private final Set<String> prepared = ConcurrentHashMap.newKeySet();

    AuditTransformer(final Targets targets, final Report report, final boolean reads, final boolean breakOwnership) {
        this.targets = targets;
        this.report = report;
        this.reads = reads;
        this.breakOwnership = breakOwnership;
    }

    @Override
    public byte[] transform(final ClassLoader loader, final String name, final Class<?> redefined, final ProtectionDomain domain, final byte[] bytes) {
        if (name == null || loader == null || SKIPPED.stream().anyMatch(name::startsWith)) {
            return null;
        }
        try {
            return this.transform(loader, name, bytes);
        } catch (final Throwable thr) {
            this.report.note("無法檢查 " + name.replace('/', '.') + "：" + thr);
            return null;
        }
    }

    /** 載入過、但有掛勾沒套用上的類別。伺服器改了方法名稱時，工具必須說出來，不能默默失效。 */
    void reportMissing(final Class<?>... classes) {
        for (final Class<?> type : classes) {
            final String name = type.getName().replace('.', '/');
            if (this.targets.tracked.containsKey(name) && !this.prepared.contains(name)) {
                this.report.note(type.getName() + " 沒有改寫，完全沒有檢查到");
            }
        }
        for (final Targets.Hook hook : this.targets.hooks) {
            if (!this.applied.contains(hook) && (!hook.optional() || this.loaded.contains(hook.owner()) && !hook.method().startsWith("lightcone$"))) {
                this.report.note("找不到 " + hook.owner().replace('/', '.') + "." + hook.method() + "，相關的檢查不準");
            }
        }
    }

    byte[] transform(final ClassLoader loader, final String name, final byte[] bytes) {
        final ClassReader reader = new ClassReader(bytes);
        final ClassNode node = new ClassNode();
        reader.accept(node, ClassReader.EXPAND_FRAMES);
        if (node.superName != null) {
            this.superClasses.put(name, node.superName);
        }
        boolean changed = false;
        final boolean self = this.isTracked(loader, name);
        for (final MethodNode method : node.methods) {
            if (method.instructions.size() != 0) {
                changed |= this.instrument(loader, node, method, self);
            }
        }
        changed |= this.addHooks(node);
        if (this.targets.tracked.containsKey(name)) {
            this.addAccessors(node, TRACKED, "audit$stamp", "audit$parent");
            this.prepared.add(name);
            changed = true;
        }
        if (name.equals(this.targets.stateHolder)) {
            this.addAccessors(node, STATE_HOLDER, "audit$state");
            if (this.breakOwnership) {
                breakOwnership(node);
            }
            changed = true;
        }
        if (!changed) {
            return null;
        }
        // 插入的程式碼沒有分支，原本的 frame 都還有效
        final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    // ───── 類別階層 ─────

    private boolean isTracked(final ClassLoader loader, final String name) {
        return this.trackedBase(loader, name) != null;
    }

    private String trackedBase(final ClassLoader loader, final String name) {
        String current = name;
        while (current != null && !current.startsWith("java/") && !current.startsWith("[")) {
            if (this.targets.tracked.containsKey(current)) {
                return current;
            }
            current = this.superClass(loader, current);
        }
        return null;
    }

    /** 直接讀類別檔。這時載入類別會打亂載入順序，也可能造成循環。 */
    private String superClass(final ClassLoader loader, final String name) {
        final String known = this.superClasses.get(name);
        if (known != null) {
            return known;
        }
        String found = "java/lang/Object";
        // 外掛的類別載入器不一定找得到伺服器的類別檔
        final InputStream own = loader.getResourceAsStream(name + ".class");
        try (InputStream in = own == null ? ClassLoader.getSystemResourceAsStream(name + ".class") : own) {
            if (in != null) {
                final String superName = new ClassReader(in.readAllBytes()).getSuperName();
                found = superName == null ? found : superName;
            }
        } catch (final IOException ex) {
            this.report.note("讀不到 " + name + "：" + ex);
        }
        this.superClasses.put(name, found);
        return found;
    }

    // ───── 寫入檢查 ─────

    private boolean instrument(final ClassLoader loader, final ClassNode owner, final MethodNode method, final boolean self) {
        final boolean constructor = method.name.equals("<init>");
        final AbstractInsnNode constructed = constructor ? superCall(owner, method) : null;
        boolean afterSuper = !constructor;
        boolean changed = false;
        Map<AbstractInsnNode, Origins.Origin> origins = null;
        final Set<FieldInsnNode> checkedFields = new HashSet<>();
        int line = -1;
        for (AbstractInsnNode insn = method.instructions.getFirst(), next; insn != null; insn = next) {
            next = insn.getNext();
            if (insn instanceof LineNumberNode number) {
                line = number.line;
            }
            afterSuper |= insn == constructed;
            if (insn instanceof FieldInsnNode field) {
                if (insn.getOpcode() == Opcodes.PUTFIELD && this.isTracked(loader, field.owner)) {
                    final boolean own = constructor && self && this.isAncestor(loader, field.owner, owner.name);
                    if (!own) {
                        method.instructions.insertBefore(insn, this.fieldCheck(field, this.site(owner, method, field, line)));
                        changed = true;
                    }
                    if (afterSuper && this.isChild(loader, field.desc) && !this.targets.borrowed.contains(field.owner + "#" + field.name)) {
                        method.instructions.insertBefore(insn, new InsnNode(Opcodes.DUP2));
                        method.instructions.insertBefore(insn, call("link", "(" + OBJECT + OBJECT + ")V"));
                        changed = true;
                    }
                } else if (this.reads && insn.getOpcode() == Opcodes.GETFIELD && !constructor && this.isTracked(loader, field.owner)) {
                    method.instructions.insertBefore(insn, topCheck("read", this.site(owner, method, field, line)));
                    changed = true;
                }
                continue;
            }
            if (!isCollectionWrite(insn)) {
                continue;
            }
            if (origins == null) {
                origins = Origins.find(method);
            }
            final Origins.Origin origin = origins.get(insn);
            if (origin == null || !this.isTracked(loader, origin.field().owner)
                || constructor && self && this.isAncestor(loader, origin.field().owner, owner.name)) {
                continue;
            }
            final int site = this.site(owner, method, origin.field(), line);
            if (origin.ownerLocal() >= 0) {
                final InsnList check = new InsnList();
                check.add(new VarInsnNode(Opcodes.ALOAD, origin.ownerLocal()));
                check.add(new LdcInsnNode(site));
                check.add(call("write", "(" + OBJECT + "I)V"));
                method.instructions.insertBefore(insn, check);
            } else if (checkedFields.add(origin.field())) {
                method.instructions.insertBefore(origin.field(), topCheck("write", site));
            }
            changed = true;
        }
        final Set<String> mutators = this.targets.mutators.get(owner.name);
        if (mutators != null && mutators.contains(method.name) && (method.access & Opcodes.ACC_STATIC) == 0) {
            final InsnList check = new InsnList();
            check.add(new VarInsnNode(Opcodes.ALOAD, 0));
            check.add(new LdcInsnNode(Sites.register(owner.name.replace('/', '.') + "#" + method.name + "()", name(owner, method), line)));
            check.add(call("write", "(" + OBJECT + "I)V"));
            method.instructions.insert(check);
            changed = true;
        }
        return changed;
    }

    private static boolean isCollectionWrite(final AbstractInsnNode insn) {
        final int op = insn.getOpcode();
        if (op >= Opcodes.IASTORE && op <= Opcodes.SASTORE) {
            return true;
        }
        return insn instanceof MethodInsnNode call && op != Opcodes.INVOKESTATIC && COLLECTION_WRITES.contains(call.name)
            && COLLECTIONS.stream().anyMatch(call.owner::startsWith) && !call.owner.startsWith("java/util/concurrent/");
    }

    private boolean isChild(final ClassLoader loader, final String descriptor) {
        if (!descriptor.startsWith("L")) {
            return false;
        }
        final String base = this.trackedBase(loader, descriptor.substring(1, descriptor.length() - 1));
        return base != null && this.targets.tracked.get(base);
    }

    private boolean isAncestor(final ClassLoader loader, final String ancestor, final String name) {
        String current = name;
        while (current != null && !current.startsWith("java/")) {
            if (current.equals(ancestor)) {
                return true;
            }
            current = this.superClass(loader, current);
        }
        return false;
    }

    /** 建構式呼叫 {@code super(..)} 或 {@code this(..)} 的指令；在它之前不可以把 {@code this} 傳出去。 */
    private static AbstractInsnNode superCall(final ClassNode owner, final MethodNode method) {
        int pending = 0;
        for (final AbstractInsnNode insn : method.instructions) {
            if (insn instanceof TypeInsnNode type && insn.getOpcode() == Opcodes.NEW && (type.desc.equals(owner.superName) || type.desc.equals(owner.name))) {
                ++pending;
            } else if (insn instanceof MethodInsnNode call && call.name.equals("<init>") && (call.owner.equals(owner.superName) || call.owner.equals(owner.name))
                && pending-- == 0) {
                return insn;
            }
        }
        return null;
    }

    private int site(final ClassNode owner, final MethodNode method, final FieldInsnNode field, final int line) {
        return Sites.register(field.owner.replace('/', '.') + "#" + field.name, name(owner, method), line);
    }

    private static String name(final ClassNode owner, final MethodNode method) {
        return owner.name.replace('/', '.') + "." + method.name;
    }

    /** 堆疊是「物件、值」，檢查後維持原樣。 */
    private InsnList fieldCheck(final FieldInsnNode field, final int site) {
        final InsnList list = new InsnList();
        if (Type.getType(field.desc).getSize() == 1) {
            list.add(new InsnNode(Opcodes.DUP2));
            list.add(new InsnNode(Opcodes.POP));
        } else {
            list.add(new InsnNode(Opcodes.DUP2_X1));
            list.add(new InsnNode(Opcodes.POP2));
            list.add(new InsnNode(Opcodes.DUP_X2));
        }
        list.add(new LdcInsnNode(site));
        list.add(call("write", "(" + OBJECT + "I)V"));
        return list;
    }

    private static InsnList topCheck(final String name, final int site) {
        final InsnList list = new InsnList();
        list.add(new InsnNode(Opcodes.DUP));
        list.add(new LdcInsnNode(site));
        list.add(call(name, "(" + OBJECT + "I)V"));
        return list;
    }

    private static MethodInsnNode call(final String name, final String descriptor) {
        return new MethodInsnNode(Opcodes.INVOKESTATIC, AUDITOR, name, descriptor, false);
    }

    // ───── 掛勾 ─────

    private boolean addHooks(final ClassNode node) {
        boolean changed = false;
        for (final Targets.Hook hook : this.targets.hooks) {
            if (!hook.owner().equals(node.name)) {
                continue;
            }
            this.loaded.add(node.name);
            for (final MethodNode method : node.methods) {
                if (method.name.equals(hook.method()) && method.instructions.size() != 0 && (method.access & Opcodes.ACC_BRIDGE) == 0) {
                    this.addHook(method, node.name, hook);
                    this.applied.add(hook);
                    changed = true;
                }
            }
        }
        return changed;
    }

    private void addHook(final MethodNode method, final String owner, final Targets.Hook hook) {
        if (hook.position() == Targets.Position.ENTER) {
            method.instructions.insert(hookCall(hook));
            return;
        }
        for (final AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn.getOpcode() >= Opcodes.IRETURN && insn.getOpcode() <= Opcodes.RETURN) {
                method.instructions.insertBefore(insn, hookCall(hook));
            }
        }
        if (hook.position() == Targets.Position.FINALLY) {
            final LabelNode start = new LabelNode();
            final LabelNode end = new LabelNode();
            method.instructions.insert(start);
            method.instructions.add(end);
            method.instructions.add(new FrameNode(Opcodes.F_NEW, 0, new Object[0], 1, new Object[]{"java/lang/Throwable"}));
            method.instructions.add(hookCall(hook));
            method.instructions.add(new InsnNode(Opcodes.ATHROW));
            method.tryCatchBlocks.add(new TryCatchBlockNode(start, end, end, null));
        }
    }

    private static InsnList hookCall(final Targets.Hook hook) {
        final InsnList list = new InsnList();
        final boolean server = hook.call().startsWith("ServerModel.");
        final String owner = server ? PACKAGE + "ServerModel" : AUDITOR;
        final String name = server ? hook.call().substring("ServerModel.".length()) : hook.call();
        String descriptor = "()V";
        if (hook.argument() >= 0) {
            list.add(new VarInsnNode(Opcodes.ALOAD, hook.argument()));
            descriptor = "(" + OBJECT + ")V";
        }
        list.add(new MethodInsnNode(Opcodes.INVOKESTATIC, owner, name, descriptor, false));
        return list;
    }

    // ───── 加上欄位 ─────

    private void addAccessors(final ClassNode node, final String type, final String... names) {
        node.interfaces.add(type);
        for (final String name : names) {
            node.fields.add(new FieldNode(FIELD_ACCESS, name, OBJECT, null, null));
            final MethodNode getter = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_SYNTHETIC, name, "()" + OBJECT, null, null);
            getter.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
            getter.instructions.add(new FieldInsnNode(Opcodes.GETFIELD, node.name, name, OBJECT));
            getter.instructions.add(new InsnNode(Opcodes.ARETURN));
            node.methods.add(getter);
            final MethodNode setter = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_SYNTHETIC, name, "(" + OBJECT + ")V", null, null);
            setter.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
            setter.instructions.add(new VarInsnNode(Opcodes.ALOAD, 1));
            setter.instructions.add(new FieldInsnNode(Opcodes.PUTFIELD, node.name, name, OBJECT));
            setter.instructions.add(new InsnNode(Opcodes.RETURN));
            node.methods.add(setter);
        }
    }

    private static void breakOwnership(final ClassNode node) {
        for (final MethodNode method : node.methods) {
            if (method.name.equals("isTickThreadFor")) {
                method.instructions.clear();
                method.tryCatchBlocks.clear();
                method.localVariables = null;
                method.instructions.add(new InsnNode(Opcodes.ICONST_1));
                method.instructions.add(new InsnNode(Opcodes.IRETURN));
            }
        }
    }
}
