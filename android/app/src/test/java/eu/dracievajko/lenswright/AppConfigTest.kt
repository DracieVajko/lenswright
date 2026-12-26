package eu.dracievajko.lenswright

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppConfigTest {
    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("test", Context.MODE_PRIVATE)

    @Before fun clear() { prefs.edit().clear().commit() }

    @Test fun oldPcAddressBecomesAProfileAndKeepsItsToken() {
        prefs.edit().putString("remote_host", "http://192.168.1.20:8101").putString("connection_mode", "auto")
            .putString("auth_token", "old-shared-token").commit()
        AppConfig.load(prefs)
        assertEquals("http://192.168.1.20:8101", AppConfig.activeBaseUrl())
        assertEquals("old-shared-token", AppConfig.pcToken)
        assertEquals("old-shared-token", AppConfig.authToken)
    }

    @Test fun phoneTokenIsNotCopiedToAPcThatWasNotUsed() {
        prefs.edit().putString("remote_host", "http://192.168.1.20:8101").putString("auth_token", "phone-token-123").commit()
        AppConfig.load(prefs)
        assertEquals("", AppConfig.pcToken)
    }

    @Test fun everyAddressGetsOnlyItsOwnToken() {
        prefs.edit().putString("auth_token", "phone-token-123").commit()
        AppConfig.load(prefs)
        AppConfig.saveProfile(prefs, EndpointProfile(name = "PC", baseUrl = "http://192.168.1.20:8101"))
        AppConfig.savePcToken(prefs, "pc-token-456")
        assertEquals("phone-token-123", AppConfig.tokenFor("http://127.0.0.1:8101/health"))
        assertEquals("pc-token-456", AppConfig.tokenFor("http://192.168.1.20:8101/v1/models"))
        assertEquals("", AppConfig.tokenFor("http://192.168.1.20:9999/"))
        assertEquals("", AppConfig.tokenFor("http://192.168.1.20.evil.example:8101/"))
        assertEquals("", AppConfig.tokenFor("http://127.0.0.1@evil.example/"))
        // A changed address is a different computer.
        val profile = EndpointProfiles.decode(AppConfig.endpointProfilesJson).single()
        AppConfig.saveProfile(prefs, profile.copy(baseUrl = "http://192.168.1.99:8101"))
        assertEquals("", AppConfig.pcToken)
    }
}
