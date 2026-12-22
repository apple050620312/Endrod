package fake;

public class FakeThread extends Thread {
    public FakeThread(final Runnable run) {
        super(run);
    }
}
