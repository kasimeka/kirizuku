package moe.shizuku.manager.ext.api

import moe.shizuku.manager.ext.review.Reviewed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ReviewedServerTest {
    @Test
    fun `what the user allowed does not reach a server that came during the question`() {
        val answer = Reviewed.Allowed(setOf("app"))
        assertEquals(setOf("app"), answer.allowed(isSameServer = true))
        val refused = assertThrows(ApiException::class.java) { answer.allowed(isSameServer = false) }
        assertEquals(ApiErrorCode.UNAVAILABLE, refused.code)
    }
}
