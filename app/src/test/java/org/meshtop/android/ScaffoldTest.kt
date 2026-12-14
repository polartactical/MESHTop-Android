package org.meshtop.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScaffoldTest {
    @Test fun phaseFourVersionIsSet() {
        assertTrue(BuildConfig.VERSION_NAME.startsWith("0.3.2-phase4"))
        assertEquals(8, BuildConfig.VERSION_CODE)
    }

    @Test fun buildIdentityIsAvailableForDiagnostics() {
        assertTrue(BuildConfig.BUILD_TYPE.isNotBlank())
        assertTrue(BuildConfig.GIT_COMMIT.isNotBlank())
    }
}
