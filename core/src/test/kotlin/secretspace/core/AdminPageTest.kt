package secretspace.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test

/**
 * The server's admin page link (5.1.2, the iPhone's AdminPageTests and the
 * PC's admin_page_url tests): `https://<host>[:port]/admin` from the sync
 * address, shown only when /health lists "admin-web", the port from
 * "admin_port" (443 left out, missing = 443, 0 = off, malformed = no link).
 */
class AdminPageTest {
    private fun health(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test fun theLinkIsOnTheSyncHostAt443WithoutAPort() {
        assertEquals("https://10.10.10.3/admin", AdminPage.url("https://10.10.10.3:59872"))
        assertEquals("https://vault.example.org/admin", AdminPage.url("https://Vault.Example.org:59872/"))
        assertEquals("https://10.10.10.3/admin", AdminPage.url("https://10.10.10.3", 443))
    }

    @Test fun anotherPortIsInTheLink() {
        assertEquals("https://10.10.10.3:8443/admin", AdminPage.url("https://10.10.10.3:59872", 8443))
        assertEquals("https://host:1/admin", AdminPage.url("https://host", 1))
        assertEquals("https://host:65535/admin", AdminPage.url("https://host", 65535))
    }

    @Test fun theLoginPathQueryAndSchemeAreDropped() {
        assertEquals("https://10.10.10.3/admin", AdminPage.url("http://alice:pw@10.10.10.3:59872/v2/x?y=1#z"))
        assertEquals("https://10.10.10.3/admin", AdminPage.url("  https://10.10.10.3:59872?a=b  "))
    }

    @Test fun anIpv6HostIsInBrackets() {
        assertEquals("https://[fd00::3]/admin", AdminPage.url("https://[fd00::3]:59872"))
        assertEquals("https://[fd00::3]:8443/admin", AdminPage.url("https://[FD00::3]:59872/", 8443))
        assertEquals("https://[::1]/admin", AdminPage.url("https://user@[::1]"))
        assertNull(AdminPage.url("https://[fd00::3:59872"))           // never closed
        assertNull(AdminPage.url("https://[not-v6]:59872"))
    }

    @Test fun noHostNoLink() {
        assertNull(AdminPage.url(""))
        assertNull(AdminPage.url(null))
        assertNull(AdminPage.url("https://"))
        assertNull(AdminPage.url("https://:59872"))
        assertNull(AdminPage.url("10.10.10.3:59872"))                  // no scheme: not an address
        assertNull(AdminPage.url("https://bad host/"))
        assertNull(AdminPage.url("https://a\"b/"))
    }

    @Test fun aPortOutsideTheRangeGivesNoLink() {
        assertNull(AdminPage.url("https://host", 0))
        assertNull(AdminPage.url("https://host", -1))
        assertNull(AdminPage.url("https://host", 65536))
    }

    @Test fun thePortComesFromHealth() {
        assertEquals(443, AdminPage.port(health("""{"features":["admin-web"]}""")))   // missing = 443
        assertEquals(443, AdminPage.port(health("""{"admin_port":443}""")))
        assertEquals(8443, AdminPage.port(health("""{"admin_port":8443}""")))
        assertEquals(0, AdminPage.port(health("""{"admin_port":0}""")))
        assertNull(AdminPage.port(health("""{"admin_port":"443"}""")))
        assertNull(AdminPage.port(health("""{"admin_port":true}""")))
        assertNull(AdminPage.port(health("""{"admin_port":null}""")))
        assertNull(AdminPage.port(health("""{"admin_port":443.5}""")))
        assertNull(AdminPage.port(health("""{"admin_port":-1}""")))
        assertNull(AdminPage.port(health("""{"admin_port":65536}""")))
        assertNull(AdminPage.port(health("""{"admin_port":[443]}""")))
        assertNull(AdminPage.port(health("""{"admin_port":{"p":443}}""")))
    }

    @Test fun theLinkOnlyWhenTheServerHasTheAdminPage() {
        val url = "https://10.10.10.3:59872"
        assertEquals(AdminPage.Link("https://10.10.10.3/admin"),
            AdminPage.from(url, health("""{"features":["vaults","admin-web"]}""")))
        assertEquals(AdminPage.Hidden, AdminPage.from(url, health("""{"features":["vaults","pq-only"]}""")))
        assertEquals(AdminPage.Hidden, AdminPage.from(url, health("""{}""")))
        assertEquals(AdminPage.Hidden, AdminPage.from(url, health("""{"features":"admin-web"}""")))
        assertEquals(AdminPage.Hidden, AdminPage.from(url, health("""{"features":["Admin-Web"]}""")))
        assertTrue(AdminPage.offered(health("""{"features":["admin-web"]}""")))
        assertFalse(AdminPage.offered(health("""{"features":[]}""")))
        // admin_port without admin-web is still no link
        assertEquals(AdminPage.Hidden, AdminPage.from(url, health("""{"admin_port":8443}""")))
    }

    @Test fun thePortCasesFromHealth() {
        val url = "https://10.10.10.3:59872"
        assertEquals(AdminPage.Link("https://10.10.10.3/admin"),
            AdminPage.from(url, health("""{"features":["admin-web"],"admin_port":443}""")))
        assertEquals(AdminPage.Link("https://10.10.10.3/admin"),
            AdminPage.from(url, health("""{"features":["admin-web"]}""")))
        assertEquals(AdminPage.Link("https://10.10.10.3:9443/admin"),
            AdminPage.from(url, health("""{"features":["admin-web"],"admin_port":9443}""")))
        assertEquals(AdminPage.Off, AdminPage.from(url, health("""{"features":["admin-web"],"admin_port":0}""")))
        assertEquals(AdminPage.Hidden, AdminPage.from(url, health("""{"features":["admin-web"],"admin_port":"x"}""")))
        assertEquals(AdminPage.Hidden, AdminPage.from(url, health("""{"features":["admin-web"],"admin_port":70000}""")))
        assertEquals(AdminPage.Hidden, AdminPage.from("", health("""{"features":["admin-web"]}""")))
        assertEquals("The server's admin page is off", AdminPage.OFF_TEXT)
    }

    @Test fun onlyAnHttpsLinkIsOpened() {
        assertEquals("https://10.10.10.3/admin", AdminPage.openable("https://10.10.10.3/admin"))
        assertEquals("https://[fd00::3]:8443/admin", AdminPage.openable("https://[fd00::3]:8443/admin"))
        assertNull(AdminPage.openable("http://10.10.10.3/admin"))
        assertNull(AdminPage.openable("javascript:alert(1)"))
        assertNull(AdminPage.openable("file:///etc/passwd"))
        assertNull(AdminPage.openable("intent://x#Intent;end"))
        assertNull(AdminPage.openable("https://"))
        assertNull(AdminPage.openable("https://host/ad min"))
        assertNull(AdminPage.openable("https://host/admin\n"))
        assertNull(AdminPage.openable(""))
        assertNull(AdminPage.openable(null))
    }
}
