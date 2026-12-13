package app.metanotes.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CredentialStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file = File(context.cacheDir, "test-credentials-${System.nanoTime()}.preferences_pb")
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val store = CredentialStore(PreferenceDataStoreFactory.create(scope = scope) { file })

    @After
    fun tearDown() {
        scope.cancel()
        file.delete()
    }

    @Test
    fun keepsPasswordsEncryptedPerAccount() = runTest {
        val tricky = "pä55:wörd 😀 \" ' \\ end"
        store.save(1, tricky)
        store.save(2, "other")
        assertEquals(tricky, store.password(1))
        assertEquals("other", store.password(2))
        assertNull(store.password(3))
        // The file never holds the password itself.
        assertFalse(String(file.readBytes(), Charsets.ISO_8859_1).contains("other"))
        store.save(1, "changed")
        assertEquals("changed", store.password(1))
        store.remove(1)
        assertNull(store.password(1))
        assertEquals("other", store.password(2))
    }
}
