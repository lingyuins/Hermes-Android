package com.xiaoxing.app.hermes

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HermesSkillsTest {
    @Test fun dashboardSkillRowsRetainPublicStateWithoutRetainingServerPaths() {
        MockWebServer().use { server ->
            val client = DashboardClient(server.url("/").toString(), profile = "work")
            server.enqueue(MockResponse().setBody("""[{"name":"daily","description":"Daily notes","category":"productivity","enabled":false,"locked":true,"usage":7,"provenance":"hub","path":"private/path"}]"""))
            val installed = HermesSkills.load(client, SkillTab.INSTALLED)
            val skill = installed.entries!!.single()
            assertEquals("hub", skill.source)
            assertEquals(false, skill.enabled)
            assertEquals(7L, skill.usage)
            assertTrue(skill.locked)
            assertEquals("daily", skill.installedName)
            assertFalse(skill.toString().contains("private/path"))
            assertEquals("/api/skills?profile=work", server.takeRequest().path)
            client.close()
        }
    }

    @Test fun hubSearchEncodesQueriesMapsClawhubIdsAndPreviewsBeforeInstall() {
        MockWebServer().use { server ->
            val client = DashboardClient(server.url("/p/mobile").toString(), profile = "dev team")
            server.enqueue(MockResponse().setBody("""{
                "results":[{"name":"Oracle","identifier":"agent-oracle","source":"clawhub","description":"Git"}],
                "installed":{},"timed_out":[]}""").setHeader("Content-Type", "application/json"))
            val search = HermesSkills.load(client, SkillTab.SEARCH, "hello world")
            val skill = search.entries!!.single()
            assertEquals("clawhub/agent-oracle", skill.identifier)
            assertEquals("/p/mobile/api/skills/hub/search?q=hello%20world&limit=20&profile=dev%20team", server.takeRequest().path)
            server.enqueue(MockResponse().setBody("""{"identifier":"clawhub/agent-oracle","skill_md":"# Safe"}""").setHeader("Content-Type", "application/json"))
            val content = HermesSkills.preview(client, skill)
            assertEquals("# Safe", content.content)
            assertEquals("/p/mobile/api/skills/hub/preview?identifier=clawhub%2Fagent-oracle&profile=dev%20team", server.takeRequest().path)
            server.enqueue(MockResponse().setBody("""{"identifier":"clawhub/agent-oracle","summary":"Review","verdict":"safe",
                "trust_level":"trusted","policy":"allow","policy_reason":"Allowed","findings":[]}""").setHeader("Content-Type", "application/json"))
            val preview = HermesSkills.scan(client, skill).copy(content = content.content)
            assertEquals("safe", preview.verdict)
            assertEquals("clawhub/agent-oracle", server.takeRequest().requestUrl!!.queryParameter("identifier"))
            var submissionStarted = false
            assertThrows(IllegalArgumentException::class.java) {
                HermesSkills.submit(client, "dev team", search.copy(preview = preview.copy(policy = "ask")),
                    SkillCommand.INSTALL, skill) { submissionStarted = true }
            }
            assertFalse(submissionStarted)
            assertEquals(3, server.requestCount)
            server.enqueue(MockResponse().setBody("""{"ok":true,"pid":71,"name":"skills-install-oracle-abcd1234"}""").setHeader("Content-Type", "application/json"))
            val task = HermesSkills.submit(client, "dev team", search.copy(preview = preview), SkillCommand.INSTALL, skill) {
                submissionStarted = true
            }
            assertEquals(71, task!!.pid)
            assertTrue(submissionStarted)
            val body = JSONObject(server.takeRequest().body.readUtf8())
            assertEquals("clawhub/agent-oracle", body.getString("identifier"))
            assertEquals("dev team", body.getString("profile"))
            client.close()
        }
    }

    @Test fun skillBackgroundStatusRequiresMatchingNamePidExitAndRefreshesAfterSuccess() {
        MockWebServer().use { server ->
            val client = DashboardClient(server.url("/").toString(), profile = "default")
            val task = SkillTask("skills-uninstall-daily-abc12345", 91, "卸载 daily")
            server.enqueue(MockResponse().setBody("""{"name":"skills-uninstall-daily-abc12345","pid":91,"running":true}""").setHeader("Content-Type", "application/json"))
            assertNull(HermesSkills.exitCode(client, task))
            assertEquals("/api/actions/skills-uninstall-daily-abc12345/status?lines=1", server.takeRequest().path)
            server.enqueue(MockResponse().setBody("""{"name":"skills-uninstall-daily-abc12345","pid":92,"running":false,"exit_code":0}""").setHeader("Content-Type", "application/json"))
            assertThrows(IllegalStateException::class.java) { HermesSkills.exitCode(client, task) }
            server.takeRequest()
            server.enqueue(MockResponse().setBody("""{"name":"skills-uninstall-daily-abc12345","pid":91,"running":false,"exit_code":0,"lines":["contains-secret"]}""").setHeader("Content-Type", "application/json"))
            assertEquals(0, HermesSkills.exitCode(client, task))
            val result = server.takeRequest()
            assertEquals("1", result.requestUrl!!.queryParameter("lines"))
            assertFalse(result.toString().contains("contains-secret"))
            server.enqueue(MockResponse().setBody("[]").setHeader("Content-Type", "application/json"))
            assertTrue(HermesSkills.load(client, SkillTab.INSTALLED).entries!!.isEmpty())
            server.takeRequest()
            client.close()
        }
    }

    @Test fun apiServerShowsAvailableSkillsWithoutExposingManagementActions() {
        MockWebServer().use { server ->
            val client = HermesApi(server.url("/").toString(), "test")
            server.enqueue(MockResponse().setBody("""{"object":"list","data":[{"name":"daily","description":"Daily","category":"work"}]}""").setHeader("Content-Type", "application/json"))
            val state = HermesSkills.load(client)
            assertEquals("daily", state.entries!!.single().name)
            assertNull(state.entries.single().enabled)
            assertTrue(state.entries.single().identifier.isEmpty())
            assertEquals("/v1/skills", server.takeRequest().path)
            assertThrows(IllegalArgumentException::class.java) { HermesSkills.load(client, SkillTab.OFFICIAL) }
            client.close()
        }
    }
}
