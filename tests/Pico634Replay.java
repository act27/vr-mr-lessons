import com.pico.spatial.core.math.Quat;
import com.pico.spatial.core.math.Vector3;
import com.pico.spatial.tracking.hand.HandJoint;
import com.pico.spatial.tracking.hand.HandPinch;
import com.pico.spatial.tracking.hand.HandPose;
import com.pico.spatial.tracking.hand.HandTrackingData;
import com.pico.spatial.tracking.hand.PinchPose;
import hands.HandInbox;
import hands.HandTrace;
import hands.PalmPresentation;
import hands.PinchGate;
import hands.PicoHandDriver;
import hands.PicoHandInput;
import hands.PicoPinchEvidence;
import hands.PicoPinchEvidence.Mode;
import hands.PicoPinchEvidence.State;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.ArrayList;
import java.util.Collections;

/** Uses SDK value classes with fabricated samples, no live service or hardware. */
public final class Pico634Replay {
    private static HandPose make(HandJoint.Index bad) throws Throwable {
        return make(bad, null);
    }

    private static HandPose make(HandJoint.Index bad, HandJoint.Index duplicate) throws Throwable {
        return make(bad, duplicate, -1);
    }

    private static HandPose make(HandJoint.Index bad, HandJoint.Index duplicate, int frame) throws Throwable {
        ArrayList<HandJoint> list = new ArrayList<>();
        for (HandJoint.Index j : HandJoint.Index.values()) {
            if (j == bad) continue;
            float x = j == HandJoint.Index.PALM ? .123f : .456f;
            if (frame >= 4 && j == HandJoint.Index.PALM) x = .163f;
            if (frame >= 0 && j == HandJoint.Index.INDEX_TIP) x = .42f + frame*.001f;
            list.add(new HandJoint(new Vector3(x, .2f, .3f), new Quat(0f,0f,0f,1f), j));
        }
        Collections.reverse(list);
        if (duplicate != null) {
            list.add(new HandJoint(new Vector3(.5f,0,0), new Quat(0,0,1,0), duplicate));
            list.add(new HandJoint(new Vector3(.6f,0,0), new Quat(0,0,0,1), duplicate));
        }
        // Select just the public List constructor. The unrelated overload's
        // Android-only extension types are absent from a desktop JVM.
        return (HandPose) MethodHandles.publicLookup().findConstructor(
                HandPose.class, MethodType.methodType(void.class, List.class)).invoke(list);
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    private static void evidence(float size) {
        float width = .08f*size, segment = .02f*size;
        PicoPinchEvidence rules = new PicoPinchEvidence(width, segment, segment, .25,
                .20, .45, .3, .75);
        HandInbox.Packet p = new HandInbox.Packet();
        p.rootOk = p.tipsOk = p.pinchReady = true;
        p.pinch = .92f;
        int thumb = PicoHandInput.offset(HandJoint.Index.THUMB_TIP);
        int index = PicoHandInput.offset(HandJoint.Index.INDEX_TIP);
        int base = PicoHandInput.offset(HandJoint.Index.INDEX_DISTAL);
        int other = PicoHandInput.offset(HandJoint.Index.THUMB_DISTAL);
        for (int k : new int[]{thumb,index,base,other}) {
            p.stage[k] = 0;
            p.stage[k+1] = 0;
            p.stage[k+2] = .2f;
        }
        p.stage[base+1] = p.stage[other+1] = -segment;
        p.stage[index] = p.stage[base] = width*.1f;
        check(rules.read(p, Mode.REQUIRE_BOTH) == State.CLOSED);
        p.stage[index] = width*1.5f; // finite point, implausibly stretched last bone
        check(rules.read(p, Mode.REQUIRE_BOTH) == State.UNKNOWN);
        check(rules.read(p, Mode.SYSTEM) == State.CLOSED);
        p.stage[index] = p.stage[base] = width*.6f;
        check(rules.read(p, Mode.REQUIRE_BOTH) == State.UNKNOWN);
        p.pinch = .05f;
        check(rules.read(p, Mode.REQUIRE_BOTH) == State.OPEN);
        p.pinchReady = false;
        check(rules.read(p, Mode.REQUIRE_BOTH) == State.UNKNOWN);
        check(rules.read(p, Mode.GEOMETRY) == State.OPEN);
        p.rootOk = false;
        check(rules.read(p, Mode.GEOMETRY) == State.UNKNOWN);
    }

    private static final class Probe implements PicoHandDriver.Sink {
        final HandInbox box = new HandInbox(6);
        final PinchGate gate = new PinchGate(.25f, .75f, ms(70), ms(180));
        final PalmPresentation palm;
        final PicoHandDriver driver;
        final ArrayList<String> edges = new ArrayList<>();
        final HandTrace trace = new HandTrace(0, 200);
        int nextId, interrupts;
        long time, measured = -1, drawn = -1;
        boolean continuous;

        Probe(double fade) {
            palm = new PalmPresentation(.018, .014, .070, fade, .16, .007, .002,
                    new PalmPresentation.Recovery(.050, 1.2, .015, .130));
            driver = new PicoHandDriver(box, () -> time,
                    new PicoPinchEvidence(.08, .02, .02, .2, .2, .4, .25, .75),
                    Mode.SYSTEM, gate, palm, ms(40), ms(65), this);
            for (int i = 0; i <= 20; ++i) {
                put(10*i, 0, i >= 19);
                frame(10*i);
            }
            check(gate.isHeld() && palm.opacity() == 1);
        }

        public void measured(HandInbox.Packet p, boolean validHistory) {
            measured = p.seq;
            continuous = validHistory;
        }
        public void interrupted() { ++interrupts; continuous = false; }
        public void edge(PinchGate.Edge e, long seq, long t) {
            edges.add(e + "@" + t/1000000);
            trace.edge(time, seq, e);
        }
        public void draw(PalmPresentation p, long t, long seq) {
            drawn = seq;
            boolean visible = p.opacity() > 0;
            trace.frame(t, p, visible, visible, visible && t == ms(220) ? 0 : Float.NaN);
        }
        void put(int t, float x, boolean closed) {
            HandInbox.Packet p = new HandInbox.Packet();
            p.begin(nextId++, ms(t));
            int k = PicoHandInput.offset(HandJoint.Index.PALM);
            p.stage[k] = x;
            p.stage[k+1] = p.stage[k+2] = 0;
            p.rootOk = p.pinchReady = true;
            p.pinch = closed ? .9f : .1f;
            trace.sample(p.arrivalNs, p.seq, true, false, true);
            check(box.offer(p));
        }
        void frame(int t) { time = ms(t); driver.frame(false); }
    }

    private static long ms(int t) { return t * 1000000L; }

    private static void fadingMatrix() {
        for (int gap : new int[]{90, 140, 190}) {
            for (boolean closed : new boolean[]{false, true}) {
                for (boolean far : new boolean[]{false, true}) {
                    List<String> expected = new ArrayList<>();
                    expected.add("PRESS@190");
                    if (gap >= 180) expected.add("CANCEL@380");
                    else if (far) expected.add("CANCEL@" + (210 + gap));
                    else if (!closed) expected.add("RELEASE@" + (200 + gap));
                    for (double fade : new double[]{.055, .110}) {
                        Probe r = new Probe(fade);
                        int back = 200 + gap;
                        for (int t = 210; t < back; t += 10) r.frame(t);
                        if (gap == 140) check((r.palm.opacity() == 0) == (fade == .055));
                        for (int t = back; t <= back + 10; t += 10) {
                            r.put(t, far ? .30f : .01f, closed);
                            r.frame(t);
                            if (t == back && far) {
                                check(r.palm.acceptedSeq() == 20 && !r.continuous);
                                check(r.gate.isHeld() == (gap < 180));
                            }
                        }
                        check(r.edges.equals(expected));
                        check(r.gate.isHeld() == (gap < 180 && !far && closed));
                        check(r.palm.discontinuity() == far);
                        if (far) {
                            check(r.interrupts == 2 && r.measured == 20);
                            // Closed at the new location cannot restore the old hold.
                            r.put(back + 20, .30f, true);
                            r.frame(back + 20);
                            check(!r.continuous && !r.gate.isHeld() && r.edges.equals(expected));
                        }
                    }
                }
            }
        }
    }

    private static void predictionCannotCancel() {
        for (boolean predict : new boolean[]{false, true}) {
            Probe r = new Probe(.055);
            for (int i = 1; i <= 20; ++i) {
                int at = 200 + i * 20;
                r.put(at, .020f * i, true);
                r.time = ms(at);
                r.driver.frame(predict);
                r.time = ms(at + 15);
                r.driver.frame(predict);
            }
            check((r.palm.displayMode() == PalmPresentation.Mode.PREDICT) == predict);
            double before = r.palm.x();
            if (predict) check(before - .25 > .16);
            // True reversal is 150 mm. Only the old predicted offset exceeds 160 mm.
            r.put(630, .25f, true);
            r.time = ms(630);
            r.driver.frame(predict);
            check(!r.palm.discontinuity() && r.gate.isHeld() && r.edges.size() == 1);
            check(Math.abs(r.palm.x() - before) <= .16);
            r.put(640, .25f, false);
            r.frame(640);
            check(r.edges.equals(java.util.Arrays.asList("PRESS@190", "RELEASE@640")));
        }
    }

    private static void batchTrace(boolean print) throws java.io.IOException {
        Probe r = new Probe(.055);
        r.put(210, .005f, true);
        r.put(215, .35f, false);
        r.frame(220);
        check(r.measured == 21 && r.drawn == 21 && r.palm.processedSeq() == 22);
        check(r.palm.displaySeq() == 20 && r.palm.displayMode() == PalmPresentation.Mode.HOLD);
        check(r.gate.isHeld() && r.interrupts == 1);
        check(r.trace.finish());
        java.io.StringWriter out = new java.io.StringWriter();
        r.trace.writeCsv(out);
        check(out.toString().contains("220000000,frame,21,,,,1,1,0.0,22,20,HOLD"));
        if (print) System.out.print(out);

        Probe reverse = new Probe(.055);
        reverse.put(210, .35f, false);
        reverse.put(215, .005f, true);
        reverse.frame(220);
        check(reverse.gate.isHeld() && !reverse.continuous);
        check(reverse.drawn == 22 && reverse.palm.displaySeq() == 22);
        reverse.put(230, .006f, false);
        reverse.put(235, .007f, true);
        reverse.frame(280);
        check(reverse.palm.processedSeq() == 24 && reverse.drawn == 22);
        check(reverse.edges.equals(java.util.Arrays.asList("PRESS@190", "CANCEL@280")));

        Probe jump = new Probe(.055);
        jump.put(210, .01f, false);
        jump.put(215, .35f, false);
        jump.put(220, .36f, false);
        jump.put(225, .37f, true);
        jump.frame(230);
        check(jump.edges.equals(java.util.Arrays.asList("PRESS@190", "CANCEL@230")));
        check(jump.palm.discontinuity() && jump.palm.displaySeq() == 20 && jump.drawn == 24);
    }

    private static void accumulatedJump() {
        HandInbox box = new HandInbox(4);
        long[] now = {0};
        PicoHandInput.Clock clock = () -> now[0] * 1000000;
        PicoPinchEvidence rules = new PicoPinchEvidence(.08, .02, .02, .2, .2, .4, .25, .75);
        PinchGate gate = new PinchGate(.25f, .75f, 60000000, 160000000);
        PalmPresentation palm = new PalmPresentation(0, 0, .070, .030, .15, .008, .001);
        int[] resets = {0};
        PicoHandDriver.Sink sink = new PicoHandDriver.Sink() {
            public void measured(HandInbox.Packet p, boolean continuous) {}
            public void interrupted() { resets[0]++; }
            public void edge(PinchGate.Edge e, long seq, long t) { throw new AssertionError(e); }
            public void draw(PalmPresentation p, long t, long seq) {}
        };
        try {
            new PicoHandDriver(box, clock, rules, Mode.SYSTEM,
                    new PinchGate(.5f,.8f,60000000,160000000), palm,40000000,55000000,sink);
            throw new AssertionError("ambiguous middle state would qualify as open");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("0.5"));
        }
        PicoHandDriver driver = new PicoHandDriver(box, clock, rules, Mode.SYSTEM, gate,
                palm, 40000000, 55000000, sink);
        int k = PicoHandInput.offset(HandJoint.Index.PALM);
        HandInbox.Packet p = new HandInbox.Packet();
        for (int i = 0; i <= 7; i++) {
            now[0] = i*10;
            p.begin(i,clock.nowNs());
            p.rootOk = p.pinchReady = true;
            p.pinch = i < 6 ? .1f : .95f;
            p.stage[k] = i < 5 ? 0 : .09f*(i-4);
            p.stage[k+1] = p.stage[k+2] = 0;
            check(box.offer(p));
            if (i <= 4 || i == 7) driver.frame(false);
        }
        check(palm.discontinuity() && resets[0] == 1 && !gate.isArmed());
        check(palm.isRelocating() || palm.opacity() == 0);
    }

