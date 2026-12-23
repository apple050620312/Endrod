package lightcone.audit;

import java.util.ArrayList;
import java.util.List;

/** 一條執行緒正在做什麼。除了標示 {@code volatile} 的欄位，只由該執行緒自己讀寫。 */
final class ThreadState {

    /** 可以存取的區域，和該區域的資料。 */
    record Access(Object region, Object data) {}

    final Thread thread;
    /** 沒有在工作單位內時為 {@code null}，這時每次寫入都要完整檢查。 */
    Stamp stamp;
    /** 給沒有固定擁有者的物件使用；把工作交給別人時換新，因為那些物件可能一起交出去。 */
    Stamp loose;
    /** 正在執行的區域。平行計算期間伺服器會清掉「目前區域」，這裡仍保留。 */
    Access home;
    /** 持有獨占時取得的其他區域。 */
    final List<Access> granted = new ArrayList<>(2);
    volatile int phase;
    int lockDepth;
    private Stamp outerStamp;
    /** 等待權杖或獨占時的狀態名稱；不是 {@code null} 就代表停住。 */
    volatile String parked;
    /** 正在檢查，避免檢查本身碰到的程式碼又觸發檢查。 */
    boolean checking;

    ThreadState(final Thread thread) {
        this.thread = thread;
    }

    void beginUnit() {
        this.endUnit();
        this.stamp = new Stamp(this);
        this.loose = new Stamp(this);
    }

    void endUnit() {
        if (this.stamp != null) {
            this.stamp.active = false;
            this.stamp = null;
        }
        if (this.loose != null) {
            this.loose.active = false;
            this.loose = null;
        }
        this.granted.clear();
    }

    /** 之前寫過的東西可能已經輪到別人寫。 */
    void renewStamp() {
        if (this.stamp != null) {
            this.stamp.active = false;
            this.stamp = new Stamp(this);
        }
        this.renewLoose();
    }

    void renewLoose() {
        if (this.loose != null) {
            this.loose.active = false;
            this.loose = new Stamp(this);
        }
    }

    void enterLock() {
        if (this.lockDepth++ == 0) {
            this.outerStamp = this.stamp;
            this.stamp = new Stamp(this);
        }
    }

    void exitLock() {
        if (--this.lockDepth == 0) {
            this.stamp.active = false;
            this.stamp = this.outerStamp;
            this.outerStamp = null;
        }
    }

    /** 停在工作單位之間，沒有做到一半的操作。CLAIMING 是工作單位開始之前先等權杖。 */
    boolean isParkedClean() {
        final String parked = this.parked;
        return parked != null && (parked.equals("CLEAN") || parked.equals("RESERVING") || parked.equals("CLAIMING"));
    }
}
