package io.github.icexxl.etax.enhance.safety

import io.github.icexxl.etax.enhance.splash.SplashSkipController
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppAccessGateTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @After
    fun tearDown() {
        AppAccessStore.setBlockedForTest(emptySet())
    }

    @Test
    fun registryPersistsAndReloadsBlockedPackages() {
        val file = File(tempFolder.root, "etax_app_access.json")
        val first = AppAccessRegistry { file }
        first.setBlocked("com.example.bank", true)
        first.setBlocked("com.example.wallet", true)
        first.setBlocked("com.example.wallet", false)

        assertTrue(first.isBlocked("com.example.bank"))
        assertFalse(first.isBlocked("com.example.wallet"))

        val reloaded = AppAccessRegistry { file }
        assertTrue(reloaded.isBlocked("com.example.bank"))
        assertEquals(setOf("com.example.bank"), reloaded.blockedPackages())
    }

    @Test
    fun gateRejectsBlockedPackageWithStructuredJson() {
        val blocked = setOf("com.secret.app")
        val allowed = AppAccessGate.checkPackageJson("com.open.app", "launch_app") { it in blocked }
        assertNull(allowed)

        val denied = AppAccessGate.checkPackageJson("com.secret.app", "launch_app") { it in blocked }
        assertNotNull(denied)
        val json = JSONObject(denied!!)
        assertFalse(json.getBoolean("ok"))
        assertEquals(AppAccessGate.CODE_APP_ACCESS_DENIED, json.getString("code"))
        assertTrue(json.getBoolean("access_denied"))
        assertEquals("com.secret.app", json.getString("package_name"))
    }

    @Test
    fun splashSkipControllerRespectsAppAccessBlacklist() {
        AppAccessStore.setBlockedForTest(setOf("com.blocked.pay"))
        assertTrue(SplashSkipController.appAccessBlocked("com.blocked.pay"))
        assertFalse(SplashSkipController.appAccessBlocked("com.normal.app"))
    }
}
