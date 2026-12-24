package hands

/**
 * Optional integration for PicoHandDriver. One hand, one tracking space.
 * Supply PicoSkinWriter::write as the write function, or a test double.
 * Subclasses implement the game's input validation, palm transform and trace.
 */
abstract class PicoFingerSink(
    private val guard: PicoMiddleGuard,
    private val rig: PicoFingerRig,
    private val write: (FloatArray) -> Boolean
) : PicoHandDriver.Sink {
    private val eye = DoubleArray(3)
    private val local = FloatArray(4 * rig.size())

    /** Fill xyz in Stage meters for this delivery, or return false if unavailable. */
    protected abstract fun viewpointAt(arrivalNs: Long, xyz: DoubleArray): Boolean

    /** Ignore UNKNOWN for decisions requiring the middle finger. Never retain packet. */
    protected abstract fun sample(
        packet: HandInbox.Packet,
        continuous: Boolean,
        middle: PicoMiddleGuard.Shape,
        reason: PicoMiddleGuard.Reason
    )

    /** Optionally reject individual suspect joints, using 1 shl index.ordinal. */
    protected open fun invalidJoints(packet: HandInbox.Packet): Int = 0

    /** Clear velocities and gesture candidates. Do not synthesize a release. */
    protected abstract fun breakHistory()

    /**
     * Apply root transform and visibility, and record the actual outcome.
     * seq is the last accepted palm. Log palm.displayMode() and displaySeq() separately.
     * A successful batch write alone does not prove that the mesh is visible.
     */
    protected abstract fun present(palm: PalmPresentation, nowNs: Long, seq: Long, wrote: Boolean)

    final override fun interrupted() {
        guard.interrupt()
        breakHistory()
    }

    final override fun measured(packet: HandInbox.Packet, continuous: Boolean) {
        val invalid = invalidJoints(packet)
        eye.fill(Double.NaN)
        val shape = if (viewpointAt(packet.arrivalNs, eye)) {
            guard.observe(packet, eye[0], eye[1], eye[2], invalid)
        } else {
            guard.interrupt()
            PicoMiddleGuard.Shape.UNKNOWN
        }
        rig.observe(packet, guard.mayWriteMiddle(packet.seq), invalid)
        sample(packet, continuous, shape, guard.reason())
    }

    final override fun draw(palm: PalmPresentation, nowNs: Long, acceptedSeq: Long) {
        rig.render(nowNs, local)
        val wrote = palm.opacity() > 0 && write(local)
        present(palm, nowNs, acceptedSeq, wrote)
    }

    // Implement edge() in the game, verifying intent against the current
    // target, focus, ownership, visibility and action generation.
}
