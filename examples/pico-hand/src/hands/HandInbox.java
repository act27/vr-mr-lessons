package hands;

import java.util.Arrays;

/**
 * One inbox per hand and session. The producer fills its own packet and offers
 * a copy. The consumer drains once per visual frame into a private array.
 * No SDK objects cross threads. Only array copies happen inside the lock.
 */
public final class HandInbox {
    public static final int LOST = -1;
    public static final class Packet {
        public long seq, arrivalNs;
        public boolean rootOk, tipsOk, pinchReady;
        public float pinch;
        // Application-defined slot order. Each joint is xyz in meters then xyzw.
        public final float[] stage = new float[26 * 7];

        public Packet() { begin(-1, 0); }

        public void begin(long id, long timeNs) {
            seq = id;
            arrivalNs = timeNs;
            rootOk = tipsOk = pinchReady = false;
            pinch = Float.NaN;
            Arrays.fill(stage, Float.NaN);
        }

        private void copy(Packet src) {
            seq = src.seq;
            arrivalNs = src.arrivalNs;
            rootOk = src.rootOk;
            tipsOk = src.tipsOk;
            pinchReady = src.pinchReady;
            pinch = src.pinch;
            System.arraycopy(src.stage, 0, stage, 0, stage.length);
        }
    }

    private final Packet[] pending;
    private int count;
    private long highest = -1, latestTime = Long.MIN_VALUE;
    private boolean lost;

    public HandInbox(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("Empty inbox");
        pending = newBatch(capacity);
    }

    private static Packet[] newBatch(int capacity) {
        Packet[] batch = new Packet[capacity];
        for (int i = 0; i < capacity; i++) batch[i] = new Packet();
        return batch;
    }

    /** Allocate once, never reuse another consumer's buffer. */
    public Packet[] newBatch() { return newBatch(pending.length); }

    public synchronized boolean offer(Packet packet) {
        if (packet.seq <= highest || packet.arrivalNs < latestTime) return false;
        highest = packet.seq;
        latestTime = packet.arrivalNs;
        if (lost || count == pending.length) {
            lost = true;
            return false;
        }
        pending[count++].copy(packet);
        return true;
    }

    /**
     * LOST means discard the entire ambiguous batch, cancel ownership and
     * rearm from a future open hand. Also check age after draining. The
     * caller must not process outputs beyond the returned count.
     */
    public synchronized int drain(Packet[] output) {
        if (output.length < pending.length) throw new IllegalArgumentException("Short batch");
        int n = lost ? LOST : count;
        for (int i = 0; i < n; i++) output[i].copy(pending[i]);
        count = 0;
        lost = false;
        return n;
    }
}
