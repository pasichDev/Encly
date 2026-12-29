package com.pasich.encly.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pasich.encly.core.common.UiText
import com.pasich.encly.core.di.platformIoDispatcher
import com.pasich.encly.core.resources.Res
import com.pasich.encly.core.resources.biometric_change_not_confirmed
import com.pasich.encly.core.resources.biometric_enroll_failed
import com.pasich.encly.core.resources.pin_update_failed
import com.pasich.encly.core.security.AuthType
import com.pasich.encly.core.security.AutoLock
import com.pasich.encly.core.security.AutoLockDelay
import com.pasich.encly.core.security.BiometricStatus
import com.pasich.encly.core.security.DuressPinChange
import com.pasich.encly.core.security.KeyStoreProblem
import com.pasich.encly.core.security.KeyboardPrivacy
import com.pasich.encly.core.security.PinChange
import com.pasich.encly.core.security.PinCheck
import com.pasich.encly.core.security.PinSecretPolicy
import com.pasich.encly.core.security.ScreenshotAllowance
import com.pasich.encly.core.security.SecretKind
import com.pasich.encly.core.security.SecurityManager
import com.pasich.encly.core.security.SensitiveDataCleaner
import com.pasich.encly.core.security.UnlockSecretPolicy
import com.pasich.encly.core.security.WipePinChange
import com.pasich.encly.platform.ScreenBiometricHost
import com.pasich.encly.platform.secretVariant
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@ContributesIntoMap(AppScope::class, binding<ViewModel>())
@ViewModelKey
@Suppress("TooManyFunctions") // One small entry point per setting on the Security page.
@Inject
class SecuritySettingsViewModel(
    private val securityManager: SecurityManager,
    private val keyboardPrivacy: KeyboardPrivacy,
    private val autoLock: AutoLock,
    private val screenshots: ScreenshotAllowance,
    /** What the vault's secret is; the graph always passes the real policy, the default only spares tests. */
    policy: UnlockSecretPolicy = PinSecretPolicy(),
) : ViewModel() {

    private val secrets = SecretChoice(policy)

    /** What the user types to unlock and to set the wipe and duress secrets: a PIN or a passphrase. */
    val secretKind: SecretKind = secrets.kind

    /** The most UTF-16 units a typed passphrase may have: the field takes no more. */
    val secretMaxUnits: Int = secrets.maxTypedUnits

    /** Why [typed] may not be the new secret (a passphrase the policy refuses), or null. [typed] stays the caller's. */
    fun refusalOf(typed: CharArray): SecretRefusal? = secrets.refusal(typed)

    /** Whether the two entries are the same secret. Both stay the caller's. */
    fun sameSecret(first: CharArray, second: CharArray): Boolean = secrets.same(first, second)

    /** A passphrase to offer, or null for a PIN. The caller wipes it. */
    fun suggestSecret(): CharArray? = secrets.suggest()

    private val _uiState = MutableStateFlow(SecuritySettingsUiState())
    val uiState: StateFlow<SecuritySettingsUiState> = _uiState.asStateFlow()

    /** The open enrol or disable prompt, if any (see [BiometricPromptGuard]). */
    private val biometricPrompt = BiometricPromptGuard()

    /** An enrol or disable prompt is open; taps on the switch are ignored meanwhile. */
    val biometricInFlight: Boolean get() = biometricPrompt.inFlight

    /** "Strict keyboard privacy" (see KeyboardPrivacy). */
    val strictKeyboard: StateFlow<Boolean> = keyboardPrivacy.strict

    fun setStrictKeyboard(enabled: Boolean) = keyboardPrivacy.setStrict(enabled)

    private val _autoUnlock = MutableStateFlow(securityManager.isAutoUnlockEnabled())

    /** "Unlock when the PIN is typed": the lock screen opens at the PIN's last digit (see SecurityManager). */
    val autoUnlock: StateFlow<Boolean> = _autoUnlock.asStateFlow()

    fun setAutoUnlock(enabled: Boolean) {
        if (securityManager.setAutoUnlockEnabled(enabled)) _autoUnlock.value = securityManager.isAutoUnlockEnabled()
    }

    /** How long the vault stays open after leaving the app (see AutoLock). */
    val autoLockDelay: StateFlow<AutoLockDelay> = autoLock.delay

    fun setAutoLockDelay(delay: AutoLockDelay) = autoLock.setDelay(delay)

    /**
     * "Allow screenshots until the app locks" is on. Turning it on goes through re-authentication
     * ([BackupAction.ALLOW_SCREENSHOTS]); turning it off needs none, and so does the next lock.
     */
    val screenshotsAllowed: StateFlow<Boolean> = screenshots.allowed

    fun stopAllowingScreenshots() = screenshots.revoke()

    init {
        refresh()
    }

    /** Reloads the vault's security state, e.g. after a recovery phrase was added. */
    fun refresh() {
        viewModelScope.launch {
            val authSettings = withContext(platformIoDispatcher) { securityManager.getSettingsAuth() }
            _uiState.value = _uiState.value.copy(
                isUserCreatedSeedKey = authSettings.isUserCreatedSeedKey,
                authType = authSettings.authType,
                biometricEnable = authSettings.isBiometricEnabled,
                biometricStatus = securityManager.biometricStatus(),
                hasPinSlot = authSettings.hasPinSlot,
                wipePinTurnedOff = authSettings.wipePinTurnedOff,
                hasDuressPin = authSettings.hasDuressPin,
                duressPinTurnedOff = authSettings.duressPinTurnedOff,
                loaded = true,
            )
        }
    }

    /**
     * False right after the vault was unlocked with the recovery phrase: the user forgot the
     * PIN, so the new one is set without it.
     */
    fun requiresCurrentPin(): Boolean = !securityManager.canResetPinWithoutCurrent()

    fun pinLockoutRemainingMillis(): Long = securityManager.pinLockoutRemainingMillis()

    /** What the device key store was missing when the last check or change found it unusable; see [keyStoreMessage]. */
    fun keyStoreProblem(): KeyStoreProblem? = securityManager.keyStoreProblem()

    /**
     * Checks [pin] against the vault and says what the check found: a wrong secret ([PinCheck.WRONG]), or a device key
     * store that did not answer (which says nothing about the secret). [pin] is wiped.
     */
    fun verifyCurrentPin(pin: CharArray, onResult: (PinCheck) -> Unit) {
        val job = viewModelScope.launch {
            val check = withContext(Dispatchers.Default) {
                try {
                    securityManager.verifyPinResult(pin)
                } finally {
                    SensitiveDataCleaner.clear(pin)
                }
            }
            val message = pinCheckError(check, securityManager.keyStoreProblem())
            if (message != null) {
                _uiState.value = _uiState.value.copy(
                    error = UiText.of(if (check == PinCheck.WRONG) secretVariant(message, secretKind) else message),
                )
            }
            onResult(check)
        }
        // Cancelled before the body began (the screen was left): the secret still goes.
        job.invokeOnCompletion { SensitiveDataCleaner.clear(pin) }
    }

    /** Makes [pin] the vault's new PIN; [pin] is wiped. */
    fun activationPinAuth(pin: CharArray, onResult: (PinChange) -> Unit = {}) {
        val job = viewModelScope.launch {
            val result = withContext(Dispatchers.Default) {
                try {
                    securityManager.changePin(pin)
                } finally {
                    SensitiveDataCleaner.clear(pin)
                }
            }
            when (result) {
                PinChange.SET -> _uiState.value = _uiState.value.copy(authType = AuthType.PIN, hasPinSlot = true)

                // The screen says why, next to the keypad.
                PinChange.IN_USE -> Unit

                PinChange.FAILED ->
                    _uiState.value =
                        _uiState.value.copy(error = UiText.of(secretVariant(Res.string.pin_update_failed, secretKind)))

                PinChange.KEY_STORE_UNAVAILABLE ->
                    _uiState.value =
                        _uiState.value.copy(error = UiText.of(keyStoreMessage(securityManager.keyStoreProblem())))
            }
            onResult(result)
        }
        job.invokeOnCompletion { SensitiveDataCleaner.clear(pin) }
    }

    /**
     * Makes [pin] the wipe PIN, replacing any earlier one; [pin] is wiped. Only reached after
     * [verifyCurrentPin] in the same screen.
     */
    fun setWipePin(pin: CharArray, onResult: (WipePinChange) -> Unit) {
        val job = viewModelScope.launch {
            val result = withContext(Dispatchers.Default) { securityManager.configureWipePin(pin) }
            if (result == WipePinChange.SET) _uiState.value = _uiState.value.copy(wipePinTurnedOff = false)
            onResult(result)
        }
        job.invokeOnCompletion { SensitiveDataCleaner.clear(pin) }
    }

    /** Turns the wipe PIN off (whether one was set is never known). */
    fun removeWipePin(onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = withContext(platformIoDispatcher) { securityManager.removeWipePin() }
            if (ok) _uiState.value = _uiState.value.copy(wipePinTurnedOff = false)
            onResult(ok)
        }
    }

    /**
     * Makes [pin] the duress PIN, replacing any earlier one; [pin] is wiped. Only reached after
     * [verifyCurrentPin] in the same screen.
     */
    fun setDuressPin(pin: CharArray, onResult: (DuressPinChange) -> Unit) {
        val job = viewModelScope.launch {
            val result = withContext(Dispatchers.Default) { securityManager.configureDuressPin(pin) }
            if (result == DuressPinChange.SET || result == DuressPinChange.SET_NEW_VAULT) {
                _uiState.value = _uiState.value.copy(hasDuressPin = true, duressPinTurnedOff = false)
            }
            onResult(result)
        }
        job.invokeOnCompletion { SensitiveDataCleaner.clear(pin) }
    }

    /** Turns the duress PIN off and deletes the decoy vault with its notes. */
    fun removeDuressPin(onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = withContext(platformIoDispatcher) { securityManager.removeDuressPin() }
            if (ok) _uiState.value = _uiState.value.copy(hasDuressPin = false, duressPinTurnedOff = false)
            onResult(ok)
        }
    }

    /**
     * Enabling biometrics performs the auth-bound CryptoObject enrollment itself.
     * Disabling an existing biometric slot requires a fresh strong-biometric confirmation.
     * Taps while either prompt is open are ignored: a second enrolment would replace the key the
     * first one is wrapping.
     */
    fun toggleBiometric(host: ScreenBiometricHost, enable: Boolean) {
        biometricPrompt.launch(host.owner) { release ->
            if (enable) enrollBiometric(host, release) else disableBiometric(host, release)
        }
    }

    private fun enrollBiometric(host: ScreenBiometricHost, release: () -> Boolean) {
        securityManager.enrollBiometric(host.biometric) { ok ->
            release()
            _uiState.value = _uiState.value.copy(
                biometricEnable = ok && securityManager.isBiometricEnabled(),
                error = if (ok) null else UiText.of(Res.string.biometric_enroll_failed),
            )
        }
    }

    private fun disableBiometric(host: ScreenBiometricHost, release: () -> Boolean) {
        securityManager.confirmBiometric(host.biometric) { confirmed ->
            release()
            if (confirmed) {
                securityManager.disableBiometric()
                _uiState.value = _uiState.value.copy(biometricEnable = false)
            } else {
                _uiState.value = _uiState.value.copy(
                    biometricEnable = securityManager.isBiometricEnabled(),
                    error = UiText.of(Res.string.biometric_change_not_confirmed),
                )
            }
        }
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(error = null)
    }

    data class SecuritySettingsUiState(
        val error: UiText? = null,
        val authType: AuthType = AuthType.NONE,
        val isUserCreatedSeedKey: Boolean = false,
        val biometricEnable: Boolean = false,
        val biometricStatus: BiometricStatus = BiometricStatus.UNAVAILABLE,
        /** A PIN slot exists, so a wipe PIN can be set next to it. */
        val hasPinSlot: Boolean = false,
        /** The PIN key was reset and any wipe PIN with it; Settings asks to set it again. */
        val wipePinTurnedOff: Boolean = false,
        /** The real vault has a duress PIN. */
        val hasDuressPin: Boolean = false,
        /** The PIN key was reset and the duress PIN with it; setting it again keeps the notes. */
        val duressPinTurnedOff: Boolean = false,
        /** The first [refresh] finished; until then the page shows nothing rather than guesses. */
        val loaded: Boolean = false,
    ) {
        val isBiometricAvailable: Boolean get() = biometricStatus == BiometricStatus.AVAILABLE
    }
}
