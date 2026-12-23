package lightcone.audit;

import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.entity.EntityInLevelCallback;

/** 帶著 agent 執行，用真正的伺服器類別檢查，但不啟動伺服器。 */
public final class AgentCheck {

    private static final List<String> FAILURES = new ArrayList<>();

    private static void check(final boolean condition, final String message) {
        if (!condition) {
            FAILURES.add(message);
        }
    }

    private static Object allocate(final Class<?> type) throws ReflectiveOperationException {
        final Field unsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        return ((sun.misc.Unsafe)unsafe.get(null)).allocateInstance(type);
    }

    private static void set(final Class<?> type, final Object target, final String name, final Object value) throws ReflectiveOperationException {
        final Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    /** agent 啟動時若提早載入任何一個類別，那個類別就永遠不會被檢查。 */
    private static void everyTargetIsInstrumented() throws ClassNotFoundException {
        for (final String name : Targets.server().tracked.keySet()) {
            final Class<?> type = Class.forName(name.replace('/', '.'), false, AgentCheck.class.getClassLoader());
            check(Tracked.class.isAssignableFrom(type), "沒有改寫 " + type.getName());
        }
        check(StateHolder.class.isAssignableFrom(ca.spottedleaf.moonrise.common.util.TickThread.class), "沒有改寫 TickThread");
    }

    /** 插入的呼叫對不上時，伺服器執行到那裡才會失敗。 */
    private static void everyHookResolves() {
        for (final Targets.Hook hook : Targets.server().hooks) {
            final boolean server = hook.call().startsWith("ServerModel.");
            final String name = hook.call().substring(hook.call().indexOf('.') + 1);
            final MethodType type = hook.argument() < 0 ? MethodType.methodType(void.class) : MethodType.methodType(void.class, Object.class);
            try {
                MethodHandles.publicLookup().findStatic(server ? ServerModel.class : Auditor.class, name, type);
            } catch (final ReflectiveOperationException ex) {
                check(false, "掛勾呼叫的方法不存在：" + ex.getMessage());
            }
        }
    }

    /** 實體離開區域後、加入目的地之前，不屬於任何區域，但仍然不可以由兩條執行緒同時寫入。 */
    private static void entityInTransit() throws ReflectiveOperationException {
        final ServerModel model = new ServerModel();
        for (final Class<?> type : List.of(Pig.class, ItemEntity.class)) {
            final Entity entity = (Entity)allocate(type);
            set(Entity.class, entity, "level", allocate(ServerLevel.class));

            entity.setLevelCallback(EntityInLevelCallback.NULL);
            check(!model.isLive(entity) && !model.isLoose(entity), "還沒加入世界的實體不檢查");

            entity.setLevelCallback((EntityInLevelCallback)allocate(Class.forName(EntityLookup.class.getName() + "$EntityCallback")));
            check(model.isLive(entity) && !model.isLoose(entity), "世界裡的實體要檢查擁有權");

            entity.setLevelCallback((EntityInLevelCallback)allocate(Class.forName(EntityLookup.class.getName() + "$NoOpCallback")));
            check(!model.isLive(entity), "傳送途中的實體不屬於任何區域");
            check(model.isLoose(entity), "傳送途中的實體仍要檢查同時寫入");

            set(Entity.class, entity, "removalReason", Entity.RemovalReason.KILLED);
            check(!model.isLive(entity) && !model.isLoose(entity), "已移除的實體不檢查");
        }
    }

    public static void main(final String[] arguments) throws ReflectiveOperationException {
        everyTargetIsInstrumented();
        everyHookResolves();
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        entityInTransit();
        FAILURES.forEach(failure -> Report.print("失敗：" + failure));
        Report.print("agent 檢查：" + (FAILURES.isEmpty() ? "通過" : FAILURES.size() + " 項失敗"));
        // 不執行關閉掛勾：沒有區域在執行，摘要沒有意義
        Runtime.getRuntime().halt(FAILURES.isEmpty() ? 0 : 1);
    }
}
