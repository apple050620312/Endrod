package lightcone.plugin;

import ca.spottedleaf.moonrise.common.list.IteratorSafeOrderedReferenceSet;
import ca.spottedleaf.moonrise.common.list.ReferenceList;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import it.unimi.dsi.fastutil.ints.AbstractInt2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectSet;
import it.unimi.dsi.fastutil.objects.ObjectSets;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTickList;

/**
 * 外掛用反射直接存取的實體清單。資料已經分到各區域，這裡的物件只負責把讀寫轉到實體所在的區域。
 *
 * <p>核心不使用這些物件。沒有排隊的外掛時欄位是 {@code null}，轉接的類別也不會載入。
 */
public final class EntityViews {

    /** 找出實體所在的區域。 */
    interface Regions {

        /** 取得實體所在的區域；現在不能存取時是 {@code null}。 */
        RegionizedWorldData of(Entity entity);

        Entity byId(int id);

        /** 這個世界的所有區域，回傳之前先停住它們。 */
        Iterable<RegionizedWorldData> all();
    }

    private EntityViews() {}

    public static Int2ObjectMap<ChunkMap.TrackedEntity> trackers(final ServerLevel world) {
        return PluginTiers.hasQueued() ? new TrackerMap(new WorldRegions(world)) : null;
    }

    public static ReferenceList<Entity> tracked(final ServerLevel world) {
        return PluginTiers.hasQueued() ? new TrackedEntities(new WorldRegions(world)) : null;
    }

    public static EntityTickList ticking(final ServerLevel world) {
        return PluginTiers.hasQueued() ? new EntityTickList(new TickingEntities(new WorldRegions(world))) : null;
    }

    /**
     * 外掛用另一個物件頂替同一個實體。外掛只會更新它知道的清單，而擁有權與分割區域還要看其他清單，所以在這裡一次換完。
     *
     * @param old {@code CraftEntity} 原本代表的實體
     */
    public static void onHandleChanged(final Entity old, final Entity now) {
        if (!PluginTiers.hasQueued() || old == null || old == now || old.getId() != now.getId() || old.level() != now.level()
            || old.hasNullCallback() || !(old.level() instanceof final ServerLevel world)) {
            return;
        }
        RegionAccess.beforeEntity(old);
        final RegionizedWorldData data = world.getCurrentWorldData();
        if (data != null) {
            data.lightcone$replaceEntity(old, now);
        }
    }

    /** 加入世界的通知途中，外掛可能已經換掉實體；核心手上還是舊的，剩下的步驟要用新的。 */
    public static Entity current(final Entity entity) {
        if (!PluginTiers.hasQueued() || entity.getBukkitEntityRaw() == null) {
            return entity;
        }
        final Entity now = entity.getBukkitEntityRaw().getHandleRaw();
        return now != null && now != entity && now.getId() == entity.getId() && now.level() == entity.level() ? now : entity;
    }

    private record WorldRegions(ServerLevel world) implements Regions {

        @Override
        public RegionizedWorldData of(final Entity entity) {
            if (entity.level() != this.world) {
                return null;
            }
            RegionAccess.beforeEntity(entity);
            return this.world.getCurrentWorldData();
        }

        @Override
        public Entity byId(final int id) {
            return this.world.moonrise$getEntityLookup().get(id);
        }

        @Override
        public Iterable<RegionizedWorldData> all() {
            RegionAccess.claimShared();
            final List<RegionizedWorldData> ret = new ArrayList<>();
            this.world.regioniser.computeForAllRegionsUnsynchronised(region -> ret.add(region.getData().lightcone$worldData()));
            return ret;
        }
    }

    /** {@code ChunkMap.entityMap}：追蹤器存在實體上。 */
    static final class TrackerMap extends AbstractInt2ObjectMap<ChunkMap.TrackedEntity> {

        private final transient Regions regions;

        TrackerMap(final Regions regions) {
            this.regions = regions;
        }

        @Override
        public ChunkMap.TrackedEntity get(final int id) {
            final Entity entity = this.regions.byId(id);
            return entity == null ? null : entity.moonrise$getTrackedEntity();
        }

        @Override
        public boolean containsKey(final int id) {
            return this.get(id) != null;
        }

        @Override
        public ChunkMap.TrackedEntity put(final int id, final ChunkMap.TrackedEntity tracker) {
            final Entity known = this.regions.byId(id);
            return this.set(known == null ? tracker.lightcone$entity() : known, tracker);
        }

        @Override
        public ChunkMap.TrackedEntity remove(final int id) {
            final Entity entity = this.regions.byId(id);
            return entity == null ? null : this.set(entity, null);
        }

        private ChunkMap.TrackedEntity set(final Entity entity, final ChunkMap.TrackedEntity tracker) {
            this.regions.of(entity); // 所在的區域可能正在走訪追蹤器
            final ChunkMap.TrackedEntity previous = entity.moonrise$getTrackedEntity();
            entity.moonrise$setTrackedEntity(tracker);
            return previous;
        }

