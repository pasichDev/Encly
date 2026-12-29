package com.pasich.encly.presentation.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import com.pasich.encly.core.resources.Res
import com.pasich.encly.core.resources.lock_back_to_pin
import com.pasich.encly.core.resources.lock_biometric_invalidated
import com.pasich.encly.core.resources.lock_recover_access
import com.pasich.encly.core.resources.lock_recovery_subtitle
import com.pasich.encly.core.resources.lock_recovery_title
import com.pasich.encly.core.resources.lock_subtitle
import com.pasich.encly.core.resources.lock_title
import com.pasich.encly.core.resources.lock_unlock
import com.pasich.encly.core.resources.lock_unlocking
import com.pasich.encly.core.resources.lock_use_recovery_phrase
import com.pasich.encly.core.security.SecretKind
import com.pasich.encly.core.security.SensitiveDataCleaner
import com.pasich.encly.platform.hostString
import com.pasich.encly.platform.secretString
import com.pasich.encly.presentation.designsystem.EnclyButton
import com.pasich.encly.presentation.designsystem.EnclyIcons
import com.pasich.encly.presentation.designsystem.EnclyTextButton
import com.pasich.encly.presentation.designsystem.RecoveryPhraseInput
import com.pasich.encly.presentation.designsystem.authCardApplies
import com.pasich.encly.presentation.screen.pincode.AuthLoading
import com.pasich.encly.presentation.screen.pincode.PinEntry
import com.pasich.encly.presentation.screen.pincode.PinEntryActions
import com.pasich.encly.presentation.screen.pincode.PinEntryScaffold
import com.pasich.encly.presentation.screen.pincode.PinLockoutTicker
import com.pasich.encly.presentation.screen.pincode.PinSubmit
import com.pasich.encly.presentation.screen.pincode.pinLockoutText
import com.pasich.encly.presentation.viewmodel.PinUnlockResult
import com.pasich.encly.presentation.viewmodel.SeedUnlockResult
import com.pasich.encly.ui.theme.EnclyTheme
import org.jetbrains.compose.resources.stringResource

/** What the lock screen offers besides the form on show: the fingerprint key and the recovery phrase. */
internal data class LockCapabilities(
    val biometricEnabled: Boolean,
    val recoveryAvailable: Boolean,
    /** The fingerprint slot was dropped because a new fingerprint was enrolled; the subtitle says so. */
    val biometricInvalidated: Boolean = false,
    /** What the vault's secret is: the PIN pad is shown for a PIN, a passphrase field for a passphrase. */
    val secretKind: SecretKind = SecretKind.PIN,
    /** The PIN is sent as soon as it has this many digits (auto-unlock); 0 waits for the Unlock button. */
    val autoUnlockLength: Int = 0,
)

/** The checks of a secret the lock screen can send; each wipes what it is given. */
internal class LockChecks(
    val pin: (pin: CharArray, onResult: (PinUnlockResult) -> Unit) -> Unit,
    val seed: (phrase: CharArray, onResult: (SeedUnlockResult) -> Unit) -> Unit,
)

/** What the lock screen's forms ask of the view model and of the screen (the view model stays in [LockScreen]). */
internal class LockActions(
    val checks: LockChecks,
    val lockoutRemainingMillis: () -> Long,
    val onUnlock: () -> Unit,
    /** The recovery phrase opened the vault: the PIN is forgotten, set a new one or keep it. */
    val onRecoveryUnlock: () -> Unit,
    /** The device-bound key is gone for good (see [PinUnlockResult.KEY_LOST]). */
    val onKeyLoss: () -> Unit,
    val onPromptBiometric: () -> Unit,
    /** The vault is erased from the missing-key screen, the last resort. */
    val onWipeVault: () -> Unit = {},
)

/** The form on show: the recovery phrase, or the PIN pad (the passphrase field where the secret is a passphrase). */
@Composable
internal fun LockForms(
    form: LockFormState,
    busy: Boolean,
    capabilities: LockCapabilities,
    actions: LockActions,
    modifier: Modifier = Modifier,
) {
    val card = authCardApplies()
    Box(modifier = if (card) modifier.fillMaxWidth() else modifier.fillMaxSize()) {
        if (form.keyNotFound) {
            KeyNotFoundContent(
                KeyNotFoundActions(
                    onTryAgain = form::leaveKeyNotFound,
                    onRecover = form::recoverFromKeyNotFound.takeIf { capabilities.recoveryAvailable },
                    onWipe = actions.onWipeVault,
                ),
            )
        } else if (form.useRecovery) {
            SeedLockContent(
                form = form,
                busy = busy,
                authenticateSeed = actions.checks.seed,
                onUnlock = actions.onRecoveryUnlock,
                kind = capabilities.secretKind,
            )
            // Drawn over the phrase form rather than instead of it, so it keeps its state. The PIN
            // form shows the check in place (full dots, breathing logo) and hands over to the reveal.
            if (busy) {
                if (card) {
                    AuthLoading(stringResource(Res.string.lock_unlocking), Modifier.matchParentSize(), inCard = true)
                } else {
                    AuthLoading(stringResource(Res.string.lock_unlocking))
                }
            }
        } else if (capabilities.secretKind == SecretKind.PASSWORD) {
            PassphraseLockContent(form, capabilities, busy, actions)
        } else {
            PinLockContent(form, capabilities, busy, actions)
        }
    }
}

