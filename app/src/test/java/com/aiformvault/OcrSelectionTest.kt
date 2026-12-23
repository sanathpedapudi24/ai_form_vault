package com.aiformvault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrSelectionTest {
    @Test fun aadhaarWithDocumentTextIsAUsefulEarlyExit() {
        val text = "Government of India\nRahul Kumar\nDOB 15/08/2004\n2345 6789 0124"
        assertTrue(OcrSelection.goodEnough(text))
    }

    @Test fun invalidAadhaarAloneDoesNotPassEarlyExit() {
        val text = "Aadhaar number 2345 6789 0123"
        assertFalse(OcrSelection.goodEnough(text))
    }

    @Test fun bestStructuredPassWinsOverLongerUnstructuredText() {
        val card = "PAN CARD\nName: RAHUL KUMAR\nABCDE1234F"
        val noise = "a".repeat(180)
        assertEquals("rot270", OcrSelection.best(listOf(
            OcrSelection.Pass("plain", noise),
            OcrSelection.Pass("rot270", card),
        ))?.variant)
    }

    @Test fun bestFallsBackToMostReadableTextWhenNoFieldsAreExtracted() {
        val best = OcrSelection.best(listOf(
            OcrSelection.Pass("plain", "abc"),
            OcrSelection.Pass("rot90", "A longer readable line"),
        ))
        assertEquals("rot90", best?.variant)
    }
}
