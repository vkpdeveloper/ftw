package com.vkpdeveloper.ftw.chatgpt.auth

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CodexCredentialStoreTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val chat = CodexCredentialStore(app)
    private val settings = CodexCredentialStore(app)

    @Before
    fun setUp(): Unit = runBlocking {
        Security.addProvider(FakeKeystoreProvider())
        chat.clear()
    }

    @After
    fun tearDown(): Unit = runBlocking {
        chat.clear()
        Security.removeProvider(KEYSTORE)
    }

    @Test
    fun `only the first read decrypts, whichever store asks`(): Unit = runBlocking {
        chat.write(credentials("first"))
        keyReads = 0

        repeat(3) { assertEquals(credentials("first"), chat.read()) }
        assertEquals(credentials("first"), settings.read())

        assertEquals(1, keyReads)
    }

    @Test
    fun `a refresh is seen at once by every store`(): Unit = runBlocking {
        chat.write(credentials("first"))
        val beforeRefresh = chat.readSnapshot()

        assertTrue(settings.writeIfCurrent(beforeRefresh, credentials("refreshed")))

        assertEquals(credentials("refreshed"), chat.read())
        assertEquals(credentials("refreshed"), settings.read())
    }

    @Test
    fun `a sign-out is seen at once by every store`(): Unit = runBlocking {
        chat.write(credentials("first"))
        assertEquals(credentials("first"), chat.read())

        settings.clear()

        assertNull(chat.read())
        assertNull(settings.read())
    }

    @Test
    fun `a file changed behind the store is read again`(): Unit = runBlocking {
        val file = File(app.noBackupFilesDir, "chatgpt_credentials.enc")
        chat.write(credentials("first"))
        val first = file.readBytes()
        chat.write(credentials("second"))
        assertEquals(credentials("second"), chat.read())

        val modifiedAt = file.lastModified()
        file.writeBytes(first)
        assertTrue(file.setLastModified(modifiedAt + 5_000))
        assertEquals(credentials("first"), chat.read())

        assertTrue(file.delete())
        assertNull(chat.read())
    }

    private fun credentials(accessToken: String) = CodexCredentials(
        accessToken = accessToken,
        refreshToken = "$accessToken-refresh",
        idToken = null,
        accountId = "test-account",
        expiresAtEpochMs = 4_000_000_000_000L,
    )

    /** Robolectric has no AndroidKeyStore. This one holds a single key and counts how often it is asked for. */
    private class FakeKeystoreProvider : Provider(KEYSTORE, 1.0, "") {
        init {
            put("KeyStore.$KEYSTORE", FakeKeyStore::class.java.name)
            put("KeyGenerator.AES", FakeKeyGenerator::class.java.name)
        }
    }

    class FakeKeyStore : KeyStoreSpi() {
        override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
        override fun engineGetKey(alias: String?, password: CharArray?): Key? {
            keyReads++
            return key
        }
        override fun engineContainsAlias(alias: String?): Boolean = key != null
        override fun engineDeleteEntry(alias: String?) {
            key = null
        }

        override fun engineAliases(): Enumeration<String> = Collections.emptyEnumeration()
        override fun engineSize(): Int = if (key == null) 0 else 1
        override fun engineIsKeyEntry(alias: String?): Boolean = key != null
        override fun engineIsCertificateEntry(alias: String?): Boolean = false
        override fun engineGetCertificate(alias: String?): Certificate? = null
        override fun engineGetCertificateChain(alias: String?): Array<Certificate>? = null
        override fun engineGetCertificateAlias(cert: Certificate?): String? = null
        override fun engineGetCreationDate(alias: String?): Date? = null
        override fun engineSetKeyEntry(alias: String?, key: Key?, password: CharArray?, chain: Array<out Certificate>?) = Unit
        override fun engineSetKeyEntry(alias: String?, key: ByteArray?, chain: Array<out Certificate>?) = Unit
        override fun engineSetCertificateEntry(alias: String?, cert: Certificate?) = Unit
        override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
    }

    class FakeKeyGenerator : KeyGeneratorSpi() {
        override fun engineInit(random: SecureRandom?) = Unit
        override fun engineInit(params: AlgorithmParameterSpec?, random: SecureRandom?) = Unit
        override fun engineInit(keysize: Int, random: SecureRandom?) = Unit
        override fun engineGenerateKey(): SecretKey =
            SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES").also { key = it }
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        var key: SecretKey? = null
        var keyReads = 0
    }
}
