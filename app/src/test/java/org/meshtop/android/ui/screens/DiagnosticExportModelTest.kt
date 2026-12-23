package org.meshtop.android.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticExportModelTest {
    @Test fun unknownSignalReadingsAreNotJsonNumbers() {
        assertNull(diagnosticNumber(Double.NaN))
        assertNull(diagnosticNumber(Double.POSITIVE_INFINITY))
        assertNull(diagnosticNumber(Double.NEGATIVE_INFINITY))
        assertEquals(11.75, requireNotNull(diagnosticNumber(11.75)), 0.0)
        assertEquals(-7.5, requireNotNull(diagnosticNumber(-7.5)), 0.0)
    }

    @Test fun onlyValidReportedLocationsAreExported() {
        assertTrue(diagnosticLocationAvailable(true, 64.0, -21.0))
        assertFalse(diagnosticLocationAvailable(false, 64.0, -21.0))
        assertFalse(diagnosticLocationAvailable(true, 0.0, 0.0))
        assertFalse(diagnosticLocationAvailable(true, Double.NaN, 10.0))
        assertFalse(diagnosticLocationAvailable(true, 10.0, Double.POSITIVE_INFINITY))
        assertFalse(diagnosticLocationAvailable(true, 91.0, 0.0))
        assertFalse(diagnosticLocationAvailable(true, 0.0, -181.0))
    }

    @Test fun sharedParseSummaryDoesNotQuoteRawInput() {
        assertEquals("None", diagnosticParseSummary("None"))
        assertEquals("JSONException", diagnosticParseSummary("JSONException: invalid raw input"))
    }
}