@Composable
private fun PinLockContent(form: LockFormState, capabilities: LockCapabilities, busy: Boolean, actions: LockActions) {
    PinLockoutTicker(form.lockedOut, actions.lockoutRemainingMillis) { form.lockoutSeconds = it }
    // Digits typed but never submitted do not outlive the lock screen.
    DisposableEffect(form) { onDispose { form.clearPin() } }
    // Read when it runs: the button pressed right after the last digit sent the PIN finds the form already emptied,
    // and an empty PIN would be charged as an attempt.
    val submit = {
        if (form.canSubmitPin) {
            submitSecret(form.takePin(), actions.checks.pin, actions) { r, ms -> form.onPinResult(r, ms) }
        }
    }

    val shownError = form.pinError
    PinEntryScaffold(
        title = stringResource(Res.string.lock_title),
        bodyAtBottom = true,
        // The sub-heading slot carries the lockout countdown or the last error.
        subtitle = when {
            form.lockedOut -> pinLockoutText(form.lockoutSeconds)
            shownError != null -> hostString(shownError)
            capabilities.biometricInvalidated -> hostString(Res.string.lock_biometric_invalidated)
            else -> stringResource(Res.string.lock_subtitle)
        },
        subtitleIsError = form.lockedOut || shownError != null,
        subtitleTicks = form.lockedOut,
        busy = busy,
        inCard = authCardApplies(),
    ) { fit ->
        PinEntry(
            fit = fit,
            // The PIN is taken out of the form for the check; keep the dots as they were meanwhile.
            entered = if (busy) form.submittedLength else form.pinLength,
            error = shownError != null && form.pinLength == 0,
            shakeKey = form.shakeKey,
            enabled = !form.lockedOut && !busy,
            actions = PinEntryActions(
                onDigit = { digit -> if (form.typeDigit(digit, capabilities.autoUnlockLength) && !busy) submit() },
                onBackspace = form::deleteDigit,
                onBiometric = actions.onPromptBiometric.takeIf { capabilities.biometricEnabled },
            ),
            // A PIN is 6 to 12 digits: with auto-unlock on and its length known it is sent at its last digit,
            // otherwise the user says when it is complete. The button stays for a shorter wipe or duress PIN.
            submit = PinSubmit(
                text = stringResource(Res.string.lock_unlock),
                enabled = form.canSubmitPin && !busy,
                onClick = submit,
            ),
        )
        if (capabilities.recoveryAvailable) RecoveryLink(onUseRecovery = { form.useRecovery = true })
    }
}

/**
 * Sends [secret] (the PIN) to be checked by [authenticate], unless a lockout runs. The ViewModel wipes it
 * once it is checked; [onFailure] shows a result that did not unlock, with the lockout left.
 */
internal fun submitSecret(
    secret: CharArray,
    authenticate: (CharArray, (PinUnlockResult) -> Unit) -> Unit,
    actions: LockActions,
    onFailure: (PinUnlockResult, lockoutMillis: Long) -> Unit,
) {
    if (actions.lockoutRemainingMillis() > 0) {
        SensitiveDataCleaner.clear(secret)
        return
    }
    authenticate(secret) { result ->
        when (result) {
            PinUnlockResult.SUCCESS -> actions.onUnlock()

            PinUnlockResult.KEY_LOST -> {
                onFailure(result, actions.lockoutRemainingMillis())
                actions.onKeyLoss()
            }

            else -> onFailure(result, actions.lockoutRemainingMillis())
        }
    }
}

@Composable
private fun SeedLockContent(
    form: LockFormState,
    busy: Boolean,
    authenticateSeed: (phrase: CharArray, onResult: (SeedUnlockResult) -> Unit) -> Unit,
    onUnlock: () -> Unit,
    kind: SecretKind,
) {
    ReleaseFocusWhile(busy)
    val submit = {
        if (form.phrase.canSubmit && !busy) {
            authenticateSeed(form.phrase.toCharArray()) { result ->
                if (result == SeedUnlockResult.SUCCESS) onUnlock() else form.onSeedResult(result)
            }
        }
    }
    PinEntryScaffold(
        title = stringResource(Res.string.lock_recovery_title),
        subtitle = stringResource(Res.string.lock_recovery_subtitle),
        icon = EnclyIcons.Key,
        // The 12 cells need the room: no 96 dp top, so they stay above the keyboard.
        compact = true,
        inCard = authCardApplies(),
        // Pinned above the keyboard: typing the phrase must never hide the button.
        footer = {
            EnclyButton(
                text = stringResource(Res.string.lock_recover_access),
                onClick = submit,
                enabled = form.phrase.canSubmit && !busy,
            )
            EnclyTextButton(
                text = secretString(kind, Res.string.lock_back_to_pin),
                onClick = form::leaveRecovery,
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
            )
        },
    ) {
        RecoveryPhraseInput(
            state = form.phrase,
            enabled = !busy,
            error = form.phraseError?.let { secretString(kind, it) },
            onEdit = form::onPhraseEdited,
            onDone = submit,
            modifier = Modifier
                .padding(horizontal = EnclyTheme.spacing.gutter)
                .padding(top = EnclyTheme.spacing.l),
        )
    }
}

/** "Recover access with your recovery phrase" under the keypad. */
@Composable
private fun RecoveryLink(onUseRecovery: () -> Unit) {
    EnclyTextButton(
        text = stringResource(Res.string.lock_use_recovery_phrase),
        onClick = onUseRecovery,
        modifier = Modifier.padding(
            top = EnclyTheme.spacing.l,
            start = EnclyTheme.spacing.gutter,
            end = EnclyTheme.spacing.gutter,
        ),
    )
}

/**
 * The loading view covers a form but not the keyboard: while the phrase is checked the
 * field lets go of focus, so the keyboard closes and cannot type into it meanwhile.
 */
@Composable
internal fun ReleaseFocusWhile(busy: Boolean) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(busy) {
        if (busy) {
            focusManager.clearFocus(force = true)
            keyboard?.hide()
        }
    }
}
