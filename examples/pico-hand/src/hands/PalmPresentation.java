package hands;

/**
 * Visual-only palm translation, in meters in one fixed space. Single owner.
 * Observe on the scene thread before rendering. Do not use this pose for
 * gestures, throwing, collision sweeps or hit tests. No per-frame allocation.
 */
public final class PalmPresentation {
    /** How the visual target was produced, before host visibility and write checks. */
    public enum Mode { HIDDEN, FADE, HOLD, FOLLOW, PREDICT, CATCH_UP }

    /** Optional bounds for closing a small gap without a one-frame snap. */
    public static final class Recovery {
        private final double gap, speed, step, deadline;
        public Recovery(double gapSec, double maxSpeedMps, double maxStepM, double maxTimeSec) {
            if (!(gapSec > 0 && maxSpeedMps > 0 && maxStepM > 0 && maxTimeSec > 0
                    && Double.isFinite(gapSec + maxSpeedMps + maxStepM + maxTimeSec))) {
                throw new IllegalArgumentException("Invalid recovery bounds");
            }
            gap = gapSec;
            speed = maxSpeedMps;
            step = maxStepM;
            deadline = maxTimeSec;
        }
    }

    private final Recovery recovery;
    private boolean catchingUp;
    private long recoveryStart;
    private final double maxLead, maxOffset, continuity, fade, jump, follow, noise;
    private long seq = -1, lastPacket, lastGood, lastDraw;
    private long processed = -1, accepted = -1, displayed = -1;
    private boolean pendingJump, discontinuity, following;
    private double shownX, shownY, shownZ;
    private Mode mode = Mode.HIDDEN;
    private boolean ever, broken, suspect, drawing, relocating;
    private double px, py, pz, vx, vy, vz, sx, sy, sz, period;
    private double agreement;
    private long suspectAt;
    // Unpredicted reference for accumulated motion and recovery decisions.
    private double x, y, z, alpha;

    /**
     * maxLeadSec=0 disables extrapolation. followSec is the time constant of
     * display correction. continuitySec also bounds the age before fade-out.
     * noiseM is a stationary displacement floor, measured between samples.
     * Parameters must be calibrated per task. No values are SDK defaults.
     */
    public PalmPresentation(double maxLeadSec, double maxOffsetM, double continuitySec,
                            double fadeSec, double jumpM, double followSec, double noiseM) {
        this(maxLeadSec, maxOffsetM, continuitySec, fadeSec, jumpM, followSec, noiseM, null);
    }

    public PalmPresentation(double maxLeadSec, double maxOffsetM, double continuitySec,
                            double fadeSec, double jumpM, double followSec, double noiseM,
                            Recovery recovery) {
        if (recovery != null && recovery.step >= jumpM)
            throw new IllegalArgumentException("Recovery step must be smaller than jump distance");
        this.recovery = recovery;
        if (!(maxLeadSec >= 0 && maxOffsetM >= 0 && continuitySec > 0 && fadeSec > 0
                && jumpM > 0 && followSec > 0 && maxLeadSec < continuitySec && noiseM >= 0 && noiseM < jumpM
                && maxOffsetM < jumpM) || !Double.isFinite(maxLeadSec + maxOffsetM
                + continuitySec + fadeSec + jumpM + followSec)) {
            throw new IllegalArgumentException("Invalid display parameters");
        }
        maxLead = maxLeadSec;
        maxOffset = maxOffsetM;
        continuity = continuitySec;
        fade = fadeSec;
        jump = jumpM;
        follow = followSec;
        noise = noiseM;
    }

