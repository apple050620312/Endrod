package lightcone.audit;

/** 檢查需要的世界知識。和檢查邏輯分開，測試才不需要啟動伺服器。 */
interface WorldModel {

    /** 沒有固定擁有者，只檢查是否同時寫入。 */
    boolean isLoose(Object target);

    /** 已經在世界裡；建構中、還沒加入與已移除的物件不檢查。 */
    boolean isLive(Object root);

    /** {@code root} 是否屬於這個區域。 */
    boolean belongsTo(Object root, ThreadState.Access access);

    /** {@code root} 所在位置的區域；查不到時為 {@code null}。 */
    Object regionOf(Object root);

    /** 目前執行緒的「目前區域」。 */
    ThreadState.Access currentRegion();

    /** 關閉伺服器的執行緒在所有區域停止後接手，可以寫入任何資料。 */
    boolean ownsEverything(Thread thread);

    String describe(Object root);
}
