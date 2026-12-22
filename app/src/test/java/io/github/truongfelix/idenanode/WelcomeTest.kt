package io.github.truongfelix.idenanode

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WelcomeTest {
    @Test
    fun showsOnceAndOnlyWithoutAKey() {
        assertTrue(welcomeDue(hasKey = false, finished = false))
        assertFalse(welcomeDue(hasKey = false, finished = true))
        // Someone who updates the app: a key, and no welcome ever finished.
        assertFalse(welcomeDue(hasKey = true, finished = false))
        assertFalse(welcomeDue(hasKey = true, finished = true))
    }
}
