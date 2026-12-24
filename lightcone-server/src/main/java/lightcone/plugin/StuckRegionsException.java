package lightcone.plugin;

/** 需要停住所有區域才能做的事，因為有區域一直不停而放棄。還沒動到任何狀態。 */
public final class StuckRegionsException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    StuckRegionsException(final String message) {
        super(message);
    }
}
