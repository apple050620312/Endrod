package lightcone.plugin;

/** 外掛要存取的區域正停在做到一半的操作，而且無法先讓對方做完；放行會弄壞世界狀態。 */
public final class CrossRegionConflictException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String plugin;

    CrossRegionConflictException(String plugin, String message) {
        super(message);
        this.plugin = plugin;
    }

    /** 發出這次存取的外掛。 */
    public String plugin() {
        return plugin;
    }
}
