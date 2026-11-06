package com.vkpdeveloper.ftw.offers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfferClassifierTest {

    private fun notice(
        title: String,
        text: String = "",
        pkg: String = "in.swiggy.android",
        channel: String? = "general",
        category: String? = null,
    ) = OfferNotice(pkg, channel, category, title, text)

    private fun held(n: OfferNotice, corrections: List<OfferCorrection> = emptyList()) =
        OfferClassifier.shouldHold(n, corrections)

    @Test
    fun `sale words, promo category and promo channels are held`() {
        assertTrue(held(notice("40% off tonight")))
        assertTrue(held(notice("Sale ends soon", pkg = "com.myntra.android")))
        assertTrue(held(notice("Flat ₹150 on your next meal")))
        assertTrue(held(notice("Use code FEAST for a treat")))
        assertTrue(held(notice("Craving pizza?", category = "promo")))
        assertTrue(held(notice("Craving pizza?", channel = "marketing_push")))
    }

    @Test
    fun `order, delivery, payment and OTP updates are shown`() {
        assertFalse(held(notice("Order on the way")))
        assertFalse(held(notice("Delivered", "Your package was left at the door", pkg = "in.amazon.mShop.android.shopping")))
        assertFalse(held(notice("Payment successful", "₹349 paid")))
        assertFalse(held(notice("Refund processed")))
        assertFalse(held(notice("Hello there", "How was your day?")))
    }

    @Test
    fun `order words win over sale words and promo channels`() {
        assertFalse(held(notice("Your OTP is 4821", "Flat ₹100 off your next order")))
        assertFalse(held(notice("Your order is out for delivery", channel = "promotions")))
        assertFalse(held(notice("Out for delivery", category = "promo")))
    }

    @Test
    fun `free delivery and order now are still offers`() {
        assertTrue(held(notice("Free delivery today", "Order now")))
    }

    @Test
    fun `calls and chats are never eligible`() {
        assertFalse(OfferClassifier.eligible("call", fromPerson = false))
        assertFalse(OfferClassifier.eligible("msg", fromPerson = false))
        assertFalse(OfferClassifier.eligible(null, fromPerson = true))
        assertTrue(OfferClassifier.eligible(null, fromPerson = false))
        assertTrue(OfferClassifier.eligible("promo", fromPerson = false))
    }

    @Test
    fun `user apps and store-updated preinstalled apps are covered, the OS and phone apps never`() {
        val never = setOf("com.vkpdeveloper.ftw", "com.google.android.dialer", "com.google.android.apps.messaging")
        assertTrue(OfferClassifier.appEligible("in.swiggy.android", AppKind.USER, never))
        assertTrue(OfferClassifier.appEligible("in.amazon.mShop.android.shopping", AppKind.UPDATED_SYSTEM, never))
        assertFalse(OfferClassifier.appEligible("com.oem.weather", AppKind.SYSTEM, never))
        assertFalse(OfferClassifier.appEligible("com.example.gone", AppKind.UNKNOWN, never))
        assertFalse(OfferClassifier.appEligible("android", AppKind.UPDATED_SYSTEM, never))
        assertFalse(OfferClassifier.appEligible("com.android.systemui", AppKind.UPDATED_SYSTEM, never))
        never.forEach { assertFalse(it, OfferClassifier.appEligible(it, AppKind.UPDATED_SYSTEM, never)) }
        assertFalse(OfferClassifier.appEligible("com.vkpdeveloper.ftw", AppKind.USER, never))
    }

    @Test
    fun `showing a held offer teaches its title, not its channel`() {
        val wanted = notice("Your weekly 20% off is here", channel = "deals")
        val correction = OfferClassifier.correctionFor(wanted, hold = false)
        assertEquals(null, correction.channelId)

        val corrections = listOf(correction)
        assertFalse(held(notice("Your weekly 35% off is here", channel = "deals"), corrections))
        assertTrue(held(notice("Flat 50% off", channel = "deals"), corrections))
        // Same title from another app is not affected.
        assertTrue(held(notice("Your weekly 20% off is here", pkg = "com.zomato", channel = "deals"), corrections))
    }

    @Test
    fun `holding a shown notification teaches its channel`() {
        val missed = notice("Craving biryani?", channel = "food_ideas")
        val corrections = listOf(OfferClassifier.correctionFor(missed, hold = true))
        assertTrue(held(notice("Hungry? Try momos", channel = "food_ideas"), corrections))
        // Order updates on that channel still show.
        assertFalse(held(notice("Your order is on the way", channel = "food_ideas"), corrections))
        // Other channels are untouched.
        assertFalse(held(notice("Hungry? Try momos", channel = "orders"), corrections))
    }

    @Test
    fun `holding on a generic channel or with order words teaches the title`() {
        val generic = OfferClassifier.correctionFor(notice("Craving biryani?", channel = "general"), hold = true)
        assertEquals(null, generic.channelId)
        assertEquals("craving biryani", generic.titlePattern)

        val orderish = notice("Track your favourites", channel = "food_ideas")
        val corrections = listOf(OfferClassifier.correctionFor(orderish, hold = true))
        assertTrue(held(orderish, corrections))
    }

    @Test
    fun `title corrections ignore numbers`() {
        val corrections = listOf(OfferCorrection("in.swiggy.android", hold = true, titlePattern = "order # is on the way"))
        assertTrue(held(notice("Order 4821 is on the way"), corrections))
        assertEquals(
            OfferClassifier.titlePattern(notice("Order #4821 is on the way!")),
            OfferClassifier.titlePattern(notice("Order #9,310 is on the way")),
        )
    }

    @Test
    fun `a newer correction replaces the older one for the same key`() {
        val first = OfferCorrection("a", hold = true, titlePattern = "x")
        val second = OfferCorrection("a", hold = false, titlePattern = "x")
        assertEquals(listOf(second), OfferClassifier.withCorrection(listOf(first), second))
    }

    @Test
    fun `only notices no rule recognises are unsure, for the model on this phone`() {
        assertEquals(null, OfferClassifier.decide(notice("Craving pizza?"), emptyList()))
        assertEquals(true, OfferClassifier.decide(notice("40% off tonight"), emptyList()))
        assertEquals(false, OfferClassifier.decide(notice("Payment successful", "₹349 paid"), emptyList()))
        val taught = listOf(OfferClassifier.correctionFor(notice("Craving pizza?", channel = null), hold = false))
        assertEquals(false, OfferClassifier.decide(notice("Craving pizza?"), taught))
    }

    @Test
    fun `the model's corrections become examples and its answer reads as one word`() {
        val prompt = OfferClassifier.aiPrompt(
            notice("Craving pizza?", "Order now"),
            "Swiggy",
            listOf(OfferCorrection("in.swiggy.android", hold = true, titlePattern = "Hungry?")),
        )
        assertTrue("\"Hungry?\": ad" in prompt)
        assertTrue(prompt.endsWith("App: Swiggy\nTitle: Craving pizza?\nText: Order now"))
        assertEquals(true, OfferClassifier.aiVerdict("Ad"))
        assertEquals(true, OfferClassifier.aiVerdict("**ad**"))
        assertEquals(false, OfferClassifier.aiVerdict("not an ad"))
        assertEquals(null, OfferClassifier.aiVerdict("I can't tell"))
        assertEquals(null, OfferClassifier.aiVerdict(null))
    }
}
