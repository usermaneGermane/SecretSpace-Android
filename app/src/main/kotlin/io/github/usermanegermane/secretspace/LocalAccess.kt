package io.github.usermanegermane.secretspace

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import secretspace.core.LocalNetwork
import secretspace.core.SyncError
import java.net.InetAddress

/**
 * Android does not let the app reach the server on the local network.
 * ``fresh``: the user said no just now; ``dropped``: nobody answered (the
 * app locked meanwhile), so there is nothing to say.
 */
class LocalNetworkRefused(val fresh: Boolean = false, val dropped: Boolean = false) : SyncError(LocalAccessRules.REFUSED) {
    override val endsSync get() = true
}

/** When to ask, apart from Android itself (LocalAccessRulesTest). */
object LocalAccessRules {
    /** What brought the app to the server. */
    enum class Moment {
        /** The user pressed something that needs the server. */
        ACTION,
        /** By itself, right after an unlock. */
        AFTER_UNLOCK,
        /** By itself, for something nobody asked for (the admin page's link). */
        NEVER_ASK,
    }

    enum class Step { GO, NEED }

    const val REFUSED = "Android does not let SecretSpace reach your local network, so it cannot reach your server. " +
        "Allow it in Android's settings: Apps → SecretSpace → Permissions → Nearby devices. " +
        "Your vaults on this phone keep working."

    /** Android 17, the first version that asks. */
    const val FIRST_SDK = 37

    /** May the call go out, or does it need the permission first? ``place`` is only looked up when it matters. */
    fun step(sdk: Int, granted: Boolean, moment: Moment, place: () -> LocalNetwork.Place): Step {
        if (sdk < FIRST_SDK || granted) return Step.GO
        return when (place()) {
            LocalNetwork.Place.ELSEWHERE -> Step.GO
            LocalNetwork.Place.LOCAL -> Step.NEED
            // Not resolved counts as local, but only for something the user pressed: a phone without a
            // network must not ask after an unlock about a server that may well be on the internet.
            LocalNetwork.Place.UNKNOWN -> if (moment == Moment.ACTION) Step.NEED else Step.GO
        }
    }

    /**
     * Once per app start at most, only with the app itself on the screen, and
     * not when Android would refuse without showing its question.
     */
    fun mayAsk(moment: Moment, askedThisStart: Boolean, inFront: Boolean, androidWouldAsk: Boolean): Boolean =
        moment != Moment.NEVER_ASK && !askedThisStart && inFront && androidWouldAsk

    /**
     * Was "not allowed" the user's no, to be remembered? Android wants a reason
     * shown (its rationale) after a first no, and no longer after a second one,
     * when it also refuses at once without a question. Closing its question
     * without an answer is not a no.
     */
    fun countsAsNo(rationaleBefore: Boolean, rationaleAfter: Boolean, tookMs: Long): Boolean =
        rationaleBefore || rationaleAfter || tookMs < 400
}

/**
 * The permission to reach devices on the local network, asked for just
 * before the first contact with a server there. [check] runs before every
 * connection to a server (AccountServer.beforeContact), whatever starts it.
 */
class LocalAccess(private val context: Context) {
    /** Our own question, then Android's. */
    class Prompt {
        val answer = CompletableDeferred<Boolean?>()       // null: the app locked, nobody answered
        /** Android's question is up: ours is not drawn. */
        var handedOver by mutableStateOf(false)
            internal set
        internal var refusedBefore = false
        internal var askedAt = 0L
    }

    var prompt by mutableStateOf<Prompt?>(null)
        private set
    /** The dialog that says it was refused, with a way to Android's settings. */
    var refused by mutableStateOf(false)
    /** The app's own window while it is on the screen (not the autofill one: that never asks). */
    var front: Activity? = null

    private var asked = false
    private val one = Mutex()
    private val moment = ThreadLocal<LocalAccessRules.Moment>()

    /** Run ``work`` (on this thread) as something the user did not press. */
    fun <T> quietly(at: LocalAccessRules.Moment, work: () -> T): T {
        val before = moment.get()
        moment.set(at)
        try {
            return work()
        } finally {
            if (before == null) moment.remove() else moment.set(before)
        }
    }

    private fun granted() =
        context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    /** Before a connection to ``url``, never on the main thread: returns, or [LocalNetworkRefused]. */
    fun check(url: String) {
        if (Build.VERSION.SDK_INT < LocalAccessRules.FIRST_SDK) return
        val now = moment.get() ?: LocalAccessRules.Moment.ACTION
        val granted = granted()
        if (granted) Prefs.setLocalRefused(context, false)
        if (LocalAccessRules.step(Build.VERSION.SDK_INT, granted, now) { LocalNetwork.placeOf(url) } ==
            LocalAccessRules.Step.GO) return
        val outcome = runBlocking { withContext(Dispatchers.Main) { ask(now) } }
        if (outcome == Outcome.ALLOWED || !blocked(url)) return
        throw LocalNetworkRefused(fresh = outcome == Outcome.REFUSED, dropped = outcome == Outcome.DROPPED)
    }

    private enum class Outcome { ALLOWED, REFUSED, DROPPED, NOT_ASKED }

    private suspend fun ask(now: LocalAccessRules.Moment): Outcome = one.withLock {
        if (granted()) return@withLock Outcome.ALLOWED
        val activity = front
        if (!LocalAccessRules.mayAsk(now, asked, activity != null, activity != null &&
                (!Prefs.localRefused || rationale(activity)))) return@withLock Outcome.NOT_ASKED
        asked = true
        val question = Prompt()
        prompt = question
        try {
            when (question.answer.await()) {
                true -> Outcome.ALLOWED
                false -> Outcome.REFUSED
                null -> Outcome.DROPPED
            }
        } finally {
            prompt = null
        }
    }

    private fun rationale(activity: Activity) =
        activity.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_LOCAL_NETWORK)

    /** "Continue": Android's question comes next. */
    fun handOver(question: Prompt) {
        question.refusedBefore = front?.let { rationale(it) } == true
        question.askedAt = SystemClock.elapsedRealtime()
        question.handedOver = true
    }

    /** What Android's question came to. */
    fun answered(allowed: Boolean) {
        val question = prompt
        if (!allowed && LocalAccessRules.countsAsNo(question?.refusedBefore == true, front?.let { rationale(it) } == true,
                SystemClock.elapsedRealtime() - (question?.askedAt ?: 0L))) Prefs.setLocalRefused(context, true)
        question?.answer?.complete(allowed)
    }

    fun notNow() {
        prompt?.answer?.complete(false)
    }

    /** The app locks: the question goes, unanswered. */
    fun drop() {
        prompt?.answer?.complete(null)
        refused = false
    }

    /**
     * Without the permission: would Android really stop this? It stops what is
     * on the network the phone itself is in. A private address behind a VPN or
     * another router may still work, so there the call is tried.
     */
    private fun blocked(url: String): Boolean {
        val host = LocalNetwork.hostOf(url) ?: return false
        if (host.lowercase().endsWith(".local")) return true
        return try {
            val addresses = InetAddress.getAllByName(host)
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return true
            val network = manager.activeNetwork ?: return true
            if (manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) return false
            val near = manager.getLinkProperties(network)?.routes.orEmpty().filter { !it.hasGateway() && !it.isDefaultRoute }
            addresses.any { a -> a.isLinkLocalAddress || near.any { it.matches(a) } }
        } catch (e: Exception) {
            true
        }
    }

    /** Android's page about this app, where Permissions is. */
    fun openSettings(from: Context) {
        refused = false
        from.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName)))
    }
}
