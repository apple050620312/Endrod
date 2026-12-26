package lightcone.network;

import io.papermc.paper.util.KeepAlive;
import java.util.concurrent.TimeUnit;

/**
 * 寬鬆的連線確認：回應的順序不對、重複或晚到時不斷線，連續送出 30 次都沒有有效的回應才算逾時。
 *
 * <p>算次數而不是算時間：玩家所在的區域變慢時，送出的次數也跟著變少，伺服器自己落後的時間不會算在玩家頭上。
 */
public final class LenientKeepAlive {

    private LenientKeepAlive() {}

    /**
     * 距離上一次確認是否已經滿一秒。是的話從現在重新計算。
     *
     * @param now 和 {@link System#nanoTime()} 相同
     */
    public static boolean isDue(final KeepAlive keepAlive, final long now) {
        if (now - keepAlive.lastKeepAliveTx < TimeUnit.SECONDS.toNanos(1L)) {
            return false;
        }
        keepAlive.lastKeepAliveTx = now;
        return true;
    }

    /** 每個還沒有回應的編號算一秒。 */
    public static boolean isTimedOut(final KeepAlive keepAlive, final long limitMillis) {
        return keepAlive.pendingKeepAlives.size() * 1000L >= limitMillis;
    }

    /** {@link #isDue} 之後呼叫，把編號加入等待中的名單，回傳要送出的編號。 */
    public static long next(final KeepAlive keepAlive, final long id) {
        keepAlive.pendingKeepAlives.add(new KeepAlive.PendingKeepAlive(keepAlive.lastKeepAliveTx, id));
        return id;
    }

    /**
     * 收到還在等的任何一個編號，就把等待中的全部清掉，重新計算次數。
     *
     * <p>在網路執行緒呼叫，同時區域執行緒可能正在加入新的編號。剛加入的那一個也被清掉時，它的回應會被忽略，由下一秒的補上。
     *
     * @param now 收到的時間，和 {@link System#nanoTime()} 相同
     * @return 是否更新了延遲
     */
    public static boolean receive(final KeepAlive keepAlive, final long id, final long now) {
        for (final KeepAlive.PendingKeepAlive pending : keepAlive.pendingKeepAlives) {
            if (pending.challengeId() == id) {
                keepAlive.pendingKeepAlives.clear();
                final KeepAlive.KeepAliveResponse response = new KeepAlive.KeepAliveResponse(pending.txTimeNS(), now);
                keepAlive.pingCalculator1m.update(response);
                keepAlive.pingCalculator5s.update(response);
                return true;
            }
        }
        return false;
    }
}
