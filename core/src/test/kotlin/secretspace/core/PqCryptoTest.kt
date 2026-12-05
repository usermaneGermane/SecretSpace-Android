package secretspace.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.MLDSAParameters
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import secretspace.core.AccountCrypto as ac

/**
 * Post-quantum protection, step 1 (DESIGN-PQC.md): the account's ML-KEM-768
 * / ML-DSA-65 keys derived from its keyset, their signed publication and the
 * hybrid wrap (version 3) -- the PC's tests/test_pq.py, parts A to C, and the
 * PC's vectors (tools/make_vectors.py, from its make_pq_vectors.py).
 */
class PqCryptoTest {
    private val v: JsonObject = Json.parseToJsonElement(
        javaClass.getResource("/vectors.json")!!.readText(Charsets.UTF_8),
    ).jsonObject

    private fun list(name: String): List<JsonObject> = v[name]!!.jsonArray.map { it.jsonObject }
    private fun JsonObject.s(key: String) = this[key]!!.jsonPrimitive.content
    private fun JsonObject.b(key: String) = ac.unb64(s(key), key)
    private fun JsonObject.map(key: String) = this[key]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
    private fun unb64(text: String) = Base64.getDecoder().decode(text)

    /** HKDF-SHA256 written out here, not ac.hkdf: the design's inputs, checked independently. */
    private fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32) = ByteArray(length).also {
        HKDFBytesGenerator(SHA256Digest()).apply { init(HKDFParameters(ikm, salt, info)); generateBytes(it, 0, length) }
    }

    private fun label(text: String) = "SecretSpace4 $text".toByteArray()

    // ===================================================================== A. the account's PQ keys
    @Test fun theSeedsAreHkdfOfThePersonalVaultKeyAsDesigned() {
        val ks = ac.newKeyset()
        val pvk = unb64(ks.getValue("personal_vault_key"))
        val (kem, dsa) = ac.pqSeeds(ks)
        assertContentEquals(hkdf(pvk, label("pq seed"), label("ml-kem-768"), 64), kem)
        assertContentEquals(hkdf(pvk, label("pq seed"), label("ml-dsa-65"), 32), dsa)
    }

    @Test fun thePublicKeysComeFromTheSeedsAndOnlyFromTheVaultKey() {
        val ks = ac.newKeyset()
        val (kem, dsa) = ac.pqSeeds(ks)
        assertContentEquals(MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_768, kem).publicKeyParameters.encoded,
            ac.mlkemPublicOf(ks))
        assertContentEquals(MLDSAPrivateKeyParameters(MLDSAParameters.ml_dsa_65, dsa).publicKeyParameters.encoded,
            ac.mldsaPublicOf(ks))
        assertEquals(1184, ac.mlkemPublicOf(ks).size)
        assertEquals(1952, ac.mldsaPublicOf(ks).size)
        // every device computes the same keys ... from the personal vault key, never from the X25519 key (Shor)
        assertContentEquals(ac.mlkemPublicOf(HashMap(ks)), ac.mlkemPublicOf(ks))
        val otherX = ks + ("x25519_private" to ac.newKeyset().getValue("x25519_private"))
        assertContentEquals(ac.mlkemPublicOf(ks), ac.mlkemPublicOf(otherX))
        val otherV = ks + ("personal_vault_key" to ac.newKeyset().getValue("personal_vault_key"))
        assertFalse(ac.mlkemPublicOf(otherV).contentEquals(ac.mlkemPublicOf(ks)))
        assertFalse(ac.mldsaPublicOf(otherV).contentEquals(ac.mldsaPublicOf(ks)))
    }

    @Test fun publishedKeysVerifyAndEveryTamperingIsRefused() {
        val ks = ac.newKeyset()
        val other = ac.newKeyset()
        val fields = ac.signPqKeys(ks, "alex")
        val signing = ac.signingKeyOf(ks)
        val (k, d) = ac.verifyPqKeys(signing, "alex", fields)
        assertContentEquals(ac.mlkemPublicOf(ks), k)
        assertContentEquals(ac.mldsaPublicOf(ks), d)
        // NFKC: the same name in another Unicode form is the same name
        ac.verifyPqKeys(signing, "fiancé", ac.signPqKeys(ks, "ﬁancé"))

        fun flipped(name: String, at: Int = 3) =
            fields + (name to ac.b64(unb64(fields.getValue(name)).also { it[at] = (it[at].toInt() xor 1).toByte() }))
        for (bad in listOf(flipped("mlkem_public"), flipped("mldsa_public"), flipped("pq_sig"),
            flipped("pq_sig_mldsa", 200), fields + ("mlkem_public" to ac.signPqKeys(other, "alex").getValue("mlkem_public")),
            fields + ("pq_sig" to ""), emptyMap(), fields + ("pq_sig_mldsa" to "not base64!"))) {
            assertFailsWith<CryptoError> { ac.verifyPqKeys(signing, "alex", bad) }
        }
        assertFailsWith<CryptoError> { ac.verifyPqKeys(signing, "alexa", fields) }
        assertFailsWith<CryptoError> { ac.verifyPqKeys(ac.signingKeyOf(other), "alex", fields) }
    }

    @Test fun theEd25519SignatureIsOverTheDesignedMessage() {
        val ks = ac.newKeyset()
        val fields = ac.signPqKeys(ks, "alex")
        val message = "SecretSpace4 pq keys|alex".toByteArray() + ac.mlkemPublicOf(ks) + ac.mldsaPublicOf(ks)
        assertContentEquals(message, ac.pqKeysMessage("alex", ac.mlkemPublicOf(ks), ac.mldsaPublicOf(ks)))
        assertTrue(ac.verify(ac.signingKeyOf(ks), message, fields.getValue("pq_sig")))
        assertTrue(ac.mldsaVerify(ac.mldsaPublicOf(ks), message, unb64(fields.getValue("pq_sig_mldsa"))))
        assertFalse(ac.mldsaVerify(ac.mldsaPublicOf(ks), message + 0, unb64(fields.getValue("pq_sig_mldsa"))))
    }

    // ===================================================================== B. the hybrid wrap
    private class Wrapped(val wrapped: String, val vaultId: ByteArray, val key: ByteArray)

    private fun wrap(ks: Map<String, String>, member: String = "alex"): Wrapped {
        val id = ac.newVaultId()
        val key = ac.newVaultKey()
        return Wrapped(ac.wrapKeyPq(ac.publicKeyOf(ks), ac.mlkemPublicOf(ks), key, id, member), id, key)
    }

    @Test fun aHybridWrapRoundTripsAndIsVersion3Of1181Bytes() {
        val ks = ac.newKeyset()
        val w = wrap(ks)
        val raw = unb64(w.wrapped)
        assertEquals(1181, raw.size)
        assertEquals(ac.WRAPPED_PQ_LEN, raw.size)
        assertEquals(3, raw[0].toInt())
        assertContentEquals(w.key, ac.unwrapKey(ks, w.wrapped, w.vaultId, "alex"))
        assertEquals("pq", ac.wrapKind(w.wrapped))
        assertTrue(ac.wrapFormat(w.wrapped) === ac.NOW)
    }

    /** An independent unwrap from the layout in DESIGN-PQC.md §4. */
    @Test fun theHybridKeyIsDerivedExactlyAsDesigned() {
        val ks = ac.newKeyset()
        val w = wrap(ks, "Mária")
        val raw = unb64(w.wrapped)
        val eph = raw.copyOfRange(1, 33)
        val ct = raw.copyOfRange(33, 1121)
        val nonce = raw.copyOfRange(1121, 1133)
        val sealed = raw.copyOfRange(1133, raw.size)
        val ssX = ByteArray(32).also {
            X25519Agreement().apply {
                init(X25519PrivateKeyParameters(unb64(ks.getValue("x25519_private")), 0))
                calculateAgreement(X25519PublicKeyParameters(eph, 0), it, 0)
            }
        }
        val ssK = MLKEMExtractor(MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_768, ac.pqSeeds(ks).first))
            .extractSecret(ct)
        val xPub = ac.publicKeyOf(ks)
        val kemPub = ac.mlkemPublicOf(ks)
        val k = hkdf(ssK + ssX, eph + ct + xPub + MessageDigest.getInstance("SHA-256").digest(kemPub),
            label("wrap key pq"))
        val aad = "SecretSpace4 wrap|".toByteArray() + w.vaultId + "|Mária".toByteArray()
        val plain = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(aad)
            doFinal(sealed)
        }
        assertContentEquals(w.key, plain)
    }

    @Test fun aHybridWrapOpensOnlyForItsAccountVaultAndMember() {
        val ks = ac.newKeyset()
        val w = wrap(ks)
        assertFailsWith<CryptoError> { ac.unwrapKey(ks, w.wrapped, w.vaultId, "alexa") }
        assertFailsWith<CryptoError> { ac.unwrapKey(ks, w.wrapped, ac.newVaultId(), "alex") }
        assertFailsWith<CryptoError> { ac.unwrapKey(ac.newKeyset(), w.wrapped, w.vaultId, "alex") }
        // The same X25519 key but another vault key (so other ML-KEM keys): the X25519 half alone opens nothing.
        val half = ks + ("personal_vault_key" to ac.newKeyset().getValue("personal_vault_key"))
        assertFailsWith<CryptoError> { ac.unwrapKey(half, w.wrapped, w.vaultId, "alex") }
    }

    @Test fun anyChangedByteOfAHybridWrapIsRefused() {
        val ks = ac.newKeyset()
        val w = wrap(ks)
        for (at in listOf(0, 1, 32, 33, 600, 1120, 1121, 1132, 1133, 1180)) {
            val raw = unb64(w.wrapped)
            raw[at] = (raw[at].toInt() xor 0x40).toByte()
            assertFailsWith<CryptoError>("byte $at") { ac.unwrapKey(ks, ac.b64(raw), w.vaultId, "alex") }
            assertFailsWith<CryptoError>("byte $at, one short") {
                ac.unwrapKey(ks, ac.b64(raw.copyOf(raw.size - 1)), w.vaultId, "alex")
            }
        }
    }

    @Test fun hybridIsOnlyWrittenInTheCurrentFormat() {
        val ks = ac.newKeyset()
        assertFailsWith<IllegalArgumentException> {
            ac.wrapKeyPq(ac.publicKeyOf(ks), ac.mlkemPublicOf(ks), ac.newVaultKey(), ac.newVaultId(), "alex", ac.OLD)
        }
        assertFailsWith<CryptoError> {
            ac.wrapKeyPq(ac.publicKeyOf(ks), ac.mlkemPublicOf(ks).copyOf(1183), ac.newVaultKey(), ac.newVaultId(), "alex")
        }
    }

    @Test fun classicWrapsAreUnchangedInBothFormats() {
        val ks = ac.newKeyset()
        for ((fmt, version) in listOf(ac.NOW to 2, ac.OLD to 1)) {
            val id = ac.newVaultId()
            val key = ac.newVaultKey()
            val wrapped = ac.wrapKey(ac.publicKeyOf(ks), key, id, "alex", fmt)
            val raw = unb64(wrapped)
            assertEquals(93, raw.size)
            assertEquals(version, raw[0].toInt())
            assertEquals("classic", ac.wrapKind(wrapped))
            assertTrue(ac.wrapFormat(wrapped) === fmt)
            assertContentEquals(key, ac.unwrapKey(ks, wrapped, id, "alex"))
        }
        assertEquals("classic", ac.wrapKind("not base64!"))
    }

    /** A vault still in the SecretSpace 3 format keeps classic wraps in that format, even with the switch on. */
    @Test fun anOldFormatVaultNeverGetsAHybridWrap() {
        val store = AccountStore(Files.createTempDirectory("olda").toFile(), PasswordSecretStore(1, 64, 1))
        val account = NewAccount.prepare(store, "olda", "pw", 1, 64, 1).createHere(store)
        account.setPqEnabled(true)
        account.setPqPublished(true)
        assertTrue(account.pqReady)
        val key = ac.newVaultKey()
        val id = ac.newVaultId()
        val wrapped = account.wrapForSelf(key, id, fmt = ac.OLD)
        assertEquals(1, unb64(wrapped)[0].toInt())
        assertTrue(ac.wrapFormat(wrapped) === ac.OLD)
        assertEquals(3, unb64(account.wrapForSelf(key, id))[0].toInt())
        assertContentEquals(key, ac.unwrapKey(account.keyset, wrapped, id, "olda"))
        // ... and the switch alone (keys not on a server) is not enough
        account.setPqPublished(false)
        assertEquals(2, unb64(account.wrapForSelf(key, id))[0].toInt())
    }

    /** Settings: an account on no server just keeps the choice, for when it goes on one. */
    @Test fun anAccountOnNoServerJustStoresTheChoice() {
        val store = AccountStore(Files.createTempDirectory("solo").toFile(), PasswordSecretStore(1, 64, 1))
        val account = NewAccount.prepare(store, "solo", "pw", 1, 64, 1).createHere(store)
        assertFalse(account.pqEnabled)
        assertTrue(OpenAccount(account).pqHint().startsWith("Off."))
        assertEquals("stored", AccountSync.setPqProtection(account, true))
        assertTrue(store.unlock("solo", "pw").pqEnabled)
        assertFalse(account.pqPublished)
        assertEquals("On. Your keys are published when this account goes on a server.", OpenAccount(account).pqHint())
        // a vault made now stays classic: nobody has the keys yet
        val made = account.createVault("Box")
        assertEquals("classic", ac.wrapKind(account.vaultRecord(made.hex)["wrapped_key"]!!.jsonPrimitive.content))
        assertEquals("off", AccountSync.setPqProtection(account, false))
        assertFalse(store.unlock("solo", "pw").pqEnabled)
    }

    // ===================================================================== C. the vectors every port is held to
    @Test fun theDeterministicVectorsAreWhatThisCodeMakes() {
        assertEquals(3, list("pq_keys").size)
        for (c in list("pq_keys")) {
            val ks = c.map("keyset")
            val (kem, dsa) = ac.pqSeeds(ks)
            assertEquals(c.s("mlkem_seed"), ac.b64(kem))
            assertEquals(c.s("mldsa_seed"), ac.b64(dsa))
            val fields = ac.signPqKeys(ks, c.s("username"))
            assertEquals(c.s("mlkem_public"), fields["mlkem_public"])
            assertEquals(c.s("mldsa_public"), fields["mldsa_public"])
            assertEquals(c.s("pq_sig"), fields["pq_sig"])                   // Ed25519: deterministic
            assertEquals(c.s("message"), ac.b64(ac.pqKeysMessage(c.s("username"), c.b("mlkem_public"),
                c.b("mldsa_public"))))
            assertContentEquals(c.b("public_key"), ac.publicKeyOf(ks))
            assertContentEquals(c.b("signing_key"), ac.signingKeyOf(ks))
            // the PC's ML-DSA signature (randomised: verify only) holds here, and ours holds too
            assertTrue(ac.mldsaVerify(c.b("mldsa_public"), c.b("message"), c.b("pq_sig_mldsa")))
            val (k, d) = ac.verifyPqKeys(c.b("signing_key"), c.s("username"),
                c.strings())
            assertContentEquals(c.b("mlkem_public"), k)
            assertContentEquals(c.b("mldsa_public"), d)
            ac.verifyPqKeys(c.b("signing_key"), c.s("username"), fields)
        }
        for (c in list("pq_key_messages")) {
            val message = AccountSync.keyMessage(c.s("vault_hex"), c["generation"]!!.jsonPrimitive.int.toLong(),
                c.s("member"), c.s("wrapped"), c.s("signer"))
            assertEquals(c.s("message"), ac.b64(message))
            assertEquals(c.s("signature"), ac.sign(list("pq_keys")[0].map("keyset"), message))
        }
    }

    /** The string fields of a vector, as a server's reply would carry them. */
    private fun JsonObject.strings(): Map<String, String> = mapValues { (it.value as? JsonPrimitive)?.content ?: "" }

    @Test fun everyVectorWrapOpensAndEveryBadOneIsRefused() {
        assertTrue(list("pq_wraps").size >= 6)
        for (c in list("pq_wraps")) {
            assertEquals("pq", ac.wrapKind(c.s("wrapped")))
            assertContentEquals(c.b("vault_key"), ac.unwrapKey(c.map("keyset"), c.s("wrapped"), c.b("vault_id"), c.s("member")))
        }
        assertTrue(list("pq_wrap_errors").size >= 9)
        for (c in list("pq_wrap_errors")) {
            assertFailsWith<CryptoError>(c.s("why")) {
                ac.unwrapKey(c.map("keyset"), c.s("wrapped"), c.b("vault_id"), c.s("member"))
            }
        }
        assertTrue(list("pq_keys_bad").size >= 7)
        for (c in list("pq_keys_bad")) {
            assertFailsWith<CryptoError>(c.s("why")) {
                ac.verifyPqKeys(c.b("signing_key"), c.s("username"), c.map("fields"))
            }
        }
    }
}
