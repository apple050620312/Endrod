package lightcone.region;

import io.canvasmc.canvas.region.RegionTickData;
import io.canvasmc.canvas.region.RegionTickData.IRegionizedData.IRegionizedCallback;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginRegionDataTest {

    private static PluginRegionData.Store store() {
        return new PluginRegionData.Store((RegionTickData)Proxy.newProxyInstance(
            PluginRegionDataTest.class.getClassLoader(), new Class<?>[] {RegionTickData.class}, (proxy, method, args) -> null));
    }

    private static PluginRegionData<List<Integer>> lists(final boolean broken) {
        return new PluginRegionData<>((region, world) -> new ArrayList<>(), new IRegionizedCallback<>() {
            @Override
            public void merge(final List<Integer> from, final List<Integer> into, final long fromTickOffset) {
                if (broken) {
                    throw new IllegalStateException("外掛的錯誤");
                }
                into.addAll(from);
                into.add((int)fromTickOffset);
            }

            @Override
            public void split(final List<Integer> from, final int shift, final Long2ReferenceOpenHashMap<List<Integer>> regions, final ReferenceOpenHashSet<List<Integer>> all) {
                if (broken) {
                    throw new IllegalStateException("外掛的錯誤");
                }
                from.forEach(value -> regions.get(value.longValue()).add(value));
                all.forEach(list -> list.add(-shift));
            }
        });
    }

    @Test
    void 每個區域各有一份而且只建立一次() {
        final PluginRegionData<List<Integer>> data = lists(false);
        final PluginRegionData.Store first = store();
        assertTrue(first.isEmpty());
        assertSame(first.get(data), first.get(data));
        assertNotSame(first.get(data), store().get(data));
    }

    @Test
    void 合併與分割交給外掛處理() {
        final PluginRegionData<List<Integer>> data = lists(false);
        final PluginRegionData.Store from = store();
        final PluginRegionData.Store into = store();
        from.get(data).add(1);
        from.mergeInto(into, 7L);
        assertEquals(List.of(1, 7), into.get(data));

        final PluginRegionData.Store left = store();
        final PluginRegionData.Store right = store();
        final Long2ReferenceOpenHashMap<PluginRegionData.Store> sections = new Long2ReferenceOpenHashMap<>();
        sections.put(1L, left);
        sections.put(2L, left);
        sections.put(7L, right);
        into.split(4, sections);
        assertEquals(List.of(1, -4), left.get(data));
        assertEquals(List.of(7, -4), right.get(data));
    }

    @Test
    void 外掛丟出例外不影響區域與其他資料() {
        final PluginRegionData<List<Integer>> broken = lists(true);
        final PluginRegionData<List<Integer>> good = lists(false);
        final PluginRegionData.Store from = store();
        final PluginRegionData.Store into = store();
        from.get(broken).add(1);
        from.get(good).add(1);
        from.mergeInto(into, 0L);
        assertEquals(List.of(1, 0), into.get(good));
        final Long2ReferenceOpenHashMap<PluginRegionData.Store> sections = new Long2ReferenceOpenHashMap<>();
        sections.put(0L, store());
        sections.put(1L, store());
        from.split(4, sections);
        assertEquals(List.of(1, -4), sections.get(1L).get(good));
    }

    @Test
    void 建立資料時可以要求另一種資料() {
        final PluginRegionData<List<Integer>> inner = lists(false);
        final PluginRegionData.Store region = store();
        final PluginRegionData<List<Integer>> outer = new PluginRegionData<>((tick, world) -> region.get(inner), inner.getCallback());
        assertSame(region.get(inner), region.get(outer));
        final PluginRegionData<List<Integer>> empty = new PluginRegionData<>((tick, world) -> null, inner.getCallback());
        assertThrows(NullPointerException.class, () -> region.get(empty));
    }

    @Test
    void 外掛停用時只清掉它自己的() {
        final IRegionizedCallback<Object> callback = new IRegionizedCallback<>() {
            @Override
            public void merge(final Object from, final Object into, final long fromTickOffset) {
                throw new AssertionError("外掛已經停用");
            }

            @Override
            public void split(final Object from, final int shift, final Long2ReferenceOpenHashMap<Object> regions, final ReferenceOpenHashSet<Object> all) {
                throw new AssertionError("外掛已經停用");
            }
        };
        final PluginRegionData<Object> first = new PluginRegionData<>((region, world) -> new Object(), callback, "甲");
        final PluginRegionData<Object> second = new PluginRegionData<>((region, world) -> new Object(), callback, "乙");
        final PluginRegionData<Object> unknown = new PluginRegionData<>((region, world) -> new Object(), callback, null);
        final PluginRegionData.Store store = store();
        final Object old = store.get(first);
        final Object kept = store.get(second);
        final Object own = store.get(unknown);
        store.forget("甲");
        assertSame(kept, store.get(second));
        assertSame(own, store.get(unknown));
        assertNotSame(old, store.get(first), "再次啟用時重新建立");
        store.forget("甲");
        store.forget("乙");
        assertFalse(store.isEmpty());
    }
}
