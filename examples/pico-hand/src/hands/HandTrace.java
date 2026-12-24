package hands;

import java.io.IOException;
import java.io.Writer;

/**
 * Bounded diagnostic buffer for one hand, one test phase and one tracking epoch.
 * No pose, room, device ID or wall clock. No file access or formatting in callbacks.
 * Supply timestamps from a single monotonic clock in nanoseconds.
 */
public final class HandTrace {
    /** Adjacent delivered positions only. No coordinates or velocity in the trace. */
    public enum Comparison { UNKNOWN, CHANGED, SAME }

    private static final String[] NAMES = {"sample", "frame", "press", "release", "cancel"};
    private final long start;
    private final long[] time, seq, processed, display;
    private final PalmPresentation.Mode[] modes;
    private final byte[] type, flags, comparisons;
    private boolean extended, hasFrames, withPath;
    private final float[] step;
    private int count;
    private boolean full, stopped;

    public HandTrace(long startNs, int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("Empty trace");
        start = startNs;
        time = new long[capacity];
        seq = new long[capacity];
        processed = new long[capacity];
        display = new long[capacity];
        modes = new PalmPresentation.Mode[capacity];
        type = new byte[capacity];
        flags = new byte[capacity];
        comparisons = new byte[capacity];
        step = new float[capacity];
    }

    private void record(int kind, long now, long id, int bits, float distance, int comparison) {
        record(kind, now, id, bits, distance, comparison, null);
    }

    private synchronized void record(int kind, long now, long id, int bits, float distance,
                                     int comparison, PalmPresentation palm) {
        if (stopped) return;
        if (count == time.length) {
            full = true;
            return;
        }
        if (kind == 1) {
            if (hasFrames && withPath != (palm != null))
                throw new IllegalArgumentException("Use one frame format per capture");
            hasFrames = true;
            withPath = palm != null;
            if (withPath) {
                processed[count] = palm.processedSeq();
                display[count] = palm.displaySeq();
                modes[count] = palm.displayMode();
            }
        }
        time[count] = now - start;
        seq[count] = id;
        type[count] = (byte)kind;
        flags[count] = (byte)bits;
        step[count] = distance;
        if (comparison >= 0) {
            extended = true;
            comparisons[count] = (byte)comparison;
        }
        count++;
    }

    /** Include missing-hand deliveries. Use a new local id per delivery, not per poll. */
    public void sample(long now, long id, boolean rootOk, boolean tipsOk, boolean pinchReady) {
        record(0, now, id, fields(rootOk, tipsOk, pinchReady), 0, -1);
    }

    private static int fields(boolean rootOk, boolean tipsOk, boolean pinchReady) {
        return (rootOk ? 1 : 0) | (tipsOk ? 2 : 0) | (pinchReady ? 4 : 0);
    }

    /** Optional three-point repeat probe. Unknown covers first and unusable pairs. */
    public void sample(long now, long id, boolean rootOk, boolean tipsOk, boolean pinchReady,
                       Comparison palm, Comparison indexTip, Comparison middleTip) {
        int packed = palm.ordinal() | (indexTip.ordinal() << 2) | (middleTip.ordinal() << 4);
        record(0, now, id, fields(rootOk, tipsOk, pinchReady), 0, packed);
    }

    /**
     * Every application frame including skipped skin writes. Use -1 for no input,
     * NaN for an unmeasured step. Step is the magnitude of consecutive visible
     * palm displacements in the same space, not a world coordinate.
     */
    public void frame(long now, long usedId, boolean wrote, boolean visible, float stepMm) {
        record(1, now, usedId, (wrote ? 1 : 0) | (visible ? 2 : 0), stepMm, -1);
    }

    /**
     * Call on the scene thread after render and the host's attempt to write.
     * The source of the display target is separate from write success and visibility.
     * Use the same overload throughout a capture.
     */
    public void frame(long now, PalmPresentation palm, boolean wrote, boolean visible, float stepMm) {
        record(1, now, palm.acceptedSeq(), (wrote ? 1 : 0) | (visible ? 2 : 0), stepMm, -1, palm);
    }

    public void edge(long now, long id, PinchGate.Edge edge) {
        if (edge != PinchGate.Edge.NONE) {
            int kind = edge == PinchGate.Edge.PRESS ? 2 : edge == PinchGate.Edge.RELEASE ? 3 : 4;
            record(kind, now, id, 0, 0, -1);
        }
    }

    /** Call off the hot path. False means the capture overflowed; do not analyze. */
    public synchronized boolean finish() {
        stopped = true;
        return !full;
    }

    /** Caller owns the writer. Freeze first, then export outside the scene thread. */
    public void writeCsv(Writer out) throws IOException {
        synchronized (this) {
            if (!stopped || full) throw new IllegalStateException("Trace not finished or truncated");
        }
        out.write("time_ns,event,seq,root_ok,tips_ok,ready,wrote,visible,step_mm");
        if (extended) out.write(",palm_same,index_same,middle_same");
        if (withPath) out.write(",processed_seq,display_seq,display_mode");
        out.write("\n");
        for (int i = 0; i < count; ++i) {
            int f = flags[i];
            out.write(time[i] + "," + NAMES[type[i]] + "," + seq[i] + ",");
            if (type[i] == 0) {
                out.write((f & 1) + "," + ((f >> 1) & 1) + "," + ((f >> 2) & 1) + ",,,");
            } else if (type[i] == 1) {
                out.write(",,," + (f & 1) + "," + ((f >> 1) & 1) + ",");
                if (!Float.isNaN(step[i])) out.write(Float.toString(step[i]));
            } else {
                out.write(",,,,,");
            }
            if (extended) {
                for (int shift = 0; shift <= 4; shift += 2) {
                    int value = (comparisons[i] >> shift) & 3;
                    out.write(",");
                    if (value != 0) out.write(value == Comparison.SAME.ordinal() ? "1" : "0");
                }
            }
            if (withPath) {
                if (type[i] == 1) out.write("," + processed[i] + "," + display[i] + "," + modes[i].name());
                else out.write(",,,");
            }
            out.write("\n");
        }
    }
}
