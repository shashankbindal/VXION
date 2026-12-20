package com.vixion.ui

import com.vixion.net.isVerifierAddress
import com.vixion.pipeline.ClaimAttempt
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUxStateTest {
    private val claimId = "CLM-TEST"
    private val state = UiState(baseUrl = "https://verifier.example", attempt = ClaimAttempt(claimId, null))

    @Test fun matchingReceiptPreservesARecordedClaimEvenIfItNeedsReview() {
        assertTrue(state.copy(submit = SubmitState.Done(200, "", claimId, false)).receiptRecorded)
    }

    @Test fun malformedOrUnsuccessfulResponseLeavesTheResultUnsent() {
        assertFalse(state.copy(submit = SubmitState.Done(200, "", "CLM-OTHER", true)).receiptRecorded)
        assertFalse(state.copy(submit = SubmitState.Done(200, "", null, null)).receiptRecorded)
        assertFalse(state.copy(submit = SubmitState.Done(503, "", claimId, null)).receiptRecorded)
        assertFalse(state.copy(submit = SubmitState.Failed("offline")).receiptRecorded)
    }

    @Test fun verifierSettingsRejectMalformedAddressesAndReleaseCleartext() {
        assertTrue(isVerifierAddress(" https://verifier.example ", allowHttp = false))
        assertTrue(isVerifierAddress("http://127.0.0.1:8011", allowHttp = true))
        assertFalse(isVerifierAddress("http://127.0.0.1:8011", allowHttp = false))
        assertFalse(isVerifierAddress("10.0.0.5:8011", allowHttp = true))
        assertFalse(isVerifierAddress("https://verifier.example?query=1", allowHttp = true))
        assertFalse(isVerifierAddress("https://verifier.example:65536", allowHttp = true))
    }
}
