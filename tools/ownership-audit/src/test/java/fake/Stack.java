package fake;

import fakeapi.Item;

public class Stack implements Item {
    public int count;

    @Override
    public boolean live() {
        return true;
    }

    @Override
    public String region() {
        return null;
    }

    @Override
    public boolean loose() {
        return true;
    }
}
