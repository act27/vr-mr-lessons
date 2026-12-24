package hands;

/**
 * Single owner, one instance per hand and tracking epoch. Use monotonic delivery
 * times in nanoseconds. Feed real observations only, never the visual hand.
 * An event describes intent, not permission to throw, hit or charge a player.
 */
public final class PinchGate {
    public enum Edge { NONE, PRESS, RELEASE, CANCEL }

    private final float open, closed;
    private final long maxGap, timeout, pressNs, releaseNs;
    private boolean candidate;
    private long since;
    private boolean armed, held, hasEvidence;
    private long lastSeq = -1, lastReliable, lastDecisive, clock = Long.MIN_VALUE;
    private long lastArrival = Long.MIN_VALUE;

    public PinchGate(float open, float closed, long maxGapNs, long timeoutNs) {
        this(open, closed, maxGapNs, timeoutNs, 0, 0);
    }

    /** Positive confirmation times require more than one reliable sample. */
    public PinchGate(float open, float closed, long maxGapNs, long timeoutNs,
                     long pressNs, long releaseNs) {
        if (pressNs < 0 || releaseNs < 0) throw new IllegalArgumentException("Negative duration");
        this.pressNs = pressNs;
        this.releaseNs = releaseNs;
        if (!(0 <= open && open < closed && closed <= 1)
                || maxGapNs <= 0 || timeoutNs < maxGapNs) {
            throw new IllegalArgumentException("Require 0 <= open < closed <= 1 and 0 < gap <= timeout");
        }
        this.open = open;
        this.closed = closed;
        this.maxGap = maxGapNs;
        this.timeout = timeoutNs;
    }

    public boolean isHeld() { return held; }
    public boolean isArmed() { return armed; }
    boolean acceptsDiscreteStates() { return open < .5f && closed > .5f; }

    /** Drain available observations in order first. Call even when the source stops. */
    public Edge tick(long nowNs) {
        if (nowNs < clock) throw new IllegalArgumentException("Clock moved back");
        clock = nowNs;
        if (hasEvidence && nowNs - lastReliable > maxGap) candidate = armed = false;
        // A stream of ambiguous middle-band values must not keep a stale grab alive.
        if (hasEvidence && nowNs - lastDecisive >= timeout) candidate = armed = false;
        if (held && nowNs - lastDecisive >= timeout) {
            candidate = false;
            held = false;
            armed = false;
            return Edge.CANCEL;
        }
        return Edge.NONE;
    }

    /**
     * Sequence is local, strictly increasing for new deliveries. Reject stale
     * sessions before this call. A gap invalidates new presses; only a prior
     * hold may resume, with the caller checking owner and target separately.
     */
    public Edge observe(long seq, long arrivalNs, boolean usable, float strength) {
        if (seq < 0 || seq <= lastSeq || arrivalNs < lastArrival) return Edge.NONE;
        lastArrival = arrivalNs;
        lastSeq = seq;
        // A producer may have entered before the last tick but published after it.
        // Never reverse timers or replay expired presses.
        if (arrivalNs < clock && clock - arrivalNs > maxGap) return Edge.NONE;
        Edge expired = arrivalNs >= clock ? tick(arrivalNs) : Edge.NONE;
        if (!usable || !(strength >= 0 && strength <= 1)) {
            candidate = armed = false;
            return expired;
        }
        if (!hasEvidence || strength <= open || strength >= closed) lastDecisive = arrivalNs;
        hasEvidence = true;
        lastReliable = arrivalNs;
        boolean opening = strength <= open && !armed;
        boolean closing = strength >= closed && armed && !held;
        if (!opening && !closing) {
            candidate = false;
            return expired;
        }
        if (!candidate) {
            since = arrivalNs;
            candidate = true;
        }
        if (arrivalNs - since < (opening ? releaseNs : pressNs)) return expired;
        candidate = false;
        armed = opening;
        if (closing) {
            held = true;
            return Edge.PRESS;
        }
        if (held) {
            held = false;
            return Edge.RELEASE;
        }
        return expired;
    }

    /** Retire this instance on focus loss, recenter, source change or queue overflow. */
    public Edge cancel() {
        boolean wasHeld = held;
        candidate = held = armed = hasEvidence = false;
        return wasHeld ? Edge.CANCEL : Edge.NONE;
    }
}