    public double x() { return shownX; }
    public double y() { return shownY; }
    public double z() { return shownZ; }
    public double opacity() { return alpha; }
    public boolean isRelocating() { return relocating; }
    public boolean isCatchingUp() { return catchingUp; }
    /** Latched for exactly one render, even if the prior hand was already invisible. */
    public boolean discontinuity() { return discontinuity; }
    /** Latest known drained packet, including rejected or expired packets. */
    public long processedSeq() { return processed; }
    public long acceptedSeq() { return accepted; }
    /** Last source contributing to the current visible target. A blend has no single pose age. */
    public long displaySeq() { return alpha > 0 ? displayed : -1; }
    public Mode displayMode() { return mode; }

    private static double length(double a, double b, double c) {
        return Math.sqrt(a * a + b * b + c * c);
    }

    /** Local monotonic arrival time, not a timestamp in an unknown SDK clock. */
    public boolean observe(long id, long arrivalNs, boolean usable,
                           float ax, float ay, float az) {
        if (id < 0 || id <= seq) return false;
        processed = id;
        if (seq >= 0 && arrivalNs <= lastPacket) {
            broken = true;
            suspect = false;
            return false;
        }
        boolean skipped = seq >= 0 && id != seq + 1;
        seq = id;
        lastPacket = arrivalNs;
        if (!usable || !Float.isFinite(ax) || !Float.isFinite(ay) || !Float.isFinite(az)) {
            broken = true;
            suspect = false;
            return false;
        }
        double dt = (arrivalNs - lastGood) * 1e-9;
        double dx = ax - px, dy = ay - py, dz = az - pz;
        boolean far = ever && length(dx, dy, dz) > jump;
        // A hidden model may still own an object. Confirm distant data with two
        // consecutive nearby observations, independently of fade duration.
        if (far && (skipped || !suspect || (arrivalNs - suspectAt) * 1e-9 > continuity
                || length(ax - sx, ay - sy, az - sz) > jump)) {
            sx = ax; sy = ay; sz = az;
            suspectAt = arrivalNs;
            suspect = broken = true;
            return false;
        }
        boolean gap = broken || skipped || dt > continuity || (recovery != null && dt > recovery.gap);
        if (recovery != null && ever && gap && !far && !catchingUp) {
            recoveryStart = arrivalNs;
            catchingUp = true;
        }
        boolean continuous = ever && !gap && !far && dt > 0;
        if (continuous) {
            // Project the preceding velocity onto the new one. No extrapolation
            // across reversal, onset, a single spike or small alternating noise.
            double distance = length(dx, dy, dz);
            double along = distance > noise
                    ? (dx*vx + dy*vy + dz*vz) * dt / (distance*distance) : 0;
            double signal = noise > 0 ? Math.min(1, Math.max(0, distance/noise - 1)) : 1;
            agreement = Math.max(0, Math.min(1, along)) * signal;
            vx = dx / dt; vy = dy / dt; vz = dz / dt;
            period = dt;
        } else {
            vx = vy = vz = period = agreement = 0;
        }
        pendingJump |= far;
        accepted = id;
        px = ax; py = ay; pz = az;
        lastGood = arrivalNs;
        ever = true;
        suspect = broken = false;
        return true;
    }

    /** Reject future cross-gap velocity, keep the current pose only until fade. */
    public void breakContinuity() {
        discardThrough(-1);
    }

    /** Use -1 when overflow prevents identifying the last discarded packet. */
    public void discardThrough(long lastDiscarded) {
        processed = lastDiscarded;
        broken = true;
        suspect = false;
        vx = vy = vz = period = agreement = 0;
    }

    /** Called on every visual tick, even without a new delivery. */
    public void render(long nowNs) {
        render(nowNs, true);
    }

