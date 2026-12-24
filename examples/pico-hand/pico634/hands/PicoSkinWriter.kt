package hands

import com.pico.spatial.core.ecs.SkeletonPoseComponent
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Transform
import kotlin.math.sqrt

/**
 * One instance per skinned mesh. Create on the scene thread after the model
 * is ready. Discard the binding when the model, hierarchy or component changes.
 * Pass already retargeted rotations in the component's coordinate convention.
 */
class PicoSkinWriter(
    private val pose: SkeletonPoseComponent,
    controlledNames: List<String>
) {
    private val batch = RotationBatch(pose.getJointNames(), controlledNames)

    /** Call once after animation on the main thread. Check the returned status. */
    fun write(rotations: FloatArray): Boolean {
        val result = batch.compose(pose.getJointTransforms(), rotations) ?: return false
        return pose.setJointTransforms(result)
    }
}

/** Kept separate so geometry, order and fallback can be tested without an ECS. */
internal class RotationBatch(runtime: List<String>, controlled: List<String>) {
    private val count = runtime.size
    private val slots = IntArray(controlled.size)
    private val cached = arrayOfNulls<Transform>(controlled.size)
    private val output = ArrayList<Transform>(count)

    init {
        require(count > 0 && controlled.isNotEmpty() && controlled.distinct().size == controlled.size)
        for (i in controlled.indices) {
            val name = controlled[i]
            val k = runtime.indexOf(name)
            require(name.isNotBlank() && k >= 0 && runtime.lastIndexOf(name) == k) {
                "Missing or ambiguous joint $name"
            }
            slots[i] = k
        }
    }

    /**
     * Input xyzw follows controlled names, not SDK joint ordinals. Preserve
     * animation of unowned joints and every translation and scale. This list
     * is a scratch buffer for an immediate, synchronous batch setter only.
     */
    fun compose(current: List<Transform>, rotations: FloatArray): List<Transform>? {
        if (current.size != count || rotations.size != slots.size * 4) return null
        output.clear()
        for (i in 0 until count) output.add(current[i])
        var changed = false
        for (i in slots.indices) {
            val k = 4*i
            val x = rotations[k]
            val y = rotations[k+1]
            val z = rotations[k+2]
            val w = rotations[k+3]
            val norm = sqrt(x*x + y*y + z*z + w*w)
            if (!norm.isFinite() || norm < 1e-6f) continue
            val before = current[slots[i]]
            val old = cached[i]
            val q = old?.quaternion
            if (old == null || q == null || before.position != old.position || before.scale != old.scale ||
                q.x != x/norm || q.y != y/norm || q.z != z/norm || q.w != w/norm) {
                cached[i] = Transform(before.position, Quat(x/norm,y/norm,z/norm,w/norm), before.scale)
            }
            output[slots[i]] = checkNotNull(cached[i])
            changed = true
        }
        return if (changed) output else null
    }
}
