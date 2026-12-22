package fakeapi;

/** 測試用的物件。由測試的類別載入器以外的地方共用，所以是介面。 */
public interface Item {
    boolean live();

    String region();

    boolean loose();
}
