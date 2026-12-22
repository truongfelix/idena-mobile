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

    @Test
    fun thePanelOpensOnTheKeyUnlessThePersonLooksAround() {
        assertTrue(panelOpenAtStart(hasKey = false, choice = WelcomeChoice.CreateAccount))
        assertTrue(panelOpenAtStart(hasKey = false, choice = WelcomeChoice.ImportKey))
        assertFalse(panelOpenAtStart(hasKey = false, choice = WelcomeChoice.LookAround))
        // A later start, with no welcome.
        assertTrue(panelOpenAtStart(hasKey = false, choice = null))
        assertFalse(panelOpenAtStart(hasKey = true, choice = null))
    }
}