    /** Disable prediction near a precision contact or when the SDK already predicts. */
    public void render(long nowNs, boolean allowPrediction) {
        if ((drawing && nowNs < lastDraw) || (seq >= 0 && nowNs < lastPacket)) {
            throw new IllegalArgumentException("Clock moved back");
        }
        double dt = drawing ? (nowNs - lastDraw) * 1e-9 : 0;
        drawing = true;
        lastDraw = nowNs;
        discontinuity = pendingJump;
        pendingJump = false;
        if (!ever) return;
        double age = (nowNs - lastGood) * 1e-9;

        // The old mesh may still be fading while the new baseline is known.
        // Advance the motion guard independently of opacity.
        double weight = -Math.expm1(-dt / follow);
        Mode next = advance(nowNs, dt, age, weight);
        if (discontinuity && alpha > 0) relocating = true;
        if (relocating || age > continuity) {
            double fadeTime = relocating ? dt : Math.min(dt, age - continuity);
            alpha = Math.max(0, alpha - fadeTime / fade);
            if (alpha == 0) relocating = false;
            mode = alpha > 0 ? Mode.FADE : Mode.HIDDEN;
            return;
        }
        if (next == Mode.HOLD) {
            mode = alpha > 0 ? Mode.HOLD : Mode.HIDDEN;
            return;
        }
        if (alpha == 0) {
            shownX = x; shownY = y; shownZ = z;
        } else {
            next = updateVisual(next, allowPrediction, age, dt, weight);
        }
        displayed = accepted;
        alpha = Math.min(1, alpha + dt / fade);
        mode = alpha > 0 ? next : Mode.HIDDEN;
    }

    private Mode advance(long nowNs, double dt, double age, double followWeight) {
        if (age > continuity) catchingUp = false;
        double distance = length(px - x, py - y, pz - z);
        if (discontinuity || (following && distance > jump)) {
            return rebase();
        }
        if (broken || age > continuity) return Mode.HOLD;
        if (recovery != null && !catchingUp && following && dt > recovery.gap
                && distance > recovery.step) {
            catchingUp = true;
            recoveryStart = nowNs;
        }
        double weight = following ? followWeight : 1;
        Mode path = Mode.FOLLOW;
        if (catchingUp) {
            path = Mode.CATCH_UP;
            double cap = Math.min(recovery.step, recovery.speed * dt);
            if (distance > 0) weight = Math.min(weight, cap / distance);
            if (distance * (1 - weight) <= .25 * recovery.step) {
                catchingUp = false;
            } else if ((nowNs - recoveryStart) * 1e-9 >= recovery.deadline) {
                // A very fast hand can escape a rate limiter. Stop pursuing it.
                return rebase();
            }
        }
        x += (px - x) * weight;
        y += (py - y) * weight;
        z += (pz - z) * weight;
        following = true;
        return weight > 0 ? path : Mode.HOLD;
    }

    // A predicted target (including the previous frame's offset) must never
    // cancel a grab. Only the displayed path sees extrapolation.
    private Mode updateVisual(Mode path, boolean predict, double age, double dt, double weight) {
        double lead = predict && path == Mode.FOLLOW
                ? Math.min(Math.min(maxLead, period), age) * agreement : 0;
        if (lead > 0) {
            double speed = length(vx, vy, vz);
            if (speed > 0) lead = Math.min(lead, maxOffset / speed);
        }
        double dx = px - shownX, dy = py - shownY, dz = pz - shownZ;
        double distance = length(dx + vx * lead, dy + vy * lead, dz + vz * lead);
        if (distance > jump && lead > 0) {
            lead = 0;
            distance = length(dx, dy, dz);
        }
        double cap = path == Mode.CATCH_UP ? Math.min(recovery.step, recovery.speed * dt) : jump;
        if (distance > cap) weight = Math.min(weight, cap / distance);
        shownX += (dx + vx * lead) * weight;
        shownY += (dy + vy * lead) * weight;
        shownZ += (dz + vz * lead) * weight;
        return lead > 0 ? Mode.PREDICT : path;
    }

    private Mode rebase() {
        discontinuity = following = true;
        catchingUp = false;
        vx = vy = vz = period = agreement = 0;
        x = px; y = py; z = pz;
        return broken ? Mode.HOLD : Mode.FOLLOW;
    }
}
