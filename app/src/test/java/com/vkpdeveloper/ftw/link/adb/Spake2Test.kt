package com.vkpdeveloper.ftw.link.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigInteger

class Spake2Test {
    private val client = "adb pair client\u0000".toByteArray()
    private val server = "adb pair server\u0000".toByteArray()

    @Test
    fun `the base point times a scalar matches Ed25519`() {
        // RFC 8032 style: the public key of seed 00..1f is its clamped scalar times the base point.
        val scalar = BigInteger("6f8eff1f84f125a1e612dede40146d9d5549e02b76356981ef0a589ca4ee9438", 16)
        assertEquals("03a107bff3ce10be1d70dd18e74bc09967e4d6309ba50d5f1ddc8664125531b8", hex(Spake2.encode(Spake2.mul(Spake2.BASE, scalar))))
        assertEquals(Spake2.IDENTITY, Spake2.mul(Spake2.BASE, Spake2.L))
    }

    @Test
    fun `M and N are BoringSSL's points`() {
        assertEquals(BigInteger("31406539342727633121250288103050113562375374900226415211311216773867585644232"), Spake2.M.x)
        assertEquals(BigInteger("21177308356423958466833845032658859666296341766942662650232962324899758529114"), Spake2.M.y)
        assertEquals(BigInteger("49918732221787544735331783592030787422991506689877079631459872391322455579424"), Spake2.N.x)
        assertEquals(BigInteger("54629554431565467720832445949441049581317094546788069926228343916274969994000"), Spake2.N.y)
        assertArrayEquals(Spake2.hex("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e"), Spake2.encode(Spake2.M))
    }

    @Test
    fun `both sides get the same key with the same code, and different keys otherwise`() {
        val pw = "123456".toByteArray() + ByteArray(64) { it.toByte() }
        val alice = Spake2(true, client, server)
        val bob = Spake2(false, server, client)
        val a = alice.generateMessage(pw)
        val b = bob.generateMessage(pw)
        assertArrayEquals(alice.processMessage(b), bob.processMessage(a))

        val alice2 = Spake2(true, client, server)
        val eve = Spake2(false, server, client)
        val a2 = alice2.generateMessage(pw)
        val e = eve.generateMessage("654321".toByteArray() + ByteArray(64) { it.toByte() })
        assertFalse(alice2.processMessage(e).contentEquals(eve.processMessage(a2)))
    }

    @Test
    fun `a message off the curve is refused`() {
        // y = 2 has no x on Ed25519.
        val bad = ByteArray(32).also { it[0] = 2 }
        assertNull(Spake2.decode(bad))
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
}
