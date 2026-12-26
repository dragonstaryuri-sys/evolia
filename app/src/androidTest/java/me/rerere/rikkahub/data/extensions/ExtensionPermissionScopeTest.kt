package me.rerere.rikkahub.data.extensions

import androidx.room.withTransaction
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import me.rerere.rikkahub.core.data.db.entity.ExtensionInstallOperationEntity
import me.rerere.rikkahub.core.data.db.entity.ExtensionPermissionEntity
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.data.ai.tools.ExtensionAgentTools
import me.rerere.rikkahub.data.extensions.runtime.DraftCapabilities
import org.junit.Assert.*
import org.junit.Test

class ExtensionPermissionScopeTest {
    private val app = "sample.costs"
    private val net = ExtensionPermissions.NETWORK_REQUEST
    private val read = ExtensionPermissions.STORAGE_READ

    private suspend fun ExtensionTestFixture.awaitVersion(version: String, condition: (InstalledExtension) -> Boolean = { true }) =
        withTimeout(5_000) {
            registry.installedExtensions.first { list ->
                list.any { it.appId == app && it.version == version && condition(it) }
            }.single { it.appId == app }
        }

    private fun ExtensionTestFixture.scaffold(kind: String, template: String): File {
        val source = File(root, "source")
        ExtensionTemplates.scaffold("Costs", app, kind, template).forEach { (path, text) ->
            File(source, path).apply { parentFile!!.mkdirs() }.writeText(text)
        }
        return source
    }

