package com.vkpdeveloper.ftw.link

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.BuildConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LinkPackageTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun install(pkg: String, signer: String) {
        @Suppress("DEPRECATION")
        val info = PackageInfo().apply {
            packageName = pkg
            applicationInfo = ApplicationInfo().apply { packageName = pkg }
            signatures = arrayOf(Signature(signer))
        }
        shadowOf(context.packageManager).installPackage(info)
    }

    @Test
    fun linkMissingIsNotTrusted() {
        install(context.packageName, "0a0b0c")
        assertFalse(LinkPackage.trusted(context))
        assertFalse(LinkSms.installed(context))
    }

    @Test
    fun linkSignedByAnotherKeyIsNotTrusted() {
        install(context.packageName, "0a0b0c")
        install(BuildConfig.LINK_PACKAGE, "0d0e0f")
        assertFalse(LinkPackage.trusted(context))
        assertFalse(LinkSms.installed(context))
        assertFalse(LinkPhoneFiles.granted(context))
    }

    @Test
    fun linkSignedBySameKeyIsTrusted() {
        install(context.packageName, "0a0b0c")
        install(BuildConfig.LINK_PACKAGE, "0a0b0c")
        assertTrue(LinkPackage.trusted(context))
        assertTrue(LinkSms.installed(context))
    }
}
