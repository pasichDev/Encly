package com.pasich.encly.core.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.UserNotAuthenticatedException
import com.pasich.encly.testutil.FakeAndroidKeyStore
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The Keystore-backed PIN factor against an in-memory Keystore that fails on demand: what it
 * generates, which failures mean "the key is gone for good" and which may pass, and that a
 * failed generation never leaves a half-made key behind. Runs on Android 9 (the first with StrongBox and the
 * unlocked-device requirement) and on 15 (the first where that requirement is asked for); the case below Android 9 is [beforeAndroid9NoStrongBoxIsAskedFor].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35])
class KeystorePinFactorTest {
    private var deviceLocked = false
    private val factor = KeystorePinFactor(
        object : DeviceLockWatcher by DeviceLockWatcher.None {
            override fun isDeviceLocked(): Boolean = deviceLocked
        },
    )
    private val aliasA = "encly_pin_factor_v3"
    private val aliasB = "encly_pin_factor_v3b"

    @Before
    fun setUp() = FakeAndroidKeyStore.install()

    @After
    fun tearDown() = FakeAndroidKeyStore.uninstall()

    private fun failure(block: () -> Unit): PinFactorException {
        try {
            block()
        } catch (e: PinFactorException) {
            return e
        }
        fail("expected a PinFactorException")
        error("unreachable")
    }

    @Test
    fun theFirstCallCreatesTheKeyAndLaterCallsKeepIt() {
        assertTrue(factor.ensureKey(PinKeySlot.A))
        val first = factor.mac(PinKeySlot.A, byteArrayOf(1, 2, 3))

        assertFalse(factor.ensureKey(PinKeySlot.A))
        assertArrayEquals(first, factor.mac(PinKeySlot.A, byteArrayOf(1, 2, 3)))
        assertEquals(32, first.size)
    }

    @Test
    fun theTwoSlotsKeepTheirOwnKeysUnderTheirOwnAliases() {
        factor.ensureKey(PinKeySlot.A)
        factor.ensureKey(PinKeySlot.B)

        assertEquals(setOf(aliasA, aliasB), FakeAndroidKeyStore.aliases())
        assertFalse(factor.mac(PinKeySlot.A, byteArrayOf(9)).contentEquals(factor.mac(PinKeySlot.B, byteArrayOf(9))))
    }

    @Test
    fun resettingReplacesTheKeySoOldMacsNoLongerMatch() {
        factor.ensureKey(PinKeySlot.A)
        val before = factor.mac(PinKeySlot.A, byteArrayOf(1))

        factor.reset(PinKeySlot.A)

        assertFalse(before.contentEquals(factor.mac(PinKeySlot.A, byteArrayOf(1))))
    }

    @Test
    fun deletingAKeyRemovesItAndMacingWithoutOneIsALostKey() {
        factor.ensureKey(PinKeySlot.A)

        factor.delete(PinKeySlot.A)

        assertFalse(FakeAndroidKeyStore.has(aliasA))
        assertTrue(failure { factor.mac(PinKeySlot.A, byteArrayOf(1)) }.lost)
        assertTrue("a key deleted behind our back is reported as newly created", factor.ensureKey(PinKeySlot.A))
    }

    @Test
    fun deletingAMissingKeyIsHarmless() {
        factor.delete(PinKeySlot.B)

        assertTrue(FakeAndroidKeyStore.aliases().isEmpty())
    }

    /** The options of every generated key, in order: StrongBox, then "unlocked device only". */
    private fun options(): List<Pair<Boolean, Boolean>> =
        FakeAndroidKeyStore.specs.map { it.isStrongBoxBacked to it.isUnlockedDeviceRequired }

    /** The defect of #169: the key is made, and refused as if the unlocked device were locked. */
    private fun refuseUnlockedOnlyKeys() {
        FakeAndroidKeyStore.onUse = { if (it.isUnlockedDeviceRequired) throw UserNotAuthenticatedException() }
    }

