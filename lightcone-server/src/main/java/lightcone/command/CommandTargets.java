package lightcone.command;

import lightcone.config.LightConeConfig;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import lightcone.region.CompactRegions;
import lightcone.world.FullSave;
import io.papermc.paper.command.brigadier.bukkit.BukkitCommandNode;
import io.papermc.paper.threadedregions.RegionizedServer;
import java.util.List;
import java.util.Set;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.coordinates.Coordinates;
import net.minecraft.commands.arguments.coordinates.RotationArgument;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * 判斷原版指令能不能在目前區域直接執行。目標全在目前區域時直接執行，否則先停住其他區域；兩種情況都在回傳之前做完，
 * 所以同一個來源的指令一律依輸入順序生效。
 */
public final class CommandTargets {

    private static final String NAMESPACE = "minecraft:";
    /** 對象不只是參數裡的實體與位置，一律需要停住其他區域。 */
    private static final Set<String> SHARED = Set.of(
        "execute", "scoreboard", "team", "bossbar", "waypoint", "dialog", "clone", "compute", "data", "loot", "spectate", "spreadplayers",
        "place", "forceload", "function", "schedule", "return", "datapack", "reload", "debug", "tick", "save-all"
    );
    /** 資料由全域區域負責。 */
    private static final Set<String> GLOBAL = Set.of("time", "weather", "worldborder");
    /** 只改參數裡的實體與位置；沒有指定時是來源自己。 */
    private static final Set<String> TARGETED = Set.of(
        "advancement", "attribute", "clear", "damage", "effect", "enchant", "experience", "xp", "fill", "fillbiome", "gamemode", "give", "item",
        "kill", "posteffect", "recipe", "ride", "rotate", "setblock", "spawnpoint", "summon", "swing", "tag", "teleport", "tp"
    );
    /** {@link #TARGETED} 裡，不會自己把工作交給對象所在區域的指令。 */
    private static final Set<String> UNSCHEDULED = Set.of("item");
    /** {@link #SHARED} 裡，資料自己會上鎖、任何執行緒都可以改的指令。 */
    private static final Set<String> LOCKED = Set.of("scoreboard", "team");
    /** {@code execute} 裡只決定後面的指令由誰、在哪裡執行的部分。 */
    private static final Set<String> SETTINGS = Set.of("as", "at", "in", "positioned", "rotated", "facing", "anchored", "align", "on");
    /** {@code execute if} 與 {@code unless} 的條件裡，不必讀取方塊或實體的完整資料就能判斷的。 */
    private static final Set<String> CONDITIONS = Set.of("entity", "score", "dimension", "loaded");
    /** 選取範圍超過這個寬度時不逐一檢查，直接當成跨區域。 */
    private static final double MAX_SELECTOR_WIDTH = 512.0;

    private CommandTargets() {}

    /** @return 會改變世界的原版指令的名稱；其他指令是 null。外掛可以註冊同名的指令，那由外掛的規則處理 */
    public static String root(final CommandContext<?> command) {
        final List<? extends ParsedCommandNode<?>> nodes = command.getNodes();
        if (nodes.isEmpty()) {
            return null;
        }
        final CommandNode<?> node = nodes.getFirst().getNode();
        if (!(node instanceof LiteralCommandNode<?>) || node instanceof BukkitCommandNode || node.apiCommandMeta != null) {
            return null;
        }
        final String name = node.getName().startsWith(NAMESPACE) ? node.getName().substring(NAMESPACE.length()) : node.getName();
        return SHARED.contains(name) || GLOBAL.contains(name) || TARGETED.contains(name) ? name : null;
    }

