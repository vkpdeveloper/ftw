package com.vkpdeveloper.ftw.finance

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.storage.FtwRoot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SubscriptionStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val file = File(FtwRoot.internalDirectory(context), "finance/subscriptions.json")

    @Test
    fun `edits run in the order asked for, and a load after them sees the last one`() = runBlocking {
        file.parentFile?.mkdirs()
        SubscriptionStore.edit {
            // Slow enough that the second edit would finish first if the two could overlap.
            Thread.sleep(100)
            file.writeText("""[{"id":1,"name":"Netflix","amount":649,"debitDay":5}]""")
        }
        SubscriptionStore.edit {
            file.writeText(
                """[{"id":1,"name":"Netflix","amount":649,"debitDay":5,"deleted":true},{"id":2,"name":"Spotify","amount":119,"debitDay":9}]""",
            )
        }

        val active = SubscriptionStore.loadActive(context)
        assertEquals(listOf("Spotify"), active.map { it.name })
        assertEquals(active, SubscriptionStore.lastActive)
    }
}
