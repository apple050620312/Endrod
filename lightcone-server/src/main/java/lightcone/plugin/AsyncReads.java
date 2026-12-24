package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.Iterator;
import java.util.Set;
import org.bukkit.plugin.Plugin;

/**
 * 排隊的外掛在自己的執行緒上讀取世界。Paper 不檢查這些讀取，外掛也習慣這樣用，所以照樣放行；讀到的內容和在 Paper 上
 * 一樣，可能剛好改到一半。標示支援區域執行緒的外掛仍會收到例外。
 *
 * <p>只送封包、不改世界的方法也一樣。
 *
 * <p>只放行列出來的方法。會交出可修改內容的方法不可以列進來，除非那些內容自己會攔下寫入；唯一的例外是 {@code getHandle}。
 *
 * <p>區域執行緒不適用。在那裡存取別的區域時，一定要先取得那個區域。
 */
public final class AsyncReads {

    private static final StackWalker STACK = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    /** 目前執行緒正在執行排隊外掛的非同步工作。 */
    private static final ThreadLocal<Boolean> QUEUED_TASK = new ThreadLocal<>();

    private static final Set<String> METHODS = Set.of(
        // 方塊
        "getType", "getBlockData", "getData", "getState", "getFluidData", "isEmpty", "isLiquid", "isSolid", "isBuildable", "isBurnable",
        "isReplaceable", "isPassable", "isCollidable", "getBiome", "getComputedBiome", "getBoundingBox", "getCollisionShape", "getBlockPower",
        "isBlockPowered", "isBlockIndirectlyPowered", "isBlockFacePowered", "isBlockFaceIndirectlyPowered", "getDrops", "isPreferredTool",
        "isValidTool", "getBreakSpeed", "getDestroySpeed", "canPlace", "isSuffocating",
        // 區塊與世界
        "getChunk", "getChunkAt", "getChunkSnapshot", "getTileEntities", "getEntities", "contains", "getHighestBlockYAt", "getHighestBlockAt",
        "getNearbyEntities", "getNearbyEntitiesByType", "getNearbyLivingEntities", "getNearbyPlayers", "rayTrace", "rayTraceBlocks",
        "rayTraceEntities", "hasCollisionsIn", "getForceLoadedChunks", "isChunkForceLoaded",
        // 實體
        "equals", "hashCode", "toString", "getUniqueId", "getEntityId", "getName", "name", "teamDisplayName", "customName", "getCustomName",
        "isCustomNameVisible", "isGlowing", "isInvulnerable", "isSilent", "isInvisible", "isVisibleByDefault", "isVisualFire", "hasGravity",
        "getFireTicks", "getMaxFireTicks", "getFreezeTicks", "getMaxFreezeTicks", "isFrozen", "getTicksLived", "getPortalCooldown",
        "getFallDistance", "getHeight", "getWidth", "getFacing", "getPassenger", "getPassengers", "getVehicle", "isInsideVehicle", "getPose",
        "isSneaking", "getScoreboardTags", "getTrackedBy", "getTrackedPlayers", "isInRain", "isInWaterOrRain", "isInWaterOrBubbleColumn",
        "isInBubbleColumn", "isInLava", "isUnderWater", "isTicking", "isInWorld", "getEntitySpawnReason", "fromMobSpawner", "getOrigin",
        "getSpawnCategory", "getPistonMoveReaction", "getSoundCategory",
        // 交出內部物件，是類別說明裡的例外：之後直接讀寫它都沒有檢查，和 Paper 一樣。外掛在網路執行緒攔封包時常用
        "getHandle",
        // 生物
        "getHealth", "getMaxHealth", "getAbsorptionAmount", "getEyeLocation", "getEyeHeight", "hasPotionEffect", "getPotionEffect",
        "getActivePotionEffects", "hasAI", "isAware", "isGliding", "isSwimming", "isRiptiding", "isSleeping", "isClimbing", "isJumping",
        "isBlocking", "isHandRaised", "isLeashed", "getLeashHolder", "getNoDamageTicks", "getMaximumNoDamageTicks", "getLastDamage",
        "getRemainingAir", "getMaximumAir", "getArrowsInBody", "getArrowCooldown", "getKiller", "getCanPickupItems", "getRemoveWhenFarAway",
        "isCollidableWith", "getTarget", "hasLineOfSight", "getLineOfSight", "getTargetBlock", "getTargetBlockExact", "getTargetBlockFace",
        "getTargetEntity", "getLastTwoTargetBlocks", "getBodyYaw", "getForwardsMovement", "getSidewaysMovement", "getUpwardsMovement",
        "getAttribute", "getEquipment", "getItem", "getItemInHand", "getItemInMainHand", "getItemInOffHand", "getHelmet", "getChestplate",
        "getLeggings", "getBoots", "getArmorContents", "getCategory", "isAdult", "isBaby", "getAge", "getProfession", "getVillagerType", "getVillagerLevel", "getOwner", "getOwnerUniqueId",
        "isTamed", "isSitting", "getVariant", "getColor", "getSize", "isAngry", "isPowered",
        // 玩家
        "getGameMode", "getPreviousGameMode", "getFoodLevel", "getSaturation", "getExhaustion", "getLevel", "getExp", "getTotalExperience",
        "calculateTotalExperiencePoints", "getExpToLevel", "getExperiencePointsNeededForNextLevel", "isFlying", "getAllowFlight", "isSprinting",
        "getFlySpeed", "getWalkSpeed", "getPing", "locale", "getLocale", "getAddress", "getHAProxyAddress", "getVirtualHost", "getProtocolVersion",
        "displayName", "getDisplayName", "playerListName", "getPlayerListName", "playerListHeader", "playerListFooter", "getPlayerListHeader",
        "getPlayerListFooter", "getPlayerListOrder", "canSee", "getStatistic", "getRespawnLocation", "getBedSpawnLocation", "getBedLocation",
        "getCompassTarget", "getPlayerTime", "getPlayerTimeOffset", "isPlayerTimeRelative", "getPlayerWeather", "getClientViewDistance",
        "getViewDistance", "getSimulationDistance", "getSendViewDistance", "getClientBrandName", "getClientOption", "getResourcePackStatus",
        "hasResourcePack", "getAttackCooldown", "getCooldown", "hasCooldown", "getCooledAttackStrength", "getSleepTicks", "isDeeplySleeping",
        "getHealthScale", "isHealthScaled", "getLastDeathLocation", "isConversing", "getListeningPluginChannels", "channels",
        "isAllowingServerListings", "getAffectsSpawning", "getIdleDuration", "isSleepingIgnored", "getSpectatorTarget", "hasSeenWinScreen",
        // 只把封包送給玩家，不改世界；讀的是實體編號，或看得到這個實體的玩家
        "sendBlockDamage", "sendEquipmentChange", "sendPotionEffectChange", "sendPotionEffectChangeRemove", "sendEntityEffect", "playEffect",
        "playHurtAnimation");

