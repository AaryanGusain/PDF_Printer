package com.widgetpreneur.pdfprinter

import org.junit.Assert.assertEquals
import org.junit.Test

class SessionPhaseTest {
    private fun phase(plan: Boolean = false, files: Boolean = false, introduced: Boolean = true, checking: Boolean = false) =
        sessionPhase(hasPlan = plan, showsSavedFiles = files, introduced = introduced, checking = checking)

    @Test fun newPeopleSeeTheIntroductionAtOnce() {
        assertEquals(SessionPhase.ONBOARDING, phase(introduced = false, checking = true))
        assertEquals(SessionPhase.ONBOARDING, phase(introduced = false))
    }

    @Test fun afterTheIntroductionTheCheckIsWaitedFor() {
        assertEquals(SessionPhase.CHECKING_SUBSCRIPTION, phase(checking = true))
        assertEquals(SessionPhase.OFFER, phase())
    }

    @Test fun aPlanOpensTheAppAndSavedFilesStayWithinReach() {
        assertEquals(SessionPhase.WORKSPACE, phase(plan = true, introduced = false))
        assertEquals(SessionPhase.FILES_ONLY, phase(files = true, checking = true))
    }
}
