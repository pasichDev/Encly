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
 * Auto-unlock: off until the user turns it on. The lock screen then opens at the last digit of the PIN, whose length is
 * remembered after a PIN opened the vault or was set, and forgotten while the setting is off.
 */
class AutoUnlockTest {
    private lateinit var store: VaultStore
    private val factor = FakePinFactor()
    private lateinit var auth: AuthenticationManager
    private lateinit var security: SecurityManager
    private val database: VaultDatabase = mock(VaultDatabase::class.java)

    @Before
    fun setUp() {
        store = tempVaultStore()
        auth = AuthenticationManager(store, factor, FakeLockoutClock())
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

    private fun turnOn() = assertTrue(security.setAutoUnlockEnabled(true))

    private fun unlock(pin: String) = security.unlockWithPin(pin.toCharArray())

    @Test
    fun itIsOffUntilTheUserTurnsItOnAndThenWaitsForThePinToBeTypedOnce() {
        assertFalse(security.isAutoUnlockEnabled())
        assertEquals(VaultUnlockResult.SUCCESS, unlock(PIN))
        assertFalse("nothing about the PIN is kept while it is off", store.contains(LENGTH_KEY))

        turnOn()
        assertTrue(security.isAutoUnlockEnabled())
        assertEquals(0, security.autoUnlockLength())

        assertEquals(VaultUnlockResult.SUCCESS, unlock(PIN))
        assertEquals(PIN.length, security.autoUnlockLength())
    }

    @Test
    fun aWrongPinRemembersNothing() {
        turnOn()

        assertEquals(VaultUnlockResult.INVALID_CREDENTIAL, unlock("00000000"))

        assertEquals(0, security.autoUnlockLength())
    }

    @Test
    fun theDuressPinNeverReplacesTheRememberedLength() {
        turnOn()
        assertEquals(VaultUnlockResult.SUCCESS, unlock(PIN))
        security.lock()

        assertEquals(VaultUnlockResult.SUCCESS, unlock(DURESS_PIN))

        assertTrue(security.isDecoySession())
        assertEquals(PIN.length, security.autoUnlockLength())
    }

    /** Else the switch would show on and the button still be needed, which only happens to the duress PIN. */
    @Test
    fun withNoLengthKnownTheDuressPinIsLearnedLikeAnyPinAndTheRightPinReplacesIt() {
        turnOn()

        assertEquals(VaultUnlockResult.SUCCESS, unlock(DURESS_PIN))
        assertEquals(DURESS_PIN.length, security.autoUnlockLength())

        // Turned off and on by someone looking at the decoy: it comes back the same way.
        assertTrue(security.setAutoUnlockEnabled(false))
        turnOn()
        security.lock()
        assertEquals(VaultUnlockResult.SUCCESS, unlock(DURESS_PIN))
        assertEquals(DURESS_PIN.length, security.autoUnlockLength())

        security.lock()
        assertEquals(VaultUnlockResult.SUCCESS, unlock(PIN))
        assertEquals(PIN.length, security.autoUnlockLength())
    }

    @Test
    fun aNewPinIsRememberedWithItsLength() {
        turnOn()
        assertEquals(VaultUnlockResult.SUCCESS, unlock(PIN))

        assertEquals(PinChange.SET, security.changePin(NEW_PIN.toCharArray()))

        assertEquals(NEW_PIN.length, security.autoUnlockLength())
    }

    /** A process killed between the new PIN and its length must not leave the old, shorter length behind. */
    @Test
    fun theOldLengthIsGoneBeforeTheNewPinIsWritten() {
        turnOn()
        assertEquals(VaultUnlockResult.SUCCESS, unlock(PIN))
        val kept = mutableListOf<Boolean>()
        factor.onMac = { kept += store.contains(LENGTH_KEY) }

        assertEquals(PinChange.SET, security.changePin(LONGER_PIN.toCharArray()))

        assertTrue(kept.isNotEmpty())
        assertTrue("the length was still there while the PIN changed", kept.none { it })
        assertEquals(LONGER_PIN.length, security.autoUnlockLength())
    }

    @Test
    fun aRefusedNewPinKeepsTheLengthOfTheOldOne() {
        turnOn()
        assertEquals(VaultUnlockResult.SUCCESS, unlock(PIN))

        assertEquals(PinChange.IN_USE, security.changePin(DURESS_PIN.toCharArray()))

        assertEquals(PIN.length, security.autoUnlockLength())
    }

    @Test
    fun turningItOffForgetsTheLength() {
        turnOn()
        assertEquals(VaultUnlockResult.SUCCESS, unlock(PIN))

        assertTrue(security.setAutoUnlockEnabled(false))

        assertFalse(security.isAutoUnlockEnabled())
        assertEquals(0, security.autoUnlockLength())
        assertFalse(store.contains(LENGTH_KEY))
    }

    private companion object {
        const val PIN = "13579024"
        const val NEW_PIN = "2468135"
        const val LONGER_PIN = "2468135790"
        const val DURESS_PIN = "975310"
        const val LENGTH_KEY = "auth.auto_unlock_length"
    }
}
