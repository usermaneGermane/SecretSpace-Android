package io.github.usermanegermane.secretspace

/**
 * May this build look for a newer version itself? The build from GitHub may,
 * when the user wants it. A build from an app store ("store" in
 * app/build.gradle.kts) never does: the store updates the app, and Google
 * Play forbids any other way. The setting of an earlier GitHub install, which
 * stays in the app's data, does not change that.
 */
object Updates {
    const val STORE_TEXT = "Updates come from the app store you installed SecretSpace from. " +
        "The app does not look for them itself."

    fun allowed(selfUpdate: Boolean = BuildConfig.SELF_UPDATE): Boolean = selfUpdate

    /** The check when the app starts: only where allowed, and only when it was turned on. */
    fun atStart(turnedOn: Boolean, selfUpdate: Boolean = BuildConfig.SELF_UPDATE): Boolean =
        allowed(selfUpdate) && turnedOn
}
