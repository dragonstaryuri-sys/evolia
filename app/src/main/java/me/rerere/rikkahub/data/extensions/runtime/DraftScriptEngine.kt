package me.rerere.rikkahub.data.extensions.runtime

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

internal data class ScriptResult(
    val error: String? = null, val output: JsonElement? = null, val uid: Int = -1, val pid: Int = -1,
)

internal typealias ScriptSdk = suspend (method: String, args: JsonObject) -> JsonObject

internal fun interface DraftScriptEngine {
    /** Null arguments select compile-only. A test with zero parameters passes an empty object. */
    suspend fun run(source: String, arguments: JsonObject?, authorize: () -> Unit, sdk: ScriptSdk?): ScriptResult

    /** Not selectable through draft arguments. Host-only conversion and target reader. */
    suspend fun runMigration(source: String, arguments: JsonObject, authorize: () -> Unit, sdk: ScriptSdk?): ScriptResult =
        run(source, arguments, authorize, sdk)
}
