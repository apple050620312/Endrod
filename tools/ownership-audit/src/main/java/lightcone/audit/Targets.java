package lightcone.audit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 要檢查哪些類別，以及要在哪些方法維護執行緒的狀態。 */
final class Targets {

    enum Position {
        ENTER,
        /** 只在正常結束時呼叫。 */
        RETURN,
        /** 丟出例外時也呼叫。 */
        FINALLY
    }

    /**
     * @param call {@link Auditor} 的方法；以 {@code ServerModel.} 開頭時改用該類別
     * @param argument 傳入第幾個區域變數；-1 代表不傳
     * @param optional 找不到時不警告，用在尚未合併的功能
     */
    record Hook(String owner, String method, Position position, String call, int argument, boolean optional) {}

    /** 被檢查的類別；子類別也算。值代表是不是從屬物件。 */
    final Map<String, Boolean> tracked = new LinkedHashMap<>();
    final List<Hook> hooks;
    /** 內容改變卻不經過自己欄位的方法：進入時就當成寫入。 */
    final Map<String, Set<String>> mutators;
    final String stateHolder;
    /** 只是暫時指向從屬物件的欄位，寫成「類別#欄位」；寫入時不改變它的主人。 */
    final Set<String> borrowed;

    Targets(final List<String> roots, final List<String> children, final List<Hook> hooks, final Map<String, Set<String>> mutators, final String stateHolder,
            final Set<String> borrowed) {
        roots.forEach(name -> this.tracked.put(name, false));
        children.forEach(name -> this.tracked.put(name, true));
        this.hooks = hooks;
        this.mutators = mutators;
        this.stateHolder = stateHolder;
        this.borrowed = borrowed;
    }

    private static final String REGIONS = "io/papermc/paper/threadedregions/";
    private static final String MOONRISE = "ca/spottedleaf/moonrise/";

    static Targets server() {
        final String entity = "net/minecraft/world/entity/";
        final String level = "net/minecraft/world/level/";
        final String scheduler = REGIONS + "TickRegionScheduler";
        return new Targets(
            List.of(
                entity + "Entity",
                level + "block/entity/BlockEntity",
                level + "chunk/ChunkAccess",
                MOONRISE + "patches/chunk_system/level/entity/ChunkEntitySlices",
                REGIONS + "RegionizedWorldData",
                "net/minecraft/world/item/ItemStack"
            ),
            List.of(
                // 實體與玩家
                "net/minecraft/network/syncher/SynchedEntityData",
                entity + "ai/attributes/AttributeMap",
                entity + "ai/Brain",
                entity + "ai/goal/GoalSelector",
                entity + "ai/navigation/PathNavigation",
                entity + "ai/control/MoveControl",
                entity + "ai/control/LookControl",
                entity + "ai/control/JumpControl",
                entity + "ai/control/BodyRotationControl",
                entity + "ai/sensing/Sensing",
                entity + "EntityEquipment",
                entity + "player/Inventory",
                entity + "player/Abilities",
                "net/minecraft/world/damagesource/CombatTracker",
                "net/minecraft/world/food/FoodData",
                "net/minecraft/world/item/ItemCooldowns",
                "net/minecraft/world/inventory/AbstractContainerMenu",
                "net/minecraft/world/SimpleContainer",
                "net/minecraft/core/NonNullList",
                "net/minecraft/server/level/ServerPlayerGameMode",
                "net/minecraft/server/level/ChunkMap$TrackedEntity",
                "net/minecraft/server/level/ServerEntity",
                // 區塊
                level + "chunk/LevelChunkSection",
                level + "chunk/PalettedContainer",
                level + "levelgen/Heightmap",
                "net/minecraft/world/ticks/LevelChunkTicks",
                MOONRISE + "common/list/ShortList",
                // 區域
                "net/minecraft/world/ticks/LevelTicks",
                level + "redstone/CollectingNeighborUpdater",
                level + "pathfinder/PathTypeCache",
                MOONRISE + "common/list/ReferenceList",
                MOONRISE + "common/list/IteratorSafeOrderedReferenceSet",
                MOONRISE + "common/list/EntityList",
                MOONRISE + "common/misc/NearbyPlayers",
                MOONRISE + "common/misc/PositionCountingAreaMap",
                "lightcone/tracker/TrackerPass"
            ),
            List.of(
                new Hook(scheduler, "setTickTask", Position.RETURN, "tickTask", 0, false),
                new Hook(scheduler, "setTickingRegion", Position.RETURN, "tickingRegion", 0, false),
                new Hook(REGIONS + "ThreadedRegionizer", "acquireWriteLock", Position.RETURN, "lockEnter", -1, false),
                new Hook(REGIONS + "ThreadedRegionizer", "releaseWriteLock", Position.ENTER, "lockExit", -1, false),
                new Hook(REGIONS + "RegionizedWorldData", "removeEntity", Position.RETURN, "released", 1, false),
                new Hook(level + "chunk/LevelChunk", "setLoaded", Position.ENTER, "ServerModel.chunkLoaded", 0, false),
                new Hook(REGIONS + "EntityScheduler", "schedule", Position.ENTER, "published", -1, false),
                new Hook(REGIONS + "RegionizedTaskQueue$PrioritisedQueue$ChunkBasedPriorityTask", "queue", Position.ENTER, "published", -1, false),
                new Hook(scheduler + "$ReadOnlyPhase", "<init>", Position.RETURN, "phaseEnter", -1, true),
                new Hook(scheduler + "$ReadOnlyPhase", "close", Position.ENTER, "phaseExit", -1, true),
                new Hook("lightcone/parallel/ParallelPool$Batch", "runAsWorker", Position.ENTER, "phaseEnter", -1, true),
                new Hook("lightcone/parallel/ParallelPool$Batch", "runAsWorker", Position.FINALLY, "phaseExit", -1, true),
                new Hook("lightcone/plugin/PluginGate", "await", Position.ENTER, "parkEnter", 2, true),
                new Hook("lightcone/plugin/PluginGate", "await", Position.FINALLY, "parkExit", -1, true),
                new Hook("lightcone/plugin/PluginGate", "endUnit", Position.ENTER, "unitEnd", -1, true),
                new Hook(scheduler, "lightcone$switchRegion", Position.RETURN, "switched", -1, true)
            ),
            Map.of(
                level + "chunk/PalettedContainer", Set.of("onResize", "getAndSet", "set", "getAndSetUnchecked", "read"),
                level + "levelgen/Heightmap", Set.of("setHeight", "setRawData")
            ),
            MOONRISE + "common/util/TickThread",
            // 正在選擇行為的生物，只在那段期間登記
            Set.of(REGIONS + "RegionizedWorldData#lightcone$sensing")
        );
    }
}
