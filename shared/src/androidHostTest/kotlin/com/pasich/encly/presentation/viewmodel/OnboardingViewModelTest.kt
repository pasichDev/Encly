package com.pasich.encly.presentation.viewmodel

import com.pasich.encly.core.backup.BackupCipher
import com.pasich.encly.core.backup.BackupPayloadCodec
import com.pasich.encly.core.backup.BackupSecret
import com.pasich.encly.core.common.UiText
import com.pasich.encly.core.resources.Res
import com.pasich.encly.core.resources.backup_error_wrong_phrase
import com.pasich.encly.core.resources.key_store_device_locked
import com.pasich.encly.core.resources.key_store_unavailable
import com.pasich.encly.core.resources.keyring_no_default
import com.pasich.encly.core.resources.keyring_not_running
import com.pasich.encly.core.resources.keyring_prompt_dismissed
import com.pasich.encly.core.resources.pin_mismatch_retry
import com.pasich.encly.core.resources.pin_save_failed
import com.pasich.encly.core.security.KeyStoreProblem
import com.pasich.encly.core.security.Mnemonic
import com.pasich.encly.core.security.PinChange
import com.pasich.encly.core.security.SecurityManager
import com.pasich.encly.core.security.bip39.Bip39
import com.pasich.encly.data.backup.BackupDocuments
import com.pasich.encly.data.backup.BackupManager
import com.pasich.encly.data.backup.BackupMapper
import com.pasich.encly.data.backup.NoBackupPreferences
import com.pasich.encly.data.backup.PendingRestore
import com.pasich.encly.data.model.Note
import com.pasich.encly.domain.usecase.OnboardingUseCase
import com.pasich.encly.platform.DocumentRef
import com.pasich.encly.testutil.InMemoryKeyValueStore
import com.pasich.encly.testutil.InMemoryVaultDataStore
import com.pasich.encly.testutil.anyCharArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

