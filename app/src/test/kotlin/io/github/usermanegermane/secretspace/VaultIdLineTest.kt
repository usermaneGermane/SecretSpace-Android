package io.github.usermanegermane.secretspace

import io.github.usermanegermane.secretspace.ui.vaultIdLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The vault's short id on the Vaults screen (5.1.1, the PC's vault_id_line
 * and _vault_id_label): "Vault ID  4c7f7ed9", muted caption, only for a vault
 * on the account's server, copied whole on a tap or a long press.
 */
class VaultIdLineTest {
    @Test fun theLineNamesTheShortId() {
        assertEquals("Vault ID  4c7f7ed9", vaultIdLine("4c7f7ed9a1b2c3d4e5f60718293a4b5c"))
        assertEquals("", vaultIdLine(""))
        assertEquals("", vaultIdLine(null))
    }

    private val vaults = File("src/main/kotlin/io/github/usermanegermane/secretspace/ui/Vaults.kt").readText(Charsets.UTF_8)

    private fun body(declaration: String): String {
        val start = vaults.indexOf(declaration)
        assertTrue("no $declaration", start >= 0)
        val next = Regex("""\n(@Composable|fun |private fun |/\*\*)""").find(vaults, start + declaration.length)
        return vaults.substring(start, next?.range?.first ?: vaults.length)
    }

    @Test fun onlyAVaultOnTheServerShowsIt() {
        val screen = body("fun VaultsScreen(")
        assertTrue(screen.contains("open.account.serverVaultId(v.id)"))
        assertTrue(screen.contains("if (serverId.isNotEmpty()) VaultIdLine(state, serverId)"))
        // under the name and the status line
        assertTrue(screen.indexOf("Text(status,") < screen.indexOf("VaultIdLine("))
    }

    @Test fun itIsAMutedCaptionThatCopiesTheWholeId() {
        val line = body("private fun VaultIdLine(")
        assertTrue(line.contains("style = Type.caption, color = Look.c.muted"))
        assertTrue(line.contains("onLongClick = copy, onClick = copy"))
        assertTrue(line.contains("Clipboard.copy(context, \"Vault ID\", serverId,"))
        assertTrue(line.contains("state.say(\"Vault ID copied\")"))
        assertFalse("the theme's tokens, not platform defaults", line.contains("MaterialTheme"))
    }
}
