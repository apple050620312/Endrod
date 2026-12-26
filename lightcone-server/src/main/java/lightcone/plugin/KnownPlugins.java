package lightcone.plugin;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 標示支援區域執行緒、實際上會少做事或出錯的外掛。名單上的外掛預設排隊執行，它看不出這裡是多區域的伺服器，結果和 Paper 相同。
 *
 * <p>每一項都要先實測：照標示直接執行時確實少做事或出錯，排隊之後和 Paper 相同。新增時寫外掛在 plugin.yml 裡的名稱（小寫），
 * 以及直接執行時會怎樣；後者會接在「但直接執行時」後面顯示在主控台。
 */
public final class KnownPlugins {

    private static final Map<String, String> MISSING = Map.ofEntries(
        Map.entry("armorstandeditor", "鎖定的盔甲座不會用發光顏色標示"),
        Map.entry("clearlag", "不能用指令卸載區塊，也不能自動卸載"),
        Map.entry("deluxehub", "隱身與隱藏玩家對其他區域的玩家無效"),
        Map.entry("gsit", "好幾個區域的玩家同時換姿勢會出錯，之後不能重新載入或停用"),
        Map.entry("mythicmobs", "對全世界玩家施放的部分技能只對同一個區域的玩家有效"),
        Map.entry("sellgui", "不能用指令重新載入設定"),
        Map.entry("towny", "權限選單不能新增玩家"),
        Map.entry("worldedit", "修改其他區域的方塊沒有作用，也不能重生地形或移除實體")
    );

    /** 用途是讓其他外掛能在 Folia 執行，這裡已經內建。它們會換掉伺服器的零件或改寫別的外掛，留著只會少掉內建的保護。 */
    private static final Set<String> BUILT_IN = Set.of("foliaforall", "foliabridge", "universalfolia");

    private KnownPlugins() {}

    /** @return 是不是只為了讓別的外掛能在 Folia 執行 */
    public static boolean isBuiltIn(final String plugin) {
        return BUILT_IN.contains(plugin.toLowerCase(Locale.ROOT));
    }

    /** @return 直接執行時會怎樣；不在名單上時是 null */
    static String missing(final String plugin) {
        return MISSING.get(plugin.toLowerCase(Locale.ROOT));
    }
}
