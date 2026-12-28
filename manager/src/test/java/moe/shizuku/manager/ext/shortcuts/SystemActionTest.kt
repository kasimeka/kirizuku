package moe.shizuku.manager.ext.shortcuts

import kotlin.time.Duration
import moe.shizuku.manager.ext.shortcuts.SystemAction.Change
import moe.shizuku.manager.ext.shortcuts.SystemAction.Companion.WAIT
import moe.shizuku.manager.ext.shortcuts.SystemAction.Delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemActionTest {
    @Test
    fun `the phone's own action waits while an extension has the buttons`() {
        assertEquals(Change.Wait(Delay.Default), SystemAction.change(Delay.Default, before = null, isTaken = true))
        assertEquals(Change.Wait(Delay.Set(500)), SystemAction.change(Delay.Set(500), before = null, isTaken = true))
        assertNull(SystemAction.change(WAIT, before = Delay.Default, isTaken = true))
    }

    @Test
    fun `its delay comes back afterwards, unless somebody set another since`() {
        assertEquals(Change.PutBack(Delay.Default), SystemAction.change(WAIT, before = Delay.Default, isTaken = false))
        assertEquals(Change.Forget, SystemAction.change(Delay.Set(500), before = Delay.Default, isTaken = false))
    }

    @Test
    fun `a delay that was never changed is left alone`() {
        assertNull(SystemAction.change(Delay.Default, before = null, isTaken = false))
        assertNull(SystemAction.change(WAIT, before = null, isTaken = false))
    }

    @Test
    fun `a delay that was set is left alone for longer than one that was only looked at`() {
        val looked = SystemAction.pauseAfter(emptyList())
        assertTrue(looked > Duration.ZERO)
        assertTrue(SystemAction.pauseAfter(listOf(Change.Wait(Delay.Default))) > looked * 10)
    }

    @Test
    fun `a delay reads as the phone prints it`() {
        assertEquals(Delay.Default, Delay.parse("null"))
        assertEquals(Delay.Set(3_000), Delay.parse("3000"))
        assertNull(Delay.parse("-1"))
        assertNull(Delay.parse("cmd: Failure"))
        listOf(Delay.Default, WAIT).forEach { assertEquals(it, Delay.parse(Delay.wire(it))) }
    }
}
