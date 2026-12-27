package io.github.usermanegermane.secretspace.autofill

import android.app.assist.AssistStructure
import android.os.Build
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import secretspace.core.FormPage
import java.util.Locale

/**
 * The login fields of a screen another app shows, from what Android tells
 * an autofill service about it: the app's own hints first, then the kind
 * of text a field takes, then the words its id and hint use. Also which web
 * site they are on ([FormPage]): for each field the pages and frames around it.
 *
 * A page's scheme is null when it is not known: Android 8 has no way to say
 * it, and a browser may leave it out.
 */
class Fields(val username: AutofillId?, val password: AutofillId?, private val around: List<List<FormPage.Site>>,
             private val everywhere: List<FormPage.Site>, val packageName: String) {
    /** The site the login goes to; ``browser``: the app was checked to be one ([Browsers]). */
    fun page(browser: Boolean): FormPage.Result = FormPage.of(around, everywhere, browser)

    val ids: List<AutofillId> get() = listOfNotNull(username, password)
    val isLogin: Boolean get() = password != null || username != null

    companion object {
        private val USER_WORDS = listOf("user", "login", "email", "e-mail", "mail", "account", "identifier", "phone")
        private val PASS_WORDS = listOf("pass", "pwd", "pin", "secret")
        private val NOT_LOGIN = listOf("search", "captcha", "otp", "code", "card", "cvv", "cvc", "zip", "postal")

        fun of(structure: AssistStructure): Fields {
            val nodes = mutableListOf<AssistStructure.ViewNode>()
            val sites = java.util.IdentityHashMap<AssistStructure.ViewNode, List<FormPage.Site>>()
            fun walk(node: AssistStructure.ViewNode, outside: List<FormPage.Site>) {
                val domain = node.webDomain
                val here = if (domain.isNullOrEmpty()) outside else outside + FormPage.Site(domain, schemeOf(node))
                sites[node] = here
                nodes += node
                for (i in 0 until node.childCount) walk(node.getChildAt(i), here)
            }
            for (i in 0 until structure.windowNodeCount) walk(structure.getWindowNodeAt(i).rootViewNode, emptyList())
            val editable = nodes.filter { it.autofillId != null && it.autofillType == View.AUTOFILL_TYPE_TEXT }
            val password = editable.firstOrNull { isPassword(it) }
            val beforePassword = if (password == null) editable else editable.subList(0, editable.indexOf(password))
            val username = editable.firstOrNull { it !== password && hinted(it, View.AUTOFILL_HINT_USERNAME, View.AUTOFILL_HINT_EMAIL_ADDRESS) }
                ?: beforePassword.lastOrNull { it !== password && !isPassword(it) && words(it, USER_WORDS) }
                ?: if (password != null) beforePassword.lastOrNull { !isPassword(it) && !words(it, NOT_LOGIN) } else null
            // (Android itself makes sure the component is the app's own.)
            return Fields(username?.autofillId, password?.autofillId, listOfNotNull(password, username).map { sites.getValue(it) },
                nodes.filter { !it.webDomain.isNullOrEmpty() }.map { FormPage.Site(it.webDomain!!, schemeOf(it)) },
                structure.activityComponent?.packageName ?: "")
        }

        private fun schemeOf(node: AssistStructure.ViewNode): String? =
            if (Build.VERSION.SDK_INT >= 28) node.webScheme else null

        private fun hinted(node: AssistStructure.ViewNode, vararg hints: String) =
            node.autofillHints?.any { h -> hints.any { it.equals(h, ignoreCase = true) } } == true

        private fun isPassword(node: AssistStructure.ViewNode): Boolean {
            if (hinted(node, View.AUTOFILL_HINT_PASSWORD, "newPassword", "currentPassword")) return true
            val variation = node.inputType and InputType.TYPE_MASK_VARIATION
            val klass = node.inputType and InputType.TYPE_MASK_CLASS
            if (klass == InputType.TYPE_CLASS_TEXT && variation in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,
                    InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)) return true
            if (klass == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return true
            if (node.htmlInfo?.attributes?.any { it.first == "type" && it.second == "password" } == true) return true
            return words(node, PASS_WORDS) && !words(node, NOT_LOGIN)
        }

        private fun words(node: AssistStructure.ViewNode, list: List<String>): Boolean {
            val text = listOfNotNull(node.idEntry, node.hint?.toString(),
                node.htmlInfo?.attributes?.firstOrNull { it.first == "name" }?.second,
                node.htmlInfo?.attributes?.firstOrNull { it.first == "id" }?.second)
                .joinToString(" ").lowercase(Locale.ROOT)
            return list.any { text.contains(it) }
        }
    }
}