    @Test fun firstRegistryEmissionReflectsOneCommitIncludingToolSwitchesAndGrants() = runBlocking(Dispatchers.IO) {
        withExtensionFixture {
            val source = scaffold(ExtensionType.MINI_APP, ExtensionTemplates.TEMPLATE_MIXED)
            val initial = installer.installFromDirectory(source, grantNewPermissions = true)
            val grants = repo.getPermissions(app)
            assertTrue(grants.isNotEmpty())
            var last = awaitVersion(initial.version) { it.toolConfigs["my_tool"]?.enable == true }
            repeat(12) { step ->
                // Observe the first changed state, just as delivery does. Waiting for all fields
                // to match the expected outcome here would hide torn registry snapshots.
                val next = async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5000) {
                        registry.installedExtensions.first { entries ->
                            entries.any { it.appId == app && it != last }
                        }.single { it.appId == app }
                    }
                }
                val enabled = step % 2 != 0
                val stamp = initial.updatedAt + step + 1
                db.withTransaction {
                    repo.upsertExtension(initial.copy(updatedAt = stamp))
                    repo.setToolEnable(app, "my_tool", enabled, stamp)
                    repo.upsertPermissions(grants.map { it.copy(granted = enabled, updatedAt = stamp) })
                }
                val observed = next.await()
                val label = "commit=$step tool=${observed.toolConfigs["my_tool"]?.enable} grants=${observed.grantedKeys.size}"
                assertEquals(label, stamp, observed.updatedAt)
                assertEquals(label, enabled, observed.toolConfigs.getValue("my_tool").enable)
                assertEquals(label, if (enabled) grants.size else 0, observed.grantedKeys.size)
                val expected = if (enabled) ToolCallCheck.OK else ToolCallCheck.TOOL_DISABLED
                assertEquals(label, expected, registry.checkToolCallable(app, "my_tool", setOf(app)))
                last = observed
            }
        }
    }

    @Test fun journalOnlyRollbackRestoresTheDisabledToolWithoutReinstalling() = runBlocking(Dispatchers.IO) {
        withExtensionFixture {
            val source = scaffold(ExtensionType.MINI_APP, ExtensionTemplates.TEMPLATE_MIXED)
            val initial = installer.installFromDirectory(source, grantNewPermissions = true)
            awaitVersion(initial.version) { it.toolConfigs["my_tool"]?.enable == true }
            // Each change below affects only one table, including the simulated rollback.
            repo.setToolEnable(app, "my_tool", false, initial.updatedAt + 1)
            val disabled = awaitVersion(initial.version) { it.toolConfigs["my_tool"]?.enable == false }
            val operation = ExtensionInstallOperationEntity(
                operationId = "pending", appId = app, operationType = "UPDATE",
                operationState = ExtensionInstallOperationState.PREPARING, createdAt = 1, updatedAt = 1,
            )
            repo.upsertInstallOperation(operation)
            withTimeout(5_000) { registry.installedExtensions.first { list -> list.none { it.appId == app } } }
            repo.deleteInstallOperation(operation.operationId)
            assertEquals(disabled, awaitVersion(initial.version))
            assertEquals(ToolCallCheck.TOOL_DISABLED, registry.checkToolCallable(app, "my_tool", setOf(app)))
        }
    }

    @Test fun schemaAndCallAgreeOnInstalledToolStateAndNeverExposeDeniedData() = runBlocking(Dispatchers.IO) {
        withExtensionFixture {
            val source = scaffold(ExtensionType.MINI_APP, ExtensionTemplates.TEMPLATE_MIXED)
            val file = File(source, "manifest.json")
            val raw = Json.parseToJsonElement(file.readText()).jsonObject
            val sample = raw.getValue("tools").jsonArray.single().jsonObject
            val ledger = JsonObject(sample + mapOf(
                "tool_id" to JsonPrimitive("ledger"),
                "entry" to JsonPrimitive("tools/ledger.js"),
                "permissions" to buildJsonArray { add(read) },
            ))
            File(source, "tools/ledger.js").writeText("42")
            file.writeText(JsonObject(raw + ("tools" to JsonArray(listOf(sample, ledger)))).toString())
            installer.installFromDirectory(source, grantNewPermissions = false)
            val initial = awaitVersion("1.0.0")
            val owner = Assistant(isMain = true, enabledMiniAppIds = setOf(app))
            val runtime = ExtensionToolRuntime(context, MiniAppStorageService(repo, registry), ExtensionNetworkService())
            val gateways = ExtensionAgentTools.buildExtensionAgentTools(registry, runtime, owner)
            assertEquals(2, gateways.size)
            suspend fun rejected(code: String, id: String = app, toolId: String = "ledger") {
                for (gateway in gateways) {
                    val result = gateway.execute(buildJsonObject { put("app_id", id); put("tool_id", toolId) }).jsonObject
                    assertFalse("input_schema" in result || "data" in result)
                    val error = result.getValue("error").jsonObject
                    assertEquals(gateway.name, JsonPrimitive(code), error["code"])
                    assertNotEquals(code, error.getValue("message").jsonPrimitive.content)
                }
            }
            rejected(ExtensionToolError.EXTENSION_NOT_FOUND, id = "sample.missing")
            rejected(ExtensionToolError.TOOL_NOT_FOUND, toolId = "missing")
            rejected(ExtensionToolError.PERMISSION_DENIED)
            assertTrue(registry.grantPermission(initial, PermissionUse(read, "ledger"), true))
            val granted = awaitVersion("1.0.0") { read in it.grantsFor("ledger") }
            val args = buildJsonObject { put("app_id", app); put("tool_id", "ledger") }
            assertTrue("input_schema" in gateways.first().execute(args).jsonObject)
            val number = gateways.last().execute(args).jsonObject.getValue("data").jsonPrimitive
            assertFalse(number.isString)
            assertEquals(42.0, number.double, 0.0)
            checkNotNull(ExtensionUse.write(app)).use { rejected(ExtensionToolError.EXTENSION_CHANGED) }
            assertTrue(registry.grantPermission(granted, PermissionUse(read, "ledger"), false))
            checkNotNull(ExtensionUse.read(app)).use {
                assertEquals(ToolCallCheck.PERMISSION_DENIED, registry.currentCheck(granted, granted.tools.single { it.toolId == "ledger" }))
            }
            awaitVersion("1.0.0") { read !in it.grantsFor("ledger") }
            rejected(ExtensionToolError.PERMISSION_DENIED)
            registry.setToolEnable(app, "ledger", false)
            awaitVersion("1.0.0") { it.toolConfigs["ledger"]?.enable == false }
            rejected(ExtensionToolError.TOOL_DISABLED)
            registry.setExtensionEnabled(app, false)
            awaitVersion("1.0.0") { !it.isEnabled }
            rejected(ExtensionToolError.EXTENSION_DISABLED)
        }
    }

    @Test fun mixedAppRejectsUndeclaredPageAndScopesEditorAndZipConsent() = runBlocking(Dispatchers.IO) {
        withExtensionFixture {
            val source = scaffold(ExtensionType.MINI_APP, ExtensionTemplates.TEMPLATE_MIXED)
            val file = File(source, "manifest.json")
            val raw = Json.parseToJsonElement(file.readText()).jsonObject
            val tool = raw.getValue("tools").jsonArray.single().jsonObject
            val original = JsonObject(tool + ("permissions" to buildJsonArray { add(net); add(read) }))
            val first = JsonObject(raw + mapOf(
                "permissions" to buildJsonArray {},
                "storage" to Json.parseToJsonElement("""{"schema_version":1,"collections":[{"name":"costs"}]}"""),
                "tools" to JsonArray(listOf(original)),
            ))
            file.writeText(first.toString())
            installer.installFromDirectory(source, grantNewPermissions = true)
            val old = awaitVersion("1.0.0") { it.grantedPermissions.containsAll(listOf(net, read)) }
            val policy = RegistryMiniAppRuntimePolicy(registry)
            val draft = DraftCapabilities(app, old.manifest.permissions.toSet(), InMemoryMiniAppStorage(old.collections), {})
            assertEquals(JsonPrimitive(false), draft.invoke("__evoliaStorageList",
                buildJsonObject { put("collection", "costs") })["ok"])
            assertFalse(policy.isPermissionAllowed(app, read))
            assertFalse(policy.canRequest(app, read))
            assertFalse(registry.grantPermission(old, PermissionUse(read), true))
            assertFalse(policy.isPermissionAllowed(app, net))

            val extra = JsonObject(tool + mapOf("tool_id" to JsonPrimitive("extra"),
                "permissions" to buildJsonArray { add(net) }))
            val second = JsonObject(first + mapOf("version" to JsonPrimitive("1.0.1"),
                "permissions" to buildJsonArray { add(net) }, "tools" to JsonArray(listOf(original, extra))))
            file.writeText(second.toString())
            val next = ZipPackageReader().parseManifestFromDirectory(source)
            val editor = ExtensionInstallReview(next, old)
            assertEquals(setOf(PermissionUse(net), PermissionUse(net, "extra")), editor.addedUses)
            assertEquals(listOf(net), ExtensionImportExport.permissionsNeedingGrant(next, listOf(old)))
            installer.installFromDirectory(source, review = editor, grantNewPermissions = false)
            val installed = awaitVersion("1.0.1") { it.toolConfigs.size == 2 }
            assertFalse(policy.isPermissionAllowed(app, net))
            assertTrue(policy.canRequest(app, net))
            assertTrue(installed.grantsFor("my_tool").containsAll(listOf(net, read)))
            assertFalse(net in installed.grantsFor("extra"))
            assertEquals(ToolCallCheck.OK, registry.checkToolCallable(app, "my_tool", setOf(app)))
            assertEquals(ToolCallCheck.PERMISSION_DENIED, registry.checkToolCallable(app, "extra", setOf(app)))
            assertEquals(listOf("my_tool"), registry.getAvailableCatalog(setOf(app)).map { it.toolId })
            assertFalse(registry.grantPermission(old, PermissionUse(net, "my_tool"), false))
            assertTrue(registry.grantPermission(installed, PermissionUse(net), true))
            awaitVersion("1.0.1") { net in it.grantsFor() }
            assertTrue(policy.isPermissionAllowed(app, net))
            assertFalse(net in registry.getInstalled(app)!!.grantsFor("extra"))
            assertTrue(registry.grantPermission(installed, PermissionUse(net), false))
            val current = awaitVersion("1.0.1") { net !in it.grantsFor() }
            assertTrue(net in current.grantsFor("my_tool"))

            file.writeText(JsonObject(second + mapOf("version" to JsonPrimitive("1.0.2"),
                "permissions" to buildJsonArray { add(net); add(read) })).toString())
            val archive = File(root, "upgrade.zip")
            ZipOutputStream(archive.outputStream()).use { zip ->
                source.walkTopDown().filter { it.isFile }.forEach { entry ->
                    zip.putNextEntry(ZipEntry(entry.relativeTo(source).invariantSeparatorsPath))
                    zip.write(entry.readBytes())
                    zip.closeEntry()
                }
            }
            val zip = installer.reviewZip(archive, current, listOf(current))
            assertEquals(setOf(PermissionUse(read), PermissionUse(read, "extra")), zip.review.addedUses)
            installer.installFromZip(archive, ExtensionSourceType.LOCAL_IMPORT, grantNewPermissions = true, review = zip)
            val upgraded = awaitVersion("1.0.2")
            assertTrue(policy.isPermissionAllowed(app, read))
            assertFalse(policy.isPermissionAllowed(app, net))
            assertTrue(read in upgraded.grantsFor("extra"))
            assertFalse(net in upgraded.grantsFor("extra"))
        }
    }

    @Test fun firstManualChangeSplitsAnOldSharedGrantWithoutChangingSiblingTools() = runBlocking(Dispatchers.IO) {
        withExtensionFixture {
            val source = scaffold(ExtensionType.MINI_APP, ExtensionTemplates.TEMPLATE_MIXED)
            val file = File(source, "manifest.json")
            val raw = Json.parseToJsonElement(file.readText()).jsonObject
            file.writeText(JsonObject(raw + ("permissions" to buildJsonArray { add(read) })).toString())
            installer.installFromDirectory(source)
            repo.deletePermissionsByAppId(app)
            repo.upsertPermission(ExtensionPermissionEntity(appId = app, permission = read, granted = true,
                createdAt = 1, updatedAt = 1))
            val old = awaitVersion("1.0.0")
            assertTrue(read in old.grantsFor() && read in old.grantsFor("my_tool"))
            assertTrue(registry.grantPermission(old, PermissionUse(read, "my_tool"), false))
            val changed = awaitVersion("1.0.0") { read !in it.grantsFor("my_tool") }
            assertTrue(read in changed.grantsFor())
            assertTrue(registry.grantPermission(changed, PermissionUse(read, "my_tool"), true))
            assertTrue(registry.grantPermission(changed, PermissionUse(read), false))
            val latest = awaitVersion("1.0.0") { read !in it.grantsFor() }
            assertTrue(read in latest.grantsFor("my_tool"))
        }
    }

    @Test fun installedToolWithHistoricalExternalSchemaRemainsCallableButNewImportsAreStrict() = runBlocking(Dispatchers.IO) {
        withExtensionFixture {
            val source = scaffold(ExtensionType.TOOL, ExtensionTemplates.TEMPLATE_EMPTY_TOOL)
            val file = File(source, "manifest.json")
            val raw = Json.parseToJsonElement(file.readText()).jsonObject
            val tool = raw.getValue("tools").jsonArray.single().jsonObject
            val changed = JsonObject(tool + ("schema" to JsonPrimitive("input.json")))
            file.writeText(JsonObject(raw + ("tools" to JsonArray(listOf(changed)))).toString())
            val legacy = """{"type":"object","required":["city","city"],"properties":{"city":{"type":"string"}}}"""
            File(source, "input.json").writeText(legacy)
            assertTrue(runCatching { installer.installFromDirectory(source) }.exceptionOrNull() is ExtensionInstaller.InstallException)
            assertNull(repo.getExtension(app))
            File(source, "input.json").writeText(legacy.replace("\"city\",\"city\"", "\"city\""))
            val row = installer.installFromDirectory(source)
            // Emulate an installation written by the old validator before the registry starts.
            val path = File(File(context.filesDir, row.installPath), "input.json")
            path.writeText(legacy)
            awaitVersion("1.0.0")
            val assistant = Assistant(isMain = true, enabledToolExtensionIds = setOf(app))
            val runtime = ExtensionToolRuntime(context, MiniAppStorageService(repo, registry), ExtensionNetworkService())
            val call = ExtensionAgentTools.buildExtensionAgentTools(registry, runtime, assistant)
                .single { it.name == ExtensionAgentTools.TOOL_CALL_EXTENSION_TOOL }
            suspend fun run(input: JsonObject) = call.execute(buildJsonObject {
                put("app_id", app)
                put("tool_id", "my_tool")
                put("arguments", input)
            }).jsonObject["success"]
            assertEquals(JsonPrimitive(true), run(buildJsonObject { put("city", "Tokyo") }))
            assertEquals(JsonPrimitive(false), run(buildJsonObject {}))
            assertEquals(legacy, path.readText())
        }
    }
}
