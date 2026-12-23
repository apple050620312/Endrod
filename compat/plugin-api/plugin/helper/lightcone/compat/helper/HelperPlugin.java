package lightcone.compat.helper;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 第二個外掛。收到 {@link #work} 後，自己的監聽者也會同時使用同一個服務。 */
public final class HelperPlugin extends JavaPlugin implements Listener {
    /** 不是 null 時，每個紅石事件轉帳一次。 */
    private volatile Bank bank;
    private volatile String[] accounts;
    public final AtomicInteger transfers = new AtomicInteger();

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    public void work(Bank bank, String[] accounts) {
        this.accounts = accounts;
        this.bank = bank;
    }

    @EventHandler
    public void onRedstone(BlockRedstoneEvent event) {
        Bank current = bank;
        if (current == null) {
            return;
        }
        ThreadLocalRandom random = ThreadLocalRandom.current();
        if (current.transfer(accounts[random.nextInt(accounts.length)], accounts[random.nextInt(accounts.length)], random.nextInt(1, 20))) {
            transfers.incrementAndGet();
        }
    }
}