    private static void catchUpEdges(boolean startHeld) {
        HandInbox box = new HandInbox(4);
        long[] time = {0};
        PicoPinchEvidence rules = new PicoPinchEvidence(.08, .02, .02, .2, .2, .4, .25, .75);
        PinchGate gate = new PinchGate(.25f, .75f, 70000000, 180000000);
        PalmPresentation palm = new PalmPresentation(.012, .014, .070, .055, .16, .007, .002,
                new PalmPresentation.Recovery(.050,1.2,.015,.130));
        ArrayList<PinchGate.Edge> edges = new ArrayList<>();
        PicoHandDriver d = new PicoHandDriver(box, () -> time[0], rules, Mode.SYSTEM,
                gate,palm,40000000,65000000,new PicoHandDriver.Sink() {
                    public void measured(HandInbox.Packet p, boolean continuous) {
                        if (palm.isCatchingUp()) check(!continuous);
                    }
                    public void edge(PinchGate.Edge e, long seq, long t) { edges.add(e); }
                    public void draw(PalmPresentation p, long t, long seq) {}
                });
        int k = PicoHandInput.offset(HandJoint.Index.PALM);
        HandInbox.Packet p = new HandInbox.Packet();
        for (int i = 0; i <= 25; i++) {
            time[0] = i*10000000L;
            if (i >= 9 && i <= 13) {
                d.frame(true);
                continue;
            }
            p.begin(i,time[0]);
            p.rootOk = p.pinchReady = true;
            // Either a new pinch or a real release during catch-up.
            p.pinch = (startHeld && i >= 7 && i <= 8) || (!startHeld && i >= 14 && i <= 22)
                    || i == 25 ? .95f : .05f;
            p.stage[k] = i < 9 ? 0 : .08f;
            p.stage[k+1] = p.stage[k+2] = 0;
            check(box.offer(p));
            d.frame(true);
            if (i == 14) check(palm.isCatchingUp() && !gate.isHeld());
            if (i == 22) check(!palm.isCatchingUp() && edges.size() == (startHeld ? 2 : 0));
        }
        if (startHeld) check(edges.equals(java.util.Arrays.asList(PinchGate.Edge.PRESS,
                PinchGate.Edge.RELEASE,PinchGate.Edge.PRESS)));
        else check(edges.equals(java.util.Arrays.asList(PinchGate.Edge.PRESS)));
    }

