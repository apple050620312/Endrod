package lightcone.advancement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lightcone.memory.MemoryConfig;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.advancements.CriterionProgress;
import net.minecraft.advancements.CriterionTriggerInstance;
import net.minecraft.advancements.triggers.Criterion;
import net.minecraft.advancements.triggers.CriterionTrigger;
import net.minecraft.resources.Identifier;
import net.minecraft.server.PlayerAdvancements.TriggerInstanceKey;
import net.minecraft.server.ServerAdvancementManager;
import org.jspecify.annotations.Nullable;

/**
 * 目前資料包的所有進度與觸發條件，所有玩家共用，建立後不再改變。
 *
 * <p>每位玩家只需要記錄和「全部都還沒完成」不同的部分。沒有顯示資訊的進度（多半是配方解鎖）等到有人讀取或授予才建立。
 */
public final class SharedAdvancements {

    private record Slot(CriterionTrigger<?> trigger, int index, String criterion) {}

    private record Details(int order, Slot[] slots) {}

    private final Map<Identifier, AdvancementHolder> source;
    private final int count;
    private final Map<AdvancementHolder, Details> details;
    private final AdvancementHolder[] displayed;
    private final Map<CriterionTrigger<?>, TriggerGroup<TriggerInstanceKey, CriterionTriggerInstance>> groups = new IdentityHashMap<>();
    private final Map<CriterionTrigger<?>, Map<TriggerInstanceKey, ? extends CriterionTriggerInstance>> untouched = new IdentityHashMap<>();
    /** 交給玩家使用的那一份，避免誤改到所有玩家。 */
    private final Map<CriterionTrigger<?>, Map<TriggerInstanceKey, ? extends CriterionTriggerInstance>> untouchedView = Collections.unmodifiableMap(this.untouched);

    private SharedAdvancements(final Map<Identifier, AdvancementHolder> source) {
        this.source = source;
        this.count = source.size();
        this.details = new HashMap<>(source.size() * 2);
        final List<AdvancementHolder> displayed = new ArrayList<>();
        final Map<CriterionTrigger<?>, List<Map.Entry<TriggerInstanceKey, CriterionTriggerInstance>>> byTrigger = new IdentityHashMap<>();
        for (final AdvancementHolder holder : source.values()) {
            if (holder.value().display().isPresent()) {
                displayed.add(holder);
            }
            final Set<String> required = holder.value().requirements().names();
            final List<Slot> slots = new ArrayList<>();
            for (final Map.Entry<String, Criterion<?>> criterion : holder.value().criteria().entrySet()) {
                if (required.contains(criterion.getKey())) {
                    final CriterionTrigger<?> trigger = criterion.getValue().trigger();
                    final var entries = byTrigger.computeIfAbsent(trigger, ignored -> new ArrayList<>());
                    slots.add(new Slot(trigger, entries.size(), criterion.getKey()));
                    entries.add(Map.entry(new TriggerInstanceKey(holder, criterion.getKey()), criterion.getValue().triggerInstance()));
                }
            }
            this.details.put(holder, new Details(this.details.size(), slots.toArray(new Slot[0])));
        }
        this.displayed = displayed.toArray(new AdvancementHolder[0]);
        byTrigger.forEach((trigger, entries) -> {
            final TriggerGroup<TriggerInstanceKey, CriterionTriggerInstance> group = new TriggerGroup<>(entries);
            this.groups.put(trigger, group);
            this.untouched.put(trigger, group.all());
        });
    }

    /**
     * 外掛加入進度時會換掉整個 {@code advancements}，所以每次都要比對。數量也要看：外掛可能換成自己的清單，之後直接加入。
     *
     * @return 關閉共用時是 {@code null}
     */
    public static @Nullable SharedAdvancements of(final ServerAdvancementManager manager) {
        if (!MemoryConfig.SHARED_ADVANCEMENTS) {
            return null;
        }
        final Map<Identifier, AdvancementHolder> source = manager.advancements;
        SharedAdvancements ret = manager.lightcone$shared;
        if (ret == null || !ret.describes(source)) {
            synchronized (manager) {
                ret = manager.lightcone$shared;
                if (ret == null || !ret.describes(source)) {
                    manager.lightcone$shared = ret = new SharedAdvancements(source);
                }
            }
        }
        return ret;
    }

    private boolean describes(final Map<Identifier, AdvancementHolder> advancements) {
        return this.source == advancements && this.count == advancements.size();
    }

    /** 有顯示資訊的進度；這些仍在登入時替每位玩家建立。 */
    public AdvancementHolder[] displayed() {
        return this.displayed;
    }

    public boolean contains(final AdvancementHolder holder) {
        return this.details.containsKey(holder);
    }

    /** 原本替玩家建立進度的先後，存檔依照這個順序；不在資料包內的排在最後。 */
    public int order(final AdvancementHolder holder) {
        final Details details = this.details.get(holder);
        return details == null ? Integer.MAX_VALUE : details.order;
    }

