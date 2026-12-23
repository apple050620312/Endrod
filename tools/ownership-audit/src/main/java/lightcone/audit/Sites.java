package lightcone.audit;

import java.util.ArrayList;
import java.util.List;

/** 插入檢查的位置。呼叫時只傳編號，需要時才查名稱。 */
final class Sites {

    /**
     * @param target 被寫入的類別與欄位，例如 {@code a.b.C#field}
     * @param method 寫入的類別與方法，例如 {@code a.b.C.method}
     */
    record Site(String target, String method, int line) {}

    private static final List<Site> SITES = new ArrayList<>();

    private Sites() {}

    static synchronized int register(final String target, final String method, final int line) {
        SITES.add(new Site(target, method, line));
        return SITES.size() - 1;
    }

    static synchronized Site get(final int id) {
        return SITES.get(id);
    }

    static synchronized int count() {
        return SITES.size();
    }
}
