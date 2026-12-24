import com.pico.spatial.tracking.hand.HandJoint.Index;
import hands.HandInbox;
import hands.LocalRotations;
import hands.PicoFingerRig;
import hands.PicoFingerRig.Bone;
import hands.PicoMiddleGuard;
import hands.PicoMiddleGuard.Shape;
import hands.PicoMiddleGuard.Reason;
import static hands.PicoHandInput.offset;

/** Fabricated Stage positions. Never uses cameras, tracking service, a real hand or a rig. */
public final class PicoMiddleReplay {
    private static int checks, trials, rawBent, guardedBent, uncertain, trueBends;
    private static double maxWait, minWait = Double.MAX_VALUE;
    private static final Index[] FRONT = {Index.INDEX_PROXIMAL, Index.INDEX_INTERMEDIATE,
        Index.INDEX_DISTAL, Index.INDEX_TIP};
    private static final Index[] BACK = {Index.MIDDLE_PROXIMAL, Index.MIDDLE_INTERMEDIATE,
        Index.MIDDLE_DISTAL, Index.MIDDLE_TIP};
    private static final double[] MM = {36, 23, 17, 40, 25, 18};

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        checks++;
    }

    private static long ms(double t) { return Math.round(t*1e6); }

    private static PicoMiddleGuard guard(double size) {
        double[] lengths = MM.clone();
        for (int i = 0; i < 6; ++i) lengths[i] *= size*.001;
        return new PicoMiddleGuard(lengths, .2, size*.010, size*.014,
                                   18, 55, ms(20), ms(65));
    }

    private static void point(HandInbox.Packet p, Index joint, double x, double y, double z) {
        // Shift and rotate both the view and the points. The eye is not the Stage origin.
        int k = offset(joint);
        p.stage[k] = (float)(.6*x + .8*z + .4);
        p.stage[k+1] = (float)(y + 1.5);
        p.stage[k+2] = (float)(.6*z - .8*x - .3);
    }

    private static HandInbox.Packet pose(long id, double t, double size, double depth,
                                        double sideMm, double frontMm, double angle) {
        HandInbox.Packet p = new HandInbox.Packet();
        p.begin(id, ms(t));
        p.rootOk = true;
        double unit = size*.001;
        point(p, Index.PALM, 0, -.04, depth);
        double a = Math.toRadians(angle);
        double y = 0, middleY = 0, z = depth;
        for (int i = 0; i < 4; i++) {
            point(p, FRONT[i], unit*sideMm, y, depth-unit*frontMm);
            point(p, BACK[i], 0, middleY, z);
            if (i == 3) break;
            y += unit*MM[i];
            middleY += unit*MM[i+3]*(i == 0 ? 1 : Math.cos(a));
            if (i > 0) z += unit*MM[i+3]*Math.sin(a);
        }
        return p;
    }

    private static Shape observe(PicoMiddleGuard guard, HandInbox.Packet p) {
        return guard.observe(p,.4,1.5,-.3);
    }

    private static void trial(int hz, double size, double depth, int side) {
        trials++;
        PicoMiddleGuard g = guard(size);
        double step = 1000.0/hz;
        int i = 0;
        for (; i < 5; i++) {
            Shape s = observe(g, pose(i, step*i, size, depth, side*22, 0, 2));
            if (i > 2) check(s == Shape.STRAIGHT, "clear start");
        }
        // Both physical fingers stay straight. Inject a plausible but incorrect
        // curl at the PIP. All six segment lengths remain exactly unchanged.
        for (; i < 17; i++) {
            double angle = i < 7 ? 0 : 80;
            Shape s = observe(g, pose(i, step*i, size, depth, side*3, 20, angle));
            check(Math.abs(g.bendDegrees()-angle)<.01, "3D bend angle");
            if (g.bendDegrees() >= 55) rawBent++;
            if (s == Shape.BENT) guardedBent++;
            if (s == Shape.UNKNOWN) uncertain++;
            check(g.reason() == Reason.OVERLAP && !g.mayWriteMiddle(i), "mask despite curled tip");
        }
        // After separation the first estimate is still bad. A single clear
        // frame may not become an order or a visible bent finger.
        check(observe(g, pose(i, step*i, size, depth, side*22, 0, 80)) == Shape.UNKNOWN,
              "do not trust first clear packet");
        i++;
        for (; i < 22; i++) {
            Shape s = observe(g, pose(i, step*i, size, depth, side*22, 0, 2));
            if (i == 21) check(s == Shape.STRAIGHT && g.mayWriteMiddle(i), "straight returns");
        }
        // A genuinely bent finger, still hidden, produces the same estimates.
        // The app cannot tell the two cases apart until they separate.
        for (; i < 30; i++)
            check(observe(g, pose(i, step*i, size, depth, side, 20, 80)) == Shape.UNKNOWN,
                  "never force straight on real hidden curl");
        int confirmed = -1;
        for (; i < 36; i++) {
            Shape s = observe(g, pose(i, step*i, size, depth, side*22, 0, 80));
            if (s == Shape.BENT && confirmed < 0) confirmed = i;
        }
        check(confirmed > 30, "real visible curl accepted");
        double wait = step*(confirmed-30);
        check(wait >= 20 && wait < 20 + step + .001, "bounded clear confirmation");
        minWait = Math.min(wait, minWait);
        maxWait = Math.max(wait, maxWait);
        trueBends++;
    }

    private static void edges() {
        PicoMiddleGuard g = guard(1);
        for (int i = 0; i < 5; ++i) {
            Shape s = observe(g, pose(i, 20*i, 1, .5, 1, -20, -65));
            if (i > 0) check(s == Shape.BENT, "middle in front of index");
        }
        observe(g, pose(5, 100, 1, .5, 8, 20, 60));
        observe(g, pose(6, 120, 1, .5, 12, 20, 60));
        check(g.reason() == Reason.OVERLAP, "hysteresis");
        HandInbox.Packet clear = pose(7, 140, 1, .5, 20, 0, 0);
        check(observe(g, clear) == Shape.UNKNOWN, "clear starts a timer");
        check(observe(g, clear) == Shape.UNKNOWN && !g.mayWriteMiddle(7), "no duplicated sample");
        check(observe(g, pose(9, 180, 1, .5, 20, 0, 0)) == Shape.UNKNOWN, "sequence gap");
        check(observe(g, pose(10, 280, 1, .5, 20, 0, 0)) == Shape.UNKNOWN, "long gap");
        HandInbox.Packet damaged = pose(11, 300, 1, .5, 20, 0, 0);
        damaged.stage[offset(Index.MIDDLE_TIP)] += .04f;
        check(observe(g, damaged) == Shape.UNKNOWN && g.reason() == Reason.INVALID, "stretched joint");
        damaged = pose(12, 320, 1, .5, 20, 0, 0);
        damaged.stage[offset(Index.INDEX_INTERMEDIATE)] = Float.NaN;
        check(observe(g, damaged) == Shape.UNKNOWN && g.reason() == Reason.INVALID, "missing joint");
        check(g.observe(pose(13, 340, 1, .5, 20, 0, 0), Double.NaN, 0, 0) == Shape.UNKNOWN,
              "invalid viewpoint");
        for (int i = 14; i <= 15; i++)
            check(observe(g, pose(i, 100 + i*20, 1, .5, 20, 0, 38)) == Shape.UNKNOWN, "intermediate");
        check(g.reason() == Reason.TRANSITION && g.mayWriteMiddle(15), "visual only");
        g.interrupt();
        check(!g.mayWriteMiddle(15), "cancel visual permission");
        // Even when the base is closer, a bend away can put the distal
        // segment behind the index. The tip is now ambiguous in projection.
        observe(g, pose(16, 420, 1, .5, 1, -20, 65));
        check(g.reason() == Reason.OVERLAP, "only distal part behind index");
    }

    private static void offsetSweep() {
        int cases = 0, missed = 0, clearBlocked = 0;
        for (double depth : new double[]{.3,.5,.7}) {
            for (int verticalMm = -18; verticalMm <= 18; verticalMm += 3) {
                for (int side : new int[]{-1,1}) {
                    for (boolean aligned : new boolean[]{true,false}) {
                        PicoMiddleGuard g = guard(1);
                        Shape result = Shape.UNKNOWN;
                        for (int i = 0; i < 3; i++) {
                            HandInbox.Packet p = pose(i, i*20, 1, depth, side*(aligned ? 3 : 22), 20, 80);
                            // Slide the nearer finger vertically with no change of bone lengths.
                            for (Index j : FRONT) p.stage[offset(j)+1] += verticalMm * .001f;
                            result = observe(g,p);
                        }
                        if (aligned) {
                            cases++;
                            if (result == Shape.BENT) missed++;
                        } else if (result != Shape.BENT) clearBlocked++;
                    }
                }
            }
        }
        System.out.printf("Offset pairs=%d acceptedWhileAligned=%d blockedWhenSeparated=%d%n",
                cases, missed, clearBlocked);
        check(cases == 78 && missed == 0 && clearBlocked == 0, "offset alignment and clear controls");
    }

    private static void naturalMotion() {
        PicoMiddleGuard g = guard(1);
        int blocked = 0;
        for (int i = 0; i < 21; i++) {
            observe(g, pose(i, i*17, 1,.5,22,0, i < 5 ? 0 : (i-5)*5));
            if (i >= 5 && !g.mayWriteMiddle(i)) blocked++;
        }
        System.out.println("Visible slow curl suppressed packets=" + blocked + "/16");
        check(blocked == 0, "gesture thresholds must not freeze clear motion");
    }

    private static void nearThresholdAfterOverlap() {
        int blocked = 0, eligible = 0;
        for (int hz : new int[]{30,45,60}) for (int boundary : new int[]{18,55}) {
            PicoMiddleGuard g = guard(1);
            double dt = 1000.0/hz;
            observe(g, pose(0, 0, 1,.5,2,20,80));
            // Geometry is now clear. A small wobble around a recognition
            // threshold must neither fire a gesture nor lock the visual joint.
            for (int i = 0; i < 15; ++i) {
                int id = i+1;
                Shape s = observe(g, pose(id, id*dt, 1,.5,22,0, boundary+(i%2==0 ? -1 : 1)));
                check(s == Shape.UNKNOWN, "unstable class must remain unknown");
                if (dt*i < 20) {
                    check(!g.mayWriteMiddle(id), "quarantine until clear interval is long enough");
                } else {
                    eligible++;
                    if (!g.mayWriteMiddle(id)) blocked++;
                }
            }
        }
        System.out.println("Post-overlap threshold wobble suppressed packets=" + blocked + "/" + eligible);
        check(eligible == 82 && blocked == 0, "unstable class must not stall a recovered finger");
    }

    private static void localOnly() {
        PicoMiddleGuard g = guard(1);
        LocalRotations pose = new LocalRotations(new float[]{0,0,0,1, 0,0,0,1}, ms(60), .006, .080);
        float[] visible = new float[8];
        for (int i=0; i<20; i++) {
            boolean overlap = i>=4;
            HandInbox.Packet p = pose(i, i*20, 1,.5, overlap ? 1 : 20, 20, overlap ? 80 : 0);
            observe(g,p);
            if (g.mayWriteMiddle(i)) pose.observe(0, p.arrivalNs, overlap ? .8f : 0, 0, 0, 1);
            pose.observe(1, p.arrivalNs, 0, 0, i*.02f, 1);
            pose.render(p.arrivalNs,visible);
            check(visible[0] == 0, "no false middle curl");
        }
        check(visible[6] > .3f, "other bone continues to move");
    }

    private static void rotation(HandInbox.Packet p, Index joint, float... xyzw) {
        System.arraycopy(xyzw,0,p.stage,offset(joint)+3,4);
    }

    private static void rig() {
        float v = (float)Math.sqrt(.5);
        float[] I = {0,0,0,1};
        float[] Z = {0,0,v,v};
        Bone[] binding = {
            new Bone(Index.INDEX_PROXIMAL,Index.INDEX_INTERMEDIATE,I,Z),
            new Bone(Index.MIDDLE_PROXIMAL,Index.MIDDLE_INTERMEDIATE,Z,I)
        };
        HandInbox.Packet p = pose(0,0,1,.5,22,0,0);
        rotation(p,Index.INDEX_PROXIMAL,I);
        rotation(p,Index.INDEX_INTERMEDIATE,I);
        rotation(p,Index.MIDDLE_PROXIMAL,I);
        try {
            new PicoFingerRig(binding,p,ms(55),.002,.020);
            throw new AssertionError("reference must be complete");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("calibration"), "bad reference");
        }
        rotation(p,Index.MIDDLE_INTERMEDIATE,Z);
        PicoFingerRig rig = new PicoFingerRig(binding,p,ms(55),.002,.020);
        float[] draw = new float[8];
        // Rotate all four bones through the same global Z rotation.
        rotation(p,Index.INDEX_PROXIMAL,Z);
        rotation(p,Index.INDEX_INTERMEDIATE,Z);
        rotation(p,Index.MIDDLE_PROXIMAL,Z);
        rotation(p,Index.MIDDLE_INTERMEDIATE,0,0,1,0);
        rig.observe(p,true,0);
        rig.render(0,draw);
        check(Math.abs(draw[3]-1)<1e-5 && Math.abs(draw[6]-v)<1e-5, "no curl from wrist turn");
        p.seq = 1; p.arrivalNs = ms(40);
        // Parent's Z turn times local X turn. Child-axis correction maps X to Y.
        rotation(p,Index.INDEX_INTERMEDIATE,.5f,.5f,.5f,.5f);
        rotation(p,Index.MIDDLE_INTERMEDIATE,I);
        rig.observe(p,false,0);
        rig.render(ms(40),draw);
        check(Math.abs(draw[1]-v)<1e-4 && Math.abs(draw[0])<1e-5, "different model axes");
        check(Math.abs(draw[6]-v)<1e-5, "hold middle only during overlap");
        p.seq = 2; p.arrivalNs = ms(60);
        rotation(p,Index.INDEX_INTERMEDIATE,Z);
        rig.observe(p,true,1 << Index.INDEX_PROXIMAL.ordinal());
        rig.render(ms(60),draw);
        check(Math.abs(draw[1]-v)<1e-4 && Math.abs(draw[6]+v)<1e-4, "bad parent isolated");
        p.seq = 3; p.arrivalNs = ms(80);
        rotation(p,Index.MIDDLE_INTERMEDIATE,0,0,0,0);
        rig.observe(p,true,0);
        rig.render(ms(80),draw);
        check(Math.abs(draw[1])<1e-4 && Math.abs(draw[6]+v)<1e-4, "zero rotation isolated");
    }

    // For the offline handbook. All numbers are synthetic, independently of the user.
    private static void plot(int hz, int scenario) {
        PicoMiddleGuard g = guard(1);
        LocalRotations bones = new LocalRotations(new float[]{0,0,0,1},ms(65),.010,.085);
        float[] q = new float[4];
        int clear = 0;
        for (int i = 0; i*1000 <= hz*650; i++) {
            double t = i*1000.0/hz;
            boolean overlap = t >= 130 && t < 400 && scenario != 2;
            boolean real = t >= 190 && scenario != 0;
            boolean bent = real || (t >= 190 && (overlap || (t >= 400 && clear == 0)));
            if (t >= 400) clear++;
            int gap = overlap ? 2 : 22;
            int depth = overlap ? 20 : 0;
            HandInbox.Packet p = pose(i,t,1,.5,gap,depth,bent ? 80 : 0);
            Shape shape = observe(g,p);
            if (g.mayWriteMiddle(i)) {
                double angle = Math.toRadians(g.bendDegrees())*.5;
                bones.observe(0,p.arrivalNs,(float)Math.sin(angle),0,0,(float)Math.cos(angle));
            }
            bones.render(p.arrivalNs,q);
            double displayed = 2*Math.toDegrees(Math.atan2(q[0],q[3]));
            System.out.printf(java.util.Locale.ROOT, "f,%d,%d,%.2f,%d,%.2f,%.2f,%s,%s,%d,%d%n",
                    hz,scenario,t,real ? 80 : 0,g.bendDegrees(),displayed,shape,g.reason(),gap,depth);
        }
    }

    public static void main(String[] args) {
        edges();
        offsetSweep();
        naturalMotion();
        nearThresholdAfterOverlap();
        rig();
        if (args.length == 1 && "--plot".equals(args[0]))
            for (int hz : new int[]{30,45,60})
                for (int scenario = 0; scenario < 3; scenario++) plot(hz,scenario);
        localOnly();
        for (int hz : new int[]{30,45,60})
            for (double size : new double[]{.75,1,1.25})
                for (double depth : new double[]{.3,.5,.7})
                    for (int side : new int[]{-1,1}) trial(hz,size,depth,side);
        check(rawBent == trials*10 && guardedBent == 0 && uncertain == trials*12,
              "synthetic occlusion counts");
        System.out.printf(java.util.Locale.ROOT,
                "PASS checks=%d trials=%d injectedBent=%d acceptedFalseBends=%d unknown=%d " +
                "trueBendsAfterSeparation=%d waitFromFirstClearMs=%.2f..%.2f%n",
                checks,trials,rawBent,guardedBent,uncertain,trueBends,minWait,maxWait);
    }
}
