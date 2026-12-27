package io.github.usermanegermane.secretspace.autofill

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

/** What this phone knows about an app that asks for a login. */
enum class AppTrust {
    /** A known browser, signed by its maker: believed about the page it shows. */
    BROWSER,
    /** The package name of a known browser under another signature: perhaps a fake. */
    FAKE,
    /** Any other app, also a browser that is not on the list. */
    OTHER,
}

/**
 * The browsers whose word about the page they show is taken (5.4.0). Android
 * hands an autofill service whatever site an app names, so any app could ask
 * for the login of any site. A browser counts by its package name and the
 * SHA-256 of its signing certificate together.
 *
 * Where the certificates are from (read 27 Dec 2026; none is guessed):
 * - Google Password Manager's open list of privileged apps,
 *   https://www.gstatic.com/gpm-passkeys-privileged-apps/apps.json, which
 *   https://developer.android.com/identity/sign-in/credential-provider
 *   offers to other password managers; only its browsers, and never a
 *   "userdebug" (test) certificate;
 * - for Fennec F-Droid, Cromite, IronFox and Iceraven, Bitwarden's
 *   app/src/main/assets/fido2_privileged_community.json
 *   (https://github.com/bitwarden/android).
 * A browser missing there is not believed; the window says so.
 */
object Browsers {
    /** "package digest [digest ...]", one per line. */
    private const val LIST = """
ai.perplexity.comet 8958a405401f69f5b0fb544424746c40dec30c091f401f951f613c4835c3e5ec
app.vanadium.browser c6adb8b83c6d4c17d292afde56fd488a51d316ff8f2c11c5410223bff8a7dbb3
com.aeriumbrowser.android bded2812df1d3154c01ae71389d452d921000200d466c1904d9adfa845685dd4 fc200d571c5912e38d02a2cb8221f32cf47934202e612dca76b51e073cfb274b
com.aloha.browser 123688a47f71839165ff6044cd3be2168d1fa4cd283c8037612c0b0a20467701
com.alohamobile.browser 123688a47f71839165ff6044cd3be2168d1fa4cd283c8037612c0b0a20467701
com.amazon.cloud9 2f19adeb284eb36f7f07786152b9a1d14b21653203ad0b04ebbf9c73ab6d7625 70d568ec6ae6f338bc1a6399a6537ee06908ca1d72fb8ff04874ab95433b250e
com.android.browser c9009d01ebf9f5d0302bc71b2fe9aa9a47a432bba17308a3111b75d7b2149025
com.android.chrome f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83
com.brave.browser 9c2db70513515fdbfbbc585b3edf3d7123d4dc67c94ffd306361c1d79bbf18ac
com.brave.browser_beta 9c2db70513515fdbfbbc585b3edf3d7123d4dc67c94ffd306361c1d79bbf18ac
com.brave.browser_nightly 9c2db70513515fdbfbbc585b3edf3d7123d4dc67c94ffd306361c1d79bbf18ac
com.browser.red 76b45aba51254728a4785b30fb90b1ffa902f8d1aaa9dc67918e33d421c0d5cf
com.chrome.beta da633d34b69e63ae2103b49d53ce052fc5f7f3c53aab94fdc2a208bdfd14249c 3d7a1223019aa39d9ea0e3436ab7c0896bfb4fb679f4de5fe7c23f326c8f994a
com.chrome.canary 2019dfa1fb23efbf70c5bcd1443c5beab04f3f2ff4366e9ac1e3457639a24cfc
com.chrome.dev 9044ee5fee4bbc5e21dd44665431c4eb1f1f71a32716a0bc927bcbb39233cabf 3d7a1223019aa39d9ea0e3436ab7c0896bfb4fb679f4de5fe7c23f326c8f994a
com.cloudmosa.puffinSecureBrowser aafe32672a42c065160640a090de41a5988eccdd0dbeb25c6dd0d301a6fd27f0
com.ddu.browser.oversea c747d67ebab11a94e59adbaa1da633d05d79a9c41ed7f47594594dbb7fac7369
com.duckduckgo.mobile.android bb7bb31c573c46a1da7fc5c528a6acf432108456feec50810c7f33694eb3d2d4
com.duckduckgo.mobile.android.debug c4f09e2bd725adf5ad920ba2802766ac164ac153b3ea9e0848b0579837f76a29
com.heytap.browser b29aa0bbdc9fd9def55dc56ea7d74576d5846cbcf5e5abd305e2d9319e4f42ae aff8a749cf0e7d754465d0fbfa7b8d0c645e225c10c6e232ada0d9748836b8e5 a8fea4cafb9332da26b8e6810817c1da90a5030e35a60a79e06c9097aac6a442
com.keepbrowser 45ebe2617453f556369eec39bd3864acc07a0ba7395a21161f021ea8a9133df1
com.microsoft.emmx 01e1999710a82c2749b4d50c445dc85d670b6136089d0a766a73827c82a1eac9
com.microsoft.emmx.beta 01e1999710a82c2749b4d50c445dc85d670b6136089d0a766a73827c82a1eac9
com.microsoft.emmx.canary 01e1999710a82c2749b4d50c445dc85d670b6136089d0a766a73827c82a1eac9
com.microsoft.emmx.dev 01e1999710a82c2749b4d50c445dc85d670b6136089d0a766a73827c82a1eac9
com.naver.whale 0b8b8523bb4aeffa346e4bdd4fbf7d193450569aa14aaad4adfd94a3f7b227bb
com.netskope.browser b8bbf59cbd84eb217bf43d1c50e85c5343e79369039390069dc00ba8a88fbade
com.norton.neo c52a34def81eded53d48add3756c7324a85b4204d565a7220f0838e3076d034b
com.opera.browser 5d6afbf87f652af04647ada0df634cf22370900b164b09d50bd23aa2cb5285b8
com.opera.browser.beta 5d6afbf87f652af04647ada0df634cf22370900b164b09d50bd23aa2cb5285b8
com.opera.mini.native 57acbc525f1b2ebd19196cd6f014397cc910fd18841e0ae850febc3e1e593ff2
com.opera.mini.native.beta 57acbc525f1b2ebd19196cd6f014397cc910fd18841e0ae850febc3e1e593ff2
com.sec.android.app.sbrowser 34df0e7a9f1cf1892e45c056b4973cd81ccf148a4050d11aea4ac5a65f900a42
com.sec.android.app.sbrowser.beta 34df0e7a9f1cf1892e45c056b4973cd81ccf148a4050d11aea4ac5a65f900a42
com.talonsec.intune.talon 090c4ce620659b0400358fc83fdc9f02d2ab77c37f4c8014308eff96ba544955
com.talonsec.talon a3660344a6f6afca818cbf4396a23ccfd5ed7a781bb4a3d1850301e2f46d2383 e2a56474ea237b0667b6f52cdce9045e24883baed082599aa2df0b603acf6a3b
com.talonsec.talon_beta f586627a32c89fe67e006db18c34319e017fb3b2bed69d0101b7f943e77c48ae 9aa125d5e55e3fb0de9672d9a95d04653f494a1ec3ee761e94c44e5d2f658e2f
com.vivaldi.browser e8a78544655ba8c09817f732768f5689b1662ec4b2bc5a0bc0ec138d33ca3d1e
com.vivaldi.browser.snapshot e8a78544655ba8c09817f732768f5689b1662ec4b2bc5a0bc0ec138d33ca3d1e
com.vivaldi.browser.sopranos e8a78544655ba8c09817f732768f5689b1662ec4b2bc5a0bc0ec138d33ca3d1e
com.yandex.browser aca405ded8b25cb2e8c6da69425d2b4307d087c1276fc06ad5942731ccc51dba
com.yandex.browser.alpha aca405ded8b25cb2e8c6da69425d2b4307d087c1276fc06ad5942731ccc51dba
com.yandex.browser.beta aca405ded8b25cb2e8c6da69425d2b4307d087c1276fc06ad5942731ccc51dba
com.yandex.browser.broteam 1da9cbae2dccc6a58d6c947be94cdbb733d65da4d1770fa14a5364cb4a28eb49
com.yandex.browser.canary 1da9cbae2dccc6a58d6c947be94cdbb733d65da4d1770fa14a5364cb4a28eb49
com.yandex.browser.corp aca405ded8b25cb2e8c6da69425d2b4307d087c1276fc06ad5942731ccc51dba
com.zoho.primeum.stable a9d6d0a2afdb15849b8cd31d51fe73b8e1b170baa570c2f8f2a3f8652829cbbd
cz.seznam.sbrowser db9540661078836e4eb166f69ef407309e8dae3334685ec8f6fa2f1381b9acf6
io.github.forkmaintainers.iceraven 9c0d22379f487b70a4f9f8bec0173cf91a1644f08f93385b5b782ce37660ba81
io.github.jqssun.helium 095540494d53f48ca051bc86c392c46edb29725da5592bd8af3c3d027b3166bb
io.island.Island d9c339ac9c3aeee1751d858c35d9bac5cc87b3ce763093f0f51064f5a2f69b04
io.island.IslandBeta 3531831a9e2b211de6aac3694b45836e5609b9d7d004c31b218740fb771738d1
io.island.IslandCanary 90171323456e6f39cbfdcfb256be1dcff3bc1c598a159330e49773d04cb9c905
io.island.island.beta.intune d25eadf61ce6366ca423a47fc4db9b8c9c8a35b4b019e8d982fbd08ad9db495a
io.island.island.canary.intune 1e1674bb79ea09fb37cf9f1b071b1d518d46030ed3eef2c14ead939ec6ee3a4c
io.island.island.intune c23824154120a08fc39542acd82ae9249478801e47fd6c662b181c28ca7e594e
net.quetta.browser befee731126aa56e7efdaeaf5ef3faea441c19cce0caec426b65bbf82c594680
net.waterfox.android.release 2939997a2d8f07303ceb37ad6810afef0bda710be2116476e3525a7379ec2e1a
org.barebrowser ae2a0e7fb7a132ec517d26a8e7c83d275e83747b0a777d4a42225b1d343271a0
org.chromium.chrome c6adb8b83c6d4c17d292afde56fd488a51d316ff8f2c11c5410223bff8a7dbb3
org.cromite.cromite 633fa41d8211d6d0916a819b89668c6de92e64232da67f9d16fd81c3b7e923ff
org.ironfoxoss.ironfox c5e291b5a571f9c8cd9a9799c2c94e02ec9703948893f2ca756d67b94204f904
org.mozilla.fenix 5004779088e7f988d5bc5cc5f8798febf4f8cd084a1b2a46efd4c8ee4aeaf211
org.mozilla.fennec_aurora bc0488838d06f4ca6bf32386daab0dd8ebcf3e7730787459f62fb3cd14a1baaa
org.mozilla.fennec_fdroid 06665358efd8ba05be236a47a12cb0958d7d75dd939d77c2b31f5398537ebdc5
org.mozilla.firefox a78b62a5165b4494b2fead9e76a280d22d937fee6251aece599446b2ea319b04
org.mozilla.firefox_beta a78b62a5165b4494b2fead9e76a280d22d937fee6251aece599446b2ea319b04
org.mozilla.focus 6203a473be36d64ee37f87fa500edbc79eab930610ab9b9fa4ca7d5c1f1b4ffc
org.mozilla.focus.beta 6203a473be36d64ee37f87fa500edbc79eab930610ab9b9fa4ca7d5c1f1b4ffc
org.mozilla.focus.nightly 6203a473be36d64ee37f87fa500edbc79eab930610ab9b9fa4ca7d5c1f1b4ffc
org.mozilla.klar 6203a473be36d64ee37f87fa500edbc79eab930610ab9b9fa4ca7d5c1f1b4ffc
org.mozilla.reference.browser b00990e30f9d815d2ebc7b9bb221ce47e5c9d517aac70e7fd595b1e53e9a4b14
org.mozilla.rocket 863a46f0973932b7d0199b549112741c2d2731ac72ea11b7523aa90a11bf5691
"""

