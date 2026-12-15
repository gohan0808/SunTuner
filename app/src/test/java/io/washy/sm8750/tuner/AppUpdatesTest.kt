package io.washy.sm8750.tuner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdatesTest {
    @Test
    fun parsesAndOrdersReleaseVersionsCorrectly() {
        val b1 = ReleaseVersion.parse("0.5.6beta")
        val b2 = ReleaseVersion.parse("0.5.6beta2")
        val stable = ReleaseVersion.parse("0.5.6")
        val next = ReleaseVersion.parse("0.5.7beta")
        val major = ReleaseVersion.parse("1.0.0")

        assertNotNull(b1)
        assertNotNull(b2)
        assertNotNull(stable)
        assertNotNull(next)
        assertNotNull(major)

        assertTrue(b1!! < b2!!)
        assertTrue(b2 < stable!!)
        assertTrue(stable < next!!)
        assertTrue(next < major!!)
        assertEquals(b1, ReleaseVersion.parse("0.5.6beta0"))
    }

    @Test
    fun rejectsInvalidReleaseVersionStrings() {
        assertNull(ReleaseVersion.parse(""))
        assertNull(ReleaseVersion.parse("v0.5.6"))
        assertNull(ReleaseVersion.parse("0.5.6-test"))
        assertNull(ReleaseVersion.parse("0.5"))
        assertNull(ReleaseVersion.parse("0.5.6alpha"))
    }
}
