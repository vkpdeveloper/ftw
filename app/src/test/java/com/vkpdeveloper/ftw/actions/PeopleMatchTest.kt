package com.vkpdeveloper.ftw.actions

import android.app.Application
import com.vkpdeveloper.ftw.helper.Person
import com.vkpdeveloper.ftw.helper.PhoneLine
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** On Android because names in other scripts are read with its own letter tables. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PeopleMatchTest {
    @Test
    fun `mom is found however she is saved`() {
        listOf("Mom", "MOM", "Mom ❤️", "❤️Mom❤️", "Mummy", "Maa", "Maa ❤️", "Amma", "Mom Jio", "My Mom", "Mummy ji", "Mataji", "माँ", "मम्मी", "Mom 2")
            .forEach { saved -> assertEquals(saved, one("mom", saved, "Tom", "Mohan", "Dad")) }
    }

    @Test
    fun `other family words, in English and Hindi, however they are said`() {
        assertEquals("Papa", one("dad", "Papa", "Mummy"))
        assertEquals("Papa ji", one("my dad", "Papa ji", "Dadi"))
        assertEquals("Dad", one("papa", "Dad", "Mom"))
        assertEquals("Dad", one("पापा", "Dad", "Mom"))
        assertEquals("Mom", one("meri maa", "Mom", "Dad"))
        assertEquals("Bhaiya", one("brother", "Bhaiya", "Didi"))
        assertEquals("Didi", one("my sister", "Bhaiya", "Didi"))
        assertEquals("Biwi ❤️", one("wife", "Biwi ❤️", "Didi"))
        assertEquals("Nani", one("grandma", "Nani", "Mummy"))
    }

    @Test
    fun `grandparents of two sides are different people`() {
        assertEquals(Who.Nobody, find("dadi", "Nani"))
        assertEquals(listOf("Dadi", "Nani"), several("grandma", "Dadi", "Nani"))
    }

    @Test
    fun `the exact name wins over every relative and every longer name`() {
        assertEquals("Mom", one("mom", "Mummy", "Mom Jio", "Mom", "Maa"))
        assertEquals("Mom ❤️", one("mom", "Mummy", "Mom Jio", "Mom ❤️"))
        assertEquals("Rahul", one("rahul", "Rahul Sharma", "Rahul", "Rahul Office"))
        assertEquals("Mama", one("mama", "Mummy", "Mama"))
    }

    @Test
    fun `no mom means no stranger`() {
        assertEquals(
            Who.Nobody,
            find("mom", "Tom", "Mohan", "Mon", "Mo", "Momin Khan", "Aarav Mummy", "Mom's Kitchen", "Moa", "Monica", "Dad", "Thomas", "M", "❤️"),
        )
        assertEquals(Who.Nobody, find("dad", "Dan", "Dada", "Danish", "Ryan Papa", "Papa John's Pizza Place"))
    }

    @Test
    fun `someone else's mother is only a guess`() {
        assertEquals(listOf("Aarav Mom"), near("mom", "Aarav Mom", "Tom"))
        assertEquals(listOf("Mummy Sunita"), near("mom", "Mummy Sunita"))
        assertEquals("Mom Sunita", one("mom", "Mom Sunita", "Aarav Mom"))
    }

    @Test
    fun `what the microphone may have misheard can suggest someone, never decide`() {
        val people = people("Kiran Rao", "Mom")
        assertEquals(Who.Near(people.take(1)), PeopleMatch.find(people, "karen", listOf("kiran")))
        val rahuls = people("Rahul A", "Rahul B", "Rahul C", "Rahul D", "Rahul E", "Rahul F")
        assertEquals(Who.Near(rahuls.take(PeopleMatch.MAX_CHOICES)), PeopleMatch.find(rahuls, "zzz", listOf("rahul")))
        // "mom" was heard clearly enough: another guess never turns it into Tom.
        assertEquals(Who.Nobody, PeopleMatch.find(people("Tom"), "mom", listOf("tom")))
    }

    @Test
    fun `part of a name fits everyone who has it`() {
        assertEquals("Rahul Sharma", one("sharma", "Rahul Sharma", "Rahul Verma"))
        assertEquals("Rahul Sharma", one("sharma ji", "Rahul Sharma", "Rahul Verma"))
        assertEquals(listOf("Rahul Sharma", "Rahul Verma"), several("rahul", "Rahul Sharma", "Rahul Verma", "Ravi"))
        assertEquals(6, several("rahul", "Rahul A", "Rahul B", "Rahul C", "Rahul D", "Rahul E", "Rahul F").size)
    }

    @Test
    fun `a name that only sounds alike is a guess, and a far one is nobody`() {
        assertEquals(listOf("Kiran"), near("karan", "Kiran", "Meera"))
        assertEquals(Who.Nobody, find("karan", "Meera", "Aman", "Kavya", "Tarun Gupta"))
        assertEquals(Who.Nobody, find("ana", "Ann Lee", "Amy", "Asa"))
    }

    @Test
    fun `names in another script are found both ways`() {
        assertEquals("राहुल", one("rahul", "राहुल", "रोहित"))
        assertEquals("Rahul", one("राहुल", "Rahul", "Rohit"))
        assertEquals("Анна", one("anna", "Анна", "Иван"))
        assertEquals("José", one("jose", "José", "Josh"))
        // Without the vowel signs these two would be one name.
        assertEquals("राम", one("राम", "राम", "रमा"))
    }

    @Test
    fun `words added after a name are not part of it, unless somebody is saved that way`() {
        listOf("rahul bhai", "rahul na", "rahul again", "rahul quickly", "rahul karo", "rahul's phone", "rahul bhai please").forEach {
            assertEquals(it, "Rahul Verma", one(it, "Rahul Verma", "Mom"))
        }
        listOf("mom na", "mom again", "mom's phone", "my mom please").forEach { assertEquals(it, "Mom", one(it, "Mom", "Tom")) }
        assertEquals("Rahul Bhai", one("rahul bhai", "Rahul Bhai", "Rahul"))
        assertEquals("Didi", one("didi", "Didi", "Mom"))
    }

    @Test
    fun `somebody who isn't saved is never taken for a namesake`() {
        assertEquals(listOf("Rahul Verma"), near("rahul gandhi", "Rahul Verma", "Mom"))
        assertEquals(listOf("Rahul Verma", "Rahul Mehta"), near("rahul gandhi", "Rahul Verma", "Rahul Mehta"))
        assertEquals(listOf("Amit Rao"), near("doctor amit", "Amit Rao", "Mom"))
        assertEquals(Who.Nobody, find("the italian place", "Mom", "The Taj"))
        assertEquals(Who.Nobody, find("mom's kitchen", "Mom", "Dad"))
    }

    @Test
    fun `a number that isn't there is said, never swapped`() {
        val rahul = Person("Rahul", listOf(PhoneLine("98765 43210", "mobile", mobile = true)))
        mapOf(
            "rahul at work" to "a work number", "rahul at work please" to "a work number", "rahul's office number" to "an office number", "rahul 9999" to "a number ending 9999",
            "rahul on mobile" to null, "rahul" to null, "rahul 3210" to null,
        ).forEach { (said, missing) -> assertEquals(said, missing, PeopleMatch.missingLine(rahul, said)) }
        assertEquals(null, PeopleMatch.missingLine(rahul.copy(name = "Rahul Office"), "rahul office"))
        // Two work numbers: neither is missing, and the mobile is not a stand-in.
        val two = rahul.copy(lines = rahul.lines + PhoneLine("011 2345 6789", "work") + PhoneLine("011 2345 6780", "work"))
        assertEquals(null, PeopleMatch.missingLine(two, "rahul at work"))
        assertEquals(null, PeopleMatch.line(two, "rahul at work"))
    }

    @Test
    fun `a named number is used, and someone saved with that word still comes first`() {
        val mom = Person("Mom", listOf(PhoneLine("98765 43210", "mobile", mobile = true), PhoneLine("011 2345 6789", "work")))
        listOf("mom work", "mom at work", "mom's work number", "my mom's office", "mom on her work phone", "mom 6789", "mom work quickly", "mom at work please", "mom 6789 now").forEach {
            assertEquals(it, Who.One(mom), PeopleMatch.find(listOf(mom), it))
            assertEquals(it, "work", PeopleMatch.line(mom, it)?.type)
        }
        listOf("mom", "mom's number", "mom on mobile", "mom home").forEach {
            assertEquals(it, Who.One(mom), PeopleMatch.find(listOf(mom), it))
            assertEquals(it, "mobile", PeopleMatch.line(mom, it)?.type)
        }
        assertEquals("Rahul Office", one("rahul office", "Rahul", "Rahul Office"))
    }

    @Test
    fun `people with the same name are told apart by their number`() {
        fun person(name: String, number: String, type: String) = Person(name, listOf(PhoneLine(number, type, mobile = type == "mobile")))
        val mobile = person("Rahul", "98765 43210", "mobile")
        assertEquals(listOf("Rahul mobile", "Rahul work"), Wording.labels(listOf(mobile, person("Rahul", "011 2345 6789", "work"))))
        assertEquals(
            listOf("Rahul \u2764\uFE0F ending 3210", "Rahul \uD83C\uDFCF ending 1111", "Rahul Sharma"),
            Wording.labels(listOf(mobile.copy(name = "Rahul \u2764\uFE0F"), person("Rahul \uD83C\uDFCF", "91111 11111", "mobile"), person("Rahul Sharma", "92222 22222", "mobile"))),
        )
    }

    @Test
    fun `names are said without emoji`() {
        assertEquals("Mom", Wording.name("Mom ❤️"))
        assertEquals("Mom", Wording.name("👩‍👧 Mom"))
        assertEquals("क्षितिज", Wording.name("क्षितिज"))
        assertEquals("❤️", Wording.name("❤️"))
        assertEquals("A, B or C", Wording.either(listOf("A", "B", "C")))
    }

    private fun one(said: String, vararg names: String): String? = when (val who = find(said, *names)) {
        is Who.One -> who.person.name
        else -> "$who"
    }

    private fun several(said: String, vararg names: String) = (find(said, *names) as Who.Several).people.map { it.name }

    private fun near(said: String, vararg names: String) = (find(said, *names) as Who.Near).people.map { it.name }

    private fun find(said: String, vararg names: String) = PeopleMatch.find(people(*names), said)

    private fun people(vararg names: String) = names.mapIndexed { i, name -> Person(name, listOf(PhoneLine("98765 4321$i", "mobile", mobile = true))) }
}
