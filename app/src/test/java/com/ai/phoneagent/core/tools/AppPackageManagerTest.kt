package com.ai.phoneagent.core.tools

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.Log
import com.ai.phoneagent.core.cache.MillisClock
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class AppPackageManagerTest {
    private class TestClock(initial: Long = 1L) : MillisClock {
        private val value = AtomicLong(initial)
        override fun nowMillis(): Long = value.get()
        fun advanceBy(delta: Long) = value.addAndGet(delta)
    }

    private lateinit var context: Context
    private lateinit var packageManager: PackageManager
    private lateinit var clock: TestClock

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        packageManager = mockk()
        context = mockk()
        every { context.applicationContext } returns context
        every { context.packageManager } returns packageManager
        every { packageManager.getApplicationLabel(any()) } answers {
            "Label ${firstArg<ApplicationInfo>().packageName.substringAfterLast('.')}"
        }
        clock = TestClock()
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    @Test
    fun `snapshot retains more than 256 applications and supports exact labels only`() {
        every { packageManager.getInstalledApplications(0) } returns
            applications(320, "com.example.app")
        val manager = AppPackageManager(clock)

        manager.refresh(context)

        assertEquals(320, manager.labels.packages.size)
        assertEquals("com.example.app319", manager.labels.exact("Label app319"))
        assertEquals("com.example.app319", manager.labels.exact(" LABEL APP319 "))
        assertEquals(null, manager.labels.exact("app319"))
        assertEquals(null, manager.labels.exact(""))
        assertEquals("com.trusted.app", manager.labels.exact("Label app319", "com.trusted.app"))
        assertEquals(clock.nowMillis(), manager.labels.updated)
    }

    @Test
    fun `snapshot refreshes only after validity boundary`() {
        every { packageManager.getInstalledApplications(0) } returns
            applications(1, "com.example.first") andThen applications(1, "com.example.second")
        val manager = AppPackageManager(clock)

        manager.refresh(context)
        clock.advanceBy(299_999L)
        manager.refresh(context)
        verify(exactly = 1) { packageManager.getInstalledApplications(0) }

        clock.advanceBy(1L)
        manager.refresh(context)

        verify(exactly = 2) { packageManager.getInstalledApplications(0) }
        assertEquals("com.example.second0", manager.labels.packages.values.single())
        assertEquals(clock.nowMillis(), manager.labels.updated)
    }

    @Test
    fun `resolved package cache does not cross snapshot generations`() {
        val first = applications(1, "com.example.first")
        val second = applications(1, "com.example.second")
        every { packageManager.getInstalledApplications(0) } returns
            first andThen second
        every { packageManager.getApplicationLabel(any()) } returns "Shared Label"
        val manager = AppPackageManager(clock)

        manager.refresh(context)
        assertEquals("com.example.first0", manager.labels.exact("Shared Label"))

        clock.advanceBy(300_000L)
        manager.refresh(context)

        assertEquals("com.example.second0", manager.labels.exact("Shared Label"))
    }

    @Test
    fun `readers see old complete snapshot until refresh is published`() {
        val refreshEntered = CountDownLatch(1)
        val allowRefresh = CountDownLatch(1)
        val invocation = AtomicInteger()
        every { packageManager.getInstalledApplications(0) } answers {
            if (invocation.incrementAndGet() == 1) {
                applications(2, "com.example.old")
            } else {
                refreshEntered.countDown()
                assertTrue(allowRefresh.await(10, TimeUnit.SECONDS))
                applications(3, "com.example.new")
            }
        }
        val manager = AppPackageManager(clock)
        manager.refresh(context)
        clock.advanceBy(300_000L)

        val executor = Executors.newSingleThreadExecutor()
        val refresh = executor.submit { manager.refresh(context) }
        assertTrue(refreshEntered.await(10, TimeUnit.SECONDS))

        assertEquals(
            listOf("com.example.old0", "com.example.old1"),
            manager.labels.packages.values.toList(),
        )
        assertEquals("com.example.old1", manager.labels.exact("Label old1"))

        allowRefresh.countDown()
        refresh.get(10, TimeUnit.SECONDS)
        executor.shutdownNow()
        assertEquals(3, manager.labels.packages.size)
        assertEquals("com.example.new2", manager.labels.exact("Label new2"))
    }

    @Test
    fun `failed refresh preserves previous snapshot and timestamp`() {
        every { packageManager.getInstalledApplications(0) } returns
            applications(2, "com.example.stable") andThenThrows IllegalStateException("query failed")
        val manager = AppPackageManager(clock)
        manager.refresh(context)
        val originalTimestamp = manager.labels.updated
        clock.advanceBy(300_000L)

        assertEquals(false, manager.refresh(context))
        assertEquals("", manager.resolve(context, "label", "Label stable1", null))

        assertEquals(
            listOf("com.example.stable0", "com.example.stable1"),
            manager.labels.packages.values.toList(),
        )
        assertEquals(originalTimestamp, manager.labels.updated)
        assertEquals("com.example.stable1", manager.labels.exact("Label stable1"))
    }

    @Test
    fun `a duplicate label is ambiguous even with a pinned alias`() {
        every { packageManager.getInstalledApplications(0) } returns applications(2, "org.app")
        every { packageManager.getApplicationLabel(any()) } returns "Chat" andThen " CHAT "
        val manager = AppPackageManager(clock)
        assertTrue(manager.refresh(context))
        assertEquals(null, manager.labels.exact("chat"))
        assertEquals(null, manager.labels.exact("CHAT", "org.app0"))
    }

    @Test
    fun `unknown selectors and unlaunchable packages never fall back to a label`() {
        every { context.packageName } returns "org.self"
        every { packageManager.getLaunchIntentForPackage("org.absent") } returns null
        val manager = AppPackageManager(clock)
        assertEquals("", manager.resolve(context, "other", "Chat", null))
        assertEquals("", manager.resolve(context, "package", "org.self", null))
        assertEquals("", manager.resolve(context, "package", "org.absent", null))
        verify(exactly = 0) { packageManager.getInstalledApplications(any<Int>()) }
    }

    private fun applications(count: Int, prefix: String): List<ApplicationInfo> =
        List(count) { index ->
            ApplicationInfo().apply {
                packageName = "$prefix$index"
                flags = 0
            }
        }
}
