package lightcone.command;

import lightcone.plugin.ExclusiveCommands;
import lightcone.plugin.PluginCalls;
import lightcone.plugin.PluginContext;

/**
 * 一次最外層的指令執行。途中觸發的函式與巢狀的指令只排進它的佇列，輪到時才執行；那時觸發它們的程式碼早就返回，
 * 所以獨占要由最外層保留到佇列做完，順序才會和單一主執行緒的伺服器相同。
 */
public final class CommandChain {

    /** 整個佇列都在外掛或獨占的範圍內執行，不需要自己保留。 */
    private final boolean owned = PluginContext.inPluginCode();
    private boolean wanted;
    private PluginCalls.Scope scope;

    /** 已經取得獨占的函式或指令排進佇列時呼叫。這時可能在外掛的範圍內，範圍要依相反順序結束，所以不能現在就保留。 */
    public void hold() {
        this.wanted = !this.owned;
    }

    /** 執行佇列的下一項之前呼叫。 */
    public void beforeNext() {
        if (this.wanted && this.scope == null) {
            this.scope = ExclusiveCommands.enterHeld(); // 獨占保留到工作單位結束，不會等待，也不會衝突
        }
    }

    /** 佇列做完之後呼叫。 */
    public void close() {
        PluginCalls.exit(this.scope);
        this.scope = null;
    }
}
