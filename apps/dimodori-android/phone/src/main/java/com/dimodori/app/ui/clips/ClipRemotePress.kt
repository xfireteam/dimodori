package com.dimodori.app.ui.clips

/** One complete physical press owns its release; repeats/inherited releases do nothing. */
internal class ClipRemotePress {
    private var pressed: Int? = null
    fun reset() { pressed = null }
    fun accepts(code: Int) = code in setOf(19, 20, 21, 22, 23, 66, 160, 85)
    fun event(code: Int, down: Boolean, repeat: Int = 0, cancelled: Boolean = false): Int? {
        if (!accepts(code)) return null
        if (cancelled) { pressed = null; return null }
        if (down) {
            if (repeat == 0 && pressed == null) pressed = code
            return null
        }
        val action = code.takeIf { pressed == code }
        pressed = null
        return action
    }
}
