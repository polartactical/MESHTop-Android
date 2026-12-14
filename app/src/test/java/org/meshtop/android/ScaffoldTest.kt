package org.meshtop.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScaffoldTest {
    @Test fun phaseFiveVersionIsSet() {
        assertTrue(BuildConfig.VERSION_NAME.startsWith("0.3.3-phase5"))
        assertEquals(9, BuildConfig.VERSION_CODE)
    }

    @Test fun buildIdentityIsAvailableForDiagnostics() {
        assertTrue(BuildConfig.BUILD_TYPE.isNotBlank())
        assertTrue(BuildConfig.GIT_COMMIT.isNotBlank())
    }
}
