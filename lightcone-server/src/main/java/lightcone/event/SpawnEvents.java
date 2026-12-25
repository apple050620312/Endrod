package lightcone.event;

import com.destroystokyo.paper.event.entity.PreCreatureSpawnEvent;

/**
 * 生怪前的事件。沒有外掛監聽時不建立事件，結果和觸發後沒有人取消相同。
 *
 * <p>{@code PreSpawnerSpawnEvent} 與 {@code PhantomPreSpawnEvent} 沒有自己的處理函式清單，和 {@code PreCreatureSpawnEvent} 共用，所以只看這一份。
 */
public final class SpawnEvents {

    private SpawnEvents() {}

    /** 有外掛監聽生怪前的事件。每次生怪嘗試都會呼叫，只讀處理函式清單的長度。 */
    public static boolean preCreatureHeard() {
        return PreCreatureSpawnEvent.getHandlerList().getRegisteredListeners().length != 0;
    }
}
