package hands;

import com.pico.spatial.tracking.hand.HandJoint.Index;
import static hands.PicoHandInput.offset;

/**
 * Optional per-hand guard against an index finger in front of the middle one.
 * Operates on estimated positions, not camera pixels, identity or confidence.
 * The caller provides one synchronized viewpoint in the SAME Stage space.
 * Single scene-thread owner. One observe per new measurement. No allocations
 * in observe(). Only touches decisions for the middle finger.
 */
public final class PicoMiddleGuard {
    public enum Shape { UNKNOWN, STRAIGHT, BENT }
    public enum Reason { INVALID, OVERLAP, CONFIRMING, TRANSITION, CLEAR }
    private static final int[] FRONT = {
        offset(Index.INDEX_PROXIMAL), offset(Index.INDEX_INTERMEDIATE),
        offset(Index.INDEX_DISTAL), offset(Index.INDEX_TIP)
    };
    private static final int[] BACK = {
        offset(Index.MIDDLE_PROXIMAL), offset(Index.MIDDLE_INTERMEDIATE),
        offset(Index.MIDDLE_DISTAL), offset(Index.MIDDLE_TIP)
    };

    private static final int REQUIRED;
    static {
        int bits = 1 << Index.PALM.ordinal();
        for (int k : FRONT) bits |= 1 << (k/7);
        for (int k : BACK) bits |= 1 << (k/7);
        REQUIRED = bits;
    }

    private final double enterM, exitM, straightDeg, bentDeg, tolerance;
    private final double[] lengths;
    private final long confirmNs, maxGapNs;
    private long seq = -1, lastNs, since, clearSince;
    private boolean risk, candidate, drive, trackingClear;
    private Shape proposed = Shape.UNKNOWN;
    private Reason reason = Reason.INVALID;
    private double bend = Double.NaN;

    /**
     * Reference lengths in meters: index MCP-PIP, PIP-DIP, DIP-tip, then
     * middle in the same order. Calibrate from clear samples of this hand.
     * Thresholds are application choices. Confirm with >=2 clear deliveries.
     */
    public PicoMiddleGuard(double[] lengthsM, double tolerance, double enterM, double exitM,
                           double straightDeg, double bentDeg, long confirmNs, long maxGapNs) {
        if (lengthsM.length != 6 || !(tolerance > 0 && tolerance < 1 &&
                enterM > 0 && exitM > enterM && Double.isFinite(exitM) &&
                straightDeg >= 0 && straightDeg < bentDeg && bentDeg <= 360)
                || confirmNs < 0 || maxGapNs <= 0) {
            throw new IllegalArgumentException("Check calibration and timing");
        }
        lengths = lengthsM.clone();
        for (double l : lengths) if (!(l > 0 && Double.isFinite(l)))
            throw new IllegalArgumentException("Bad length");
        this.tolerance = tolerance;
        this.enterM = enterM;
        this.exitM = exitM;
        this.straightDeg = straightDeg;
        this.bentDeg = bentDeg;
        this.confirmNs = confirmNs;
        this.maxGapNs = maxGapNs;
    }

    /** Diagnostic only. PIP + DIP turning magnitude; excludes the MCP and twist. */
    public double bendDegrees() { return bend; }
    public Reason reason() { return reason; }

    /** Only for this packet, never grant authority from a later render tick. */
    public boolean mayWriteMiddle(long packetSeq) { return drive && packetSeq == seq; }

    /** Call on any interrupted delivery, overflow, root loss or epoch change. */
    public void interrupt() {
        trackingClear = candidate = drive = risk = false;
        proposed = Shape.UNKNOWN;
        bend = Double.NaN;
        reason = Reason.INVALID;
    }

    private static double norm(double x, double y, double z) {
        return Math.sqrt(x*x + y*y + z*z);
    }

    private boolean valid(float[] a, int[] joints, int base) {
        for (int i = 0; i < 3; ++i) {
            int u = joints[i], v = joints[i+1];
            double l = norm(a[v]-a[u], a[v+1]-a[u+1], a[v+2]-a[u+2]);
            if (!(Math.abs(l/lengths[base+i]-1) <= tolerance)) return false;
        }
        return true;
    }

    private static double turn(float[] p, int a, int b, int c) {
        double x = p[b]-p[a], y = p[b+1]-p[a+1], z = p[b+2]-p[a+2];
        double u = p[c]-p[b], v = p[c+1]-p[b+1], w = p[c+2]-p[b+2];
        return Math.toDegrees(Math.atan2(norm(y*w-z*v, z*u-x*w, x*v-y*u), x*u+y*v+z*w));
    }

