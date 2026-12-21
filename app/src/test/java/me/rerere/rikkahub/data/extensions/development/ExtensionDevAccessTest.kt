package me.rerere.rikkahub.data.extensions.development

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.CustomBody
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.TextGenerationParams
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.uuid.Uuid

class ExtensionDevAccessTest {
    @get:Rule val tmp = TemporaryFolder()
    private val main = Uuid.random()
    private val other = Uuid.random()
    private var grant = DevGrant(main, enabled = true, epoch = 1)
    private var env = DevEnvironment(main, main, temporary = false, inCall = false,
        supportsTools = true, runtimeReady = true)
    private val request = DevRequest(DevOrigin.USER_CHAT, grant)
    private val turn = DevTurn(main, Uuid.random(), "turn-1", request)
    private fun begin(t: DevTurn = turn) = ExtensionDevTools.begin(t, { grant }, { env })
    private val base = TextGenerationParams(
        model = Model(modelId = "fixture"),
        tools = listOf("sandbox_command", "call_mcp_tool", "call_extension_tool").map {
            Tool(it, it, execute = { error("Unexpected execution") })
        },
    )

    @Test fun onlyExplicitOriginsAllowNewRequests() {
        DevOrigin.entries.forEach {
            val t = turn.copy(request = request.copy(origin = it))
            val allowed = it == DevOrigin.USER_CHAT || it == DevOrigin.USER_EXPLICIT_RESUME
            assertEquals(it.name, allowed, begin(t) != null)
        }
        assertNull(begin(turn.copy(assistantId = other)))
        assertNull(begin(turn.copy(turnId = "")))
        assertNull(begin(turn.copy(request = DevRequest(DevOrigin.USER_CHAT))))
    }

    @Test fun checkEveryGateAtRegistrationAndOnLaterRequests() {
        val good = env
        val denied = listOf(
            good.copy(mainId = null), good.copy(mainId = other),
            good.copy(conversationOwner = null), good.copy(conversationOwner = other),
            good.copy(temporary = true), good.copy(inCall = true),
            good.copy(supportsTools = false), good.copy(runtimeReady = false),
        )
        for (bad in denied) {
            val live = checkNotNull(begin())
            env = bad
            assertNull(bad.toString(), begin())
            assertSame(base, base.withDevTools(live, false))
            env = good
            assertSame(base, base.withDevTools(live, false))
        }
    }

    @Test fun turnCannotRegainAuthorityThroughToggleOrRetry() {
        val live = checkNotNull(begin())
        val first = base.withDevTools(live, false)
        assertEquals(base.tools + ExtensionDevTools.declaration, first.tools)
        assertEquals(first.tools, first.withDevTools(live, false).tools)
        assertTrue(first.withDevTools(live, true).tools.isEmpty())
        grant = grant.copy(enabled = false, epoch = 2)
        assertEquals(base.tools, first.withDevTools(live, false).tools)
        grant = grant.copy(enabled = true, epoch = 3)
        assertNull(begin())
        assertSame(base, base.withDevTools(live, false))
        assertNotNull(begin(turn.copy(turnId = "next", request = request.copy(grant = grant))))
        assertSame(base, base.withDevTools(null, false))
    }

    @Test fun reservedNameCannotBeInjectedByAnotherTool() {
        val shadow = Tool("ext_dev", "unexpected", execute = { error("must not execute") })
        val polluted = base.copy(tools = base.tools + shadow)
        assertEquals(base.tools, polluted.withDevTools(null, false).tools)
        assertEquals(base.tools + ExtensionDevTools.declaration, polluted.withDevTools(begin(), false).tools)
    }

    @Test fun overridesRemoveOnlyReservedDeclarationsAndConflictingSelectors() {
        fun body(key: String, json: String) = CustomBody(key, Json.parseToJsonElement(json))
        val unrelated = CustomBody("metadata", JsonPrimitive("ext_dev"))
        val plain = body("tools", """[{"name":"ok","description":"ext_dev"}]""")
        val google = body("tools", """[{"functionDeclarations":[{"name":"ok"},{"name":"ext_dev"}]}]""")
        val chat = body("tools", """[{"function":{"name":"ext_dev"}},{"function":{"name":"ok"}}]""")
        val declarations = listOf(
            unrelated, plain, google, chat, body("functions", """[{"name":"ext_dev"}]"""),
            body("tools", """[{"name":"ext_dev"}]"""),
            body("tool_choice", """{"function":{"name":"ext_dev"}}"""),
            body("toolConfig", """{"functionCallingConfig":{"allowedFunctionNames":["ext_dev"]}}"""),
        )
        assertEquals(listOf(
            unrelated, plain, body("tools", """[{"functionDeclarations":[{"name":"ok"}]}]"""),
            body("tools", """[{"function":{"name":"ok"}}]"""),
        ), declarations.withoutDevOverrides())
    }

    @Test fun noRuntimeCannotIssueGrants() = runBlocking {
        val access = DevAccessStore(null)
        access.bindMain(main)
        access.setEnabled(main, 0, true)
        assertFalse(access.runtimeReady)
        assertFalse(access.grant.value.enabled)
    }

    @Test fun durableToggleIsLocalAndChangingMainInvalidatesStaleTaps() = runBlocking {
        val file = File(tmp.root, "test.preferences_pb")
        suspend fun session(block: suspend (DevAccessStore) -> Unit) {
            val job = SupervisorJob()
            try {
                val data = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
                block(DevAccessStore(data))
            } finally {
                job.cancelAndJoin()
            }
        }
        var enabledEpoch = 0L
        var disabledEpoch = 0L
        session { access ->
            access.bindMain(main)
            assertFalse(access.grant.value.enabled)
            access.setEnabled(other, access.grant.value.epoch, true)
            assertFalse(access.grant.value.enabled)
            access.setEnabled(main, access.grant.value.epoch, true)
            assertTrue(access.grant.value.enabled)
            enabledEpoch = access.grant.value.epoch
        }
        session { access ->
            access.bindMain(main)
            assertEquals(enabledEpoch, access.grant.value.epoch)
            val original = access.grant.value
            assertTrue(original.enabled)
            access.bindMain(main)
            assertEquals(original, access.grant.value)
            access.bindMain(other)
            assertFalse(access.grant.value.enabled)
            access.bindMain(main)
            access.setEnabled(main, original.epoch, true)
            assertFalse(access.grant.value.enabled)
            access.setEnabled(main, access.grant.value.epoch, true)
            val live = access.grant.value
            access.setEnabled(main, live.epoch, false)
            assertFalse(access.grant.value.enabled)
            assertTrue(access.grant.value.epoch > live.epoch)
            disabledEpoch = access.grant.value.epoch
        }
        session { access ->
            access.bindMain(main)
            assertFalse(access.grant.value.enabled)
            access.setEnabled(main, enabledEpoch, true)
            assertFalse(access.grant.value.enabled)
            access.setEnabled(main, access.grant.value.epoch, true)
            assertTrue(access.grant.value.epoch > disabledEpoch)
        }
    }
}