    /**
     * 玩家載入進度之後，仍在等待的觸發條件。
     *
     * @param progress 已經建立的進度；沒有列出的都視為完全沒有進展
     * @return 可能是共用的，只能透過 {@link #remove} 與 {@link #add} 修改
     */
    public Map<CriterionTrigger<?>, Map<TriggerInstanceKey, ? extends CriterionTriggerInstance>> listeners(final Map<AdvancementHolder, AdvancementProgress> progress) {
        final Map<CriterionTrigger<?>, boolean[]> excluded = new IdentityHashMap<>();
        progress.forEach((holder, state) -> {
            final Details details = this.details.get(holder);
            if (details == null) {
                return;
            }
            final boolean done = state.isDone();
            for (final Slot slot : details.slots) {
                final CriterionProgress criterion = state.getCriterion(slot.criterion);
                if (done || criterion == null || criterion.isDone()) {
                    excluded.computeIfAbsent(slot.trigger, trigger -> new boolean[this.groups.get(trigger).size()])[slot.index] = true;
                }
            }
        });
        if (excluded.isEmpty()) {
            return this.untouchedView;
        }
        final var ret = new IdentityHashMap<>(this.untouched);
        excluded.forEach((trigger, flags) -> {
            final Map<TriggerInstanceKey, CriterionTriggerInstance> remaining = this.groups.get(trigger).without(flags);
            if (remaining.isEmpty()) {
                ret.remove(trigger);
            } else {
                ret.put(trigger, remaining);
            }
        });
        return ret;
    }

    /** 移除一個條件，回傳玩家之後要使用的條件；共用的那一份會先換成玩家自己的。 */
    public Map<CriterionTrigger<?>, Map<TriggerInstanceKey, ? extends CriterionTriggerInstance>> remove(
        final Map<CriterionTrigger<?>, Map<TriggerInstanceKey, ? extends CriterionTriggerInstance>> listeners,
        final CriterionTrigger<?> trigger, final TriggerInstanceKey key
    ) {
        Map<TriggerInstanceKey, ? extends CriterionTriggerInstance> map = listeners.get(trigger);
        if (map == null || !map.containsKey(key)) {
            return listeners;
        }
        final var ret = this.writable(listeners);
        if (map == this.untouched.get(trigger)) {
            ret.put(trigger, map = this.groups.get(trigger).copyOfAll());
        }
        if (map instanceof ListenerView<TriggerInstanceKey, ? extends CriterionTriggerInstance> view) {
            view.deactivate(key);
        } else {
            map.remove(key);
        }
        if (map.isEmpty()) {
            ret.remove(trigger);
        }
        return ret;
    }

    /**
     * 加入一個條件，回傳玩家之後要使用的條件。撤銷進度才會用到，次數很少，所以改用一般的 {@link HashMap}，順序才會和原本相同。
     */
    @SuppressWarnings("unchecked")
    public Map<CriterionTrigger<?>, Map<TriggerInstanceKey, ? extends CriterionTriggerInstance>> add(
        final Map<CriterionTrigger<?>, Map<TriggerInstanceKey, ? extends CriterionTriggerInstance>> listeners,
        final CriterionTrigger<?> trigger, final TriggerInstanceKey key, final CriterionTriggerInstance instance
    ) {
        Map<TriggerInstanceKey, CriterionTriggerInstance> map = (Map<TriggerInstanceKey, CriterionTriggerInstance>)listeners.get(trigger);
        if (map != null && map.containsKey(key)) {
            return listeners;
        }
        final var ret = this.writable(listeners);
        if (map == null) {
            ret.put(trigger, map = new HashMap<>());
        } else {
            if (map == this.untouched.get(trigger)) {
                ret.put(trigger, map = this.groups.get(trigger).copyOfAll());
            }
            if (map instanceof ListenerView<TriggerInstanceKey, CriterionTriggerInstance> view) {
                ret.put(trigger, map = view.toHashMap());
            }
        }
        map.put(key, instance);
        return ret;
    }

    private Map<CriterionTrigger<?>, Map<TriggerInstanceKey, ? extends CriterionTriggerInstance>> writable(
        final Map<CriterionTrigger<?>, Map<TriggerInstanceKey, ? extends CriterionTriggerInstance>> listeners
    ) {
        return listeners == this.untouchedView ? new IdentityHashMap<>(this.untouched) : listeners;
    }

    /** 依照原本建立進度的順序排列；{@code fixed} 之前的是從檔案讀到的，維持原位。 */
    public List<Map.Entry<AdvancementHolder, AdvancementProgress>> inOriginalOrder(final Map<AdvancementHolder, AdvancementProgress> progress, final int fixed) {
        final List<Map.Entry<AdvancementHolder, AdvancementProgress>> head = new ArrayList<>();
        final List<Map.Entry<AdvancementHolder, AdvancementProgress>> tail = new ArrayList<>();
        int index = 0;
        for (final Map.Entry<AdvancementHolder, AdvancementProgress> entry : progress.entrySet()) {
            (index++ < fixed ? head : tail).add(entry);
        }
        tail.sort(Comparator.comparingInt(entry -> this.order(entry.getKey())));
        head.addAll(tail);
        return head;
    }
}
