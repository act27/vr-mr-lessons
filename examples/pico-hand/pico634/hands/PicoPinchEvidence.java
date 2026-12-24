package hands;

import com.pico.spatial.tracking.hand.HandJoint.Index;

/**
 * Optional, conservative evidence for a thumb-index pinch. Measured on the
 * current packet only. Distances are normalized by a previously calibrated
 * hand width, not by a moving or partially occluded measurement.
 */
public final class PicoPinchEvidence {
    public enum Mode { SYSTEM, GEOMETRY, REQUIRE_BOTH }
    public enum State {
        UNKNOWN(Float.NaN), OPEN(0), BETWEEN(.5f), CLOSED(1);
        public final float value;
        State(float value) { this.value = value; }
    }

    private final double width, thumb, index, tolerance, near, far, low, high;

    /** Segment lengths from distal joint to tip; tolerance is fractional. */
    public PicoPinchEvidence(double widthM, double thumbM, double indexM, double tolerance,
                             double closeRatio, double openRatio, double low, double high) {
        if (!(widthM > 0 && thumbM > 0 && indexM > 0 && tolerance > 0 && tolerance < 1
                && closeRatio >= 0 && closeRatio < openRatio && low >= 0 && low < high
                && high <= 1 && Double.isFinite(widthM + thumbM + indexM + openRatio))) {
            throw new IllegalArgumentException("Check calibration and thresholds");
        }
        this.width = widthM;
        this.thumb = thumbM;
        this.index = indexM;
        this.tolerance = tolerance;
        this.near = closeRatio;
        this.far = openRatio;
        this.low = low;
        this.high = high;
    }

    private static double distance(float[] a, Index first, Index second) {
        int i = PicoHandInput.offset(first), j = PicoHandInput.offset(second);
        double dx = a[i] - a[j], dy = a[i+1] - a[j+1], dz = a[i+2] - a[j+2];
        return Math.sqrt(dx*dx + dy*dy + dz*dz);
    }

    private boolean plausible(double length, double calibrated) {
        return Math.abs(length / calibrated - 1) <= tolerance;
    }

    private State geometry(HandInbox.Packet p) {
        if (!p.tipsOk || !plausible(distance(p.stage, Index.THUMB_DISTAL, Index.THUMB_TIP), thumb)
                || !plausible(distance(p.stage, Index.INDEX_DISTAL, Index.INDEX_TIP), index)) {
            return State.UNKNOWN;
        }
        double ratio = distance(p.stage, Index.THUMB_TIP, Index.INDEX_TIP) / width;
        if (!Double.isFinite(ratio)) return State.UNKNOWN;
        return ratio <= near ? State.CLOSED : ratio >= far ? State.OPEN : State.BETWEEN;
    }

    private State signal(HandInbox.Packet p) {
        if (!p.pinchReady || !(p.pinch >= 0 && p.pinch <= 1)) return State.UNKNOWN;
        return p.pinch >= high ? State.CLOSED : p.pinch <= low ? State.OPEN : State.BETWEEN;
    }

    /** This example requires a palm for close manipulation in all modes. */
    public State read(HandInbox.Packet p, Mode mode) {
        if (!p.rootOk) return State.UNKNOWN;
        if (mode == Mode.SYSTEM) return signal(p);
        if (mode == Mode.GEOMETRY) return geometry(p);
        State a = signal(p), b = geometry(p);
        if (a == State.UNKNOWN || b == State.UNKNOWN) return State.UNKNOWN;
        if (a == b) return a;
        if (a == State.BETWEEN || b == State.BETWEEN) return State.BETWEEN;
        return State.UNKNOWN; // Strong disagreement, never manufacture a release.
    }
}
