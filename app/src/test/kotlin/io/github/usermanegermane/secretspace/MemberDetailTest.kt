package io.github.usermanegermane.secretspace

import io.github.usermanegermane.secretspace.ui.memberDetail
import io.github.usermanegermane.secretspace.ui.membersLeft
import org.junit.Assert.assertEquals
import org.junit.Test
import secretspace.core.AccountSync

/** The line under a member's name: the PC's sharing_ui.member_detail (its test_the_members_window_marks). */
class MemberDetailTest {
    private fun member(role: String, me: Boolean, verified: Boolean, wrap: String) =
        AccountSync.Member("x", role, "", "", me, verified, wrap)

    @Test fun theWrapIsMarkedWhenKnown() {
        assertEquals("Owner  ·  post-quantum", memberDetail(member("owner", me = true, verified = false, wrap = "pq")))
        assertEquals("Editor  ·  classic  ·  fingerprint not checked on this phone",
            memberDetail(member("editor", me = false, verified = false, wrap = "classic")))
        assertEquals("Editor  ·  fingerprint checked on this phone",
            memberDetail(member("editor", me = false, verified = true, wrap = "")))
        assertEquals("Reader  ·  fingerprint checked on this phone",
            memberDetail(member("reader", me = false, verified = true, wrap = "something new")))
    }

    /** 5.4.0: an owner sees who would get no new key; a compared fingerprint alone (another vault's) is not enough. */
    @Test fun anOwnerSeesWhoIsNotConfirmed() {
        val checked = member("editor", me = false, verified = true, wrap = "pq")
        assertEquals("Editor  ·  post-quantum  ·  not confirmed for this vault", memberDetail(checked, owner = true))
        assertEquals("Editor  ·  post-quantum  ·  fingerprint checked on this phone", memberDetail(
            AccountSync.Member("x", "editor", "", "", false, true, "pq", confirmed = true), owner = true))
    }

    /** "Check the members": the new key goes out only when each is confirmed or picked to go. */
    @Test fun everybodyIsDecidedAboutBeforeTheKeyChanges() {
        fun m(name: String, confirmed: Boolean) = AccountSync.MemberToCheck(name, "editor", null, "", confirmed)
        val found = listOf(m("bob", true), m("eve", false), m("mallory", false))
        assertEquals(listOf("eve", "mallory"), membersLeft(found, emptySet()))
        assertEquals(listOf("eve"), membersLeft(found, setOf("mallory")))
        assertEquals(emptyList<String>(), membersLeft(found, setOf("mallory", "eve")))
    }
}
