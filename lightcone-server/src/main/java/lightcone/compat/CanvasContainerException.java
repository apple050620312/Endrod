package lightcone.compat;

/** CanvasMC 的木桶或終界箱比較大，直接啟動會掉物品。訊息是給使用者看的完整說明。 */
public final class CanvasContainerException extends IllegalStateException {

    CanvasContainerException(final String message) {
        super(message);
    }
}
