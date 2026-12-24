package hands;

/**
 * Optional display-only rotation in a single tracking space, Hamilton xyzw.
 * Shortest-arc spherical interpolation, no angular extrapolation. A visual
 * pose must never be used as throw, aim, contact or gesture evidence.
 * One owner per hand and epoch. No allocation during observation or drawing.
 */
public final class PalmOrientation {
    private final double follow, speed, step, minDot;
    private final long hold;
    private final double[] target = new double[4], candidate = new double[4];
    private final double[] next = new double[4], shown = new double[4];
    private long lastSeq = -1, lastArrival, lastValid, lastDraw;
    private boolean valid, pending, drawn, hasClock;
    private double error = Double.NaN;

    /**
     * Calibrate on real rotations. The last argument bounds both the age
     * of the previous target and the separation of a large turn's two samples.
     */
    public PalmOrientation(double followSec, double maxDegPerSec, double maxDegPerFrame,
                           double confirmAboveDeg, long holdNs) {
        if (!(followSec > 0 && maxDegPerSec > 0 && maxDegPerFrame > 0 &&
                maxDegPerFrame < confirmAboveDeg && confirmAboveDeg <= 180 &&
                Double.isFinite(followSec + maxDegPerSec)) || holdNs <= 0)
            throw new IllegalArgumentException("Invalid orientation parameters");
        follow = followSec;
        speed = Math.toRadians(maxDegPerSec) * .5;
        step = Math.toRadians(maxDegPerFrame) * .5;
        minDot = confirmAboveDeg == 180 ? 0 : Math.cos(Math.toRadians(confirmAboveDeg) * .5);
        hold = holdNs;
    }

    private static boolean normalize(double[] q) {
        double n = Math.sqrt(dot(q,q));
        if (!(n > 1e-6 && Double.isFinite(n))) return false;
        for (int i = 0; i < 4; ++i) q[i] /= n;
        return true;
    }

    private static double dot(double[] a, double[] b) {
        return a[0]*b[0] + a[1]*b[1] + a[2]*b[2] + a[3]*b[3];
    }

    /** Clear the unconfirmed turn, retaining the old display only until expiry. */
    public void interrupt() { pending = false; }

    /** One call per real observation. A failed observation never renews the target. */
    public boolean observe(long seq, long arrivalNs, boolean usable, float[] xyzw, int offset) {
        if (seq < 0 || seq <= lastSeq || (lastSeq >= 0 && arrivalNs <= lastArrival)) return false;
        boolean adjacent = seq == lastSeq + 1 && arrivalNs - lastArrival <= hold;
        lastArrival = arrivalNs;
        lastSeq = seq;
        if (usable) for (int i = 0; i < 4; ++i) next[i] = xyzw[offset+i];
        if (!usable || !normalize(next)) {
            pending = false;
            return false;
        }
        if (drawn && Math.abs(dot(target,next)) < minDot &&
                !(pending && adjacent && Math.abs(dot(candidate,next)) >= minDot)) {
            System.arraycopy(next,0,candidate,0,4);
            pending = true;
            return false;
        }
        System.arraycopy(next,0,target,0,4);
        pending = false;
        valid = true;
        lastValid = arrivalNs;
        return true;
    }

    /** Residual to the accepted orientation, not error relative to the real hand. */
    public double residualDeg() { return error; }

    /**
     * Every scene tick. Pass false only if the hand is hidden, so reappearance
     * may start at the latest valid target. A false result leaves out unchanged.
     * Use an alternate visual cue when no valid orientation is available.
     */
    public boolean render(long nowNs, boolean visible, float[] out) {
        if (out.length != 4 || (hasClock && nowNs < lastDraw) ||
                (lastSeq >= 0 && nowNs < lastArrival))
            throw new IllegalArgumentException("Invalid rotation buffer or clock");
        double dt = hasClock ? (nowNs-lastDraw)*1e-9 : 0;
        hasClock = true;
        lastDraw = nowNs;
        error = Double.NaN;
        if (!visible) {
            drawn = pending = false;
            return false;
        }
        if (!valid || nowNs-lastValid > hold) return false;
        if (!drawn) {
            System.arraycopy(target,0,shown,0,4);
            drawn = true;
        } else {
            double d = dot(shown,target);
            // Unit quaternion angles are half physical rotation angles.
            double a = Math.acos(Math.min(1,Math.abs(d)));
            if (a > 1e-12) {
                double move = Math.min(a * -Math.expm1(-dt/follow), Math.min(step, speed*dt));
                double inverse = 1 / Math.sin(a);
                double left = Math.sin(a - move) * inverse;
                double right = Math.copySign(Math.sin(move) * inverse, d);
                for (int i = 0; i < 4; ++i) shown[i] = shown[i]*left + target[i]*right;
                normalize(shown);
            }
        }
        error = 2 * Math.toDegrees(Math.acos(Math.min(1,Math.abs(dot(shown,target)))));
        for (int i = 0; i < 4; ++i) out[i] = (float)shown[i];
        return true;
    }
}
