package lightcone.compat;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 所有情境的清單。代號一旦有了標準答案就不要改名。 */
final class Catalog {
    private static final long NORMAL_MS = 30_000;
    private static final long LONG_MS = 90_000;

    /** 不是由執行迴圈觸發，而是在伺服器結束時才寫出的情境。 */
    static final Map<String, String> PASSIVE = new LinkedHashMap<>();

    static {
        PASSIVE.put("life.quit-event", "每位玩家離線都觸發一次 PlayerQuitEvent，記下當時的執行緒、查詢結果與物品欄大小");
        PASSIVE.put("life.disable", "伺服器關閉時的 onDisable：執行緒、isEnabled、不能再排工作、仍讀得到世界");
        PASSIVE.put("cmd.console-stdin", "從主控台標準輸入打進來的外掛指令");
    }

    private final List<Scenario> list = new ArrayList<>();
    private final Set<String> seen = new HashSet<>();

    static List<Scenario> all() {
        Catalog c = new Catalog();
        SchedulerCases.add(c);
        EventCases.add(c);
        SharedCases.add(c);
        CrossCases.add(c);
        TeleportCases.add(c);
        CommandCases.add(c);
        ApiCases.add(c);
        LockCases.add(c);
        return c.list;
    }

    void add(String id, String about, Scenario.Body body) {
        add(id, about, NORMAL_MS, body);
    }

    /** 需要大量重複的情境。 */
    void heavy(String id, String about, Scenario.Body body) {
        add(id, about, LONG_MS, body);
    }

    private void add(String id, String about, long limit, Scenario.Body body) {
        if (!seen.add(id) || PASSIVE.containsKey(id)) {
            throw new IllegalStateException("重複的情境 " + id);
        }
        list.add(new Scenario(id, about, limit, body));
    }

    /** 列出代號與說明，供產生文件使用。 */
    public static void main(String[] args) {
        var out = new java.io.PrintStream(System.out, true, java.nio.charset.StandardCharsets.UTF_8);
        all().forEach(s -> out.println(s.id() + "\t" + s.about()));
        PASSIVE.forEach((id, about) -> out.println(id + "\t" + about));
    }
}
