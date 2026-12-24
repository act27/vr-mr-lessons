package hands;

import com.pico.spatial.tracking.hand.HandJoint.Index;

/**
 * Optional bridge from global joint quaternions to finger rotations in a
 * calibrated model. Assumes rigid transforms, Hamilton xyzw products, a
 * common handedness, and model channels in parent-local space. No engine
 * calls or per-sample allocations. Never guesses a rig's axes or hierarchy.
 */
public final class PicoFingerRig {
    public static final class Bone {
        private final int parent, child;
        private final boolean middle;
        private final Q rest, axes;

        /**
         * rest = model local rotation in the calibration pose.
         * axes rotates vectors from tracked child axes to model child axes
         * in that pose. Identity is correct ONLY when both frames agree.
         */
        public Bone(Index parent, Index child, float[] rest, float[] axes) {
            if (parent == child) throw new IllegalArgumentException("Same parent and child");
            this.parent = PicoHandInput.offset(parent) + 3;
            this.child = PicoHandInput.offset(child) + 3;
            this.rest = Q.calibration(rest);
            this.axes = Q.calibration(axes);
            middle = child == Index.MIDDLE_METACARPAL || child == Index.MIDDLE_PROXIMAL
                    || child == Index.MIDDLE_INTERMEDIATE || child == Index.MIDDLE_DISTAL
                    || child == Index.MIDDLE_TIP;
        }
    }

    private static final class Q {
        double x, y, z, w;
        static Q calibration(float[] in) {
            Q q = new Q();
            if (in.length != 4 || !q.read(in,0)) throw new IllegalArgumentException("Bad calibration");
            return q;
        }

        boolean read(float[] in, int i) {
            double a = in[i], b = in[i+1], c = in[i+2], d = in[i+3];
            double n = Math.sqrt(a*a + b*b + c*c + d*d);
            if (!(n > 1e-6 && Double.isFinite(n))) return false;
            x = a/n; y = b/n; z = c/n; w = d/n;
            return true;
        }

        Q inverse() { x = -x; y = -y; z = -z; return this; }

        Q inverseCopy() {
            Q q = new Q();
            q.x = -x; q.y = -y; q.z = -z; q.w = w;
            return q;
        }

        Q multiply(Q a, Q b) {
            double i = a.w*b.x+a.x*b.w+a.y*b.z-a.z*b.y;
            double j = a.w*b.y-a.x*b.z+a.y*b.w+a.z*b.x;
            double k = a.w*b.z+a.x*b.y-a.y*b.x+a.z*b.w;
            double l = a.w*b.w-a.x*b.x-a.y*b.y-a.z*b.z;
            x = i; y = j; z = k; w = l;
            return this;
        }
    }

    private final Bone[] bones;
    private final Q[] left, right;
    private final Q parent = new Q(), child = new Q(), local = new Q();
    private final LocalRotations smoothing;
    private long last = -1;

    private boolean readLocal(float[] packet, Bone bone) {
        if (!parent.read(packet,bone.parent) || !child.read(packet,bone.child)) return false;
        local.multiply(parent.inverse(),child);
        return true;
    }

    /**
     * Capture all calibration terms now. Do not keep the provider's packet.
     * Reject incomplete calibration; retry with an unoccluded neutral pose.
     */
    public PicoFingerRig(Bone[] bindings, HandInbox.Packet clearReference,
                         long keepNs, double followSec, double relaxSec) {
        if (bindings.length == 0 || !clearReference.rootOk)
            throw new IllegalArgumentException("Missing rig or palm");
        bones = bindings.clone();
        left = new Q[bones.length];
        right = new Q[bones.length];
        float[] rest = new float[4*bones.length];
        for (int i = 0; i < bones.length; i++) {
            Bone b = bones[i];
            if (!readLocal(clearReference.stage,b))
                throw new IllegalArgumentException("Missing calibration rotation at slot " + i);
            // M = M0 * A * inverse(T0) * T * inverse(A)
            left[i] = new Q().multiply(b.rest,b.axes);
            left[i].multiply(left[i],local.inverse());
            right[i] = b.axes.inverseCopy();
            rest[4*i] = (float)b.rest.x;
            rest[4*i+1] = (float)b.rest.y;
            rest[4*i+2] = (float)b.rest.z;
            rest[4*i+3] = (float)b.rest.w;
        }
        smoothing = new LocalRotations(rest,keepNs,followSec,relaxSec);
    }

    /** Bit j in rejected marks a suspect SDK joint ordinal for THIS PACKET only. */
    public void observe(HandInbox.Packet p, boolean allowMiddle, int rejected) {
        if (p.seq <= last || !p.rootOk) return;
        last = p.seq;
        for (int i = 0; i < bones.length; i++) {
            Bone b = bones[i];
            if (b.middle && !allowMiddle) continue;
            if ((rejected & ((1 << (b.child/7)) | (1 << (b.parent/7)))) != 0) continue;
            if (!readLocal(p.stage,b)) continue;
            local.multiply(left[i],local);
            local.multiply(local,right[i]);
            smoothing.observe(i,p.arrivalNs,(float)local.x,(float)local.y,(float)local.z,(float)local.w);
        }
    }

    public int size() { return bones.length; }

    /** Keep the same private array of 4 * bindings.length floats across scene frames. */
    public void render(long nowNs, float[] modelLocal) { smoothing.render(nowNs,modelLocal); }
}
