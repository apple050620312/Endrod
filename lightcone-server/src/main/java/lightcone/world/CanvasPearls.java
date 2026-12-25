package lightcone.world;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import lightcone.config.LightConeConfig;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.world.level.storage.SavedDataStorage;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * CanvasMC 把離線玩家的終界珍珠放在 {@code data/canvas/pearls.dat}，不寫進玩家的存檔。從 CanvasMC 換過來時，由這裡在登入時讀進來，
 * 之後和原版一樣存在玩家的存檔。啟動時沒有這個檔案就完全不作用，也不會建立它。
 *
 * <p>玩家存檔寫入成功之後才從清單移除，登入到一半斷線或當機時，下一次登入仍然讀得到。清單在背景寫入，中間當機的話會留著已經處理過、
 * 甚至已經用掉的珍珠。所以玩家存檔多寫一個 {@link #MARKER 標記}，有標記就不採用清單。別的伺服器重新存檔時標記會消失，那時清單才是新的。
 *
 * <p>沒有看過清單的玩家物件不可以動清單，也不可以寫標記，見 {@link Login}。外掛會自己建立玩家物件來改離線玩家的資料，
 * 那個物件也不知道存檔裡有珍珠，存檔時要沿用。
 *
 * <p>換回 CanvasMC 時不必寫回清單：它登入時也會讀玩家存檔裡的珍珠。兩邊都寫的話，同一顆會載入兩次。
 */
public final class CanvasPearls extends SavedData {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** 玩家物件和清單的關係，決定存檔時可以做什麼。 */
    public enum Login {
        /** 外掛自己建立來改離線資料的物件。 */
        NONE,
        /** 正在登入，還沒看過清單。沒有玩家存檔或沒有開啟存檔時會停在這裡，下次登入再讀。 */
        WITHOUT_LIST,
        /** 清單裡沒有要讀的，或已經讀進來了。 */
        WITH_LIST
    }

    public static final String MARKER = "LightCone.pearls";
    private static final String PLAYERS = "Data";
    private static final String ITEM_LEVEL = "level";
    private static final String ITEM_ENTITY = "data";
    private static final String DIMENSION = "ender_pearl_dimension";

    private static final Codec<CanvasPearls> CODEC = CompoundTag.CODEC.comapFlatMap(CanvasPearls::read, CanvasPearls::write);
    private static final SavedDataType<CanvasPearls> TYPE = new SavedDataType<>(
        Identifier.fromNamespaceAndPath("canvas", "pearls"), () -> new CanvasPearls(new CompoundTag(), Map.of()), CODEC, DataFixTypes.NONE);

    /** 沒有檔案、讀不懂或設定關閉時是 {@code null}。 */
    private static volatile @Nullable CanvasPearls active;

    private final CompoundTag rest;
    /** 每位玩家的項目，原樣保留，讀不懂的才寫得回去。放進來之後就不再修改，只整份替換。 */
    private final Map<String, Tag> players;
    private final AtomicBoolean toldNotSaved = new AtomicBoolean();
    private @Nullable SavedDataStorage storage;

    private CanvasPearls(final CompoundTag rest, final Map<String, Tag> players) {
        this.rest = rest;
        this.players = new ConcurrentHashMap<>(players);
    }

    private static DataResult<CanvasPearls> read(final CompoundTag tag) {
        final CompoundTag rest = tag.copy();
        final Tag players = rest.remove(PLAYERS);
        if (players == null) {
            return DataResult.success(new CanvasPearls(rest, Map.of()));
        }
        if (!(players instanceof final CompoundTag compound)) {
            return DataResult.error(() -> PLAYERS + " is not a compound");
        }
        final Map<String, Tag> lists = new ConcurrentHashMap<>();
        compound.forEach(lists::put);
        return DataResult.success(new CanvasPearls(rest, lists));
    }

    private CompoundTag write() {
        final CompoundTag ret = this.rest.copy();
        if (!this.players.isEmpty()) {
            final CompoundTag lists = new CompoundTag();
            this.players.forEach((player, list) -> lists.put(player, list.copy()));
            ret.put(PLAYERS, lists);
        }
        return ret;
    }

    /** 伺服器啟動時、有人登入之前呼叫。 */
    public static void load(final SavedDataStorage storage) {
        final CanvasPearls loaded = LightConeConfig.get().compat.canvasData() ? storage.get(TYPE) : null;
        if (loaded != null) {
            loaded.storage = storage;
            LOGGER.info("讀到 CanvasMC 的終界珍珠清單，裡面有 {} 位玩家。玩家登入時會讀進來，之後存在玩家的存檔", loaded.players.size());
        }
        active = loaded;
    }

    /** @return 要套用到玩家身上的內容。清單裡沒有要加進去的珍珠時就是原本的 */
    public static CompoundTag restore(final ServerPlayer owner, final CompoundTag data) {
        final CanvasPearls canvas = active;
        if (canvas == null) {
            return data;
        }
        final UUID player = owner.getUUID();
        if (data.contains(MARKER)) {
            owner.lightcone$pearlList = Login.WITH_LIST;
            return data;
        }
        final Tag items = canvas.players.get(player.toString());
        if (items == null) {
            owner.lightcone$pearlList = Login.WITH_LIST;
            return data;
        }
        if (org.spigotmc.SpigotConfig.disablePlayerDataSaving) { // 啟動時讀清單的時候還沒有這個設定的值
            if (canvas.toldNotSaved.compareAndSet(false, true)) {
                LOGGER.warn("spigot.yml 的 players.disable-saving 開著，玩家的存檔不會寫入。CanvasMC 存的終界珍珠不會還原，原樣留在檔案裡");
            }
            return data;
        }
        owner.lightcone$pearlList = Login.WITH_LIST;
        final ListTag pearls = data.getListOrEmpty(ServerPlayer.ENDER_PEARLS_TAG).copy();
        final Set<UUID> known = new HashSet<>();
        pearls.compoundStream().forEach(pearl -> pearl.read(Entity.TAG_UUID, UUIDUtil.CODEC).ifPresent(known::add));
        int added = 0;
        int unreadable = 0;
        if (items instanceof final ListTag list) {
            for (final Tag item : list) {
                final CompoundTag pearl = fromCanvas(item);
                if (pearl == null) {
                    ++unreadable;
                } else if (known.add(pearl.read(Entity.TAG_UUID, UUIDUtil.CODEC).orElseThrow())) {
                    pearls.add(pearl);
                    ++added;
                }
            }
        } else {
            unreadable = 1;
        }
        if (unreadable != 0) {
            LOGGER.warn("CanvasMC 的終界珍珠清單裡，玩家 {} 有 {} 個項目讀不懂，原樣留在檔案裡", player, unreadable);
        }
        if (added == 0) {
            return data;
        }
        LOGGER.info("從 CanvasMC 的清單還原玩家 {} 的 {} 顆終界珍珠", player, added);
        final CompoundTag ret = data.copy();
        ret.put(ServerPlayer.ENDER_PEARLS_TAG, pearls);
        return ret;
    }

    private static Login login(final Player player) {
        return player instanceof final ServerPlayer serverPlayer ? serverPlayer.lightcone$pearlList : Login.NONE;
    }

    /**
     * 寫入玩家存檔之前呼叫。
     *
     * @param stored 讀取目前的存檔，只在需要時呼叫；讀不出來時是空的
     */
    public static void saving(final Player player, final CompoundTag data, final Supplier<Optional<CompoundTag>> stored) {
        if (active == null) {
            return;
        }
        switch (login(player)) {
            case NONE -> keep(data, stored);
            case WITHOUT_LIST -> {}
            case WITH_LIST -> data.putBoolean(MARKER, true);
        }
    }

    private static void keep(final CompoundTag data, final Supplier<Optional<CompoundTag>> stored) {
        final CompoundTag old = stored.get().orElse(null);
        if (old == null) {
            return;
        }
        if (old.contains(MARKER)) {
            data.putBoolean(MARKER, true);
        }
        if (!data.contains(ServerPlayer.ENDER_PEARLS_TAG) && old.get(ServerPlayer.ENDER_PEARLS_TAG) instanceof final ListTag pearls) {
            data.put(ServerPlayer.ENDER_PEARLS_TAG, pearls);
        }
    }

    /** 玩家存檔換成新的內容之後呼叫。看過清單的玩家，珍珠從這時起由玩家的存檔保管；讀不懂的項目留在檔案裡。 */
    public static void saved(final Player owner) {
        final CanvasPearls canvas = active;
        if (canvas == null || login(owner) != Login.WITH_LIST) {
            return;
        }
        final String player = owner.getStringUUID();
        if (!canvas.players.containsKey(player)) {
            return;
        }
        synchronized (canvas) { // 從修改到排入寫入要一起完成，不然別的區域可能讓較舊的內容晚寫
            if (!(canvas.players.get(player) instanceof final ListTag list)) {
                return;
            }
            final ListTag unreadable = new ListTag();
            list.stream().filter(item -> fromCanvas(item) == null).forEach(unreadable::add);
            if (unreadable.size() == list.size()) {
                return;
            }
            if (unreadable.isEmpty()) {
                canvas.players.remove(player);
            } else {
                canvas.players.put(player, unreadable);
            }
            canvas.storage.lightcone$saveNow(TYPE, canvas); // 等到下次自動存檔的話，中間當機又換回 CanvasMC，用掉的珍珠會再出現
        }
    }

    /** @return {@code null} 代表讀不懂 */
    private static @Nullable CompoundTag fromCanvas(final Tag tag) {
        if (!(tag instanceof final CompoundTag item) || !(item.get(ITEM_ENTITY) instanceof final CompoundTag entity)
            || !entity.getStringOr(Entity.TAG_ID, "").equals("minecraft:ender_pearl")
            || !(item.get(ITEM_LEVEL) instanceof final Tag level) || item.read(ITEM_LEVEL, Level.RESOURCE_KEY_CODEC).isEmpty()) {
            return null;
        }
        final CompoundTag ret = entity.copy();
        if (ret.read(Entity.TAG_UUID, UUIDUtil.CODEC).isEmpty()) {
            return null;
        }
        ret.put(DIMENSION, level.copy());
        return ret;
    }
}
