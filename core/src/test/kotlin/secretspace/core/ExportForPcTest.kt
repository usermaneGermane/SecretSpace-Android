package secretspace.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import secretspace.core.AccountCrypto as ac
import java.io.File
import kotlin.test.Test

/**
 * Files made HERE, for the PC's code to open (tools/check_on_pc.py): the
 * other half of vectors.json. Written to core/build/made-on-android.json.
 */
class ExportForPcTest {
    @Test fun export() {
        val secret = ac.newSecretKey()
        val (sealed, login, seed) = ac.resealWithNewPassword("alex", ac.newKeyset(), "pässwörd ﬁ", secret, 1, 64, 1)
        val keyset = ac.unlockAccount("alex", "pässwörd ﬁ", secret, sealed).keyset
        val id = ac.newVaultId()
        val key = ac.newVaultKey()
        val phrase = ac.newRecoveryPhrase()
        val data = Json.parseToJsonElement("""{"accounts":[{"id":"x","site":"Bänk ✓","password":"p\"q\n"}]}""")
        val out = buildJsonObject {
            put("username", "alex"); put("password", "pässwörd ﬁ")
            put("secret_key_text", ac.formatSecretKey(secret)); put("sealed_keyset", sealed)
            put("login_key", ac.b64(login))
            // 6.0: what signs a login, and a login, a new password and a recovery as this phone signs them
            put("login_seed", ac.b64(seed)); put("login_public", ac.loginPublicOf(seed))
            val told = listOf("alex", ac.b64(ac.randomBytes(56)), "ab".repeat(32), AccountServer.originOf("https://Pass.Example.com"))
            fun message(what: String, extra: String) = ac.loginMessage(what, told[0], told[1], told[2], told[3], extra)
            put("signed_fields", JsonArray(told.map { JsonPrimitive(it) }))
            put("signed_login", ac.signLogin(seed, message(ac.LOGIN, "-")))
            put("signed_login_key", ac.sign(keyset, message(ac.LOGIN_KEY, ac.loginPublicOf(seed))))
            put("signed_recover", ac.sign(keyset, message(ac.RECOVER, ac.recoverExtra(ac.loginPublicOf(seed), sealed, "copy ✓"))))
            put("keyset", JsonObject(keyset.mapValues { JsonPrimitive(it.value) }))
            put("vault_id", ac.b64(id)); put("vault_key", ac.b64(key))
            put("wrapped", ac.wrapKey(ac.publicKeyOf(keyset), key, id, "alex"))
            put("blob", ac.encryptVault(key, id, 4, data)); put("data", data)
            put("sealed_name", ac.sealVaultName(key, id, "Wörk ✓"))
            put("phrase", phrase); put("sealed_recovery", ac.sealRecovery(phrase, "alex", keyset))
            put("signature", ac.sign(keyset, "hello".toByteArray()))
            // 5.1.7: the stored Secret Key as this phone keeps it, which no PC can open
            val phoneOnly = object : DeviceKeys {
                private val key = ac.randomBytes(32)
                override fun existing(username: String) = key
                override fun obtain(username: String) = key
                override fun delete(username: String) {}
            }
            put("device_record", DeviceSecretStore(phoneOnly, PasswordSecretStore(1, 64, 1)).protect(secret, "alex", "pässwörd ﬁ"))
        }
        File("build/made-on-android.json").writeText(out.toString(), Charsets.UTF_8)
    }

    /**
     * Post-quantum (DESIGN-PQC.md §7): the PQ keys, their two signatures and
     * hybrid wraps made HERE, for the PC's code to check and open
     * (tools/check_on_pc.py). Written to core/build/android-pq-made.json.
     */
    @Test fun exportPostQuantum() {
        val accounts = listOf("alex", "Mária", "ﬁancé").map { user ->
            val keyset = ac.newKeyset()
            val (kem, dsa) = ac.pqSeeds(keyset)
            val fields = ac.signPqKeys(keyset, user)
            val wraps = (1..2).map {
                val id = ac.newVaultId()
                val key = ac.newVaultKey()
                buildJsonObject {
                    put("vault_id", ac.b64(id)); put("vault_key", ac.b64(key))
                    put("wrapped", ac.wrapKeyPq(ac.publicKeyOf(keyset), ac.mlkemPublicOf(keyset), key, id, user))
                }
            }
            buildJsonObject {
                put("username", user)
                put("keyset", JsonObject(keyset.mapValues { JsonPrimitive(it.value) }))
                put("mlkem_seed", ac.b64(kem)); put("mldsa_seed", ac.b64(dsa))
                put("fields", JsonObject(fields.mapValues { JsonPrimitive(it.value) }))
                put("wraps", JsonArray(wraps))
                put("mldsa_hello", ac.b64(ac.mldsaSign(keyset, "hello".toByteArray())))
                // step 2a: key_sig_pq (ML-DSA-65) next to key_sig (Ed25519), over the same key message
                put("key_sigs", JsonArray(wraps.flatMap { w ->
                    val wrapped = w["wrapped"]!!.jsonPrimitive.content
                    val vaultHex = ac.unb64(w["vault_id"]!!.jsonPrimitive.content, "id").toHex()
                    listOf(user to 0L, "bob ✓" to 3L).map { (member, generation) ->
                        val message = AccountSync.keyMessage(vaultHex, generation, member, wrapped, user)
                        buildJsonObject {
                            put("vault_hex", vaultHex); put("generation", generation); put("member", member)
                            put("wrapped", wrapped); put("signer", user); put("message", ac.b64(message))
                            put("key_sig", ac.sign(keyset, message)); put("key_sig_pq", ac.signPq(keyset, message))
                        }
                    }
                }))
                // step 2b: a change log signed here and its post-quantum seals (two syncs' worth)
                val vaultHex = ac.newVaultId().toHex()
                val lines = (0 until 3).map { n ->
                    val line: Obj = linkedMapOf("id" to ac.randomBytes(8).toHex(), "at" to "2026-12-06T09:0$n:00+00:00",
                        "by" to user, "action" to Changelog.EDITED, "entry" to "e$n", "title" to "Bänk ✓ $n",
                        "fields" to mutableListOf<Any?>("password", "notes"), "count" to 0L, "sig" to "",
                        "v" to ac.NOW.number.toLong())
                    line["sig"] = ac.sign(keyset, Changelog.message(vaultHex, line))
                    line
                }
                val first = Changelog.makeSeal(keyset, vaultHex, user, lines.take(2))!!
                val second = Changelog.makeSeal(keyset, vaultHex, user, lines, listOf(first))!!
                put("change_log", buildJsonObject {
                    put("vault_hex", vaultHex)
                    put("lines", Py.json(lines.map { LinkedHashMap(it).apply { put("hash", Changelog.lineHash(vaultHex, it)) } }))
                    put("seals", Py.json(listOf(first, second)))
                    put("messages", JsonArray(listOf(first, second).map { JsonPrimitive(ac.b64(Changelog.sealMessage(vaultHex, it))) }))
                })
                // 5.0: the fingerprint v2 this phone reads out (DESIGN-PQC.md §14 item 6), and the 4.x one
                put("fingerprint_v2", ac.ownFingerprint(keyset))
                put("fingerprint_v1", ac.accountFingerprint(ac.publicKeyOf(keyset), ac.signingKeyOf(keyset)))
            }
        }
        File("build/android-pq-made.json").writeText(JsonObject(mapOf("accounts" to JsonArray(accounts))).toString(),
            Charsets.UTF_8)
    }
}
