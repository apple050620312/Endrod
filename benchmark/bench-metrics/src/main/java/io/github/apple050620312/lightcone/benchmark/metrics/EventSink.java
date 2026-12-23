package io.github.apple050620312.lightcone.benchmark.metrics;

/** 伺服器 log 的兩種輸出。 */
public interface EventSink {

    /** 送給 runner 的事件，內容是只含 ASCII 的單行 JSON。 */
    void event(String json);

    /** 給人看的說明，不屬於協定。 */
    void warn(String message);
}
