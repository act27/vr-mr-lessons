package hands;

import com.pico.spatial.tracking.hand.HandJoint;

/**
 * Single-hand scene-thread example. One owner, one tracking/space epoch.
 * Use a fresh instance on scene, hand source, target policy or space changes.
 * This class owns no Android permissions, game objects or PICO subscriptions.
 */
public final class PicoHandDriver {
    public interface Sink {
        /** Clear per-finger candidates and velocity history, without faking a release. */
        default void interrupted() {}
        /** Inspect real observations only. Never retain the reusable packet. */
        void measured(HandInbox.Packet packet, boolean continuous);
        /** Validate target, ownership and current game rules before acting. */
        void edge(PinchGate.Edge edge, long seq, long arrivalNs);
        /** acceptedSeq is the latest accepted palm, not proof of a displayed skin write. */
        void draw(PalmPresentation palm, long nowNs, long acceptedSeq);
    }

    private final HandInbox inbox;
    private final HandInbox.Packet[] batch;
    private final boolean[] accepted;
    private final PicoHandInput.Clock clock;
    private final PicoPinchEvidence evidence;
    private final PicoPinchEvidence.Mode mode;
    private final PinchGate gate;
    private final PalmPresentation palm;
    private final long maxQueueNs, velocityGapNs;
    private final Sink sink;
    private long lastTime;
    private boolean previousValid, active = true;

    public PicoHandDriver(HandInbox inbox, PicoHandInput.Clock clock, PicoPinchEvidence evidence,
                          PicoPinchEvidence.Mode mode, PinchGate gate, PalmPresentation palm,
                          long maxQueueNs, long velocityGapNs, Sink sink) {
        if (maxQueueNs <= 0 || velocityGapNs <= 0 || mode == null) {
            throw new IllegalArgumentException("Provide a mode and positive bounds");
        }
        if (!gate.acceptsDiscreteStates()) {
            throw new IllegalArgumentException("Discrete states require open < 0.5 < closed");
        }
        this.inbox = inbox;
        batch = inbox.newBatch();
        accepted = new boolean[batch.length];
        this.clock = clock;
        this.evidence = evidence;
        this.mode = mode;
        this.gate = gate;
        this.palm = palm;
        this.maxQueueNs = maxQueueNs;
        this.velocityGapNs = velocityGapNs;
        this.sink = sink;
    }

    private void emit(PinchGate.Edge edge, long seq, long time) {
        if (edge != PinchGate.Edge.NONE) sink.edge(edge, seq, time);
    }

    private void interrupt(long now) {
        previousValid = false;
        sink.interrupted();
        emit(gate.cancel(), -1, now);
    }

    /** Old callbacks must keep pointing at the retired inbox. */
    public void retire() {
        if (active) {
            active = false;
            interrupt(clock.nowNs());
        }
    }

    /** Run once per scene frame. No prediction for precision contact. */
    public void frame(boolean allowPrediction) {
        if (!active) return;
        int n = inbox.drain(batch);
        long now = clock.nowNs();
        boolean discard = n == HandInbox.LOST || (n > 0 && now - batch[0].arrivalNs > maxQueueNs);
        if (discard) {
            // Never replay old gestures after overflow or a scene stall.
            palm.discardThrough(n > 0 ? batch[n-1].seq : -1);
        } else {
            int k = PicoHandInput.offset(HandJoint.Index.PALM);
            for (int i = 0; i < n; i++) {
                HandInbox.Packet p = batch[i];
                accepted[i] = palm.observe(p.seq, p.arrivalNs, p.rootOk,
                        p.stage[k], p.stage[k+1], p.stage[k+2]);
            }
        }
        // A confirmed jump anywhere in the batch, a large accumulated step
        // or a recovery timeout vetoes edges, even if the model already faded.
        palm.render(now, allowPrediction);
        if (discard || palm.discontinuity()) {
            interrupt(now);
        } else {
            for (int i = 0; i < n && active; i++) {
                HandInbox.Packet p = batch[i];
                PicoPinchEvidence.State state = evidence.read(p, mode);
                boolean good = accepted[i] && state != PicoPinchEvidence.State.UNKNOWN;
                boolean continuous = previousValid && good && !palm.isCatchingUp() && p.arrivalNs > lastTime
                        && p.arrivalNs - lastTime <= velocityGapNs;
                if (accepted[i]) sink.measured(p, continuous);
                else sink.interrupted();
                previousValid = good && !palm.isCatchingUp();
                lastTime = p.arrivalNs;
                if (!active) return;
                // A genuine release may end an existing hold during a correction.
                // No fresh press or throw history while the displayed palm trails.
                boolean eligible = good && (!palm.isCatchingUp() || gate.isHeld());
                emit(gate.observe(p.seq, p.arrivalNs, eligible, state.value), p.seq, p.arrivalNs);
            }
        }
        if (!active) return;
        emit(gate.tick(now), -1, now);
        if (active) sink.draw(palm, now, palm.acceptedSeq());
    }
}
