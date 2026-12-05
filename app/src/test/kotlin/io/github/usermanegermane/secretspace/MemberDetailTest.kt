package io.github.usermanegermane.secretspace

import io.github.usermanegermane.secretspace.ui.memberDetail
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
}
