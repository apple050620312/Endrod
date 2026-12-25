package lightcone.network;

import io.papermc.paper.util.KeepAlive;

/** 寬鬆的連線確認：回應的順序不對、重複或晚到時不斷線，連續 30 秒完全沒有有效的回應才算逾時。 */
public final class LenientKeepAlive {

    private LenientKeepAlive() {}

    /**
     * 收到還在等的任何一個編號，就把等待中的全部清掉。逾時只看等最久的那一個，清掉之後會從下一次送出重新計時。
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
