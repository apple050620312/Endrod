package lightcone.handoff;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RayWalkTest {

    private static List<Long> expected(final Vec3 from, final Vec3 to) {
        final List<Long> chunks = new ArrayList<>();
        BlockGetter.traverseBlocks(from, to, null, (context, pos) -> {
            final long chunk = ChunkPos.pack(pos.getX() >> 4, pos.getZ() >> 4);
            if (chunks.isEmpty() || chunks.getLast() != chunk) {
                chunks.add(chunk);
            }
            return null;
        }, context -> null);
        return chunks;
    }

    private static void check(final Vec3 from, final Vec3 to) {
        final List<Long> chunks = new ArrayList<>();
        RayWalk walk = new RayWalk(from, to);
        double last = 0.0;
        while (!walk.finished()) {
            chunks.add(ChunkPos.pack(walk.chunkX(), walk.chunkZ()));
            walk = walk.copy(); // 換執行緒接著走時只靠這些狀態
            walk.skipChunk();
            final double progress = from.distanceTo(walk.position());
            assertTrue(progress >= last - 1.0E-6, () -> from + " → " + to);
            last = progress;
        }
        assertEquals(expected(from, to), chunks, () -> from + " → " + to);
        assertEquals(to, walk.position());
    }

    @Test
    void visitsTheSameChunksAsTheVanillaTraversal() {
        final Random random = new Random(20261222L);
        for (int i = 0; i < 20_000; ++i) {
            final Vec3 from = new Vec3(random.nextDouble(-500, 500), random.nextDouble(-60, 300), random.nextDouble(-500, 500));
            final double length = Math.pow(10.0, random.nextDouble(-1, 3));
            check(from, from.add(random.nextDouble(-1, 1) * length, random.nextDouble(-1, 1) * length, random.nextDouble(-1, 1) * length));
        }
    }

    @Test
    void followsSingleAxes() {
        for (final double length : new double[]{0.5, 16.0, 100.0, 1000.0, -16.0, -1000.0}) {
            check(new Vec3(8.5, 100.0, -7.5), new Vec3(8.5 + length, 100.0, -7.5));
            check(new Vec3(8.5, 100.0, -7.5), new Vec3(8.5, 100.0, -7.5 + length));
            check(new Vec3(8.5, 100.0, -7.5), new Vec3(8.5, 100.0 + length, -7.5));
        }
    }

    @Test
    void doesNothingWithoutMovement() {
        final Vec3 at = new Vec3(1.0, 2.0, 3.0);
        assertTrue(new RayWalk(at, at).finished());
    }
}
