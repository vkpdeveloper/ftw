package com.vkpdeveloper.ftw.link

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LinkAccessTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test
    fun `every message type finds the access that covers it`() {
        assertEquals("notifications", LinkPermissions.accessFor("notif.posted")?.key)
        assertEquals("notifications", LinkPermissions.accessFor("live.state")?.key)
        assertEquals("messages", LinkPermissions.accessFor("sms.send")?.key)
        assertEquals("calls", LinkPermissions.accessFor("contacts.search")?.key)
        assertEquals("phonefiles", LinkPermissions.accessFor("files.list")?.key)
        assertEquals("files", LinkPermissions.accessFor("file.offer", JSONObject())?.key)
        assertEquals("clipboard", LinkPermissions.accessFor("file.offer", JSONObject().put("clip", true))?.key)
        assertEquals("apps", LinkPermissions.accessFor("app.open")?.key)
        assertEquals("apps", LinkPermissions.accessFor("launcher.open")?.key)
        assertEquals("apps", LinkPermissions.accessFor("launcher.caps")?.key)
        assertEquals("device", LinkPermissions.accessFor("device.volume")?.key)
        assertEquals("messages", LinkPermissions.accessFor("mms.send")?.key)
        assertEquals("messages", LinkPermissions.accessFor("sms.part")?.key)
        assertEquals("calls", LinkPermissions.accessFor("calllog.list")?.key)
        assertEquals("notifications", LinkPermissions.accessFor("notif.image")?.key)
        assertEquals("camera", LinkPermissions.accessFor("camera.start")?.key)
        assertEquals("nearby", LinkPermissions.accessFor("proximity.key")?.key)
        // The session, streams, icons and features newer than the list stay open.
        listOf("hello", "ping", "ok", "stream.end", "app.icon", "pair.ok", "remote.state").forEach {
            assertNull(it, LinkPermissions.accessFor(it))
        }
    }

    @Test
    fun `a new computer can use everything it could before`() {
        LinkPermissions.clear(context)
        LinkPermissions.all.filter { it.defaultOn }.forEach {
            assertTrue(LinkPermissions.allows(context, "aaaa", it.types.first().removeSuffix(".") + ".x"))
        }
    }

    @Test
    fun `AI agents stay off for every computer until turned on, and only the full build lists them`() {
        LinkPermissions.clear(context)
        val agents = LinkPermissions.all.single { it.key == LinkAgent.ACCESS }
        assertFalse(agents.defaultOn)
        assertTrue(agents.fullOnly)
        assertEquals(agents, LinkPermissions.accessFor("agent.act"))
        assertEquals(agents, LinkPermissions.accessFor(LinkAgent.START))
        assertEquals(agents, LinkPermissions.accessFor(LinkAgent.BATCH))
        // Dev Mode, its installs by dropping an APK included, goes with AI agents for that computer.
        assertEquals(agents, LinkPermissions.accessFor(DevMode.INSTALL))
        assertEquals(agents, LinkPermissions.accessFor(DevMode.ADOPT))
        assertTrue(DevMode.DROP_FEATURE in agents.features)
        // So does Inspect's accessibility check.
        assertEquals(agents, LinkPermissions.accessFor(DevMode.INSPECT))
        assertTrue(DevMode.INSPECT_FEATURE in agents.features)
        // And hand recording's feature, which tells a computer the person can record a test app.
        assertTrue(DevRecorder.FEATURE in agents.features)
        assertFalse(LinkPermissions.allows(context, "aaaa", "agent.screen"))
        val hello = JSONObject().put("t", "hello").put("features", JSONArray(listOf("screen", LinkAgent.FEATURE)))
        val filtered = LinkPermissions.filterHello(context, "aaaa", hello).getJSONArray("features")
        assertEquals(listOf("screen"), List(filtered.length()) { filtered.getString(it) })

        LinkPermissions.set(context, "aaaa", agents, true)
        assertTrue(LinkPermissions.allows(context, "aaaa", "agent.screen"))
        assertFalse(LinkPermissions.allows(context, "bbbb", "agent.screen"))
        assertEquals(com.vkpdeveloper.ftw.BuildConfig.PHONE_SYNC_FULL, LinkPermissions.shown.any { it.key == LinkAgent.ACCESS })
        LinkPermissions.forget(context, "aaaa")
    }

    @Test
    fun `turning one off hides it from that computer alone`() {
        LinkPermissions.clear(context)
        val sms = LinkPermissions.all.first { it.key == "messages" }
        LinkPermissions.set(context, "aaaa", sms, false)

        assertFalse(LinkPermissions.allows(context, "aaaa", "sms.threads"))
        assertTrue(LinkPermissions.allows(context, "bbbb", "sms.threads"))
        val hello = JSONObject().put("t", "hello").put("features", JSONArray(listOf("notifications", "sms", "files")))
        val filtered = LinkPermissions.filterHello(context, "aaaa", hello).getJSONArray("features")
        assertEquals(listOf("notifications", "files"), List(filtered.length()) { filtered.getString(it) })

        LinkPermissions.forget(context, "aaaa")
        assertTrue(LinkPermissions.allows(context, "aaaa", "sms.threads"))
    }

    @Test
    fun `open apps off hides the launcher's pages from that computer too`() {
        LinkPermissions.clear(context)
        val apps = LinkPermissions.all.first { it.key == "apps" }
        LinkPermissions.set(context, "aaaa", apps, false)

        assertFalse(LinkPermissions.allows(context, "aaaa", "launcher.open"))
        assertTrue(LinkPermissions.allows(context, "bbbb", "launcher.open"))
        val hello = JSONObject().put("t", "hello").put("features", JSONArray(listOf("apps", LinkLauncher.FEATURE, "screen")))
        val filtered = LinkPermissions.filterHello(context, "aaaa", hello).getJSONArray("features")
        assertEquals(listOf("screen"), List(filtered.length()) { filtered.getString(it) })
        LinkPermissions.forget(context, "aaaa")
    }

    @Test
    fun `a CalmOS QR code parses and anything else does not`() {
        val text = "calmos://pair?v=1&k=ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8&s=AAECAwQFBgcICQoLDA0ODw&n=Vaibhav%27s%20Mac&p=macos"
        val code = LinkQrCode.parse(text)!!
        assertEquals("Vaibhav's Mac", code.name)
        assertEquals("macos", code.platform)
        assertTrue(code.publicKey.contentEquals(ByteArray(32) { (32 + it).toByte() }))
        assertNull(LinkQrCode.parse("https://example.com/pair?v=1"))
        assertNull(LinkQrCode.parse("calmos://pair?v=1&k=short&s=AAECAwQFBgcICQoLDA0ODw"))
    }

    @Test
    fun `the proof matches the computer's`() {
        // The same vector is in apps/desktop/test/qrpair.test.ts.
        val proof = LinkQrPairing.proof(ByteArray(16) { it.toByte() }, ByteArray(32) { (32 + it).toByte() })
        assertEquals("9c0197ccdad9fe304bf6dce37bb00dcea835bd259a7950038fae188915caaf5a", proof)
    }
}
