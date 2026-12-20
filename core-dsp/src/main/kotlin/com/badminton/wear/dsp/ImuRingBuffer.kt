package com.badminton.wear.dsp

/**
 * Fixed-capacity, zero-allocation primitive ring buffer for 3-axis timestamped IMU samples.
 *
 * Capacity must be a power of two (default 64 samples = ~320 ms at 200 Hz).
 * All writes and reads operate directly on primitive arrays without boxing or object allocation.
 */
class ImuRingBuffer(val capacity: Int = 64) {
    init {
        require(capacity > 0 && (capacity and (capacity - 1)) == 0) {
            "ImuRingBuffer capacity must be a power of two, got $capacity"
        }
    }

    private val mask = capacity - 1
    private val timestampsNs = LongArray(capacity)
    private val xs = FloatArray(capacity)
    private val ys = FloatArray(capacity)
    private val zs = FloatArray(capacity)

    private var writeIndex = 0
    private var count = 0

    val size: Int
        get() = count

    val isEmpty: Boolean
        get() = count == 0

    fun push(timestampNs: Long, x: Float, y: Float, z: Float) {
        val idx = writeIndex and mask
        timestampsNs[idx] = timestampNs
        xs[idx] = x
        ys[idx] = y
        zs[idx] = z
        writeIndex = (writeIndex + 1) and mask
        if (count < capacity) {
            count++
        }
    }

    fun clear() {
        writeIndex = 0
        count = 0
    }

    /**
     * Converts chronological offset [chronologicalIndex] in `0 until size`
     * (0 = oldest retained sample, `size - 1` = newest sample) to raw array slot.
     */
    private fun slot(chronologicalIndex: Int): Int {
        val oldest = (writeIndex - count) and mask
        return (oldest + chronologicalIndex) and mask
    }

    fun timestampAt(chronologicalIndex: Int): Long = timestampsNs[slot(chronologicalIndex)]
    fun xAt(chronologicalIndex: Int): Float = xs[slot(chronologicalIndex)]
    fun yAt(chronologicalIndex: Int): Float = ys[slot(chronologicalIndex)]
    fun zAt(chronologicalIndex: Int): Float = zs[slot(chronologicalIndex)]

    fun latestTimestampNs(): Long = if (count == 0) 0L else timestampsNs[(writeIndex - 1) and mask]
    fun latestX(): Float = if (count == 0) 0f else xs[(writeIndex - 1) and mask]
    fun latestY(): Float = if (count == 0) 0f else ys[(writeIndex - 1) and mask]
    fun latestZ(): Float = if (count == 0) 0f else zs[(writeIndex - 1) and mask]
}
