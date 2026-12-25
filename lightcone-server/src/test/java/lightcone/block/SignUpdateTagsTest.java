package lightcone.block;

import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;

/** 告示牌的更新資料在內容沒變時可以重用，交出的複本仍和重新存檔相同。 */
class SignUpdateTagsTest {

    @Test
    void reusesTheSavedTagAndReturnsACopy() {
        final SignUpdateTags tags = new SignUpdateTags();
        final AtomicInteger builds = new AtomicInteger();
        final CompoundTag first = tags.get(null, false, true, () -> tag(builds, "front", "你好"));
        first.putString("front", "改過");
        final CompoundTag second = tags.get(null, false, true, () -> tag(builds, "front", "不該用到"));

        assertEquals(1, builds.get());
        assertEquals("你好", second.getString("front").orElseThrow());
        assertNotSame(first, second);
    }

    @Test
    void rebuildsAfterClearAndWhenOperatorFeaturesChange() {
        final SignUpdateTags tags = new SignUpdateTags();
        final AtomicInteger builds = new AtomicInteger();
        tags.get(null, false, true, () -> tag(builds, "front", "一"));
        tags.clear();
        final CompoundTag afterClear = tags.get(null, false, true, () -> tag(builds, "front", "二"));
        final CompoundTag afterFlag = tags.get(null, true, true, () -> tag(builds, "front", "三"));

        assertEquals(3, builds.get());
        assertEquals("二", afterClear.getString("front").orElseThrow());
        assertEquals("三", afterFlag.getString("front").orElseThrow());
    }

    @Test
    void doesNotCacheWhenPluginDataIsPresent() {
        final SignUpdateTags tags = new SignUpdateTags();
        final AtomicInteger builds = new AtomicInteger();
        tags.get(null, false, true, () -> tag(builds, "front", "快取"));
        final CompoundTag live = tags.get(null, false, false, () -> tag(builds, "front", "外掛"));
        final CompoundTag again = tags.get(null, false, false, () -> tag(builds, "front", "又改"));

        assertEquals(3, builds.get());
        assertEquals("外掛", live.getString("front").orElseThrow());
        assertEquals("又改", again.getString("front").orElseThrow());
    }

    private static CompoundTag tag(final AtomicInteger builds, final String key, final String value) {
        builds.incrementAndGet();
        final CompoundTag tag = new CompoundTag();
        tag.putString(key, value);
        return tag;
    }
}
