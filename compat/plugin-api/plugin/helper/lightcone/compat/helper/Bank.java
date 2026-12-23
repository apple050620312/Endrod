package lightcone.compat.helper;

import java.util.HashMap;
import java.util.Map;

/** 刻意使用一般 HashMap、沒有任何同步的經濟服務，和多數外掛的寫法相同。 */
public class Bank {
    private final Map<String, Long> balances = new HashMap<>();
    /** 兩筆讀寫之間停留的時間，拉長交錯的機會。 */
    private final long pauseNanos;

    public Bank(long pauseNanos) {
        this.pauseNanos = pauseNanos;
    }

    public void open(String name, long amount) {
        balances.put(name, amount);
    }

    public long balance(String name) {
        return balances.getOrDefault(name, 0L);
    }

    public boolean transfer(String from, String to, long amount) {
        long source = balance(from);
        if (source < amount || from.equals(to)) {
            return false;
        }
        pause();
        balances.put(from, source - amount);
        long target = balance(to);
        pause();
        balances.put(to, target + amount);
        return true;
    }

    public long total() {
        long sum = 0;
        for (long value : balances.values()) {
            sum += value;
        }
        return sum;
    }

    public long lowest() {
        long min = Long.MAX_VALUE;
        for (long value : balances.values()) {
            min = Math.min(min, value);
        }
        return min;
    }

    private void pause() {
        long end = System.nanoTime() + pauseNanos;
        while (System.nanoTime() < end) {
            Thread.onSpinWait();
        }
    }
}
