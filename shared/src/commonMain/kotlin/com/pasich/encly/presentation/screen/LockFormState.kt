package com.pasich.encly.presentation.screen

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import com.pasich.encly.presentation.designsystem.RecoveryPhraseState
import com.pasich.encly.presentation.screen.pincode.PassphraseInput
import com.pasich.encly.presentation.screen.pincode.PinBuffer
import com.pasich.encly.presentation.screen.pincode.lockoutSecondsLeft
import com.pasich.encly.presentation.viewmodel.PinUnlockResult
import com.pasich.encly.presentation.viewmodel.SeedUnlockResult
import org.jetbrains.compose.resources.StringResource

/**
 * What the lock screen's forms show: the PIN typed so far (or the passphrase, where the secret is one), the recovery
 * phrase, and the last error of each. Held by [LockScreen] itself, above the "Unlocking…" view that replaces the
 * forms while a credential is checked, so a wrong PIN or phrase is still shown afterwards
 * instead of being lost with the form that asked for it.
 */
@Stable
@Suppress("TooManyFunctions") // One small handler per field of the PIN and phrase forms.
internal class LockFormState(maxPassphraseUnits: Int = PassphraseInput.MAX_TYPED_CHARS) {
    /** The recovery-phrase form is shown instead of the PIN pad. */
    var useRecovery by mutableStateOf(false)

    /** How many digits the PIN had when it was sent to be checked: the dots stay full meanwhile. */
    var submittedLength by mutableIntStateOf(0)
        private set

    /** The digits typed so far, wiped when taken or cleared (see [PinBuffer]). */
    private val pinDigits = PinBuffer()

    /** The passphrase typed so far, where the unlock secret is one (see [PassphraseInput]). */
    val passphrase = PassphraseInput(maxPassphraseUnits)

    /** How many PIN digits are typed. */
    val pinLength: Int get() = pinDigits.length

    var pinError by mutableStateOf<StringResource?>(null)
        private set

    /** Changes on every wrong PIN, so the dots shake again. */
    var shakeKey by mutableIntStateOf(0)
        private set

    var lockoutSeconds by mutableLongStateOf(0L)

    /**
     * The keyring answered but holds no key: the screen that says so (try again, the recovery phrase, and last of all
     * a wipe) replaces the forms until the user leaves it.
     */
    var keyNotFound by mutableStateOf(false)

    /** The recovery words typed so far. */
    val phrase = RecoveryPhraseState()

    var phraseError by mutableStateOf<StringResource?>(null)
        private set

    /** After a wrong PIN nothing is sent by itself: a PIN longer than the known length could never be typed whole. */
    private var waitsForButton = false

    val lockedOut: Boolean get() = lockoutSeconds > 0L

    /** A digit on the keypad; the first digit of a new attempt clears the last error. */
    fun typeDigit(digit: Int) {
        if (pinDigits.isFull || lockedOut || digit !in 0..MAX_DIGIT) return
        if (pinLength == 0) pinError = null
        pinDigits.add(digit)
    }

    /**
     * Types [digit] and says whether it made the PIN [autoUnlockLength] digits long, so the lock screen sends it
     * without the Unlock button (auto-unlock; 0 when it is off). True only for the digit that reaches the length,
     * never for a digit that was refused (a full PIN, a lockout), and never after a wrong PIN on this lock screen.
     */
    fun typeDigit(digit: Int, autoUnlockLength: Int): Boolean {
        val before = pinLength
        typeDigit(digit)
        return !waitsForButton && autoUnlockLength > 0 && pinLength != before && pinLength == autoUnlockLength
    }

    fun deleteDigit() = pinDigits.deleteLast()

    /** Enough digits are typed to be a PIN; the Unlock button is on from here, nothing is sent by itself. */
    val canSubmitPin: Boolean get() = pinDigits.canSubmit

    /** The PIN, taken out of the form to be checked. The caller wipes the copy. */
    fun takePin(): CharArray {
        submittedLength = pinDigits.length
        return pinDigits.take()
    }

