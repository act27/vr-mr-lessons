package hands;

/**
 * Per-bone parent-local quaternions (xyzw), in the model's own axes and
 * runtime order. Retarget first. Keep bind translations and scale separately.
 * A missing joint follows its parent; it never freezes the whole skeleton.
 */
public final class LocalRotations {
    private final float[] neutral, target;
    private final long[] seen;
    private final boolean[] valid;
    private final long keepNs;
    private final double followSec, relaxSec;
    private boolean drawing;
    private long lastDraw;

    public LocalRotations(float[] rest, long keepNs, double followSec, double relaxSec) {
        if (rest.length == 0 || rest.length % 4 != 0 || keepNs < 0 ||
                !(followSec > 0 && relaxSec > 0 && Double.isFinite(followSec + relaxSec))) {
            throw new IllegalArgumentException("Invalid rotation parameters");
        }
        this.keepNs = keepNs;
        this.followSec = followSec;
        this.relaxSec = relaxSec;
        neutral = rest.clone();
        for (int i = 0; i < rest.length; i += 4) {
            if (!normalize(neutral, i, rest[i], rest[i+1], rest[i+2], rest[i+3])) {
                throw new IllegalArgumentException("Invalid bind rotation");
            }
        }
        target = neutral.clone();
        seen = new long[rest.length / 4];
        valid = new boolean[seen.length];
    }

    private static boolean normalize(float[] a, int i, double x, double y, double z, double w) {
        double n = Math.sqrt(x*x + y*y + z*z + w*w);
        if (!(n > 1e-6 && Double.isFinite(n))) return false;
        a[i] = (float)(x/n); a[i+1] = (float)(y/n);
        a[i+2] = (float)(z/n); a[i+3] = (float)(w/n);
        return true;
    }

    /** Omit calls for suspect joints. Only real deliveries refresh their age. */
    public boolean observe(int joint, long arrivalNs, float x, float y, float z, float w) {
        if (valid[joint] && arrivalNs <= seen[joint]) return false;
        if (!normalize(target, 4 * joint, x, y, z, w)) return false;
        valid[joint] = true;
        seen[joint] = arrivalNs;
        return true;
    }

    /** Supply the same private output array each frame. First call initializes it. */
    public void render(long nowNs, float[] out) {
        if (out.length != neutral.length || (drawing && nowNs < lastDraw)) {
            throw new IllegalArgumentException("Invalid pose buffer or time");
        }
        if (!drawing) System.arraycopy(neutral, 0, out, 0, out.length);
        double dt = drawing ? (nowNs - lastDraw) * 1e-9 : 0;
        double track = drawing ? -Math.expm1(-dt / followSec) : 1;
        double relax = -Math.expm1(-dt / relaxSec);
        for (int j = 0; j < seen.length; j++) {
            int i = j * 4;
            if (valid[j] && nowNs < seen[j]) throw new IllegalArgumentException("Future sample");
            boolean recent = valid[j] && nowNs - seen[j] <= keepNs;
            float[] to = recent ? target : neutral;
            double dot = 0;
            for (int k = i; k < i+4; k++) dot += out[k] * to[k];
            double a = recent ? track : relax;
            double b = dot < 0 ? -a : a;
            normalize(out, i, (1-a)*out[i] + b*to[i], (1-a)*out[i+1] + b*to[i+1],
                      (1-a)*out[i+2] + b*to[i+2], (1-a)*out[i+3] + b*to[i+3]);
        }
        drawing = true;
        lastDraw = nowNs;
    }
}