    // Compare a sightline to the THREE continuous index bones. Matching
    // homologous joints alone misses offset fingers of unequal length.
    // Probe 1 adds the midpoint of the first phalanx before the PIP joint.
    private static double lateral(float[] p, int probe, double ex, double ey, double ez) {
        int b = BACK[probe == 0 ? 0 : probe-1];
        double x = p[b]-ex, y = p[b+1]-ey, z = p[b+2]-ez;
        if (probe == 1) {
            int c = BACK[1];
            x = .5*(x+p[c]-ex); y = .5*(y+p[c+1]-ey); z = .5*(z+p[c+2]-ez);
        }
        double len = norm(x,y,z);
        if (!(len > 1e-6)) return Double.NaN;
        x /= len; y /= len; z /= len;
        double best = Double.POSITIVE_INFINITY;
        for (int i = 0; i < 3; ++i) {
            int a = FRONT[i], c = FRONT[i+1];
            double u = p[a]-ex, v = p[a+1]-ey, w = p[a+2]-ez;
            double dx = p[c]-p[a], dy = p[c+1]-p[a+1], dz = p[c+2]-p[a+2];
            double depth = x*u + y*v + z*w, delta = x*dx + y*dy + z*dz;
            if (Math.min(depth, depth+delta) <= 1e-6) return Double.NaN;
            if (Math.min(depth, depth+delta) > len) continue;
            // Clip the line at the middle finger; only closer portions mask it.
            double lo = depth > len ? (len-depth)/delta : 0;
            double hi = depth+delta > len ? (len-depth)/delta : 1;
            u -= x*depth; v -= y*depth; w -= z*depth;
            dx -= x*delta; dy -= y*delta; dz -= z*delta;
            double l2 = dx*dx + dy*dy + dz*dz;
            double t = l2 > 1e-16 ? -(u*dx + v*dy + w*dz)/l2 : 0;
            t = Math.max(lo, Math.min(hi, t));
            u += t*dx; v += t*dy; w += t*dz;
            best = Math.min(best, u*u+v*v+w*w);
        }
        return Math.sqrt(best);
    }

    /** A result describes one observation only. Unknown never means release. */
    public Shape observe(HandInbox.Packet p, double eyeX, double eyeY, double eyeZ) {
        return observe(p,eyeX,eyeY,eyeZ,0);
    }

    public Shape observe(HandInbox.Packet p, double eyeX, double eyeY, double eyeZ, int rejected) {
        drive = false;
        if (p.seq <= seq || (seq >= 0 && p.arrivalNs <= lastNs)) {
            reason = Reason.INVALID;
            bend = Double.NaN;
            return Shape.UNKNOWN;
        }
        if (seq >= 0 && (p.seq != seq+1 || p.arrivalNs-lastNs > maxGapNs)) interrupt();
        seq = p.seq;
        lastNs = p.arrivalNs;
        float[] a = p.stage;
        if (!p.rootOk || (rejected & REQUIRED) != 0 || !Double.isFinite(eyeX+eyeY+eyeZ)
                || !valid(a, FRONT, 0) || !valid(a, BACK, 3)) {
            interrupt();
            return Shape.UNKNOWN;
        }
        bend = turn(a, BACK[0], BACK[1], BACK[2]) + turn(a, BACK[1], BACK[2], BACK[3]);
        int mask = 0;
        for (int j = 0; j < 5; j++) {
            double d = lateral(a,j,eyeX,eyeY,eyeZ);
            if (Double.isNaN(d)) {
                interrupt();
                return Shape.UNKNOWN;
            }
            if (d <= (risk ? exitM : enterM)) mask |= 1 << j;
        }
        // Two adjacent probes. Include the near knuckles so a spurious tip
        // curling away from the occluder cannot by itself declare recovery.
        risk = (mask & (mask >> 1)) != 0;
        if (risk) {
            reason = Reason.OVERLAP;
            candidate = trackingClear = false;
            return Shape.UNKNOWN;
        }
        // Normal motion across gesture thresholds must not halt the mesh.
        // Quarantine only the start of a new interval of clear observations.
        // Time clear geometry separately from time in the same gesture
        // class. An angle on a boundary can alternate classes indefinitely.
        drive = trackingClear && lastNs - clearSince >= confirmNs;
        if (!trackingClear) {
            trackingClear = true;
            clearSince = lastNs;
        }
        Shape current = bend <= straightDeg ? Shape.STRAIGHT
                : bend >= bentDeg ? Shape.BENT : Shape.UNKNOWN;
        if (!candidate || proposed != current) {
            candidate = true;
            proposed = current;
            since = lastNs;
            reason = Reason.CONFIRMING;
            return Shape.UNKNOWN;
        }
        if (lastNs - since < confirmNs) {
            reason = Reason.CONFIRMING;
            return Shape.UNKNOWN;
        }
        reason = proposed == Shape.UNKNOWN ? Reason.TRANSITION : Reason.CLEAR;
        return proposed;
    }
}
