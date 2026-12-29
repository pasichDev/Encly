package com.pasich.encly.presentation.screen

import com.pasich.encly.core.resources.Res
import com.pasich.encly.core.resources.error_database_open
import com.pasich.encly.core.resources.error_keystore_unavailable
import com.pasich.encly.core.resources.key_store_device_locked
import com.pasich.encly.core.resources.key_store_unavailable
import com.pasich.encly.core.resources.keyring_no_default
import com.pasich.encly.core.resources.keyring_not_running
import com.pasich.encly.core.resources.keyring_prompt_dismissed
import com.pasich.encly.core.resources.lock_device_locked
import com.pasich.encly.core.resources.lock_passphrase_slot_unusable
import com.pasich.encly.core.resources.lock_pin_key_lost
import com.pasich.encly.core.resources.lock_wrong_pin
import com.pasich.encly.core.resources.lock_wrong_recovery_phrase
import com.pasich.encly.presentation.viewmodel.PinUnlockResult
import com.pasich.encly.presentation.viewmodel.SeedUnlockResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LockFormStateTest {
    private val form = LockFormState()

    private fun typePin(pin: String) = pin.forEach { form.typeDigit(it.digitToInt()) }

    @Test
    fun aWrongPinBeforeTheLockoutShowsTheErrorAndShakes() {
        typePin("123456")
        assertEquals("123456", String(form.takePin()))

        form.onPinResult(PinUnlockResult.WRONG_PIN, lockoutRemainingMillis = 0L)

        assertEquals(Res.string.lock_wrong_pin, form.pinError)
        assertEquals(1, form.shakeKey)
        assertEquals(0, form.pinLength)
        assertEquals(0L, form.lockoutSeconds)
    }

    @Test
    fun theNextAttemptClearsTheError() {
        form.onPinResult(PinUnlockResult.WRONG_PIN, lockoutRemainingMillis = 0L)

        form.typeDigit(1)

        assertNull(form.pinError)
    }

    @Test
    fun aWrongPinThatStartsALockoutCountsItDownAndBlocksDigits() {
        form.onPinResult(PinUnlockResult.WRONG_PIN, lockoutRemainingMillis = 30_000L)

        assertEquals(30L, form.lockoutSeconds)
        form.typeDigit(1)
        assertEquals(0, form.pinLength)
    }

    @Test
    fun autoUnlockFiresOnlyOnTheDigitThatReachesTheRememberedLength() {
        val fired = "12345678".map { form.typeDigit(it.digitToInt(), autoUnlockLength = 8) }

        assertEquals(List(7) { false } + true, fired)
    }

    @Test
    fun autoUnlockOffNeverFires() {
        val fired = "123456789012".map { form.typeDigit(it.digitToInt(), autoUnlockLength = 0) }

        assertTrue(fired.none { it })
        assertEquals(12, form.pinLength)
    }

    /** The way in for a PIN longer than the length known: it is cut off once, then typed whole and sent by the button. */
    @Test
    fun afterAWrongPinALongerOneCanBeTypedToItsEnd() {
        "123456".forEach { form.typeDigit(it.digitToInt(), autoUnlockLength = 6) }
        form.takePin()
        form.onPinResult(PinUnlockResult.WRONG_PIN, lockoutRemainingMillis = 0L)

        val fired = "12345678".map { form.typeDigit(it.digitToInt(), autoUnlockLength = 6) }

        assertTrue(fired.none { it })
        assertEquals("12345678", String(form.takePin()))
    }

    @Test
    fun aDigitRefusedDuringALockoutNeverFiresAutoUnlock() {
        typePin("12345")
        form.onPinResult(PinUnlockResult.WRONG_PIN, lockoutRemainingMillis = 30_000L)

        assertFalse(form.typeDigit(6, autoUnlockLength = 6))
        assertEquals(5, form.pinLength)
    }

    @Test
    fun aDigitRefusedByAFullPinNeverFiresAutoUnlock() {
        typePin("123456789012")

        assertFalse(form.typeDigit(3, autoUnlockLength = 12))
    }

    @Test
    fun aWrongPhraseKeepsTheWordsAndShowsTheError() {
        form.phrase.onValueChange(0, "orbit cactus velvet")

        form.onSeedResult(SeedUnlockResult.WRONG_SEED)

        assertEquals(listOf("orbit", "cactus", "velvet"), form.phrase.words.take(3))
        assertEquals(Res.string.lock_wrong_recovery_phrase, form.phraseError)
        form.onPhraseEdited()
        assertNull(form.phraseError)
    }

    @Test
    fun backToThePinPadDropsTheWords() {
        form.useRecovery = true
        form.phrase.onValueChange(0, "orbit cactus")
        form.onSeedResult(SeedUnlockResult.WRONG_SEED)

        form.leaveRecovery()

        assertFalse(form.useRecovery)
        assertTrue(form.phrase.words.all(String::isEmpty))
        assertNull(form.phraseError)
    }

    @Test
    fun anUnlockRefusedByTheDeviceLockSaysSoOnThePinPadAndTheRecoveryForm() {
        form.onPinResult(PinUnlockResult.DEVICE_LOCKED, lockoutRemainingMillis = 0L)
        form.onSeedResult(SeedUnlockResult.DEVICE_LOCKED)

        assertEquals(Res.string.lock_device_locked, form.pinError)
        assertEquals(Res.string.lock_device_locked, form.phraseError)
        assertFalse(form.lockedOut)
    }

    @Test
    fun anUnavailableKeyStoreAsksToUnlockTheKeyringAndKeepsThePad() {
        form.onPinResult(PinUnlockResult.KEY_STORE_UNAVAILABLE, lockoutRemainingMillis = 0L)

        assertEquals(Res.string.key_store_unavailable, form.pinError)
        assertNull(form.phraseError)
        assertFalse(form.lockedOut)
    }

    @Test
    fun eachWayTheKeyringCanBeUnusableHasItsOwnMessage() {
        val cases = mapOf(
            PinUnlockResult.KEY_STORE_NOT_RUNNING to Res.string.keyring_not_running,
            PinUnlockResult.KEY_STORE_NO_DEFAULT to Res.string.keyring_no_default,
            PinUnlockResult.KEY_STORE_DISMISSED to Res.string.keyring_prompt_dismissed,
            PinUnlockResult.KEY_STORE_DEVICE_LOCKED to Res.string.key_store_device_locked,
        )
        for ((result, message) in cases) {
            form.onPinResult(result, lockoutRemainingMillis = 0L)
            assertEquals(message, form.pinError)
            assertFalse(form.keyNotFound)
            assertFalse(form.lockedOut)
        }
    }

    @Test
    fun aKeyThatIsNotFoundShowsItsOwnScreenWithTheWayOutNotAnErrorLine() {
        form.onPinResult(PinUnlockResult.KEY_NOT_FOUND, lockoutRemainingMillis = 0L)

        assertTrue(form.keyNotFound)
        assertNull(form.pinError)
        assertFalse(form.useRecovery)

        // Try again: back to the form, nothing left of the attempt.
        form.leaveKeyNotFound()
        assertFalse(form.keyNotFound)
        assertNull(form.pinError)
        assertFalse(form.useRecovery)

        // The recovery phrase: its form opens.
        form.onPinResult(PinUnlockResult.KEY_NOT_FOUND, lockoutRemainingMillis = 0L)
        form.recoverFromKeyNotFound()
        assertFalse(form.keyNotFound)
        assertTrue(form.useRecovery)
    }

    @Test
    fun aSecretSlotThisVersionCannotCheckIsSaidOnTheRecoveryForm() {
        form.useRecovery = true
        form.markSlotUnusable()

        assertEquals(Res.string.lock_passphrase_slot_unusable, form.phraseError)
        form.onPhraseEdited()
        assertNull(form.phraseError)
    }

    @Test
    fun aFailedKeyStoreHasItsOwnMessageAndADatabaseFailureKeepsItsOwn() {
        form.onPinResult(PinUnlockResult.KEY_STORE_FAILED, lockoutRemainingMillis = 0L)
        assertEquals(Res.string.error_keystore_unavailable, form.pinError)
        assertFalse(form.lockedOut)

        form.onPinResult(PinUnlockResult.DB_ERROR, lockoutRemainingMillis = 0L)
        assertEquals(Res.string.error_database_open, form.pinError)
    }

    @Test
    fun aBackgroundedUnlockShowsNoError() {
        form.onPinResult(PinUnlockResult.BACKGROUNDED, lockoutRemainingMillis = 0L)
        form.onSeedResult(SeedUnlockResult.BACKGROUNDED)

        assertNull(form.pinError)
        assertNull(form.phraseError)
        assertEquals(0, form.pinLength)
    }

    @Test
    fun theTypedDigitsAreWipedWhenTakenOrCleared() {
        typePin("12")
        form.deleteDigit()
        typePin("3456")
        assertEquals(5, form.pinLength)
        form.typeDigit(7)

        val taken = form.takePin()

        assertEquals("134567", String(taken))
        assertEquals(0, form.pinLength)
        typePin("99")
        form.clearPin()
        assertEquals(0, form.pinLength)
        assertEquals("a new PIN starts from nothing", "1", String(form.also { it.typeDigit(1) }.takePin()))
    }

    @Test
    fun aLostPinKeyExplainsItOnBothForms() {
        form.onPinResult(PinUnlockResult.KEY_LOST, lockoutRemainingMillis = 0L)

        assertEquals(Res.string.lock_pin_key_lost, form.pinError)
        assertEquals(Res.string.lock_pin_key_lost, form.phraseError)
    }

    @Test
    fun thePinTakesSixToTwelveDigitsAndIgnoresTheRest() {
        typePin("12345")
        assertFalse("five digits are no PIN", form.canSubmitPin)
        typePin("6")
        assertTrue(form.canSubmitPin)

        typePin("78901234567")

        assertEquals(12, form.pinLength)
        assertEquals("123456789012", String(form.takePin()))
    }

    @Test
    fun theDotsKeepTheLengthOfThePinThatWasSentForChecking() {
        typePin("12345678")

        form.takePin()

        assertEquals(0, form.pinLength)
        assertEquals(8, form.submittedLength)
    }
}
