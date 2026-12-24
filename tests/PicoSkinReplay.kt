package hands

import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Transform
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.hand.HandJoint.Index
import kotlin.math.abs

private fun sampleAt(i: Int): HandInbox.Packet {
    val p = HandInbox.Packet()
    p.begin(i.toLong(), 20_000_000L * i)
    p.rootOk = true
    p.pinchReady = true
    p.pinch = if (i in 5..6) .95f else .05f
    val overlap = i in 4..8
    fun put(j: Index, x: Float, y: Float, z: Float, curl: Boolean = false) {
        val k = PicoHandInput.offset(j)
        val row = floatArrayOf(x+i*.002f,y,z,if (curl) .6f else 0f,0f,0f,if (curl) .8f else 1f)
        row.copyInto(p.stage,k)
    }
    val dx = if (overlap) .001f else .022f
    put(Index.PALM,0f,-.04f,.50f)
    // Vary a global axis even while the index and middle fingers overlap.
    val angle = Math.toRadians(i * 3.0) / 2
    val slot = PicoHandInput.offset(Index.PALM) + 3
    p.stage[slot + 1] = kotlin.math.sin(angle).toFloat()
    p.stage[slot + 3] = kotlin.math.cos(angle).toFloat()
    put(Index.INDEX_PROXIMAL,dx,0f,.48f)
    put(Index.INDEX_INTERMEDIATE,dx,.036f,.48f)
    put(Index.INDEX_DISTAL,dx,.059f,.48f)
    put(Index.INDEX_TIP,dx,.076f,.48f)
    put(Index.MIDDLE_PROXIMAL,0f,0f,.50f)
    put(Index.MIDDLE_INTERMEDIATE,0f,.040f,.50f,overlap)
    put(Index.MIDDLE_DISTAL,0f,if (overlap) .040f else .065f,if (overlap) .525f else .50f)
    put(Index.MIDDLE_TIP,0f,if (overlap) .040f else .083f,if (overlap) .543f else .50f)
    return p
}

private fun singleHand() {
    val id = floatArrayOf(0f,0f,0f,1f)
    val bone = PicoFingerRig.Bone(Index.MIDDLE_PROXIMAL,Index.MIDDLE_INTERMEDIATE,id,id)
    val rig = PicoFingerRig(arrayOf(bone),sampleAt(0),60_000_000,.007,.050)
    val guard = PicoMiddleGuard(doubleArrayOf(.036,.023,.017,.040,.025,.018),
        .2,.010,.014,18.0,55.0,20_000_000,65_000_000)
    val box = HandInbox(4)
    val edges = ArrayList<PinchGate.Edge>()
    var now = 0L
    var writes = 0
    var frames = 0
    var resets = 0
    var masked = 0
    var last = -1.0
    val wrist = PalmOrientation(.007,720.0,10.0,75.0,125_000_000)
    val stageRotation = FloatArray(4)
    var lastTurn = -1f
    val sink = object : PicoFingerSink(guard,rig,{
        check(abs(it[0]) < .001f)
        writes++
        true
    }) {
        override fun viewpointAt(arrivalNs: Long, xyz: DoubleArray): Boolean {
            xyz.fill(0.0)
            return arrivalNs != 260_000_000L
        }
        override fun invalidJoints(packet: HandInbox.Packet): Int =
            if (packet.seq == 12L) 1 shl Index.MIDDLE_TIP.ordinal else 0
        override fun sample(packet: HandInbox.Packet, continuous: Boolean,
                            middle: PicoMiddleGuard.Shape, reason: PicoMiddleGuard.Reason) {
            val slot = PicoHandInput.offset(Index.PALM) + 3
            check(wrist.observe(packet.seq, packet.arrivalNs, packet.rootOk, packet.stage, slot))
            if (packet.seq in 4L..8L) {
                check(reason == PicoMiddleGuard.Reason.OVERLAP && middle == PicoMiddleGuard.Shape.UNKNOWN)
                masked++
            }
            if (packet.seq == 11L || packet.seq == 15L) check(middle == PicoMiddleGuard.Shape.STRAIGHT)
            if (packet.seq == 12L || packet.seq == 13L) check(reason == PicoMiddleGuard.Reason.INVALID)
        }
        override fun breakHistory() { wrist.interrupt(); resets++ }
        override fun edge(edge: PinchGate.Edge, seq: Long, arrivalNs: Long) { edges.add(edge) }
        override fun present(palm: PalmPresentation, nowNs: Long, seq: Long, wrote: Boolean) {
            check(wrote == (palm.opacity() > 0))
            check(wrist.render(nowNs, palm.opacity() > 0, stageRotation) == wrote)
            if (wrote) {
                if (seq in 4L..8L) check(stageRotation[1] > lastTurn)
                lastTurn = stageRotation[1]
            }
            if (seq in 4L..8L) check(palm.x() > last)
            last = palm.x()
            frames++
        }
    }
    val driver = PicoHandDriver(box, { now },
        PicoPinchEvidence(.08,.02,.02,.2,.2,.4,.25,.75), PicoPinchEvidence.Mode.SYSTEM,
        PinchGate(.25f,.75f,60_000_000,160_000_000),
        PalmPresentation(0.0,0.0,.065,.04,.20,.008,.001),
        40_000_000,55_000_000,sink)
    for (i in 0..16) {
        val p = sampleAt(i)
        now = p.arrivalNs
        check(box.offer(p))
        driver.frame(false)
        now += 10_000_000L
        driver.frame(false)
    }
    driver.retire()
    check(frames == 34 && writes == 33 && resets == 1 && masked == 5)
    check(lastTurn in 0.39f..0.42f)
    check(edges == listOf(PinchGate.Edge.PRESS,PinchGate.Edge.RELEASE))
    println("PASS 17 observations, 34 scene ticks, 5 occlusions, independent pinch and palm")
}

/** Real SDK value types only. No live component, scene or renderer. */
fun main() {
    singleHand();
    val names = listOf("index", "wrist", "middle")
    val batch = RotationBatch(names, listOf("middle", "index"))
    val source = List(3) {
        Transform(Vector3(.02f*it,.1f,0f), Quat(0f,0f,0f,1f), Vector3(1f,2f,1f))
    }
    val input = floatArrayOf(0f,.6f,0f,.8f, 0f,0f,3f,4f)
    val result = checkNotNull(batch.compose(source,input))
    check(result[1] === source[1])
    check(abs(result[2].quaternion.y - .6f) < 1e-6f && abs(result[0].quaternion.z - .6f) < 1e-6f)
    check(source[0].quaternion.z == 0f && result[0].position == source[0].position)
    check(result[2].scale == source[2].scale)
    val reused = result[0]
    input[0] = Float.NaN
    val partial = checkNotNull(batch.compose(source,input))
    check(partial[2] === source[2] && partial[0] === reused)
    val next = source.toMutableList()
    next[0] = Transform(Vector3(.4f,.2f,.1f),source[0].quaternion,source[0].scale)
    check(checkNotNull(batch.compose(next,input))[0].position.x == .4f)
    check(batch.compose(next,FloatArray(8)) == null)
    check(batch.compose(emptyList(),input) == null && batch.compose(next,FloatArray(7)) == null)
    check(runCatching { RotationBatch(names,listOf("ring")) }.isFailure)
    check(runCatching { RotationBatch(names+names,listOf("index")) }.isFailure)
    check(runCatching { RotationBatch(names,listOf("index","index")) }.isFailure)
    println("PASS PICO 6.3.4 Kotlin batch mapping, invalid joint isolation and channel preservation")
}
