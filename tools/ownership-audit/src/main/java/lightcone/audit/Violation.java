package lightcone.audit;

import java.util.ArrayList;
import java.util.List;

/** 違規種類，可以同時成立。 */
final class Violation {

    static final int OWNER = 1;
    static final int REGION_BUSY = 2;
    static final int SIMULTANEOUS = 4;
    static final int PHASE = 8;
    static final int HALFWAY = 16;
    static final int READ = 32;

    private static final String[] NAMES = {"沒有擁有權", "區域正由別的執行緒執行", "同時寫入", "平行階段寫入", "對方停在操作中途", "沒有擁有權的讀取"};

    private Violation() {}

    static List<String> names(final int kinds) {
        final List<String> names = new ArrayList<>();
        for (int i = 0; i < NAMES.length; ++i) {
            if ((kinds & 1 << i) != 0) {
                names.add(NAMES[i]);
            }
        }
        return names;
    }
}
