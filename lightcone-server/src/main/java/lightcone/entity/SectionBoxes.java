package lightcone.entity;

import java.util.Arrays;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;

/**
 * 一個 16×16×16 分段內，每個實體的水平碰撞範圍，順序和分段的實體清單相同。
 *
 * <p>範圍查詢原本要逐一讀取實體與它的碰撞箱，兩者都散落在記憶體各處；這裡放在連續的陣列，先排除碰不到的實體。
 * {@link #mayIntersect} 只用來排除，成立時仍要用實體目前的碰撞箱確認。
 *
 * <p>只由擁有這個分段的執行緒修改。實體的 {@code setBoundingBox} 是唯一會改變碰撞箱的地方，由它通知更新。
 */
public final class SectionBoxes {

    private static final int STRIDE = 4;

    private double[] bounds = new double[STRIDE * 4];

    /** 分段的實體清單，和 {@link #bounds} 的順序相同。 */
    private Entity[] entities;

    /**
     * 實體加入清單最後面的第 {@code index} 個位置之後呼叫。
     *
     * @param entities 分段的實體清單；容量不足時會換成新的陣列，所以每次都要傳入
     */
    public void add(final int index, final Entity entity, final Entity[] entities) {
        if ((index + 1) * STRIDE > this.bounds.length) {
            this.bounds = Arrays.copyOf(this.bounds, this.bounds.length * 2);
        }
        this.entities = entities;
        entity.lightcone$boxes = this;
        entity.lightcone$boxIndex = index;
        this.set(index, entity.getBoundingBox());
    }

    /**
     * 清單移除第 {@code index} 個實體並往前補齊之後呼叫。後面的實體不逐一更新位置，等它們移動時再找。
     *
     * @param size 補齊後的數量
     */
    public void remove(final int index, final Entity removed, final int size) {
        // 分段合併時，實體會先加入新的清單，舊的清單不可以清掉它的登記。
        if (removed.lightcone$boxes == this) {
            removed.lightcone$boxes = null;
        }
        System.arraycopy(this.bounds, (index + 1) * STRIDE, this.bounds, index * STRIDE, (size - index) * STRIDE);
    }

    /** 已登記的實體改變碰撞箱之後呼叫。 */
    public void update(final Entity entity) {
        final Entity[] entities = this.entities;
        int index = entity.lightcone$boxIndex;
        if (entities[index] != entity) {
            // 移除只會讓後面的實體往前，所以目前的位置一定在記錄的位置之前。
            do {
                --index;
            } while (entities[index] != entity);
            entity.lightcone$boxIndex = index;
        }
        this.set(index, entity.getBoundingBox());
    }

    void set(final int index, final AABB box) {
        final double[] bounds = this.bounds;
        final int at = index * STRIDE;
        bounds[at] = box.minX;
        bounds[at + 1] = box.maxX;
        bounds[at + 2] = box.minZ;
        bounds[at + 3] = box.maxZ;
    }

    /** 回傳 {@code false} 代表一定不相交。 */
    public boolean mayIntersect(final int index, final AABB box) {
        final double[] bounds = this.bounds;
        final int at = index * STRIDE;
        // 四個差都是負數才可能相交。合併符號位元後只判斷一次：各自判斷時結果難以預測，分支預測失敗比計算本身更慢。
        return (Double.doubleToRawLongBits(bounds[at] - box.maxX)
            & Double.doubleToRawLongBits(box.minX - bounds[at + 1])
            & Double.doubleToRawLongBits(bounds[at + 2] - box.maxZ)
            & Double.doubleToRawLongBits(box.minZ - bounds[at + 3])) < 0L;
    }
}
