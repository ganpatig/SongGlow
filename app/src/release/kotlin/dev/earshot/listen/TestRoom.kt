package dev.earshot.listen

/** Stands in for the microphone in tests. Does nothing in the real app. */
internal object TestRoom {
    fun open(): Microphone? = null
}
