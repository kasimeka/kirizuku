package moe.shizuku.manager.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class OwnedJobsTest {
    private class Job(var over: Boolean = false)

    private val jobs = OwnedJobs<Job>(countMax = 2) { it.over }

    @Test
    fun `a job is found by its owner only`() {
        val job = Job()
        val id = requireNotNull(jobs.add("a", job))
        assertEquals(job, jobs.find("a", id))
        assertNull(jobs.find("b", id))
    }

    @Test
    fun `only the oldest job that is over makes room`() {
        val running = requireNotNull(jobs.add("a", Job()))
        val done = Job()
        val doneId = requireNotNull(jobs.add("a", done))
        assertNull(jobs.add("a", Job()))
        done.over = true
        assertNotNull(jobs.add("a", Job()))
        assertNull(jobs.find("a", doneId))
        assertNotNull(jobs.find("a", running))
    }
}
