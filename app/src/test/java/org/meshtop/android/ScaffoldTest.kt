package org.meshtop.android

import org.junit.Assert.assertTrue
import org.junit.Test

class ScaffoldTest {
    @Test fun protocolAlphaVersionIsSet() {
        assertTrue(BuildConfig.VERSION_NAME.startsWith("0.2.0-protocol-alpha"))
    }
}