    @Test
    @Config(sdk = [35])
    fun strongBoxIsTriedFirstAndRequiresAnUnlockedDevice() {
        factor.ensureKey(PinKeySlot.A)

        assertEquals(listOf(true to true), options())
        val spec = FakeAndroidKeyStore.specs.single()
        assertEquals(256, spec.keySize)
        assertEquals(android.security.keystore.KeyProperties.PURPOSE_SIGN, spec.purposes)
    }

    @Test
    @Config(sdk = [28, 34])
    fun beforeAndroid15TheUnlockedDeviceRequirementIsNotAskedFor() {
        factor.ensureKey(PinKeySlot.A)

        assertEquals(listOf(true to false), options())
    }

    @Test
    @Config(sdk = [26])
    fun beforeAndroid9NoStrongBoxIsAskedForAndTheKeyIsStillMade() {
        // StrongBox and the unlocked-device flag do not exist on Android 8: the spec is built without them.
        assertTrue(factor.ensureKey(PinKeySlot.A))

        assertEquals(1, FakeAndroidKeyStore.specs.size)
        assertEquals(256, FakeAndroidKeyStore.specs.single().keySize)
        assertTrue(FakeAndroidKeyStore.has(aliasA))
        assertEquals(32, factor.mac(PinKeySlot.A, byteArrayOf(1)).size)
    }

    @Test
    @Config(sdk = [35])
    fun aDeviceWithoutStrongBoxFallsBackToTheTeeStillRequiringAnUnlockedDevice() {
        FakeAndroidKeyStore.onGenerate = { if (it.isStrongBoxBacked) throw ProviderException("no StrongBox") }

        assertTrue(factor.ensureKey(PinKeySlot.A))

        assertEquals(listOf(true to true, false to true), options())
        assertTrue(FakeAndroidKeyStore.has(aliasA))
    }

    @Test
    @Config(sdk = [28, 34])
    fun beforeAndroid15ADeviceWithoutStrongBoxFallsBackToTheTee() {
        FakeAndroidKeyStore.onGenerate = { if (it.isStrongBoxBacked) throw ProviderException("no StrongBox") }

        assertTrue(factor.ensureKey(PinKeySlot.A))

        assertEquals(listOf(true to false, false to false), options())
        assertTrue(FakeAndroidKeyStore.has(aliasA))
    }

    @Test
    @Config(sdk = [35])
    fun theUnlockedDeviceRequirementIsDroppedWhenThePlatformRejectsItAndStrongBoxIsKept() {
        FakeAndroidKeyStore.onGenerate = { if (it.isUnlockedDeviceRequired) throw ProviderException("rejected") }

        factor.ensureKey(PinKeySlot.A)

        assertEquals(listOf(true to true, false to true, true to false), options())
        assertTrue(FakeAndroidKeyStore.has(aliasA))
    }

    @Test
    @Config(sdk = [35])
    fun aKeyThatIsMadeButRefusedOnAnUnlockedDeviceIsReplacedByOneThatWorks() {
        refuseUnlockedOnlyKeys()

        assertTrue(factor.ensureKey(PinKeySlot.A))

        assertEquals(listOf(true to true, false to true, true to false), options())
        val first = factor.mac(PinKeySlot.A, byteArrayOf(1))
        assertEquals(32, first.size)
        assertFalse("the working key is kept", factor.ensureKey(PinKeySlot.A))
        assertArrayEquals(first, factor.mac(PinKeySlot.A, byteArrayOf(1)))
    }

    @Test
    fun aStrongBoxKeyThatIsMadeButCannotSignFallsBackToTheTee() {
        FakeAndroidKeyStore.onUse = { if (it.isStrongBoxBacked) throw ProviderException("no HMAC here") }

        factor.ensureKey(PinKeySlot.A)

        assertEquals(listOf(true, false), FakeAndroidKeyStore.specs.map(KeyGenParameterSpec::isStrongBoxBacked))
        assertEquals(32, factor.mac(PinKeySlot.A, byteArrayOf(1)).size)
    }

