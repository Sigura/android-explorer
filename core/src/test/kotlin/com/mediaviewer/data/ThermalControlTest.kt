package com.mediaviewer.data

import com.mediaviewer.data.fs.FileOperations
import com.mediaviewer.data.fs.Heat
import com.mediaviewer.data.fs.ThermalControl
import com.mediaviewer.data.fs.ThermalSource
import com.mediaviewer.data.fs.TokenBucket
import com.mediaviewer.data.fs.Volumes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalControlTest {
    private var now = 0L
    private val control = ThermalControl { now }
    private val mb = 1L shl 20

    /** A SATA disk whose limit is 60 °C: slowed down from 55, faster again below 50. */
    private fun disk(c: Float) = Heat("sda", c, warn = 55f, limit = 60f, cool = 50f)

    private fun poll(c: Float?, speed: Long? = 100 * mb) = control.step("/media/u/disk", c?.let(::disk), speed).also { now += 5000 }

    @Test
    fun `a cool drive runs at full speed`() {
        assertNull(poll(40f))
        assertNull(poll(54f))
    }

    @Test
    fun `a drive without a sensor is never slowed down`() {
        assertNull(poll(null))
    }

    @Test
    fun `near its limit the cap goes below the speed it ran at, and down a step for each rise`() {
        val first = poll(55f)!!
        assertEquals(100 * mb, first.normal)
        assertEquals(60 * mb, first.cap)
        assertEquals(36 * mb, poll(56f, speed = 60 * mb)!!.cap)
        assertEquals((36 * mb * 0.6).toLong(), poll(57f)!!.cap)
        // The normal speed stays the one before it was slowed down.
        assertEquals(100 * mb, poll(57f)!!.normal)
    }

    @Test
    fun `steady below the limit, the cap holds`() {
        val cap = poll(55f)!!.cap
        assertEquals(cap, poll(55f)!!.cap)
        assertEquals(cap, poll(55.5f)!!.cap)
        assertEquals(cap, poll(54f)!!.cap)
    }

    @Test
    fun `a slow climb still lowers the cap once it adds up to a degree`() {
        val cap = poll(55f)!!.cap
        assertEquals(cap, poll(55.5f)!!.cap)
        assertTrue(poll(56f)!!.cap < cap)
    }

    @Test
    fun `at its limit the cap keeps going down, to no less than 1 MB a second`() {
        poll(55f)
        repeat(20) { poll(61f) }
        assertEquals(ThermalControl.MIN_CAP, poll(61f)!!.cap)
    }

    @Test
    fun `between cool and warn it stays slowed down, so it doesn't flap`() {
        poll(56f)
        assertNotNull(poll(53f))
        assertNotNull(poll(51f))
        assertNotNull(poll(55f))
    }

    @Test
    fun `cooled down, the cap goes up a step at a time, then back to full speed`() {
        val cap = poll(55f)!!.cap
        now += ThermalControl.RAISE_MS
        val up = poll(49f)!!.cap
        assertEquals((cap * ThermalControl.RAISE).toLong(), up)
        // Not again before RAISE_MS passed.
        assertEquals(up, poll(49f)!!.cap)
        now += ThermalControl.RAISE_MS
        assertNull(poll(49f))
        // And warm again: slowed down from the start.
        assertNotNull(poll(55f))
    }

    @Test
    fun `the token bucket keeps a writer to its rate`() {
        var t = 0L
        var slept = 0L
        val bucket = TokenBucket(nanos = { t }, sleep = { ms -> slept += ms; t += ms * 1_000_000 })
        repeat(10) { bucket.take(mb, 4 * mb) }
        assertEquals(2500L, slept)
        // Idle time carries over, a second's worth at most.
        t += 5_000_000_000
        slept = 0
        repeat(8) { bucket.take(mb, 4 * mb) }
        assertEquals(1000L, slept)
    }

    @Test
    fun `operations on a hot drive get a cap, and full speed turns it off for one of them`() = runBlocking {
        val heat = CompletableDeferred<Unit>()
        FileOperations.thermal = object : ThermalSource {
            override fun read(root: String) = if (root == "/media/u/hot") disk(58f).also { heat.complete(Unit) } else null
        }
        Volumes.roots = listOf("/media/u/hot", "/media/u/cold")
        val hot = FileOperations.start(FileOperations.Kind.COPY, "Copying to hot", count = 1) {}
        val cold = FileOperations.start(FileOperations.Kind.COPY, "Copying to cold", count = 1) {}
        fun op(h: FileOperations.Handle) = FileOperations.ops.value.single { it.id == h.id }
        val done = CompletableDeferred<Unit>()
        try {
            val a = launch(Dispatchers.IO) { hot.onDrive("/media/u/hot/x") { done.await() } }
            val b = launch(Dispatchers.IO) { cold.onDrive("/media/u/cold/x") { done.await() } }
            withTimeout(5000) {
                heat.await()
                while (op(hot).throttle == null) delay(5)
            }
            assertEquals(ThermalControl.DEFAULT_SPEED * 6 / 10, op(hot).cap)
            assertEquals(58f, op(hot).throttle!!.heat.value)
            assertNull(op(cold).throttle)
            FileOperations.fullSpeed(hot.id, true)
            assertNull(op(hot).cap)
            assertNotNull(op(hot).throttle)
            FileOperations.fullSpeed(hot.id, false)
            assertNotNull(op(hot).cap)
            done.complete(Unit)
            withTimeout(5000) { a.join(); b.join() }
        } finally {
            hot.finish()
            cold.finish()
            FileOperations.thermal = null
            Volumes.roots = emptyList()
        }
    }
}
