package io.github.usermanegermane.secretspace.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import io.github.usermanegermane.secretspace.LocalAccess
import io.github.usermanegermane.secretspace.LocalAccessRules

/** Why, in our words, before Android's own question; and, after a no, where to change it. */
@Composable
fun LocalAccessDialogs(local: LocalAccess) {
    val context = LocalContext.current
    val android = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { local.answered(it) }
    val prompt = local.prompt
    if (prompt != null) {
        if (!prompt.handedOver) AlertDialog(
            onDismissRequest = { }, containerColor = Look.c.card, shape = Radius.dialog,
            title = { Text("Let SecretSpace reach your server", style = Type.heading) },
            text = { Text("Your server is on your local network, and Android lets an app connect there only if you " +
                "allow it. Android calls this “nearby devices”. SecretSpace uses it for your server only.",
                style = Type.body, color = Look.c.muted) },
            confirmButton = { MainButton("Continue", {
                local.handOver(prompt)
                android.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            }) },
            dismissButton = { QuietButton("Not now", { local.notNow() }) },
        )
    } else if (local.refused) AlertDialog(
        onDismissRequest = { local.refused = false }, containerColor = Look.c.card, shape = Radius.dialog,
        title = { Text("Your server cannot be reached", style = Type.heading) },
        text = { Text(LocalAccessRules.REFUSED, style = Type.body, color = Look.c.muted) },
        confirmButton = { MainButton("Open settings", { local.openSettings(context) }) },
        dismissButton = { QuietButton("Close", { local.refused = false }) },
    )
}
