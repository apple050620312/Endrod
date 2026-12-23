package lightcone.audit;

/** 一條執行緒的一段工作，例如一個區域的一次 tick。結束後不再使用，所以用物件本身當編號。 */
final class Stamp {

    final ThreadState state;
    volatile boolean active = true;

    Stamp(final ThreadState state) {
        this.state = state;
    }
}
