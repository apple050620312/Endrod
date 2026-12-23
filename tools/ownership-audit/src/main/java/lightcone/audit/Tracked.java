package lightcone.audit;

/** 載入時加到被檢查的類別上，讓每個物件自己帶著紀錄。 */
public interface Tracked {

    /** 最後寫入者的工作單位，型別是 {@link Stamp}。 */
    Object audit$stamp();

    void audit$stamp(Object stamp);

    /** 從屬物件指向擁有它的物件，例如背包指向玩家；本身就是主體時為 {@code null}。 */
    Object audit$parent();

    void audit$parent(Object parent);
}
