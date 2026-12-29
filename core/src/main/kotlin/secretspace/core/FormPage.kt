package secretspace.core

import java.util.Locale

/**
 * Which web site a login form is on, from what the app that shows it says
 * about its fields (autofill, 5.4.0). Three rules:
 *
 * - An app may name any site it likes. It is believed only when it is a
 *   browser this phone could check ([of]'s ``browser``); any other app's form
 *   is that app's own, and the site it named is only told to the user.
 * - The fields decide, not the first thing on the screen that names a site: a
 *   field belongs to the innermost page or frame around it.
 * - When the login fields are on different sites, or one is in a frame of
 *   another site than the page around it, nothing is offered: a page could
 *   otherwise have its login filled into somebody else's frame.
 */
object FormPage {
    /** A page or frame, as the app names it. */
    class Site(val domain: String, val scheme: String?)

    sealed interface Result {
        /** The app's own form. ``claimed``: the site it named and is not believed about, or null. */
        class App(val claimed: String?) : Result
        class Page(val domain: String, val scheme: String?) : Result
        /** Login fields of different sites, or in a frame of another one: nothing is filled. */
        class Mixed(val page: String, val other: String) : Result
    }

    /**
     * ``fields``: for each login field, the pages and frames around it that
     * name a site, the outermost first. ``everywhere``: every site named on
     * the screen, for a field with none around it: it is on that one page if
     * there is only one.
     */
    fun of(fields: List<List<Site>>, everywhere: List<Site>, browser: Boolean): Result {
        val named = everywhere.filter { it.domain.isNotBlank() }
        if (!browser) return Result.App((fields.flatten().lastOrNull() ?: named.firstOrNull())?.domain?.let(::shown))
        if (named.isEmpty() && fields.all { it.isEmpty() }) return Result.App(null)
        val around = fields.map { own ->
            own.ifEmpty {
                val one = named.first()
                named.firstOrNull { !same(it.domain, one.domain) }?.let { return mixed(one, it) }
                named
            }
        }
        for (path in around) {
            val own = path.last()
            path.firstOrNull { !sameOwner(it.domain, own.domain) }?.let { return mixed(it, own) }
        }
        val first = around.first().last()
        around.firstOrNull { !same(it.last().domain, first.domain) }?.let { return mixed(first, it.last()) }
        return Result.Page(shown(first.domain), Matching.pageScheme(around.flatten().map { it.scheme }))
    }

    private fun mixed(a: Site, b: Site) = Result.Mixed(shown(a.domain), shown(b.domain))
    private fun shown(domain: String) = domain.trim().lowercase(Locale.ROOT)
    private fun key(domain: String) = Matching.siteOf(domain) ?: shown(domain)
    private fun same(a: String, b: String) = key(a) == key(b)

    /** One owner: the same host, or hosts under the same registered name (login.bank.example in bank.example). */
    private fun sameOwner(a: String, b: String): Boolean = same(a, b) || registered(a).let { it != null && it == registered(b) }

    private fun registered(domain: String): String? {
        val host = Matching.siteOf(domain) ?: return null
        if (Ip.isIp(host)) return null
        val suffix = PublicSuffixes.labelsOf(host)
        val labels = host.split('.')
        return if (labels.size <= suffix) null else labels.takeLast(suffix + 1).joinToString(".")
    }
}
