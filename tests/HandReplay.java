import hands.HandInbox;
import hands.HandTrace;
import hands.LocalRotations;
import hands.PalmOrientation;
import hands.PalmPresentation;
import hands.PinchGate;
import hands.PinchGate.Edge;
import java.util.Locale;

/** Offline synthetic tests only. No device, account, tracking data or Android SDK needed. */
public final class HandReplay {
    private static int checks;

    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        checks++;
    }
    private static long ms(double t) { return Math.round(t * 1_000_000); }
    private static PalmPresentation palm(double lead) {
        return new PalmPresentation(lead, 0.014, 0.070, 0.055, 0.16, 0.007, 0.002);
    }
    private static PinchGate gate() { return new PinchGate(.3f, .75f, ms(65), ms(200)); }

    private static void confirmation() {
        PinchGate g = new PinchGate(.3f, .75f, ms(60), ms(180), ms(12), ms(14));
        g.observe(0, 0, true, .1f);
        check(!g.isArmed(), "opening must be observed");
        g.observe(1, ms(20), true, .1f);
        check(g.isArmed(), "second open");
        check(g.observe(2, ms(40), true, .9f) == Edge.NONE, "one-frame spike");
        check(g.tick(ms(59)) == Edge.NONE && !g.isHeld(), "no evidence from clock");
        check(g.observe(3, ms(60), true, .5f) == Edge.NONE, "reset candidate in deadband");
        check(g.observe(4, ms(80), true, .9f) == Edge.NONE, "begin pinch");
        check(g.observe(5, ms(100), true, .9f) == Edge.PRESS, "confirm pinch");
        check(g.observe(6, ms(120), true, .1f) == Edge.NONE, "open spike");
        check(g.observe(7, ms(140), true, .9f) == Edge.NONE && g.isHeld(), "spike rejected");
        g.observe(8, ms(160), true, .1f);
        g.observe(9, ms(180), false, 0);
        check(g.observe(10, ms(200), true, .1f) == Edge.NONE, "no time across dropout");
        check(g.observe(11, ms(220), true, .1f) == Edge.RELEASE, "confirmed open");
        for (int hz : new int[]{24,30,45,60,90,120}) {
            PinchGate timed = new PinchGate(.3f, .75f, ms(65), ms(180), ms(12), 0);
            timed.observe(0, 0, true, .2f);
            int press = 0;
            long first = ms(1000.0/hz);
            for (int i = 1; i <= 8; i++) {
                long t = ms(i*1000.0/hz);
                if (timed.observe(i, t, true, .8f) == Edge.PRESS) {
                    press++;
                    check(t-first >= ms(12) && t-first < ms(12+1000.0/hz), "time based press");
                }
            }
            check(press == 1, "one press at every frequency");
        }
    }

    private static void inbox() {
        HandInbox box = new HandInbox(3);
        HandInbox.Packet input = new HandInbox.Packet();
        HandInbox.Packet[] batch = box.newBatch();
        for (int i = 0; i < 3; i++) {
            input.begin(i, ms(4*i));
            input.pinchReady = true;
            input.pinch = i == 1 ? 1 : 0;
            if (i == 0) input.stage[0] = .12f;
            check(box.offer(input) && !box.offer(input), "reject duplicate");
        }
        input.begin(42, ms(42));
        check(box.drain(batch) == 3, "drain complete batch");
        check(batch[0].stage[0] == .12f && Float.isNaN(batch[1].stage[0]), "packet isolation");
        PinchGate g = gate();
        Edge[] expected = {Edge.NONE, Edge.PRESS, Edge.RELEASE};
        for (int i = 0; i < 3; i++) {
            HandInbox.Packet b = batch[i];
            check(g.observe(b.seq, b.arrivalNs, b.pinchReady, b.pinch) == expected[i],
                  "gesture faster than scene frame");
        }
        check(box.drain(batch) == 0, "no replay");
        for (int i = 3; i < 7; i++) {
            input.begin(i, ms(10*i));
            check(box.offer(input) == (i < 6), "detect overloaded consumer");
        }
        check(box.drain(batch) == HandInbox.LOST && box.drain(batch) == 0, "never replay backlog");
        input.begin(7, ms(75));
        check(box.offer(input) && box.drain(batch) == 1 && batch[0].seq == 7, "after overflow");
    }

    private static void pinch() {
        PinchGate g = gate();
        check(g.observe(0, 0, true, .9f) == Edge.NONE, "closed at entry");
        check(g.observe(1, ms(10), true, .1f) == Edge.NONE && g.isArmed(), "open arms");
        check(g.observe(2, ms(20), true, .8f) == Edge.PRESS, "first press");
        for (int i = 3; i < 33; ++i) {
            check(g.observe(i, ms(10*i), true, i%2==0 ? .74f : .76f) == Edge.NONE,
                  "no flickering edges");
        }
        check(g.observe(33, ms(330), false, 0) == Edge.NONE && g.isHeld(), "missing != open");
        check(g.observe(34, ms(400), true, .9f) == Edge.NONE && g.isHeld(), "short recovery");
        check(g.observe(35, ms(420), true, .1f) == Edge.RELEASE, "real release");
        check(g.observe(36, ms(430), true, .9f) == Edge.PRESS, "second press");
        check(g.observe(36, ms(600), true, .1f) == Edge.NONE, "duplicate ignored");
        check(g.tick(ms(630)) == Edge.CANCEL, "timeout without callbacks");
        check(g.tick(ms(650)) == Edge.NONE && !g.isHeld(), "cancel once");
        check(g.observe(37, ms(660), true, .9f) == Edge.NONE, "closed reacquisition");
        check(g.observe(38, ms(670), true, .1f) == Edge.NONE, "arm again");
        check(g.observe(39, ms(680), true, Float.NaN) == Edge.NONE && !g.isArmed(), "unknown");
        check(g.observe(40, ms(690), true, .9f) == Edge.NONE, "unknown cannot press");
        g.observe(41, ms(700), true, .2f);
        check(g.observe(42, ms(800), true, .8f) == Edge.NONE, "no press over missing time");
        g.observe(43, ms(810), true, .2f);
        check(g.observe(42, ms(815), true, .8f) == Edge.NONE, "old sequence");
        check(g.observe(44, ms(820), true, .8f) == Edge.PRESS, "new sequence");
        check(g.observe(45, ms(1100), true, 0) == Edge.CANCEL && g.isArmed(), "late open cancels");
        check(g.observe(46, ms(1110), true, .9f) == Edge.PRESS, "new confirmed gesture");
        check(g.cancel() == Edge.CANCEL && g.cancel() == Edge.NONE, "focus loss");
    }

    private static void heldAndLate() {
        PinchGate g = gate();
        g.observe(0, ms(0), true, .1f);
        g.tick(ms(10));
        check(g.observe(1, ms(9), true, .8f) == Edge.PRESS, "entered before tick, published after");
        for (int i = 1; i <= 9; i++)
            check(g.observe(i+1, ms(9+i*20), true, .5f) == Edge.NONE && g.isHeld(),
                  "briefly retain ambiguous hold");
        check(g.observe(11, ms(209), true, .5f) == Edge.CANCEL, "ambiguous stream cancels");
        check(g.observe(12, ms(229), true, .9f) == Edge.NONE, "not rearmed by ambiguity");
        g.tick(ms(330));
        check(g.observe(13, ms(240), true, .1f) == Edge.NONE && !g.isArmed(), "expired publication");
        g.observe(14, ms(340), true, .1f);
        check(g.observe(15, ms(360), true, .9f) == Edge.PRESS, "fresh after expired packet");
    }

    private static void rotations() {
        float[] rest = {0,0,0,1, 0,0,0,1};
        LocalRotations bones = new LocalRotations(rest, ms(55), .008, .06);
        float[] pose = new float[8];
        bones.observe(0, 0, 0, .6f, 0, .8f);
        bones.render(0, pose);
        check(bones.observe(0, ms(10), 0, -.6f, 0, -.8f), "opposite quaternion");
        bones.render(ms(10), pose);
        check(Math.abs(pose[1] - .6f) < 1e-5, "same hemisphere");
        check(!bones.observe(0, ms(20), 0, 0, 0, 0), "reject zero quaternion");
        check(!bones.observe(0, ms(20), 0, 0, Float.NaN, 0), "reject NaN");
        check(!bones.observe(0, 0, 0, 0, 0, 1), "reject old joint");
        bones.observe(1, ms(20), 0, 0, .8f, .6f);
        bones.render(ms(30), pose);
        check(pose[6] > .7 && Math.abs(pose[1] - .6) < 1e-5, "one bad finger is local");
        for (int i = 4; i < 40; i++) {
            bones.observe(1, ms(i*10), 0, 0, .8f, .6f);
            bones.render(ms(i*10), pose);
        }
        check(pose[1] < .01 && pose[6] > .79, "independent relaxation");
        check(Math.abs(pose[6]*pose[6] + pose[7]*pose[7] - 1) < 1e-5, "unit rotation");
    }

    private static void recovery() {
        PalmPresentation p = palm(.018);
        for (int i = 0; i <= 10; i++) {
            p.observe(i, ms(10*i), true, 0, 0, 0);
            p.render(ms(10*i));
        }
        check(p.opacity() == 1, "visible");
        check(!p.observe(11, ms(110), true, 1, 0, 0), "quarantine spike");
        p.render(ms(110));
        check(p.x() == 0, "no pop");
        check(p.observe(12, ms(120), true, .01f, 0, 0), "resume near");
        p.render(ms(120));
        check(!p.observe(12, ms(130), true, .9f, 0, 0), "duplicate pose");
        check(!p.observe(13, ms(135), true, Float.NaN, 0, 0), "bad translation");
        p.render(ms(140));
        check(p.opacity() == 1 && p.x() < .011, "brief gap");
        p.observe(14, ms(150), true, .51f, .1f, 0);
        p.render(ms(150));
        p.observe(15, ms(160), true, .52f, .1f, 0);
        p.render(ms(160));
        check(p.isRelocating(), "confirmed distant recovery");
        boolean hidden = false;
        for (int i = 17; i <= 32; i++) {
            double before = p.x(), opacity = p.opacity();
            p.observe(i, ms(i*10), true, .52f, .1f, 0);
            p.render(ms(i*10));
            hidden |= p.opacity() == 0;
            check(opacity == 0 || Math.abs(before-p.x()) < .16, "no visible teleport");
        }
        check(hidden && p.opacity() == 1 && Math.abs(p.x()-.52) < 1e-5, "reacquired");
        p.render(ms(500));
        check(p.opacity() == 0, "long gap fades");
        check(!p.observe(33, ms(520), true, -.4f, .4f, .2f), "confirm even when hidden");
        p.render(ms(520));
        check(p.opacity() == 0 && !p.discontinuity(), "one distant packet cannot rebase");
        check(p.observe(34, ms(530), true, -.4f, .4f, .2f), "confirmed while hidden");
        p.render(ms(530));
        check(p.discontinuity() && p.displaySeq() == 34, "hidden rebase still interrupts");
        check(Math.abs(p.x()+.4) < 1e-5 && Math.abs(p.z()-.2) < 1e-5, "no gap velocity");
    }

    private static PalmPresentation guardedPalm() {
        return new PalmPresentation(0,0,.070,.055,.16,.007,.002,
                new PalmPresentation.Recovery(.050,1.2,.015,.130));
    }

    /** Two samples missing at 30 Hz. Test silence, explicit loss and a stalled scene. */
    private static void gapTrial(int fps, int path, boolean plot) {
        PalmPresentation base = palm(0), guarded = guardedPalm();
        int sample = 0, id = 0;
        double before = 0, after = 0, maxBase = 0, maxGuarded = 0;
        double first = -1, settled = -1, baseSettled = -1, minVisibility = 1;
        for (int f = 0; f <= fps*.6; f++) {
            double t = f / (double)fps;
            if (path == 2 && t > .2 && t < .3) continue;
            while (sample/30.0 <= t + 1e-10) {
                double time = sample/30.0;
                boolean missing = sample == 7 || sample == 8;
                sample++;
                if (missing && path == 0) continue;
                float x = (float)Math.max(0,Math.min(.08,(time-.2)*.8));
                boolean valid = !missing || path == 2;
                base.observe(id,ms(1000*time),valid,x,0,0);
                guarded.observe(id++,ms(1000*time),valid,x,0,0);
            }
            base.render(ms(1000*t));
            guarded.render(ms(1000*t));
            if (t >= .15) {
                minVisibility = Math.min(minVisibility,guarded.opacity());
                check(guarded.opacity() == base.opacity(), "never improve step by hiding");
                maxBase = Math.max(maxBase,Math.abs(before-base.x()));
                maxGuarded = Math.max(maxGuarded,Math.abs(after-guarded.x()));
                if (plot && path == 0 && t <= .5) {
                    System.out.printf(Locale.ROOT, "r,%d,%.2f,%.2f,%.2f,%.2f,%.3f%n",fps,1000*t,
                            Math.max(0,Math.min(80,(t-.2)*800)),1000*base.x(),1000*guarded.x(),guarded.opacity());
                }
            }
            if (t >= .30 && first < 0) first = t;
            if (t >= .30 && baseSettled < 0 && Math.abs(.08-base.x()) <= .003) baseSettled = t;
            if (t >= .30 && settled < 0 && Math.abs(.08-guarded.x()) <= .003) settled = t;
            before = base.x();
            after = guarded.x();
        }
        check(maxBase > .05 && maxGuarded <= .015001, "small-gap step bounded");
        check(settled >= first && settled-first <= .13 && minVisibility > 0, "timely visible recovery");
        System.out.printf(Locale.ROOT, "gap fps=%d path=%d maxStepMm=%.2f->%.2f to3mmMs=%.2f->%.2f minAlpha=%.3f%n",
                fps,path,1000*maxBase,1000*maxGuarded,1000*(baseSettled-first),1000*(settled-first),minVisibility);
    }

    private static void recoveryDeadline() {
        PalmPresentation g = guardedPalm();
        for (int i=0; i<10; i++) {
            g.observe(i,ms(i*10),true,0,0,0);
            g.render(ms(i*10));
        }
        g.observe(10,ms(100),false,0,0,0);
        boolean hidden = false, relocating = false;
        for (int i=11; i<60; i++) {
            float x = .07f + Math.min(16,i-11)*.018f;
            g.observe(i,ms(i*10),true,x,0,0);
            g.render(ms(i*10));
            relocating |= g.isRelocating();
            hidden |= g.opacity() == 0;
        }
        check(hidden && relocating && !g.isCatchingUp() && g.opacity() == 1,
              "hand cannot trail forever when speed exceeds recovery bound");
    }

    private static double position(double time) {
        if (time < 1) return 0;
        if (time < 2) return .48 * (time-1);
        if (time < 3) return .48;
        if (time < 3.5) return .48 - .48 * (time-3);
        return .24 + .48 * (time-3.5);
    }

    private static final class Metrics {
        double previous, step, sum, overshoot, reversal;
        int count;
        void point(double time, double x) {
            if (time >= 1.2 && time < 1.95) {
                step = Math.max(step, Math.abs(x - previous));
                sum += Math.abs(x-position(time));
                count++;
            }
            if (time >= 2 && time <= 2.2) overshoot = Math.max(overshoot, x-.48);
            if (time >= 3.5 && time <= 3.6) reversal = Math.max(reversal, Math.abs(x-position(time)));
            previous = x;
        }
        double error() { return sum / count; }
    }

    // A positive control must actually reach prediction. Skipped IDs and
    // small same-direction displacements must independently turn it off.
    private static double predictionEffect(boolean skipIds, float step) {
        PalmPresentation zero = palm(0), lead = palm(.018);
        double max = 0;
        int delivery = 0;
        for (int frame = 0; frame < 360; ++frame) {
            long now = ms(1000.0 * frame / 90);
            if (frame % 3 == 0) {
                int id = skipIds ? frame : delivery;
                float x = step * delivery++;
                check(zero.observe(id, now, true, x, 0, 0), "zero path input");
                check(lead.observe(id, now, true, x, 0, 0), "prediction path input");
            }
            zero.render(now);
            lead.render(now);
            if (frame >= 90) max = Math.max(max, Math.abs(zero.x() - lead.x()));
        }
        return max * 1000;
    }

    private static double jitter(double lead) {
        int delivery = 0;
        PalmPresentation p = palm(lead);
        double sum = 0;
        for (int i = 0; i < 360; i++) {
            long now = ms(1000.0*i/90);
            if (i%3 == 0) p.observe(delivery++, now, true, i%6 == 0 ? .0008f : -.0008f, 0, 0);
            p.render(now);
            if (i >= 90) sum += p.x()*p.x();
        }
        return Math.sqrt(sum/270)*1000;
    }

    private static void run(int sensor, int display, double phase, double lead, boolean plot) {
        PalmPresentation p = palm(lead);
        Metrics raw = new Metrics(), shown = new Metrics();
        float latest = 0;
        int i = 0;
        for (int frame = 0; frame <= display*4; ++frame) {
            double now = frame/(double)display;
            while ((i+phase)/sensor <= now + 1e-10) {
                double t = (i+phase)/sensor;
                latest = (float)position(t);
                p.observe(i++, ms(1000*t), true, latest, 0, 0);
            }
            p.render(ms(1000*now));
            raw.point(now, latest);
            shown.point(now, p.x());
            if (plot && ((now >= 1.72 && now <= 2.22) || (now >= 3.28 && now <= 3.72))) {
                System.out.printf(Locale.ROOT, "p,%.2f,%.2f,%.2f,%.2f%n", now*1000,
                        position(now)*1000, latest*1000, p.x()*1000);
            }
            if (now >= .2) check(p.opacity() == 1, "motion never hidden");
            check(Math.abs(p.x()-latest) < .01401, "bounded correction on test path");
        }
        check(shown.step <= raw.step + 1e-5, "no larger steps on test path");
        System.out.printf(Locale.ROOT, "%d/%d,%.2f,%.0f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f%n",
                sensor, display, phase, lead*1000, raw.step*1000, shown.step*1000,
                raw.error()*1000, shown.error()*1000, shown.overshoot*1000,
                raw.reversal*1000, shown.reversal*1000);
    }

    private static float[] wrist(double degrees, int sign) {
        double a = Math.toRadians(degrees)*.5;
        // Fixed unit axis (3,4,0)/5. Include non-unit and negative inputs.
        return new float[]{(float)(sign*.6*Math.sin(a)), (float)(sign*.8*Math.sin(a)), 0,
                           (float)(sign*Math.cos(a))};
    }

    private static double angularGap(float[] a, float[] b) {
        double dot = 0, aa = 0, bb = 0;
        for (int j=0; j<4; ++j) {
            dot += (double)a[j]*b[j];
            aa += (double)a[j]*a[j];
            bb += (double)b[j]*b[j];
        }
        return Math.toDegrees(2*Math.acos(Math.min(1,Math.abs(dot/Math.sqrt(aa*bb)))));
    }

    private static PalmOrientation orientation() {
        return new PalmOrientation(.007,720,10,75,ms(125));
    }

    private static void rotationTrial(int fps) {
        PalmOrientation r = orientation();
        float[] out = new float[4], previous = wrist(0,1);
        int packet=0, seq=0, first=-1, reached=-1;
        double max=0;
        for (int frame=0; frame<=fps; ++frame) {
            long t=ms(frame*1000.0/fps);
            while (ms(packet*1000.0/30) <= t) {
                int k = packet++;
                if (k==7 || k==8) continue;
                check(r.observe(seq++,ms(k*1000.0/30),true,wrist(k<9 ? 0 : 60,k%2==0 ? 2 : -1),0),
                        "valid turn despite sign change");
            }
            check(r.render(t,true,out), "orientation never hidden");
            double step=angularGap(previous,out);
            if (t>=ms(300)) {
                if (first<0) first=frame;
                max=Math.max(max,step);
                if (reached<0 && angularGap(out,wrist(60,1))<=2) reached=frame;
            } else check(step < .001, "no jitter when sign changes");
            check(step <= Math.min(10,720.0/fps)+.001, "limit physical turn");
            check(Math.abs(r.residualDeg()-angularGap(out,wrist(t<ms(300)?0:60,1))) < .001,
                    "actual orientation residual");
            System.arraycopy(out,0,previous,0,4);
        }
        check(reached>first && (reached-first)*1000.0/fps < 110,"bounded wrist recovery");
        System.out.printf(Locale.ROOT,"wrist fps=%d maxTurnDeg=60.00->%.2f to2degMs=%.2f tipStepMm=%.2f%n",
                          fps,max,(reached-first)*1000.0/fps,200*Math.sin(Math.toRadians(max)*.5));
    }

    private static void rotationEdges() {
        PalmOrientation r=orientation();
        float[] out=wrist(30,1);
        check(!r.render(0,true,out) && angularGap(out,wrist(30,1)) < .001,"no invented first turn");
        check(r.observe(0,ms(1),true,wrist(179,1),0) && r.render(ms(1),true,out),"first valid turn");
        check(r.observe(1,ms(11),true,wrist(-179,1),0) && r.render(ms(11),true,out),"cross signed angle");
        check(angularGap(out,wrist(179,1)) < 2 && r.residualDeg() < 1,"short path over 180");
        check(!r.observe(2,ms(21),true,wrist(45,1),0),"reject isolated angle spike");
        check(r.render(ms(21),true,out) && angularGap(out,wrist(-179,1)) < 1,"no spike shown");
        check(!r.observe(3,ms(31),true,new float[4],0),"zero rotation");
        check(!r.observe(4,ms(41),true,new float[]{0,0,0,Float.NaN},0),"nonfinite rotation");
        check(!r.observe(5,ms(51),false,null,0),"invalid slot");
        check(!r.observe(6,ms(61),true,wrist(45,1),0),"old spike cannot confirm");
        check(!r.observe(6,ms(62),true,wrist(45,1),0),"duplicate cannot confirm");
        r.interrupt();
        check(!r.observe(7,ms(71),true,wrist(45,1),0),"break clears unconfirmed turn");
        check(r.observe(8,ms(81),true,wrist(46,-1),0),"consistent turn confirmed");
        float[] before=out.clone();
        check(r.render(ms(101),true,out) && angularGap(out,before)<=10.001,"long frame limit");
        before=out.clone();
        check(!r.render(ms(207),true,out) && Double.isNaN(r.residualDeg())
                && angularGap(out,before)<.001,"stale pose withheld");
        check(!r.render(ms(211),false,out),"hide");
        check(r.observe(9,ms(231),true,wrist(150,1),0) && r.render(ms(231),true,out)
                && angularGap(out,wrist(150,1))<.001,"hidden realignment");
    }

    private static void trace(boolean print) throws java.io.IOException {
        HandTrace t = new HandTrace(ms(100), 16);
        t.frame(ms(100), -1, false, false, Float.NaN);
        t.sample(ms(101), 0, true, true, true);
        t.frame(ms(112), 0, true, true, Float.NaN);
        t.sample(ms(134), 1, true, true, true);
        t.edge(ms(135), 1, Edge.PRESS);
        t.frame(ms(136), 1, true, true, 8.5f);
        t.sample(ms(167), 2, false, false, false);
        t.frame(ms(170), 2, false, true, 0);
        t.edge(ms(340), -1, Edge.CANCEL);
        t.frame(ms(340), 2, false, false, Float.NaN);
        check(t.finish(), "valid capture");
        java.io.StringWriter out = new java.io.StringWriter();
        t.writeCsv(out);
        if (print) System.out.print(out);
        HandTrace tiny = new HandTrace(0, 1);
        tiny.sample(1, 0, true, true, true);
        tiny.sample(2, 1, true, true, true);
        check(!tiny.finish(), "detect overflow");
        try {
            tiny.writeCsv(out);
            throw new AssertionError("truncated trace exported");
        } catch (IllegalStateException expected) {
            check(true, "discard truncated trace");
        }
    }

    public static void main(String[] args) throws java.io.IOException {
        boolean csv = args.length == 1 && "--trace".equals(args[0]);
        boolean plot = args.length == 1 && "--plot".equals(args[0]);
        trace(csv);
        if (csv) return;
        pinch();
        confirmation();
        heldAndLate();
        inbox();
        rotations();
        recovery();
        for (int fps : new int[]{72,90,120})
            for (int path=0; path<3; path++) gapTrial(fps,path,plot);
        recoveryDeadline();
        rotationEdges();
        for (int fps : new int[]{72,90,120}) rotationTrial(fps);
        System.out.println("Synthetic only. All distances in mm.");
        for (double lead : new double[]{0,.006,.012,.018})
            System.out.printf(Locale.ROOT, "static +/-0.8mm, lead=%.0f ms: RMS %.3f mm%n",
                              lead*1000, jitter(lead));
        System.out.println("input/display,phase,leadMs,rawStep,shownStep,rawMAE,shownMAE,overshoot,rawRev,shownRev");
        for (int hz : new int[]{30,45,60})
            for (int fps : new int[]{72,90,120})
                for (double phase : new double[]{0,.37})
                    for (double lead : new double[]{0,.006,.012,.018}) run(hz,fps,phase,lead,plot);
        check(jitter(.018) <= jitter(0) + 1e-6, "no noise amplification on alternating signal");
        double effect = predictionEffect(false, .012f);
        check(effect > 5 && effect <= 6.5, "0.36 m/s must enable bounded prediction");
        check(predictionEffect(false, .001f) == 0, "same-direction steps below noise floor");
        check(predictionEffect(true, .012f) == 0, "skipped deliveries invalidate velocity");
        System.out.printf(Locale.ROOT, "prediction control at 0.36 m/s: %.4f mm%n", effect);
        System.out.println("PASS checks=" + checks);
    }
}
