package lightcone.world;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import java.util.function.Function;

/**
 * 編碼時持有指定物件的鎖，讓其他區域不能在編碼途中修改內容。
 *
 * <p>只適合欄位很少、寫入端也用同一個鎖的資料：持有鎖的時間就是編碼一次的時間。
 */
public record LockedCodec<A>(Codec<A> codec, Function<? super A, ?> lock) implements Codec<A> {

    @Override
    public <T> DataResult<T> encode(final A input, final DynamicOps<T> ops, final T prefix) {
        synchronized (this.lock.apply(input)) {
            return this.codec.encode(input, ops, prefix);
        }
    }

    @Override
    public <T> DataResult<Pair<A, T>> decode(final DynamicOps<T> ops, final T input) {
        return this.codec.decode(ops, input);
    }
}