    private AsyncReads() {}

    /** 執行非同步工作前後呼叫。 */
    public static void enterTask(final Plugin owner) {
        if (PluginTiers.mayUseScheduler(owner)) {
            QUEUED_TASK.set(Boolean.TRUE);
        }
    }

    public static void exitTask() {
        if (PluginTiers.isActive()) {
            QUEUED_TASK.remove();
        }
    }

    /** 確定只會讀取的地方，在檢查擁有權之前呼叫。掃描大量方塊時每次都走訪堆疊太慢。 */
    public static boolean isQueuedTask() {
        return PluginTiers.isActive() && !TickThread.isTickThread() && QUEUED_TASK.get() != null;
    }

    /** 擁有權檢查失敗、要丟出例外之前呼叫。放行時看的是外掛直接呼叫的那個方法。 */
    public static boolean isAllowed() {
        return PluginTiers.isActive() && !TickThread.isTickThread() && STACK.walk(frames -> {
            String method = null;
            for (final Iterator<StackWalker.StackFrame> each = frames.iterator(); each.hasNext(); ) {
                final StackWalker.StackFrame frame = each.next();
                final var owner = PluginTiers.ownerOf(frame.getDeclaringClass());
                if (owner != null) {
                    return (PluginTiers.isQueued(owner) || QUEUED_TASK.get() != null) && method != null && METHODS.contains(method);
                }
                if (isApi(frame.getClassName())) {
                    method = frame.getMethodName();
                }
            }
            return false;
        });
    }

    /** 讀取時放行、之後可能拿來修改的物件，在修改之前呼叫。 */
    public static void beforeWrite() {
        if (PluginTiers.isActive() && !TickThread.isTickThread() && (QUEUED_TASK.get() != null || PluginTiers.isQueuedCaller())) {
            throw new IllegalStateException("Cannot modify entity asynchronously");
        }
    }

    /** 中間可能隔著 Java 或函式庫的串流，那些方法的名稱沒有意義。 */
    private static boolean isApi(final String type) {
        return type.startsWith("org.bukkit.") || type.startsWith("io.papermc.paper.") || type.startsWith("com.destroystokyo.paper.");
    }
}
