package fake;

import fakeapi.Item;
import java.util.ArrayList;
import java.util.List;

public class Thing implements Item {
    public String region;
    public boolean live = true;
    public int number;
    public long wide;
    public double real;
    public final List<String> list = new ArrayList<>();
    public final int[] array = new int[4];
    public final long[] longs = new long[4];
    public Part part;
    /** 暫時指向別人的從屬物件。 */
    public Part borrowed;

    public Thing(final String region) {
        this.region = region;
        this.number = 1;
        this.part = new Part();
        this.list.add("建構中");
    }

    @Override
    public boolean live() {
        return this.live;
    }

    @Override
    public String region() {
        return this.region;
    }

    @Override
    public boolean loose() {
        return false;
    }

    public void setNumber(final int number) {
        this.number = number;
    }
}
