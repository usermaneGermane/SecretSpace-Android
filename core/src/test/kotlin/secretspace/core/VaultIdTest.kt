package secretspace.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import secretspace.core.AccountCrypto as ac

/**
 * Each vault's short id (5.1.1, the PC's tests for short_vault_id and
 * Account.server_vault_id): the server's admin page lists vaults by the
 * first 8 characters of their id, so the app shows the same, but only for a
 * vault that is on the account's server.
 */
class VaultIdTest {
    private fun local(): OpenAccount {
        val store = AccountStore(Files.createTempDirectory("phone").toFile(), PasswordSecretStore(1, 64, 1))
        val keyset = ac.newKeyset()
        val secret = ac.newSecretKey()
        val salt = ac.randomBytes(16)
        val (auk, login) = ac.deriveAccountKeys("pw", secret, "erin", salt, 1, 64, 1)
        val me = JsonObject(mapOf(
            "personal_vault" to JsonPrimitive(ac.newVaultId().toHex()),
            "public_key" to JsonPrimitive(ac.b64(ac.publicKeyOf(keyset))),
            "keyset" to JsonPrimitive(ac.sealKeyset(auk, keyset, salt, ac.KDF_ARGON2ID, 1, 64, 1)),
            "recovery" to JsonPrimitive(ac.sealRecovery(ac.newRecoveryPhrase(), "erin", keyset)),
        ))
        val account = store.adoptFromServer("erin", me, keyset, secret, login, "pw", JsonObject(emptyMap()))
        account.saveVault(Entries.emptyVault())
        return OpenAccount(store.unlock("erin", "pw")).also { it.load() }
    }

    @Test fun theShortIdIsTheFirstEightCharacters() {
        assertEquals(8, AccountStore.SHORT_ID_LENGTH)
        assertEquals("4c7f7ed9", AccountStore.shortVaultId("4c7f7ed9a1b2c3d4e5f60718293a4b5c"))
        assertEquals("4c7f7ed9", AccountStore.shortVaultId("  4c7f7ed9a1b2  "))
        assertEquals("abc", AccountStore.shortVaultId("abc"))
        assertEquals("", AccountStore.shortVaultId(""))
        assertEquals("", AccountStore.shortVaultId(null))
    }

    @Test fun onlyAVaultOnTheAccountsServerHasAServerId() {
        val open = local()
        val account = open.account
        val personal = account.personalId
        val home = open.createVault("Home")
        val work = open.createVault("Work")
        val old = open.createVault("Old")

        // no server: nothing is on one, not even the personal vault
        assertEquals("", account.serverVaultId(personal))
        assertEquals("", account.serverVaultId(home))
        account.markVault(home, "on_server" to JsonPrimitive(true))
        assertEquals("", account.serverVaultId(home), "marked, but the account has no server")

        account.setServer("https://10.0.0.5:59872")
        account.markVault(home, "on_server" to JsonPrimitive(true))           // setServer cleared the old mark
        account.markVault(old, "on_server" to JsonPrimitive(true), "gone_from_server" to JsonPrimitive(true))
        assertEquals(personal, account.serverVaultId(personal), "the personal vault is there as soon as the account is")
        assertEquals(home, account.serverVaultId(home))
        assertEquals("", account.serverVaultId(work), "not synced yet")
        assertEquals("", account.serverVaultId(old), "gone from the server")
        assertEquals("", account.serverVaultId(""))
        assertEquals("", account.serverVaultId(null))

        // forgetting the server makes every vault this phone's own again
        account.setServer(null)
        assertEquals("", account.serverVaultId(personal))
        assertEquals("", account.serverVaultId(home))
    }
}