    private static void driver() throws Throwable {
        HandInbox box = new HandInbox(3);
        long[] now = {0};
        PicoHandInput.Clock clock = () -> now[0] * 1000000;
        PicoHandInput listener = new PicoHandInput(true, clock, box, null);
        PicoPinchEvidence rules = new PicoPinchEvidence(.08, .02, .02, .2, .2, .4, .25, .75);
        PinchGate gate = new PinchGate(.25f, .75f, 60000000, 160000000);
        PalmPresentation palm = new PalmPresentation(.01, .015, .065, .04, .20, .008, .001);
        ArrayList<PinchGate.Edge> edges = new ArrayList<>();
        int[] metrics = new int[3];
        PicoHandDriver driver = new PicoHandDriver(box, clock, rules, Mode.SYSTEM, gate,
                palm, 40000000, 55000000, new PicoHandDriver.Sink() {
                    public void measured(HandInbox.Packet p, boolean continuous) {
                        metrics[0]++;
                        if (!continuous) metrics[1]++;
                    }
                    public void edge(PinchGate.Edge e, long seq, long t) { edges.add(e); }
                    public void draw(PalmPresentation p, long t, long seq) { metrics[2]++; }
                });
        PinchPose tip = new PinchPose(new Vector3(0,0,0), new Quat(0,0,0,1));
        HandTrackingData open = new HandTrackingData(make(null), null, 0,
                new HandPinch(tip, .1f, true), null, null, null);
        HandTrackingData closed = new HandTrackingData(make(null), null, 1,
                new HandPinch(tip, .9f, true), null, null, null);
        HandTrackingData lost = new HandTrackingData(null, null, 2, null, null, null, null);
        listener.onProvideData(open);
        now[0] = 5;
        listener.onProvideData(closed);
        now[0] = 10;
        listener.onProvideData(open);
        driver.frame(false);
        check(edges.equals(java.util.Arrays.asList(PinchGate.Edge.PRESS, PinchGate.Edge.RELEASE)));
        now[0] = 20;
        listener.onProvideData(closed);
        driver.frame(true);
        now[0] = 30;
        listener.onProvideData(lost);
        driver.frame(true);
        now[0] = 55;
        driver.frame(true);
        check(gate.isHeld() && metrics[2] == 4 && metrics[0] == 4);
        now[0] = 60;
        listener.onProvideData(closed);
        driver.frame(true);
        check(edges.size() == 3 && metrics[1] == 2);
        now[0] = 70;
        listener.onProvideData(open);
        now[0] = 130;
        driver.frame(true);
        check(edges.get(3) == PinchGate.Edge.CANCEL && !gate.isHeld());
        for (int i = 0; i < 4; i++) {
            now[0] += 2;
            listener.onProvideData(i % 2 == 0 ? open : closed);
        }
        driver.frame(true);
        check(edges.size() == 4);
        now[0] = 150;
        listener.onProvideData(closed);
        driver.frame(true);
        check(!gate.isHeld());
        driver.retire();
        int before = metrics[2];
        listener.onProvideData(open);
        driver.frame(true);
        check(before == metrics[2] && edges.size() == 4);
    }

