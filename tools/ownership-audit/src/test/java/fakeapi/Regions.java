package fakeapi;

/** 代表伺服器自己認定的「目前區域」。測試可以故意設錯。 */
public final class Regions {
    public static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private Regions() {}
}