    @Test
    @Config(sdk = [35])
    fun aDeviceThatReallyIsLockedNeverGetsAWeakerKey() {
        refuseUnlockedOnlyKeys()
        deviceLocked = true

        val e = failure { factor.ensureKey(PinKeySlot.A) }

        assertEquals(KeyStoreProblem.DEVICE_LOCKED, e.problem)
        assertTrue(e.unavailable)
        assertFalse(e.lost)
        assertTrue("only keys for an unlocked device were tried", options().all { it.second })
        assertFalse("no half-made key is left", FakeAndroidKeyStore.has(aliasA))
    }

    @Test
    @Config(sdk = [35])
    fun aKeyRefusedLaterSaysTheDeviceIsLockedAndIsKept() {
        factor.ensureKey(PinKeySlot.A)
        val before = factor.mac(PinKeySlot.A, byteArrayOf(1))
        refuseUnlockedOnlyKeys()

        val e = failure { factor.mac(PinKeySlot.A, byteArrayOf(1)) }

        assertFalse("the key is intact", e.lost)
        assertTrue(e.unavailable)
        assertEquals(KeyStoreProblem.DEVICE_LOCKED, e.problem)
        assertTrue(e.cause is UserNotAuthenticatedException)

        // Unlocked with the screen lock code: the same key signs again, and it was never replaced.
        FakeAndroidKeyStore.onUse = {}
        assertArrayEquals(before, factor.mac(PinKeySlot.A, byteArrayOf(1)))
        assertEquals(1, FakeAndroidKeyStore.specs.size)
    }

    @Test
    fun aKeyMadeByAnEarlierVersionIsKeptAsItIs() {
        val old = SecretKeySpec(ByteArray(32) { 7 }, "HmacSHA256")
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.setKeyEntry(aliasA, old, null, null)

        assertFalse(factor.ensureKey(PinKeySlot.A))

        assertTrue("nothing is generated over it", FakeAndroidKeyStore.specs.isEmpty())
        val expected = Mac.getInstance("HmacSHA256", "SunJCE").run {
            init(old)
            doFinal(byteArrayOf(1))
        }
        assertArrayEquals(expected, factor.mac(PinKeySlot.A, byteArrayOf(1)))
    }

    @Test
    fun whenNoOptionWorksTheFailureIsTransientAndNoKeyIsLeftBehind() {
        FakeAndroidKeyStore.onGenerate = { throw ProviderException("keystore down") }

        val e = failure { factor.ensureKey(PinKeySlot.A) }

        assertFalse("a failed generation may succeed later", e.lost)
        assertFalse(FakeAndroidKeyStore.has(aliasA))
    }

    @Test
    fun whenNoKeyCanBeUsedTheFailureIsTransientAndNoKeyIsLeftBehind() {
        FakeAndroidKeyStore.onUse = { throw ProviderException("keystore down") }

        val e = failure { factor.ensureKey(PinKeySlot.A) }

        assertFalse(e.lost)
        assertFalse(FakeAndroidKeyStore.has(aliasA))
    }

    @Test
    fun aKeystoreThatCannotAnswerContainsAliasIsATransientFailure() {
        FakeAndroidKeyStore.aliasFailure = KeyStoreException("locked")

        val e = failure { factor.ensureKey(PinKeySlot.A) }

        assertFalse(e.lost)
        assertTrue(e.cause is KeyStoreException)
    }

    @Test
    fun aRuntimeErrorFromTheKeystoreIsMappedNotLeakedWhenCheckingForTheKey() {
        FakeAndroidKeyStore.aliasFailure = ProviderException("binder died")

        val e = failure { factor.ensureKey(PinKeySlot.A) }

        assertFalse(e.lost)
        assertTrue(e.cause is ProviderException)
    }

    /** The platform's own Keystore error (hidden constructor), as the cause of a failed `getKey`. */
    private fun keystoreError(code: Int): Throwable = Class.forName("android.security.KeyStoreException")
        .getConstructor(Int::class.javaPrimitiveType, String::class.java)
        .newInstance(code, "keystore error") as Throwable