    private static void positionTrace() throws Throwable {
        HandTrace trace = new HandTrace(0, 20);
        HandInbox box = new HandInbox(2);
        HandInbox.Packet[] result = box.newBatch();
        long[] time = {0};
        PicoHandInput listener = new PicoHandInput(true, () -> time[0], box, trace);
        for (int i = 0; i <= 6; ++i) {
            time[0] = i * 10000000L;
            HandPose pose = make(i == 2 ? HandJoint.Index.MIDDLE_TIP : null, null, i);
            listener.onProvideData(new HandTrackingData(pose, null, i, null, null, null, null));
            check(box.drain(result) == 1 && result[0].seq == i && result[0].tipsOk);
            trace.frame(time[0], i, true, true, i == 0 ? Float.NaN : i == 4 ? 40 : 0);
        }
        check(trace.finish());
        java.io.StringWriter out = new java.io.StringWriter();
        trace.writeCsv(out);
        String csv = out.toString();
        check(csv.contains("10000000,sample,1,1,1,0,,,,1,0,1\n"));
        check(csv.contains("30000000,sample,3,1,1,0,,,,1,0,\n"));
        check(csv.contains("40000000,sample,4,1,1,0,,,,0,0,1\n"));
        System.out.print(csv);
    }

    public static void main(String[] args) throws Throwable {
        if (args.length == 1 && "--trace".equals(args[0])) {
            positionTrace();
            return;
        }
        boolean path = args.length == 1 && "--path-trace".equals(args[0]);
        batchTrace(path);
        if (path) return;
        fadingMatrix();
        predictionCannotCancel();
        driver();
        accumulatedJump();
        catchUpEdges(true);
        catchUpEdges(false);
        for (float scale : new float[]{.7f, 1, 1.3f}) evidence(scale);
        HandInbox left = new HandInbox(4), right = new HandInbox(4);
        long[] now = {1000};
        PicoHandInput a = new PicoHandInput(true, () -> now[0], left, null);
        PicoHandInput b = new PicoHandInput(false, () -> now[0], right, null);
        PinchPose point = new PinchPose(new Vector3(0f,0f,0f), new Quat(0f,0f,0f,1f));
        HandPinch ready = new HandPinch(point, .88f, true);
        HandPinch unavailable = new HandPinch(point, .99f, false);
        HandTrackingData[] data = {
            new HandTrackingData(make(null), null, 1, ready, null, null, null),
            new HandTrackingData(make(HandJoint.Index.INDEX_TIP), make(null), 2, unavailable, ready, null, null),
            new HandTrackingData(null, make(HandJoint.Index.LITTLE_TIP), 3, null, null, null, null),
            new HandTrackingData(make(null), make(HandJoint.Index.PALM), 4, null, ready, null, null)
        };
        for (HandTrackingData d : data) {
            a.onProvideData(d);
            b.onProvideData(d);
            now[0] += 1000;
        }
        HandInbox.Packet[] l = left.newBatch(), r = right.newBatch();
        check(left.drain(l) == 4 && right.drain(r) == 4);
        int palm = PicoHandInput.offset(HandJoint.Index.PALM);
        check(l[0].stage[palm] == .123f && l[0].stage[palm+6] == 1f);
        check(l[0].rootOk && l[0].tipsOk && l[0].pinchReady && l[0].pinch == .88f);
        check(!r[0].rootOk && !r[0].tipsOk && !r[0].pinchReady);
        check(l[1].rootOk && !l[1].tipsOk && !l[1].pinchReady && Float.isNaN(l[1].pinch));
        check(r[1].rootOk && r[1].pinchReady && r[1].arrivalNs == 2000);
        check(Float.isNaN(l[2].stage[palm]) && !l[2].rootOk);
        check(r[2].rootOk && r[2].tipsOk && !r[2].pinchReady);
        check(!r[3].rootOk && r[3].pinchReady && r[3].seq == 3);
        // A duplicate sample must invalidate only the conflicting joint, even
        // when a third entry appears valid. Its next clean packet may recover.
        a.onProvideData(new HandTrackingData(make(null, HandJoint.Index.INDEX_TIP), null, 5,
                ready, null, null, null));
        now[0] += 1000;
        a.onProvideData(new HandTrackingData(make(null, HandJoint.Index.PALM), null, 6,
                ready, null, null, null));
        now[0] += 1000;
        a.onProvideData(data[0]);
        check(left.drain(l) == 3);
        check(l[0].rootOk && !l[0].tipsOk && l[0].pinchReady);
        check(!l[1].rootOk && l[1].tipsOk && l[1].pinchReady);
        int index = PicoHandInput.offset(HandJoint.Index.INDEX_TIP);
        for (int c = 0; c < 7; ++c) {
            check(Float.isNaN(l[0].stage[index+c]) && Float.isNaN(l[1].stage[palm+c]));
            check(Float.isFinite(l[2].stage[index+c]) && Float.isFinite(l[2].stage[palm+c]));
        }
        check(l[2].rootOk && l[2].tipsOk && l[2].seq == 6);
        System.out.println("PASS PICO 6.3.4 synthetic delivery, no runtime or headset");
    }
}
