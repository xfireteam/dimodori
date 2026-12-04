package com.dimodori.app.ui.clips

/** Main-thread ownership fence: a late extractor result cannot resurrect a released player. */
internal class ClipPlaybackLease {
    var isReleased: Boolean = false
        private set

    fun mayAttach(resumed: Boolean, inPip: Boolean) = !isReleased && resumed && !inPip

    fun release(action: () -> Unit) {
        if (isReleased) return
        isReleased = true
        action()
    }
}
