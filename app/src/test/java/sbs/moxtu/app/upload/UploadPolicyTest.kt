package sbs.moxtu.app.upload

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class UploadPolicyTest {
    @Test fun queuedTaskCannotMoveToAnotherHostOrAccount() {
        assertFalse(UploadPolicy.canRun("official", "account-a", "third-party", "account-a"))
        assertFalse(UploadPolicy.canRun("official", "account-a", "official", "account-b"))
        assertFalse(UploadPolicy.canRun("official", "account-a", "official", null))
        assertTrue(UploadPolicy.canRun("official", "account-a", "official", "account-a"))
    }
    @Test fun guestTaskStaysGuestEvenAfterLogin() {
        assertTrue(UploadPolicy.canRun("official", "guest", "official", "account-a"))
        assertFalse(UploadPolicy.canRun("official", "guest", "third-party", null))
    }
    @Test fun taskCannotRunAfterHttpPermissionChanges() {
        assertTrue(UploadPolicy.canRun("site", "guest", "site", null, true, true))
        assertFalse(UploadPolicy.canRun("site", "guest", "site", null, true, false))
        assertFalse(UploadPolicy.canRun("site", "guest", "site", null, false, true))
    }
    @Test fun uncertainWritesMustNotBeAutomaticallyRepeated() {
        assertEquals("UNCERTAIN", UploadPolicy.interruptedState(1))
        assertEquals("PAUSED", UploadPolicy.interruptedState(0))
        assertFalse(UploadPolicy.canRetryAutomatically(1, 1, 0))
        assertFalse(UploadPolicy.canRetryAutomatically(0, 3, 0))
        assertFalse(UploadPolicy.canRetryAutomatically(0, 1, 429))
        assertTrue(UploadPolicy.canRetryAutomatically(0, 1, 0))
    }
    @Test fun responseFailureAfterSendingStillNeedsConfirmation() {
        assertEquals("UNCERTAIN", UploadPolicy.failedState(20, 500))
        assertEquals("UNCERTAIN", UploadPolicy.failedState(20, 502))
        assertEquals("UNCERTAIN", UploadPolicy.failedState(20, 200))
        assertEquals("UNCERTAIN", UploadPolicy.failedState(20, 0))
        assertEquals("FAILED", UploadPolicy.failedState(20, 422))
        assertEquals("FAILED", UploadPolicy.failedState(0, 500))
    }
}
