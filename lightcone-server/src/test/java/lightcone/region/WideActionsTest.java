package lightcone.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.junit.jupiter.api.Test;

/** 動作需要的區塊範圍。 */
class WideActionsTest {

    private static final BlockPos AT = new BlockPos(100, 0, -100);

    @Test
    void actionWithoutAreaOnlyNeedsItsOwnChunk() {
        assertEquals(new WideActions.Span(6, -7, 6, -7), WideActions.Span.of(AT, null));
    }

    @Test
    void areaIncludesTheOriginAndAMargin() {
        final BoundingBox area = new BoundingBox(160, 0, -90, 200, 10, -40);
        assertEquals(new WideActions.Span(5, -8, 13, -2), WideActions.Span.of(AT, area));
    }

    @Test
    void movedAreaIsNoLongerCovered() {
        final WideActions.Span loaded = WideActions.Span.of(AT, new BoundingBox(160, 0, -90, 200, 10, -40));
        assertTrue(loaded.contains(WideActions.Span.of(AT, new BoundingBox(170, 0, -90, 180, 10, -60))));
        assertTrue(loaded.contains(WideActions.Span.of(AT, null)));
        assertFalse(loaded.contains(WideActions.Span.of(AT, new BoundingBox(300, 0, -90, 340, 10, -40))));
    }
}