        private Int2ObjectMap<ChunkMap.TrackedEntity> snapshot() {
            final Int2ObjectMap<ChunkMap.TrackedEntity> ret = new Int2ObjectOpenHashMap<>();
            for (final RegionizedWorldData data : this.regions.all()) {
                for (final Entity entity : data.trackerEntities) {
                    final ChunkMap.TrackedEntity tracker = entity.moonrise$getTrackedEntity();
                    if (tracker != null) {
                        ret.put(entity.getId(), tracker);
                    }
                }
            }
            return ret;
        }

        @Override
        public boolean containsValue(final Object value) {
            return value instanceof final ChunkMap.TrackedEntity tracker && this.get(tracker.lightcone$entity().getId()) == tracker;
        }

        @Override
        public int size() {
            return this.snapshot().size();
        }

        /** 只能讀取；走訪途中外掛可以增減追蹤器。 */
        @Override
        public ObjectSet<Int2ObjectMap.Entry<ChunkMap.TrackedEntity>> int2ObjectEntrySet() {
            return ObjectSets.unmodifiable(this.snapshot().int2ObjectEntrySet());
        }
    }

    /** {@code ChunkMap.trackerEntities}。 */
    static final class TrackedEntities extends ReferenceList<Entity> {

        private final Regions regions;

        TrackedEntities(final Regions regions) {
            this.regions = regions;
        }

        @Override
        public boolean contains(final Entity entity) {
            final RegionizedWorldData data = this.regions.of(entity);
            return data != null && data.trackerEntities.contains(entity);
        }

        @Override
        public boolean add(final Entity entity) {
            final RegionizedWorldData data = this.regions.of(entity);
            return data != null && data.hasEntity(entity) && data.trackerEntities.add(entity);
        }

        @Override
        public boolean remove(final Entity entity) {
            final RegionizedWorldData data = this.regions.of(entity);
            return data != null && data.trackerEntities.contains(entity) && data.lightcone$modifyTrackerEntities().remove(entity);
        }

        @Override
        public void clear() {
            for (final Entity entity : this) {
                this.remove(entity);
            }
        }

        @Override
        public ReferenceList<Entity> copy() {
            final ReferenceList<Entity> ret = new ReferenceList<>(new Entity[0]);
            for (final RegionizedWorldData data : this.regions.all()) {
                for (final Entity entity : data.trackerEntities) {
                    ret.add(entity);
                }
            }
            return ret;
        }

        @Override
        public int size() {
            return this.copy().size();
        }

        @Override
        public Entity getChecked(final int index) {
            return this.copy().getChecked(index);
        }

        @Override
        public Entity getUnchecked(final int index) {
            return this.copy().getUnchecked(index);
        }

        @Override
        public Object[] getRawData() {
            return this.copy().getRawData();
        }

        @Override
        public Entity[] getRawDataUnchecked() {
            return this.copy().getRawDataUnchecked();
        }

        @Override
        public java.util.Iterator<Entity> iterator() {
            return this.copy().iterator();
        }
    }

    /** {@code ServerLevel.entityTickList} 裡的清單。 */
    static final class TickingEntities extends IteratorSafeOrderedReferenceSet<Entity> {

        private final Regions regions;

        TickingEntities(final Regions regions) {
            this.regions = regions;
        }

        @Override
        public boolean contains(final Entity entity) {
            final RegionizedWorldData data = this.regions.of(entity);
            return data != null && data.hasEntityTickingEntity(entity);
        }

        @Override
        public boolean add(final Entity entity) {
            final RegionizedWorldData data = this.regions.of(entity);
            return data != null && data.hasEntity(entity) && data.lightcone$setTicking(entity, true);
        }

        @Override
        public boolean remove(final Entity entity) {
            final RegionizedWorldData data = this.regions.of(entity);
            return data != null && data.lightcone$setTicking(entity, false);
        }

        private IteratorSafeOrderedReferenceSet<Entity> snapshot() {
            final IteratorSafeOrderedReferenceSet<Entity> ret = new IteratorSafeOrderedReferenceSet<>(Entity.class);
            for (final RegionizedWorldData data : this.regions.all()) {
                data.forEachTickingEntity(ret::add);
            }
            return ret;
        }

        @Override
        public int size() {
            return this.snapshot().size();
        }

        @Override
        public Entity[] getListRaw() {
            return this.snapshot().getListRaw();
        }

        @Override
        public int getListSize() {
            return this.snapshot().getListSize();
        }

        @Override
        public Iterator<Entity> iterator(final int flags) {
            return this.snapshot().iterator(flags);
        }

        @Override
        public java.util.Iterator<Entity> unsafeIterator(final int flags) {
            return this.snapshot().unsafeIterator(flags);
        }

        @Override
        public int createRawIterator() {
            throw new UnsupportedOperationException("實體分散在各區域，請改用 iterator()");
        }
    }
}
