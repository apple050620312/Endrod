package fake;

public class SubThing extends Thing {
    public String extra;

    public SubThing(final String region) {
        super(region == null ? new String("a") : region);
        this.extra = "x";
        this.number = 5;
    }
}
