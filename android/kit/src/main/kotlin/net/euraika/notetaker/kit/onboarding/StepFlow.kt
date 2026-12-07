package net.euraika.notetaker.kit.onboarding

/**
 * The first run's steps in order. A step moves on only while it is the one showing, so two "done"s for the same step
 * (the permission prompt's return and its button) move one step, never two.
 */
class StepFlow<Step>(val steps: List<Step>, startingAt: Step? = null) {
    var index: Int = startingAt?.let { steps.indexOf(it) }?.takeIf { it >= 0 } ?: 0
        private set
    var finished: Boolean = false
        private set

    val count: Int get() = steps.size

    /** null once finished */
    val current: Step? get() = if (finished || index !in steps.indices) null else steps[index]

    /** True when it moved: on to the next step, or finished after the last one. */
    fun advance(from: Step): Boolean {
        if (current != from) return false
        if (index + 1 < steps.size) index += 1 else finished = true
        return true
    }
}
