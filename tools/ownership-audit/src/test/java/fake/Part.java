package fake;

import java.util.HashMap;
import java.util.Map;

/** 從屬物件，不知道自己屬於誰。 */
public class Part {
    public int value;
    private final Map<String, Integer> map = new HashMap<>();

    public void put(final String key) {
        this.map.put(key, 1);
    }

    /** 內容改變卻沒有寫入自己的欄位。 */
    public void hidden() {
    }
}