    @Test
    fun anUnrecoverableKeyMeansTheKeyIsLost() {
        factor.ensureKey(PinKeySlot.A)
        // What AndroidKeyStoreSpi.engineGetKey makes of a permanently invalidated key: a message, no cause.
        FakeAndroidKeyStore.getKeyFailure = UnrecoverableKeyException("User changed or deleted their auth credentials")

        assertTrue(failure { factor.mac(PinKeySlot.A, byteArrayOf(1)) }.lost)
    }

    @Test
    fun aKeystoreErrorWhileReadingTheKeyIsNotALostKey() {
        factor.ensureKey(PinKeySlot.A)
        // What the platform makes of any other Keystore error (here SYSTEM_ERROR): the key itself may be intact.
        val failed = UnrecoverableKeyException("Failed to obtain information about key")
        failed.initCause(keystoreError(code = 4))
        FakeAndroidKeyStore.getKeyFailure = failed

        val e = failure { factor.mac(PinKeySlot.A, byteArrayOf(1)) }

        assertFalse("a system error is retried, the vault is not declared lost", e.lost)
        assertTrue(e.cause is UnrecoverableKeyException)

        // The Keystore answers again: the same key still signs.
        FakeAndroidKeyStore.getKeyFailure = null
        assertEquals(32, factor.mac(PinKeySlot.A, byteArrayOf(1)).size)
    }

    @Test
    fun anUnrecoverableKeyWithAnotherCauseIsStillLost() {
        factor.ensureKey(PinKeySlot.A)
        // "Unsupported secret key type": the entry itself is unusable, which no retry mends.
        val failed = UnrecoverableKeyException("Unsupported secret key type")
        failed.initCause(IllegalArgumentException("algorithm"))
        FakeAndroidKeyStore.getKeyFailure = failed

        assertTrue(failure { factor.mac(PinKeySlot.A, byteArrayOf(1)) }.lost)
    }

    @Test
    fun anotherKeystoreErrorWhileReadingTheKeyIsTransient() {
        factor.ensureKey(PinKeySlot.A)
        FakeAndroidKeyStore.getKeyFailure = KeyStoreException("busy")

        val e = failure { factor.mac(PinKeySlot.A, byteArrayOf(1)) }

        assertFalse(e.lost)
        assertNotEquals(null, e.cause)
    }

    @Test
    fun aKeystoreServiceThatFailsWhileReadingTheKeyIsTransient() {
        factor.ensureKey(PinKeySlot.A)
        FakeAndroidKeyStore.getKeyFailure = ProviderException("Failed to connect to Keystore")

        val e = failure { factor.mac(PinKeySlot.A, byteArrayOf(1)) }

        assertFalse(e.lost)
        assertTrue(e.cause is ProviderException)
    }

    @Test
    fun aKeyTheSystemInvalidatedIsLostForGood() {
        factor.ensureKey(PinKeySlot.A)
        FakeAndroidKeyStore.invalidate(aliasA)

        assertTrue(failure { factor.mac(PinKeySlot.A, byteArrayOf(1)) }.lost)
    }

    @Test
    fun deleteSwallowsKeystoreErrorsAndNeverThrows() {
        factor.ensureKey(PinKeySlot.A)
        FakeAndroidKeyStore.aliasFailure = KeyStoreException("locked")
        factor.delete(PinKeySlot.A)

        FakeAndroidKeyStore.aliasFailure = ProviderException("binder died")
        factor.delete(PinKeySlot.A)

        assertTrue("the key could not be removed, and nothing pretended it was", FakeAndroidKeyStore.has(aliasA))
    }

    @Test
    fun theOtherSlotIsTheOtherSlot() {
        assertEquals(PinKeySlot.B, PinKeySlot.A.other)
        assertEquals(PinKeySlot.A, PinKeySlot.B.other)
    }
}