    /** Something is typed in the passphrase field; the Unlock button is on from here, nothing is sent by itself. */
    val canSubmitPassphrase: Boolean get() = passphrase.canSubmit

    /** The passphrase, taken out of the field to be checked, which is emptied. The caller wipes the copy. */
    fun takePassphrase(): CharArray = passphrase.take()

    /** An edit of the passphrase; the first one of a new attempt clears the last error. */
    fun onPassphraseEdited() {
        if (pinError != null) pinError = null
    }

    /** Forgets the typed digits, and the typed passphrase. */
    fun clearPin() {
        pinDigits.clear()
        passphrase.clear()
    }

    fun onPinResult(result: PinUnlockResult, lockoutRemainingMillis: Long) {
        when (result) {
            PinUnlockResult.WRONG_PIN -> {
                pinError = Res.string.lock_wrong_pin
                waitsForButton = true
                shakeKey++
                lockoutSeconds = lockoutSecondsLeft(lockoutRemainingMillis)
            }

            PinUnlockResult.DB_ERROR -> pinError = Res.string.error_database_open

            PinUnlockResult.KEY_STORE_UNAVAILABLE -> pinError = Res.string.key_store_unavailable

            PinUnlockResult.KEY_STORE_NOT_RUNNING -> pinError = Res.string.keyring_not_running

            PinUnlockResult.KEY_STORE_NO_DEFAULT -> pinError = Res.string.keyring_no_default

            PinUnlockResult.KEY_STORE_DISMISSED -> pinError = Res.string.keyring_prompt_dismissed

            PinUnlockResult.KEY_STORE_DEVICE_LOCKED -> pinError = Res.string.key_store_device_locked

            PinUnlockResult.KEY_NOT_FOUND -> keyNotFound = true

            PinUnlockResult.KEY_STORE_FAILED -> pinError = Res.string.error_keystore_unavailable

            PinUnlockResult.DEVICE_LOCKED -> pinError = Res.string.lock_device_locked

            PinUnlockResult.LOCKED_OUT -> lockoutSeconds = lockoutSecondsLeft(lockoutRemainingMillis)

            // The PIN can no longer unlock here: the recovery form says why, when there is one.
            PinUnlockResult.KEY_LOST -> {
                pinError = Res.string.lock_pin_key_lost
                phraseError = Res.string.lock_pin_key_lost
            }

            PinUnlockResult.SUCCESS, PinUnlockResult.BACKGROUNDED -> Unit
        }
    }

    /** Any edit of the words clears the last error. */
    fun onPhraseEdited() {
        phraseError = null
    }

    /** System back: from the recovery form to the PIN pad; the PIN pad itself stays. */
    fun back() {
        if (useRecovery) leaveRecovery()
    }

    /** The stored secret slot is of a format this version cannot check: the recovery form says so, once. */
    fun markSlotUnusable() {
        phraseError = Res.string.lock_passphrase_slot_unusable
    }

    /** "Try again" on the missing-key screen: back to the form, with nothing left of the attempt. */
    fun leaveKeyNotFound() {
        keyNotFound = false
        pinError = null
    }

    /** The recovery phrase from the missing-key screen. */
    fun recoverFromKeyNotFound() {
        keyNotFound = false
        useRecovery = true
    }

    /** Back to the PIN pad; the typed words are dropped. */
    fun leaveRecovery() {
        useRecovery = false
        phrase.clear()
        phraseError = null
    }

    /** A wrong phrase stays in the field, with the error under it, so it can be corrected. */
    fun onSeedResult(result: SeedUnlockResult) {
        when (result) {
            SeedUnlockResult.WRONG_SEED -> phraseError = Res.string.lock_wrong_recovery_phrase
            SeedUnlockResult.DB_ERROR -> phraseError = Res.string.error_database_open
            SeedUnlockResult.DEVICE_LOCKED -> phraseError = Res.string.lock_device_locked
            SeedUnlockResult.SUCCESS, SeedUnlockResult.BACKGROUNDED -> Unit
        }
    }

    private companion object {
        const val MAX_DIGIT = 9
    }
}
