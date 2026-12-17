package com.vkpdeveloper.ftw.link

/**
 * A pointer test (agent.pointer_test): when the person asks to see the Show
 * pointer's motions, an agent names some, or all, and the pointer plays each
 * as animation alone, nothing touched ([AgentPointer.demo]). Which names it
 * takes and where each plays live here, so they are tested without a phone.
 */
internal object AgentPointerTestRules {
    /** Every motion, in the order "all" plays them. */
    val MOTIONS = listOf(
        "travel", "tap", "long_press", "swipe", "scroll", "zigzag", "slider", "type", "pinch",
        "wait", "read", "miss", "done", "shortcut", "carry", "nav", "screenshot",
        "your_turn", "yield", "park", "colors",
    )

    /** Asks for every motion. */
    const val ALL = "all"

    /** Other words for a motion, as a person may say it. */
    private val ALIASES = mapOf(
        "move" to "travel", "glide" to "travel", "overshoot" to "travel", "settle" to "travel",
        "aim" to "tap", "reticle" to "tap", "ripple" to "tap", "click" to "tap",
        "longpress" to "long_press", "hold" to "long_press", "press" to "long_press",
        "trail" to "swipe", "fling" to "swipe",
        "edge" to "scroll", "arrow" to "scroll", "edge_arrow" to "scroll",
        "zig_zag" to "zigzag", "path" to "zigzag",
        "drag" to "slider", "set_value" to "slider", "grab" to "slider",
        "typing" to "type", "caret" to "type", "keys" to "type",
        "zoom" to "pinch", "two_fingers" to "pinch",
        "waiting" to "wait", "loading" to "wait", "halo" to "wait", "pulse" to "wait",
        "reading" to "read", "scan" to "read", "scan_line" to "read",
        "shake" to "miss", "fail" to "miss", "error" to "miss", "head_shake" to "miss",
        "check" to "done", "tick" to "done", "success" to "done",
        "open" to "shortcut", "open_app" to "shortcut", "arc" to "shortcut", "launch" to "shortcut",
        "copy" to "carry", "paste" to "carry", "chip" to "carry", "clipboard" to "carry",
        "back" to "nav", "home" to "nav",
        "shot" to "screenshot", "viewfinder" to "screenshot",
        "hand" to "your_turn", "handoff" to "your_turn", "turn" to "your_turn",
        "fade" to "yield", "touch" to "yield",
        "corner" to "park", "idle" to "park", "hide" to "park",
        "color" to "colors", "colour" to "colors", "colours" to "colors", "ghost" to "colors", "agents" to "colors",
    )

    /** Most names one test takes. */
    const val MAX_ASKED = 40

    /** What a test plays: [motions] in order, each once, and the names it doesn't know. */
    data class Picked(val motions: List<String>, val unknown: List<String>)

    /** [asked] as motions to play: "all" is every one, in order; a name said twice plays once. */
    fun pick(asked: List<String>): Picked {
        val motions = LinkedHashSet<String>()
        val unknown = LinkedHashSet<String>()
        for (raw in asked.take(MAX_ASKED)) {
            val name = normal(raw)
            if (name.isEmpty()) continue
            when {
                name == ALL -> motions += MOTIONS
                name in MOTIONS -> motions += name
                ALIASES[name] != null -> motions += ALIASES.getValue(name)
                else -> unknown += raw.trim().take(MAX_NAME)
            }
        }
        return Picked(motions.toList(), unknown.toList())
    }

    /** "Long press", "long-press" and "LONG_PRESS" are one name. */
    fun normal(name: String): String = name.trim().lowercase().replace(SEPARATORS, "_").trim('_')

    /**
     * A zigzag about (cx, cy) in screen pixels, [step] apart: five corners
     * across the screen and back, as x, y pairs for a drag's path.
     */
    fun zigzag(cx: Float, cy: Float, step: Float): FloatArray = floatArrayOf(
        cx - 2f * step, cy - 2f * step,
        cx + 2f * step, cy - step,
        cx - 2f * step, cy,
        cx + 2f * step, cy + step,
        cx - 2f * step, cy + 2f * step,
    )

    /** The distance motions are laid out by, in px: about a finger's width, and small enough to fit any screen. */
    fun unit(w: Int, h: Int, density: Float): Float = minOf(UNIT_DP * density, minOf(w, h) / 10f)

    private val SEPARATORS = Regex("[\\s\\-]+")
    private const val MAX_NAME = 30
    private const val UNIT_DP = 48f
}