    val KNOWN: Map<String, Set<String>> = LIST.trim().lines().associate { line ->
        line.trim().split(' ').let { it.first() to it.drop(1).toSet() }
    }

    /** ``signedBy``: is the installed app signed with the certificate of this SHA-256? */
    fun trust(packageName: String, signedBy: (String) -> Boolean): AppTrust {
        val digests = KNOWN[packageName] ?: return AppTrust.OTHER
        return if (digests.any(signedBy)) AppTrust.BROWSER else AppTrust.FAKE
    }

    fun trust(context: Context, packageName: String): AppTrust = trust(packageName) { signedBy(context, packageName, it) }

    @SuppressLint("PackageManagerGetSignatures")            // only before Android 9, and only for an app with one signer
    private fun signedBy(context: Context, packageName: String, digest: String): Boolean = try {
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= 28) {
            pm.hasSigningCertificate(packageName, digest.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
                PackageManager.CERT_INPUT_SHA256)
        } else {
            @Suppress("DEPRECATION")
            val signers = pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures.orEmpty()
            signers.size == 1 && MessageDigest.getInstance("SHA-256").digest(signers[0].toByteArray())
                .joinToString("") { "%02x".format(it) } == digest
        }
    } catch (e: Exception) {
        false                                               // not installed, or not visible: not checked
    }

    /** The name an app goes by on this phone, or its package's. */
    fun nameOf(context: Context, packageName: String): String = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString().trim().take(60).ifEmpty { packageName }
    } catch (e: Exception) {
        packageName
    }
}
