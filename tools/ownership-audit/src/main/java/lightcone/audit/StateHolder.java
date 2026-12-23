package lightcone.audit;

/** 載入時加到伺服器的執行緒類別上，省下 {@link ThreadLocal} 的查詢。 */
public interface StateHolder {

    Object audit$state();

    void audit$state(Object state);
}
