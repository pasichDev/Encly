package com.pasich.encly.core.security

import com.pasich.encly.core.backup.BackupFlags
import com.pasich.encly.testutil.FakeLockoutClock
import com.pasich.encly.testutil.FakePinFactor
import com.pasich.encly.testutil.InMemoryKeyValueStore
import com.pasich.encly.testutil.anyByteArray
import com.pasich.encly.testutil.eqValue
import com.pasich.encly.testutil.tempVaultStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * Auto-unlock: the lock screen opens at the last digit of the PIN, whose length is remembered only after the PIN of
 * the real vault was typed right or set, never after the duress PIN, and forgotten while the setting is off.
 */
class AutoUnlockTest {
    private lateinit var store: VaultStore
    private lateinit var auth: AuthenticationManager
    private lateinit var security: SecurityManager
    private val database: VaultDatabase = mock(VaultDatabase::class.java)

    @Before
    fun setUp() {
        store = tempVaultStore()
        auth = AuthenticationManager(store, FakePinFactor(), FakeLockoutClock())
        val seed = SeedPhraseManager(store)
        val prefs = InMemoryKeyValueStore()
        security = SecurityManager(prefs, store, seed, database, auth, mock(BiometricManager::class.java)) {}
        assertTrue(seed.initializeVault(seed.generateMnemonic()))
        val bootstrap = seed.copyBootstrapKey()!!
        // Set below the SecurityManager, as a vault from before auto-unlock: no length is known.
        assertTrue(auth.configurePin(PIN.toCharArray(), bootstrap))
        assertEquals(
            DuressPinChange.SET_NEW_VAULT,
            auth.configureDuressPin(DURESS_PIN.toCharArray(), bootstrap) { true },
        )
        prefs.commit {
            putBoolean("onboarding_shown_v3", true)
            putLong(BackupFlags.LAST_EXPORT_KEY, 1L)
        }
        `when`(database.unlockDatabase(anyByteArray(), anyBoolean())).thenReturn(true)
        `when`(database.unlockDatabase(anyByteArray(), anyBoolean(), eqValue(VaultKind.DECOY))).thenReturn(true)
    }

    @Test
    fun itIsOnByDefaultButWaitsForTheButtonUntilThePinIsTypedOnce() {
        assertTrue(security.isAutoUnlockEnabled())
        assertEquals(0, security.autoUnlockLength())

        assertEquals(VaultUnlockResult.SUCCESS, security.unlockWithPin(PIN.toCharArray()))

        assertEquals(PIN.length, security.autoUnlockLength())
    }

    @Test
    fun aWrongPinRemembersNothing() {
        assertEquals(VaultUnlockResult.INVALID_CREDENTIAL, security.unlockWithPin("00000000".toCharArray()))

        assertEquals(0, security.autoUnlockLength())
    }

    @Test
    fun theDuressPinNeverChangesTheRememberedLength() {
        assertEquals(VaultUnlockResult.SUCCESS, security.unlockWithPin(PIN.toCharArray()))
        security.lock()

        assertEquals(VaultUnlockResult.SUCCESS, security.unlockWithPin(DURESS_PIN.toCharArray()))

        assertTrue(security.isDecoySession())
        assertEquals(PIN.length, security.autoUnlockLength())
    }

    @Test
    fun theDuressPinAloneRemembersNoLength() {
        assertEquals(VaultUnlockResult.SUCCESS, security.unlockWithPin(DURESS_PIN.toCharArray()))

        assertEquals(0, security.autoUnlockLength())
    }

    @Test
    fun aNewPinIsRememberedWithItsLength() {
        assertEquals(VaultUnlockResult.SUCCESS, security.unlockWithPin(PIN.toCharArray()))

        assertEquals(PinChange.SET, security.changePin(NEW_PIN.toCharArray()))

        assertEquals(NEW_PIN.length, security.autoUnlockLength())
    }

    @Test
    fun turningItOffForgetsTheLengthAndTurningItOnWaitsForTheNextUnlock() {
        assertEquals(VaultUnlockResult.SUCCESS, security.unlockWithPin(PIN.toCharArray()))

        assertTrue(security.setAutoUnlockEnabled(false))

        assertFalse(security.isAutoUnlockEnabled())
        assertEquals(0, security.autoUnlockLength())
        assertFalse(store.contains(LENGTH_KEY))

        assertEquals(VaultUnlockResult.SUCCESS, security.unlockWithPin(PIN.toCharArray()))
        assertFalse(store.contains(LENGTH_KEY))

        assertTrue(security.setAutoUnlockEnabled(true))
        assertEquals(0, security.autoUnlockLength())
        assertEquals(VaultUnlockResult.SUCCESS, security.unlockWithPin(PIN.toCharArray()))
        assertEquals(PIN.length, security.autoUnlockLength())
    }

    private companion object {
        const val PIN = "13579024"
        const val NEW_PIN = "2468135"
        const val DURESS_PIN = "975310"
        const val LENGTH_KEY = "auth.auto_unlock_length"
    }
}