    /** @param root {@link #root} 的回傳值 */
    public static boolean needsExclusive(final String root, final CommandContext<?> command, final CommandSourceStack source) {
        if (!LightConeConfig.get().commands.waitForTargets() && isScheduled(root, command)) {
            return false;
        }
        if (SHARED.contains(root)) {
            return !root.equals("save-all") || !FullSave.isByRegion();
        }
        if (GLOBAL.contains(root)) {
            return !RegionizedServer.isGlobalTickThread();
        }
        // 沒有指定對象的寫法都用來源自己；多檢查一次只會比較保守
        if (!TickThread.isTickThreadFor(source.getEntity())) {
            return true;
        }
        final ServerLevel level = source.getLevel();
        final boolean teleport = root.equals("tp") || root.equals("teleport");
        BlockPos min = null;
        BlockPos max = null;
        // 別名會轉到另一個節點，參數在下一層
        for (CommandContext<?> part = command; part != null; part = part.getChild()) {
            for (final ParsedCommandNode<?> parsed : part.getNodes()) {
                if (!(parsed.getNode() instanceof final ArgumentCommandNode<?, ?> node)) {
                    continue;
                }
                final Object value = part.getArgument(node.getName(), Object.class);
                if (value instanceof final EntitySelector selector) {
                    if (!selector.lightcone$isLocal(source, MAX_SELECTOR_WIDTH)) {
                        return true;
                    }
                    if (teleport && node.getName().equals("destination") && !isDestinationLocal(selector, source)) {
                        return true;
                    }
                } else if (value instanceof final Coordinates coordinates && !(node.getType() instanceof RotationArgument)) {
                    if (teleport && !canTeleportTo(level, coordinates.getPosition(source))) {
                        return true;
                    }
                    final BlockPos pos = coordinates.getBlockPos(source);
                    min = min == null ? pos : BlockPos.min(min, pos);
                    max = max == null ? pos : BlockPos.max(max, pos);
                }
            }
        }
        if (min == null) {
            return root.equals("summon") && !TickThread.isTickThreadFor(level, source.getPosition());
        }
        return (long)max.getX() - min.getX() > MAX_SELECTOR_WIDTH * 4 || (long)max.getZ() - min.getZ() > MAX_SELECTOR_WIDTH * 4
            || !TickThread.isTickThreadFor(level, min.getX() >> 4, min.getZ() >> 4, max.getX() >> 4, max.getZ() >> 4);
    }

    /**
     * 不必停住其他區域的指令：會自己把工作交給對象所在的區域，結束時不等它做完；或資料自己會上鎖。這樣的指令直接執行，
     * 就和 Folia、CanvasMC 相同。
     */
    static boolean isScheduled(final String root, final CommandContext<?> command) {
        if (!root.equals("execute")) {
            return LOCKED.contains(root) || !SHARED.contains(root) && !UNSCHEDULED.contains(root);
        }
        // 每一段設定轉到下一層，只有第一層前面多一個 execute
        int index = 1;
        boolean condition = false;
        for (CommandContext<?> part = command; part != null; part = part.getChild(), index = 0) {
            final String name = name(part, index);
            if (name.equals("run") && part.getChild() != null) {
                final String next = root(part.getChild());
                return next == null || isScheduled(next, part.getChild());
            }
            condition = (name.equals("if") || name.equals("unless")) && CONDITIONS.contains(name(part, index + 1));
            if (!condition && !SETTINGS.contains(name)) {
                return false;
            }
        }
        return condition; // 最後一段是條件時，只回報符不符合
    }

    private static String name(final CommandContext<?> part, final int index) {
        return index < part.getNodes().size() ? part.getNodes().get(index).getNode().getName() : "";
    }

    private static boolean isDestinationLocal(final EntitySelector selector, final CommandSourceStack source) {
        try {
            final Entity destination = selector.findSingleEntity(source);
            return canTeleportTo((ServerLevel)destination.level(), destination.position());
        } catch (final com.mojang.brigadier.exceptions.CommandSyntaxException ex) {
            return true; // 執行時會丟出同一個錯誤
        }
    }

    /** 目的地是否可以從目前區域當場傳送，不必換成新的物件或等待區塊。 */
    static boolean canTeleportTo(final ServerLevel level, final Vec3 pos) {
        return TickThread.isTickThreadFor(level, CoordinateUtils.getChunkX(pos), CoordinateUtils.getChunkZ(pos), CompactRegions.teleportReach(level))
            && level.areChunksLoadedForMove(AABB.ofSize(pos, 32.0, 2.0, 32.0));
    }
}
