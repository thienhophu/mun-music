package com.munmusic.app.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class PinAuthTest {
    private var clock = 1_000L
    private val auth = PinAuth({ clock }, SecureRandom())
    private val wrongPin = if (auth.pin == "000000") "000001" else "000000"

    private fun lock() = repeat(5) { auth.login(wrongPin) }

    @Test fun thePinIsAlwaysSixPlainDigits() {
        val zeros = object : SecureRandom() {
            override fun nextInt(bound: Int) = 7
        }
        assertEquals("000007", PinAuth({ 0 }, zeros).pin)
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"))
            assertTrue(PinAuth({ 0 }, SecureRandom()).pin.matches(Regex("[0-9]{6}")))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test fun theRightPinGivesAWorkingToken() {
        val token = (auth.login(auth.pin) as LoginResult.Ok).token
        assertTrue(auth.isValid(token))
        assertTrue(token.length >= 32)
    }

    @Test fun madeUpTokensAreRejected() {
        val token = (auth.login(auth.pin) as LoginResult.Ok).token
        assertFalse(auth.isValid(null))
        assertFalse(auth.isValid(""))
        assertFalse(auth.isValid("made up"))
        assertFalse(auth.isValid(token.dropLast(1)))
        assertFalse(auth.isValid(token + "0"))
        assertFalse(auth.isValid(auth.pin))
    }

    @Test fun everyInstanceHasItsOwnToken() {
        val other = PinAuth({ clock }, SecureRandom())
        val token = (other.login(other.pin) as LoginResult.Ok).token
        assertFalse(auth.isValid(token))
        assertNotEquals(token, (auth.login(auth.pin) as LoginResult.Ok).token)
    }

    @Test fun fiveWrongPinsInARowLockForAMinute() {
        repeat(4) { assertEquals(LoginResult.WrongPin, auth.login(wrongPin)) }
        assertEquals(LoginResult.Locked(60), auth.login(wrongPin))
    }

    @Test fun theRightPinIsRefusedWhileLocked() {
        lock()
        assertEquals(LoginResult.Locked(60), auth.login(auth.pin))
        clock += 59_001
        assertEquals(LoginResult.Locked(1), auth.login(auth.pin))
        clock += 999
        assertTrue(auth.login(auth.pin) is LoginResult.Ok)
    }

    @Test fun tryingWhileLockedDoesNotExtendTheLock() {
        lock()
        clock += 30_000
        repeat(10) { assertEquals(LoginResult.Locked(30), auth.login(wrongPin)) }
        clock += 30_000
        repeat(4) { assertEquals(LoginResult.WrongPin, auth.login(wrongPin)) }
        assertEquals(LoginResult.Locked(60), auth.login(wrongPin))
    }

    @Test fun aRightPinResetsTheCount() {
        repeat(4) { auth.login(wrongPin) }
        auth.login(auth.pin)
        repeat(4) { assertEquals(LoginResult.WrongPin, auth.login(wrongPin)) }
    }

    @Test fun parallelGuessesGetNoExtraTries() {
        val pool = Executors.newFixedThreadPool(16)
        try {
            val results = pool.invokeAll(List(200) { Callable { auth.login(wrongPin) } }).map { it.get() }
            assertEquals(4, results.count { it == LoginResult.WrongPin })
            assertEquals(196, results.count { it is LoginResult.Locked })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun theTokenIsNotPrinted() {
        val ok = auth.login(auth.pin) as LoginResult.Ok
        assertFalse(ok.toString().contains(ok.token))
    }
}
