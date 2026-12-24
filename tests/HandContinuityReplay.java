import com.pico.spatial.tracking.hand.HandJoint;
import hands.HandInbox;
import hands.PalmPresentation;
import hands.PicoHandDriver;
import hands.PicoHandInput;
import hands.PicoPinchEvidence;
import hands.PinchGate;
import java.util.Random;

/** Deterministic adversarial delivery replay with independent sinks. No device or trace data. */
public final class HandContinuityReplay implements PicoHandDriver.Sink {
    private static long ms(int n) { return n*1000000L; }
    private final HandInbox inbox = new HandInbox(6);
    private final HandInbox.Packet packet = new HandInbox.Packet();
    private final PinchGate gate = new PinchGate(.25f, .75f, ms(70), ms(180));
    private final PalmPresentation palm;
    private final PicoHandDriver driver;
    private final boolean predict;
    private long clock, measured = -1, drawn = -1, lastArrival;
    private int press, release, cancel, invalid, continuous, draws;
    private double lastX, maxStep;
    private boolean visible, held;
    private final StringBuilder log = new StringBuilder();

    private void check(boolean ok) {
        if (!ok) throw new AssertionError("time=" + clock + " frame=" + draws + " predict=" + predict);
    }

    private HandContinuityReplay(double fade, boolean allow) {
        predict = allow;
        palm = new PalmPresentation(allow ? .018 : 0, .014, .070, fade, .16, .007, .002,
               new PalmPresentation.Recovery(.050, 1.2, .015, .130));
        driver = new PicoHandDriver(inbox, () -> clock,
               new PicoPinchEvidence(.08, .02, .02, .2, .2, .4, .25, .75),
               PicoPinchEvidence.Mode.SYSTEM, gate, palm, ms(40), ms(65), this);
    }

    public void measured(HandInbox.Packet p, boolean valid) {
        check(p.seq > measured);
        if (valid) {
            check(p.arrivalNs - lastArrival <= ms(65));
            continuous++;
        }
        lastArrival = p.arrivalNs;
        measured = p.seq;
    }

    public void interrupted() { invalid++; }

    public void edge(PinchGate.Edge e, long seq, long time) {
        check((e == PinchGate.Edge.PRESS) != held);
        if (e == PinchGate.Edge.PRESS) press++;
        if (e == PinchGate.Edge.CANCEL) cancel++;
        if (e == PinchGate.Edge.RELEASE) release++;
        held = e == PinchGate.Edge.PRESS;
        log.append(e).append('/').append(seq).append('/').append(time).append(' ');
    }

    public void draw(PalmPresentation p, long time, long seq) {
        draws++;
        check(Double.isFinite(p.x()) && p.opacity() >= 0 && p.opacity() <= 1);
        check((p.opacity() > 0) == (p.displaySeq() >= 0));
        check(p.displaySeq() <= seq && seq >= drawn && p.acceptedSeq() == seq);
        drawn = seq;
        if (visible && p.opacity() > 0) {
            maxStep = Math.max(maxStep, Math.abs(p.x()-lastX));
            check(maxStep < .160001);
        }
        lastX = p.x();
        visible = p.opacity() > 0;
    }

    private void input(int time, int seq, float x, float strength, boolean ok) {
        packet.begin(seq, ms(time));
        int k = PicoHandInput.offset(HandJoint.Index.PALM);
        packet.stage[k] = x;
        packet.stage[k+1] = packet.stage[k+2] = 0;
        packet.rootOk = ok;
        packet.pinchReady = Float.isFinite(strength);
        packet.pinch = strength;
        inbox.offer(packet);
    }

    private void tick(int t) {
        clock = ms(t);
        log.setLength(0);
        driver.frame(predict);
        check(gate.isHeld() == held);
    }

    private void compare(HandContinuityReplay other) {
        check(held == other.held && gate.isArmed() == other.gate.isArmed());
        check(draws == other.draws && invalid == other.invalid && continuous == other.continuous);
        check(measured == other.measured && drawn == other.drawn);
        check(palm.discontinuity() == other.palm.discontinuity());
        check(palm.isCatchingUp() == other.palm.isCatchingUp());
        check(log.toString().contentEquals(other.log));
    }

    public static void main(String[] args) {
        HandContinuityReplay[] paths = new HandContinuityReplay[8];
        int i = 0;
        for (boolean allow : new boolean[]{false, true}) {
            for (double fade : new double[]{.012, .055, .110, .300})
                paths[i++] = new HandContinuityReplay(fade, allow);
        }
        int t = 0, seq = 0;
        float x = 0;
        Random random = new Random(12242026);
        // Identical batches for all paths. Include silence, stale packets, overflow,
        // invalid poses and one-off spikes alongside real changes of location.
        for (int frame = 0; frame < 100000; frame++) {
            int dt = 8+random.nextInt(13);
            if (random.nextInt(100) < 6) dt += random.nextInt(250);
            t += dt;
            int n = random.nextInt(100) < 60 ? 1 : random.nextInt(4);
            if (random.nextInt(200) == 0) n = 7;
            int offset = dt > 65 && random.nextBoolean() ? 50 : 0;
            for (int j = 0; j < n; j++) {
                float dx = (random.nextFloat()-.5f)*.05f;
                if (random.nextInt(100) < 4) dx *= 25;
                x = Math.max(-1, Math.min(1, x+dx));
                float sample = random.nextInt(100) < 3 ? x+.35f : x;
                float strength = random.nextInt(100) < 6 ? Float.NaN : (random.nextBoolean() ? .1f : .9f);
                boolean ok = random.nextInt(100) >= 9;
                for (HandContinuityReplay p : paths) p.input(t - offset - (n - 1 - j), seq, sample, strength, ok);
                seq++;
            }
            for (HandContinuityReplay p : paths) {
                p.tick(t);
                p.compare(paths[0]);
            }
        }
        HandContinuityReplay p = paths[0];
        p.check(p.press > 0 && p.release > 0 && p.cancel > 0);
        p.check(p.press - p.release - p.cancel == (p.held ? 1 : 0));
        System.out.printf("PASS visual invariance frames=%d configurations=%d packets=%d press=%d release=%d cancel=%d%n",
                p.draws,i,seq,p.press,p.release,p.cancel);
    }
}
