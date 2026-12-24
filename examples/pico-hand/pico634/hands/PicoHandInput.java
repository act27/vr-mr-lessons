package hands;

import com.pico.spatial.core.math.Quat;
import com.pico.spatial.core.math.Vector3;
import com.pico.spatial.tracking.DataProvider;
import com.pico.spatial.tracking.hand.HandJoint;
import com.pico.spatial.tracking.hand.HandPinch;
import com.pico.spatial.tracking.hand.HandPose;
import com.pico.spatial.tracking.hand.HandTrackingData;
import java.util.List;

/** PICO Spatial SDK 6.3.4. One listener per hand, renewed at every tracking epoch. */
public final class PicoHandInput implements DataProvider.DataListener<HandTrackingData> {
    public interface Clock { long nowNs(); }
    private final boolean left;
    private final Clock clock;
    private final HandInbox inbox;
    private final HandTrace trace;
    private final float[] previousPoints;
    private final HandInbox.Packet scratch = new HandInbox.Packet();
    private long seq;

    public PicoHandInput(boolean left, Clock clock, HandInbox inbox, HandTrace trace) {
        if (HandJoint.Index.values().length * 7 != scratch.stage.length) {
            throw new IllegalStateException("Check SDK joint mapping");
        }
        this.left = left;
        this.clock = clock;
        this.inbox = inbox;
        this.trace = trace;
        previousPoints = trace == null ? null : new float[9];
        if (previousPoints != null) java.util.Arrays.fill(previousPoints, Float.NaN);
    }

    /** Ordinals are only used as scratch slots inside this build, never as rig indices. */
    public static int offset(HandJoint.Index index) { return 7 * index.ordinal(); }

    private boolean hasPoint(HandJoint.Index index) {
        int i = offset(index);
        return Float.isFinite(scratch.stage[i]) && Float.isFinite(scratch.stage[i+1])
                && Float.isFinite(scratch.stage[i+2]);
    }

    // Strict equality is diagnostic only. A motionless or quantized hand
    // can give the same positions. Never use these flags to suppress input.
    private HandTrace.Comparison compare(HandJoint.Index index, int start) {
        int k = offset(index);
        boolean valid = true, same = true;
        for (int j = 0; j < 3; ++j) {
            float next = scratch.stage[k+j], prev = previousPoints[start+j];
            valid &= Float.isFinite(next) && Float.isFinite(prev);
            same &= next == prev;
            previousPoints[start+j] = next;
        }
        if (!valid) return HandTrace.Comparison.UNKNOWN;
        return same ? HandTrace.Comparison.SAME : HandTrace.Comparison.CHANGED;
    }

    @Override public synchronized void onProvideData(HandTrackingData data) {
        long now = clock.nowNs();
        scratch.begin(seq++, now);
        HandPose pose = left ? data.getLeft() : data.getRight();
        HandPinch pinch = left ? data.getLeftPinch() : data.getRightPinch();
        if (pose != null) {
            List<HandJoint> joints = pose.getHandJoints();
            int seen = 0;
            for (int i = 0; i < joints.size(); i++) {
                HandJoint joint = joints.get(i);
                int k = offset(joint.getIndex());
                int bit = 1 << joint.getIndex().ordinal();
                if ((seen & bit) != 0) {
                    // Conflicting records for one slot invalidate only that joint.
                    java.util.Arrays.fill(scratch.stage, k, k + 7, Float.NaN);
                    continue;
                }
                seen |= bit;
                Vector3 p = joint.getPosition();
                Quat q = joint.getRotation();
                float[] a = scratch.stage;
                a[k] = p.getX(); a[k+1] = p.getY(); a[k+2] = p.getZ();
                a[k+3] = q.getX(); a[k+4] = q.getY(); a[k+5] = q.getZ(); a[k+6] = q.getW();
            }
            // Finite positions are a minimum diagnostic, not measured confidence.
            scratch.rootOk = hasPoint(HandJoint.Index.PALM);
            scratch.tipsOk = hasPoint(HandJoint.Index.THUMB_TIP) && hasPoint(HandJoint.Index.INDEX_TIP);
        }
        if (pinch != null && pinch.isReady()) {
            scratch.pinchReady = true;
            scratch.pinch = pinch.getPinchValue();
        }
        if (trace != null) {
            trace.sample(now, scratch.seq, scratch.rootOk, scratch.tipsOk, scratch.pinchReady,
                    compare(HandJoint.Index.PALM, 0), compare(HandJoint.Index.INDEX_TIP, 3),
                    compare(HandJoint.Index.MIDDLE_TIP, 6));
        }
        inbox.offer(scratch); // overflow is signaled to the consumer via HandInbox.LOST
    }
}
