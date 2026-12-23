package lightcone.compat;

/**
 * 一個情境。
 *
 * @param id      穩定的代號，標準答案以它對照
 * @param about   測什麼
 * @param limitMs 整個情境的時間上限
 * @param body    在測試自己的執行緒上執行，要碰伺服器時透過 {@link Ctx} 切到同步工作或事件內
 */
record Scenario(String id, String about, long limitMs, Body body) {
    @FunctionalInterface
    interface Body {
        void run(Ctx t) throws Exception;
    }
}
