package lightcone.plugin;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.regex.Pattern;
import org.slf4j.Logger;

/**
 * 由另一條執行緒輸出診斷。外掛可以攔截記錄檔，等待權杖的執行緒若自己輸出，會在沒有權杖時執行到外掛程式碼。
 */
final class DiagnosticLog {

    /** 區域的文字描述會列出每個 section，一個區域就可能有好幾萬字。 */
    private static final Pattern SECTION = Pattern.compile("RegionSection\\{[^}]*},?");

    private final BlockingQueue<String> queue = new ArrayBlockingQueue<>(64);

    DiagnosticLog(final Logger logger) {
        final Thread thread = new Thread(() -> {
            while (true) {
                try {
                    logger.warn(SECTION.matcher(this.queue.take()).replaceAll(""));
                } catch (final InterruptedException ex) {
                    return;
                } catch (final Throwable ignored) {
                    // 輸出失敗時丟掉這一筆，後面的診斷仍要能輸出
                }
            }
        }, "LightCone plugin diagnostics");
        thread.setDaemon(true);
        thread.start();
    }

    /** 不會等待；佇列滿了就丟掉。 */
    void add(final String text) {
        this.queue.offer(text);
    }
}