/** The onboarding step machine: order, back, skip, verification and the restore path. */
@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingViewModelTest {

    private val words = Mnemonic.generate()
    private val wordList = String(words).split(" ")
    private lateinit var security: SecurityManager
    private lateinit var store: InMemoryVaultDataStore
    private lateinit var pending: PendingRestore
    private lateinit var documents: BackupDocuments
    private var vaultSeed: String? = "not created"

    private fun anyChars(): CharArray? = ArgumentMatchers.any()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        security = mock(SecurityManager::class.java)
        `when`(security.generateMnemonicCode()).thenAnswer { words.copyOf() }
        `when`(security.initializeNewVault(anyChars())).thenAnswer {
            vaultSeed = it.getArgument<CharArray?>(0)?.let(::String)
            true
        }
        `when`(security.changePin(anyCharArray())).thenReturn(PinChange.SET)
        `when`(security.isValidRecoveryPhrase(anyChars() ?: CharArray(0))).thenAnswer {
            Bip39().isValid(it.getArgument<CharArray>(0))
        }
        store = InMemoryVaultDataStore()
        documents = mock(BackupDocuments::class.java)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(biometric: Boolean = false): OnboardingViewModel {
        `when`(security.biometricAvailable()).thenReturn(biometric)
        val backupManager = BackupManager(security, store, InMemoryKeyValueStore(), NoBackupPreferences)
        pending = PendingRestore(backupManager)
        return OnboardingViewModel(OnboardingUseCase(security, backupManager, pending), documents)
    }

    private val OnboardingViewModel.state get() = uiState.value

    private suspend fun OnboardingViewModel.settled() = uiState.first { !it.isLoading }

    private fun OnboardingViewModel.typePin(pin: String) = pin.forEach { onPinDigit(it.digitToInt()) }

    private fun OnboardingViewModel.choosePin(pin: String = "123456") {
        typePin(pin)
        submitPin()
        typePin(pin)
        submitPin()
    }

    private fun OnboardingViewModel.answerAll() = state.verificationWords.forEach { (index, word) ->
        updateUserAnswer(index, word)
    }

    // --- the create path ---------------------------------------------------------------------

    @Test
    fun theFlowStartsOnWelcomeWithoutProgress() {
        val vm = viewModel()

        assertEquals(OnboardingStep.WELCOME, vm.state.step)
        assertNull(vm.state.progress)
        assertFalse(vm.state.canGoBack)
    }

    @Test
    fun theCreatePathRunsPinPhraseCheckReadyAndWritesOnlyAtTheEnd() = runTest {
        val vm = viewModel()

        vm.getStarted()
        assertEquals(OnboardingStep.PIN, vm.state.step)
        assertEquals(StepProgress(1, 4), vm.state.progress)

        vm.choosePin()
        assertEquals(OnboardingStep.RECOVERY_INFO, vm.state.step)
        assertEquals(StepProgress(2, 4), vm.state.progress)

        vm.createPhrase()
        assertEquals(OnboardingStep.PHRASE, vm.state.step)
        assertEquals(StepProgress(3, 4), vm.state.progress)
        assertEquals(wordList, vm.state.words)

        vm.startSeedPhraseVerification()
        assertEquals(OnboardingStep.VERIFY, vm.state.step)
        assertEquals(StepProgress(3, 4), vm.state.progress)
        val indices = vm.state.verificationWords.map { it.first }
        assertEquals("three distinct words, in ascending order", indices.distinct().sorted(), indices)
        assertEquals(3, indices.size)

        // Nothing is written until the check passes.
        verify(security, never()).initializeNewVault(anyChars())
        verify(security, never()).changePin(anyCharArray())

        vm.answerAll()
        assertTrue(vm.state.isVerificationComplete)
        vm.completeVerification()
        vm.settled()

        assertEquals(OnboardingStep.READY, vm.state.step)
        assertEquals(StepProgress(4, 4), vm.state.progress)
        assertFalse("Ready has no way back", vm.state.canGoBack)
        assertEquals(SecurityType.USER_MANAGED, vm.state.securityType)
        assertEquals(String(words), vaultSeed)
        assertTrue("the words are dropped once the vault exists", vm.state.words.isEmpty())
        val order = inOrder(security)
        order.verify(security).initializeNewVault(anyChars())
        order.verify(security).changePin("123456".toCharArray())
    }

    @Test
    fun differentPinsStartTheEntryOver() {
        val vm = viewModel()
        vm.getStarted()

        vm.typePin("123456")
        vm.submitPin()
        assertTrue(vm.state.isConfirmingPin)
        vm.typePin("654321")
        vm.submitPin()

        assertEquals(OnboardingStep.PIN, vm.state.step)
        assertFalse(vm.state.isConfirmingPin)
        assertEquals(0, vm.state.pinLength)
        assertEquals(UiText.of(Res.string.pin_mismatch_retry), vm.state.pinError)
    }

    @Test
    fun thePinTakesSixToTwelveDigitsAndContinueNeedsAtLeastSix() {
        val vm = viewModel()
        vm.getStarted()

        vm.typePin("12345")
        vm.submitPin()
        assertEquals(5, vm.state.pinLength)
        assertFalse("five digits do not continue", vm.state.isConfirmingPin)

        vm.typePin("67890123456")
        assertEquals(12, vm.state.pinLength)
    }

    @Test
    fun aPinLongerThanSixDigitsIsConfirmedWhole() {
        val vm = viewModel()
        vm.getStarted()

        vm.typePin("12345678")
        vm.submitPin()
        assertTrue(vm.state.isConfirmingPin)
        vm.typePin("12345678")
        vm.submitPin()

        assertEquals(OnboardingStep.RECOVERY_INFO, vm.state.step)
    }

    @Test
    fun aLongerPinAndItsPrefixDoNotMatch() {
        val vm = viewModel()
        vm.getStarted()

        vm.typePin("12345678")
        vm.submitPin()
        vm.typePin("123456")
        vm.submitPin()

        assertEquals(OnboardingStep.PIN, vm.state.step)
        assertEquals(UiText.of(Res.string.pin_mismatch_retry), vm.state.pinError)
    }

    @Test
    fun backWalksTheStepsInReverse() {
        val vm = viewModel()
        vm.getStarted()
        vm.choosePin()
        vm.createPhrase()
        vm.startSeedPhraseVerification()

        vm.back()
        assertEquals(OnboardingStep.PHRASE, vm.state.step)
        assertTrue(vm.state.verificationWords.isEmpty())
        vm.back()
        assertEquals(OnboardingStep.RECOVERY_INFO, vm.state.step)
        vm.back()
        assertEquals(OnboardingStep.PIN, vm.state.step)
        assertFalse("the PIN is chosen again", vm.state.isConfirmingPin)
        assertEquals(0, vm.state.pinLength)
        vm.back()
        assertEquals(OnboardingStep.WELCOME, vm.state.step)
        vm.back()
        assertEquals(OnboardingStep.WELCOME, vm.state.step)
    }

    @Test
    fun theWordsStayTheSameWhenComingBackToThem() {
        val vm = viewModel()
        vm.getStarted()
        vm.choosePin()
        vm.createPhrase()
        vm.back()
        vm.createPhrase()

        assertEquals(wordList, vm.state.words)
        verify(security).generateMnemonicCode()
    }

    @Test
    fun skippingThePhraseCreatesAVaultWithoutRecoveryAndGoesToReady() = runTest {
        val vm = viewModel()
        vm.getStarted()
        vm.choosePin()

        vm.skipPhrase()
        vm.settled()

        assertEquals(OnboardingStep.READY, vm.state.step)
        assertEquals(SecurityType.AUTO_MANAGED, vm.state.securityType)
        assertNull("no recovery seed", vaultSeed)
        verify(security).changePin("123456".toCharArray())
    }

    @Test
    fun wrongWordsDoNotPassTheCheck() = runTest {
        val vm = viewModel()
        vm.getStarted()
        vm.choosePin()
        vm.createPhrase()
        vm.startSeedPhraseVerification()
        val (first, word) = vm.state.verificationWords.first()

        vm.updateUserAnswer(first, word.take(1))
        assertEquals("still typing", AnswerState.TYPING, vm.state.answerState(first))
        vm.updateUserAnswer(first, "z".repeat(word.length))
        assertEquals(AnswerState.WRONG, vm.state.answerState(first))
        vm.state.verificationWords.drop(1).forEach { (index, right) -> vm.updateUserAnswer(index, right) }

        assertFalse(vm.state.isVerificationComplete)
        vm.completeVerification()
        assertEquals(OnboardingStep.VERIFY, vm.state.step)
        verify(security, never()).initializeNewVault(anyChars())

        vm.updateUserAnswer(first, " ${word.uppercase()} ")
        assertEquals("trimmed and case-insensitive", AnswerState.CORRECT, vm.state.answerState(first))
        assertTrue(vm.state.isVerificationComplete)
    }

    @Test
    fun aPinSlotThatFailsKeepsTheStepSoTheSameButtonRetries() = runTest {
        `when`(security.changePin(anyCharArray())).thenReturn(PinChange.FAILED)
        val vm = viewModel()
        vm.getStarted()
        vm.choosePin()
        vm.createPhrase()
        vm.startSeedPhraseVerification()
        vm.answerAll()

        vm.completeVerification()
        vm.settled()
        assertEquals(OnboardingStep.VERIFY, vm.state.step)
        assertEquals(UiText.of(Res.string.pin_save_failed), vm.state.error)

        `when`(security.changePin(anyCharArray())).thenReturn(PinChange.SET)
        vm.completeVerification()
        vm.settled()
        assertEquals(OnboardingStep.READY, vm.state.step)
        verify(security, times(2)).changePin("123456".toCharArray())
    }

    @Test
    fun aPhoneNeverAsksTheKeyStoreBeforeThePinStep() = runTest {
        val vm = viewModel()

        vm.getStarted()

        assertEquals(OnboardingStep.PIN, vm.state.step)
        verify(security, never()).prepareKeyStore()
    }

    @Test
    fun theDesktopKeyringIsAskedBeforeAnySecretIsChosen() = runTest {
        `when`(security.keyStoreMayNeedPreparing()).thenReturn(true)
        `when`(security.prepareKeyStore()).thenReturn(null)
        val vm = viewModel()

        vm.getStarted()
        vm.settled()

        assertEquals(OnboardingStep.PIN, vm.state.step)
        assertNull(vm.state.keyStoreProblem)
        assertNull(vm.state.error)
        verify(security).prepareKeyStore()
    }

    @Test
    fun aKeyringThatIsNotReadyIsSaidOnWelcomeAndTryAgainAsksAgain() = runTest {
        `when`(security.keyStoreMayNeedPreparing()).thenReturn(true)
        val cases = mapOf(
            KeyStoreProblem.NOT_RUNNING to Res.string.keyring_not_running,
            KeyStoreProblem.LOCKED to Res.string.key_store_unavailable,
            KeyStoreProblem.NO_DEFAULT to Res.string.keyring_no_default,
            KeyStoreProblem.DISMISSED to Res.string.keyring_prompt_dismissed,
            KeyStoreProblem.DEVICE_LOCKED to Res.string.key_store_device_locked,
            KeyStoreProblem.OTHER to Res.string.key_store_unavailable,
        )
        val vm = viewModel()
        for ((problem, message) in cases) {
            `when`(security.prepareKeyStore()).thenReturn(problem)

            vm.getStarted()
            vm.settled()

            assertEquals(OnboardingStep.WELCOME, vm.state.step)
            assertEquals(problem, vm.state.keyStoreProblem)
            assertEquals(UiText.of(message), vm.state.error)
            assertFalse(vm.state.isLoading)
        }

        // The user fixed it: the same button goes on, with the old message gone.
        `when`(security.prepareKeyStore()).thenReturn(null)
        vm.getStarted()
        vm.settled()
        assertEquals(OnboardingStep.PIN, vm.state.step)
        assertNull(vm.state.keyStoreProblem)
        assertNull(vm.state.error)
    }

    @Test
    fun theBackupPathChecksTheKeyringToAndTryAgainRepeatsThatPath() = runTest {
        `when`(security.keyStoreMayNeedPreparing()).thenReturn(true)
        `when`(security.prepareKeyStore()).thenReturn(KeyStoreProblem.NOT_RUNNING)
        val vm = viewModel()

        vm.startRestore()
        vm.settled()
        assertEquals(OnboardingStep.WELCOME, vm.state.step)
        assertEquals(KeyStoreProblem.NOT_RUNNING, vm.state.keyStoreProblem)

        `when`(security.prepareKeyStore()).thenReturn(null)
        vm.getStarted() // the footer's "Try again"
        vm.settled()

        assertEquals(OnboardingStep.RESTORE, vm.state.step)
        assertEquals(OnboardingPath.RESTORE, vm.state.path)
    }

    @Test
    fun aKeyringThatCannotBeUsedWhenThePinIsSetSaysWhatIsMissing() = runTest {
        `when`(security.changePin(anyCharArray())).thenReturn(PinChange.KEY_STORE_UNAVAILABLE)
        `when`(security.keyStoreProblem()).thenReturn(KeyStoreProblem.NO_DEFAULT)
        val vm = viewModel()
        vm.getStarted()
        vm.choosePin()
        vm.skipPhrase()

        assertEquals(UiText.of(Res.string.keyring_no_default), vm.settled().error)
    }

    @Test
    fun aLockedKeyringSaysSoInsteadOfTheGenericPinFailure() = runTest {
        `when`(security.changePin(anyCharArray())).thenReturn(PinChange.KEY_STORE_UNAVAILABLE)
        val vm = viewModel()
        vm.getStarted()
        vm.choosePin()
        vm.createPhrase()
        vm.startSeedPhraseVerification()
        vm.answerAll()

        vm.completeVerification()
        vm.settled()

        assertEquals(OnboardingStep.VERIFY, vm.state.step)
        assertEquals(UiText.of(Res.string.key_store_unavailable), vm.state.error)
    }

    @Test
    fun biometricEnrolmentIsRequestedAtReadyOnlyWhenWantedAndAvailable() = runTest {
        val wanted = viewModel(biometric = true)
        wanted.getStarted()
        assertTrue("the switch defaults on", wanted.state.biometricRequested)
        wanted.choosePin()
        wanted.skipPhrase()
        wanted.settled()
        assertTrue(wanted.state.biometricPending)

        val declined = viewModel(biometric = true)
        declined.getStarted()
        declined.setBiometricRequested(false)
        declined.choosePin()
        declined.skipPhrase()
        declined.settled()
        assertFalse(declined.state.biometricPending)

        val unavailable = viewModel(biometric = false)
        unavailable.getStarted()
        unavailable.choosePin()
        unavailable.skipPhrase()
        unavailable.settled()
        assertFalse(unavailable.state.biometricPending)
    }

    // --- the restore path --------------------------------------------------------------------

    private suspend fun backupFile(): ByteArray {
        val source = InMemoryVaultDataStore().apply { insertNote(Note(title = "Plan", value = "[]", uid = "n-plan")) }
        val plaintext = BackupPayloadCodec.encode(BackupMapper.toPayload(source.snapshot(), exportedAt = 1))
        return BackupCipher.seal(plaintext, BackupSecret.RecoveryPhrase(words.copyOf()))
    }

    private suspend fun OnboardingViewModel.pickBackup() {
        val uri = DocumentRef("content://test/doc")
        `when`(documents.read(uri)).thenReturn(backupFile())
        `when`(documents.displayName(uri)).thenReturn("encly.enclybak")
        onRestoreFilePicked(uri)
        settled()
    }

    @Test
    fun theRestorePathRestoresThenSetsThePinAndSkipsThePhrase() = runTest {
        val vm = viewModel()
        vm.startRestore()
        assertEquals(OnboardingStep.RESTORE, vm.state.step)
        assertNull("the restore screen has a label, not progress", vm.state.progress)

        vm.pickBackup()
        assertTrue(vm.state.restoreFileReady)
        assertEquals("encly.enclybak", vm.state.restoreFileName)

        vm.restoreBackup(words.copyOf())
        vm.settled()
        assertEquals(OnboardingStep.PIN, vm.state.step)
        assertEquals(StepProgress(1, 2), vm.state.progress)
        assertEquals(String(words), vaultSeed)
        verify(security, never()).changePin(anyCharArray())

        vm.choosePin()
        vm.settled()
        assertEquals(OnboardingStep.READY, vm.state.step)
        assertEquals(StepProgress(2, 2), vm.state.progress)
        verify(security).changePin("123456".toCharArray())
        assertTrue("the backup is imported when setup is committed", store.notes.isEmpty())
        assertTrue(pending.apply())
        assertEquals(listOf("n-plan"), store.notes.map { it.uid })
    }

    @Test
    fun wrongWordsAreReportedUnderThePhraseAndCreateNothing() = runTest {
        val vm = viewModel()
        vm.startRestore()
        vm.pickBackup()

        vm.restoreBackup(Mnemonic.generate().copyOf())
        vm.settled()

        assertEquals(OnboardingStep.RESTORE, vm.state.step)
        assertEquals(UiText.of(Res.string.backup_error_wrong_phrase), vm.state.restorePhraseError)
        assertNull(vm.state.restoreFileError)
        verify(security, never()).initializeNewVault(anyChars())
    }

    @Test
    fun editingTheWordsClearsTheWrongPhraseError() = runTest {
        val vm = viewModel()
        vm.startRestore()
        vm.pickBackup()
        vm.restoreBackup(Mnemonic.generate().copyOf())
        vm.settled()

        vm.onRestorePhraseEdited()

        assertNull(vm.state.restorePhraseError)
    }

    @Test
    fun theWordsAreWipedAfterARestore() = runTest {
        val vm = viewModel()
        vm.startRestore()
        vm.pickBackup()
        val typed = words.copyOf()

        vm.restoreBackup(typed)
        vm.settled()

        assertTrue(typed.all { it == 0.toChar() })
    }

    @Test
    fun aFileThatIsNotABackupIsReportedUnderThePicker() = runTest {
        val vm = viewModel()
        vm.startRestore()
        val uri = DocumentRef("content://test/doc")
        `when`(documents.read(uri)).thenReturn(ByteArray(64) { 7 })

        vm.onRestoreFilePicked(uri)
        vm.settled()

        assertFalse(vm.state.restoreFileReady)
        assertTrue(vm.state.restoreFileError != null)
    }

    @Test
    fun leavingTheRestorePathDropsTheStagedBackup() = runTest {
        val vm = viewModel()
        vm.startRestore()
        vm.pickBackup()
        vm.restoreBackup(words.copyOf())
        vm.settled()

        vm.back()
        assertEquals("back from the PIN returns to the restore screen", OnboardingStep.RESTORE, vm.state.step)
        vm.back()
        assertEquals(OnboardingStep.WELCOME, vm.state.step)
        assertEquals(OnboardingPath.CREATE, vm.state.path)
        assertFalse(vm.state.restoreFileReady)

        assertTrue(pending.apply())
        assertTrue("nothing staged any more", store.notes.isEmpty())
    }
}
