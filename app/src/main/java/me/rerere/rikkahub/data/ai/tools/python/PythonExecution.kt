package me.rerere.rikkahub.data.ai.tools.python

import android.content.Context
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import me.rerere.rikkahub.data.ai.tools.PythonSandbox
import me.rerere.rikkahub.data.extensions.development.LocalAssistantAccess

/** Common routing for every assistant. Never retry code in another interpreter. */
internal class PythonExecution(
    context: Context, private val sandbox: PythonSandbox,
    private val networkAccess: LocalAssistantAccess? = null,
) {
    private val app = context.applicationContext
    private val client = PythonWorkerClient(app)

    internal data class Result(val response: JsonObject, val changed: Set<String>)

    private companion object {
        val execution = Mutex()
    }

    suspend fun run(assistant: Uuid, code: String): Result = withContext(Dispatchers.IO) {
        val grant = networkAccess?.grant?.value
        val network = PythonNetwork(permitted = {
            grant != null && grant.enabled && grant.mainId == assistant && grant == networkAccess?.grant?.value
        })
        execution.withLock {
            val dir = sandbox.getWorkDir(assistant)
            client.execute(code, dir, network) { output ->
                val json = Json.parseToJsonElement(output.text).jsonObject
                if ("error" in json) return@execute Result(json, emptySet())
                check(json.isNotEmpty()) { "PYTHON_INVALID_RESPONSE" }
                val changed = output.after.filter { (name, hash) ->
                    hash.isNotEmpty() && hash != output.before[name]
                }.keys
                if (output.before != output.after) sandbox.worktree(dir).publish(output)
                Result(json, changed)
            }
        }
    }
}
