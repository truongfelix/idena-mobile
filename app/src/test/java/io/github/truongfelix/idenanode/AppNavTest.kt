package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration

class AppNavTest {
    @Test
    fun withoutAKeyTheAppStartsOnIdentityUnlessThePersonLooksAround() {
        assertEquals(AppPage.Identity, startPage(hasKey = false, choice = WelcomeChoice.CreateAccount))
        assertEquals(AppPage.Identity, startPage(hasKey = false, choice = WelcomeChoice.ImportKey))
        assertEquals(AppPage.Social, startPage(hasKey = false, choice = WelcomeChoice.LookAround))
        // A later start, with no welcome.
        assertEquals(AppPage.Identity, startPage(hasKey = false, choice = null))
        assertEquals(AppPage.Social, startPage(hasKey = true, choice = null))
    }

    @Test
    fun backClosesTheMenuThenThePagesUpToSocial() {
        assertEquals(AppBack.CloseMenu, appBack(menuOpen = true, page = AppPage.Social))
        assertEquals(AppBack.CloseMenu, appBack(menuOpen = true, page = AppPage.Advanced))
        assertEquals(AppBack.Show(AppPage.Node), appBack(menuOpen = false, page = AppPage.Advanced))
        assertEquals(AppBack.Show(AppPage.Identity), appBack(menuOpen = false, page = AppPage.Invitations))
        for (page in listOf(AppPage.Identity, AppPage.Wallet, AppPage.Node)) assertEquals(AppBack.Show(AppPage.Social), appBack(menuOpen = false, page = page))
        // Social has its own Back.
        assertNull(appBack(menuOpen = false, page = AppPage.Social))
    }

    private fun notice(
        validationOpen: Boolean = false, health: Health = Health.Good, hasKey: Boolean = true, syncEnabled: Boolean = true,
        guideShown: Boolean = false, flipsMissing: Int = 0, until: Duration? = Duration.ofDays(1),
    ) = titleNotice(validationOpen, health, hasKey, syncEnabled, guideShown, flipsMissing, until)

    @Test
    fun oneStripTheMostUrgentFirst() {
        assertNull(notice())
        assertEquals(TitleNotice.Validation, notice(validationOpen = true, health = Health.Bad, flipsMissing = 2))
        assertEquals(TitleNotice.Problem, notice(health = Health.Bad, flipsMissing = 2))
        assertEquals(TitleNotice.SyncOff, notice(health = Health.Off, syncEnabled = false, flipsMissing = 2))
        assertEquals(TitleNotice.NoAccount, notice(health = Health.Off, syncEnabled = false, hasKey = false))
        assertEquals(TitleNotice.Flips, notice(flipsMissing = 2))
        // Syncing, connecting: the dot's word says it.
        assertNull(notice(health = Health.Warn))
    }

    @Test
    fun theGuideHasItsOwnButtonsForTheAccountAndTheSync() {
        assertNull(notice(health = Health.Off, syncEnabled = false, guideShown = true))
        assertNull(notice(health = Health.Off, syncEnabled = false, hasKey = false, guideShown = true))
        assertEquals(TitleNotice.Problem, notice(health = Health.Bad, guideShown = true))
    }

    @Test
    fun theFlipsShowInTheLastThreeDays() {
        assertEquals(TitleNotice.Flips, notice(flipsMissing = 1, until = FLIPS_NOTICE_BEFORE))
        assertNull(notice(flipsMissing = 1, until = FLIPS_NOTICE_BEFORE.plusMinutes(1)))
        assertNull(notice(flipsMissing = 1, until = Duration.ofMinutes(-1)))
        assertNull(notice(flipsMissing = 1, until = null))
    }

    @Test
    fun whatIsAskedAndToldBelongsToItsAccount() {
        val mining = StateByAccount { MiningActionState() }
        mining("0xAB").message = "sent"
        assertEquals("sent", mining("0xab").message)
        assertNull(mining("0xcd").message)
    }
}
