package me.rerere.rikkahub.data.extensions.development

import me.rerere.rikkahub.data.extensions.ExtensionPermissions

/** Model-facing protocol reference. Only expose capabilities implemented by the respective SDK. */
internal object DevSdkHelp {
    const val invalidInput = "invalid: violate the declared schema (wrong type or missing required input), expect {code:INVALID_ARGUMENTS}. " +
        "The script does not run. Returning {ok:false} is normal execution. "
    const val sharedRead = "shared: write a page row and assert a DOM change, then ONE normal tool case reads the nonempty collection before writing it (shared_read). "
    const val caseIsolation = "Each offline tool case without steps starts with empty storage, even for the same tool in one suite. " +
        "An add case cannot seed a summary case. Assert each call independently. "
    const val exemptions = "Only for inapplicable scenarios, copy progress.proposal_if_inapplicable.args.exemptions from test/status " +
        "as an array of exact IDs, e.g. [\"tool:ledger:exception\"]. Each requires user approval. "
    const val notSelected = "Installed but not selected for this assistant at install time. If still off, ask the user to enable it in Assistant details > Tools & Search."

    private const val pageBridge = "A page cannot call tools directly by tool_id. Use shared storage as the bridge. "
    private const val storageMethods = "storage.read: get(collection,id) returns data or null. list(collection,page,pageSize) returns {items:[data],total,page,pageSize}, NO host IDs. " +
        "listEntries(collection,page,pageSize) returns {items:[{id,data}],total,page,pageSize}. Use entry.id, not data.id. " +
        "storage.write: insert(collection,data) returns a UUID string. update(collection,id,data) replaces the full row. " +
        "update and delete(collection,id) return boolean, false for missing rows. "

    data class Topic(val usage: String, val example: String)
    val topics = mapOf(
        "manifest" to Topic(
            "manifest_version=1. Host owns app_id, extension_type and version. mini_app needs frontend.entry. " +
                "Add tools[] to either type. Every new tool needs an object schema (inline or local JSON). " +
                "For storage.collections[] use name and optional schema (inline object or local JSON path). fields is ignored. " +
                "permissions and tools[].permissions are arrays of strings. Only these permissions are supported: " +
                ExtensionPermissions.KNOWN_PERMISSIONS.joinToString(", ") + ". Declaring a permission does not grant it.",
            """{"storage":{"schema_version":1,"collections":[{"name":"records","schema":{"type":"object","properties":{"amount":{"type":"number"}},"required":["amount"]}}]},"tools":[{"tool_id":"total","name":"Total","entry":"tools/total.js","schema":{"type":"object","properties":{}}}]}"""),
        "mini_app.sdk" to Topic(
            "window.Evolia is asynchronous. ${pageBridge}All Evolia.storage methods return Promises. Await the results below. " +
                "Declare page permissions at manifest root and storage.collections[].name. ${storageMethods}" +
                "ui.toast(message) requires ui.toast permission, ui.dialog(options), navigation.close(), " +
                "lifecycle.onReady/onPause/onResume/onDestroy(fn), network.request(options) for public HTTPS GET/HEAD. " +
                "Use paths relative to the page. Script ui.dialog decisions. Add a final close step only when the app calls navigation.close(). " +
                "For a DOM modal click its button, then assert the page change.",
            "Evolia.lifecycle.onReady(async function(){ const {items} = await Evolia.storage.listEntries('records',1,20); render(items); });"),
        "tool.sdk" to Topic(
            "QuickJS script, synchronous lowercase evolia. Pass globalThis.arguments to run(input); a normal function shadows arguments. Last expression returns JSON. " +
                "storage.*, network.request/get/postJson, ui.toast. No DOM, dialog or Promise return.",
            "function run(input){return {total:Number(input.amount || 0)}} run(globalThis.arguments)"),
        "storage" to Topic(
            "Page: await Evolia.storage methods. Tool: synchronous evolia.storage, same signatures and result shapes. " +
                "Declare storage.collections[].name. ${storageMethods}Page starts at 1, max 100 rows per page. " +
                "For complete totals fetch successive pages until total or an empty page. Never double-write to store host ID.",
            "evolia.storage.listEntries('records',1,20).items.map(function(row){return row.id})"),
        "mixed" to Topic(
            "Page + tool in one mini_app. ${pageBridge}Declare collection records, storage.write and storage.read. " +
                "Page: <button id=save>Save</button><output id=state></output><script>" +
                "document.querySelector('#save').onclick=async()=>{await window.Evolia.storage.insert('records',{n:7});" +
                "document.querySelector('#state').textContent='saved'}</script>. " +
                "Tool read_first (synchronous final expression): evolia.storage.listEntries('records',1,1).items[0].data. " +
                "${sharedRead}Replace draft and rev.",
            """{"op":"test","args":{"draft":"DRAFT","rev":1,"steps":[{"action":"click","selector":"#save"},{"action":"assert","selector":"#state","equals":"saved"}],"tool_id":"read_first","cases":[{"input":{},"expect":{"path":"n","equals":7}}]}}"""),
        "network" to Topic(
            "Declare network.request. Do not put credentials in code or tool arguments. " +
                "Draft tests allow public HTTPS GET/HEAD only.",
            "evolia.network.request({url:'https://example.invalid',method:'GET'})"),
        "migration" to Topic(
            "If storage changes, increase storage.schema_version and write migrations/1_to_2.js (replace the numbers). " +
                "Define deterministic migrate({id,collection,data}) returning {collection,data}. Preserve field values. " +
                "No SDK, network, deletion or combining rows. Target must declare storage.read. Page: import <script src=\"readback.js\"></script> next to the HTML. " +
                "tool-only: define verifyMigrated(collection,id,data) in exactly one tool entry. Guard normal code with if (!Array.isArray(globalThis.arguments.readback)). " +
                "This pure JS reader must return true per converted row. User authorizes offline preview separately.",
            "function migrate(r){return {collection:'costs',data:r.data};}"),
        "assets" to Topic(
            "Use a user-authorized source_ref from status.assets. Match the alias shown to the user. " +
                "If unclear ask which alias to use. Bound to this task for up to 10 min. " +
                "No paths outside the draft, URLs or Base64. Max 10 MiB each, 50 MiB and 2000 files per draft.",
            "asset(draft,rev,path,source_ref)"),
    )
    val limits = mapOf(
        "status" to "Use status(draft) for preview, install and tests. Only takeover uses status(request_id). status(app_id,version) only checks export. Read review.state. " +
            "review.availability_at_install=NOT_SELECTED: $notSelected Never retry outcome_unknown. Page tests with the returned cursor for the same draft. history maps suite IDs to report run IDs, preserving the first failure.",
        "request_export" to "Use discover(scope=export) and the installed version only. End turn on pending. User chooses modification policy and destination. Later check status(app_id,version). Never retry outcome_unknown.",
        "preview" to "Request offline user preview of checked page. No test credit. On pending end the turn and await feedback.",
        "discover" to "Find installed apps and drafts before creating. Use name to filter. Confirm ambiguous targets with the user. For exports set scope=export to see installations only, including those that disallow edits.",
        "check" to "Static check. PASS/WARN freezes a candidate. NOT_RUN is incomplete. Page issues with cursor, same draft and rev.",
        "request_install" to "After check inspect status.tests. ${exemptions}If no proposal, use only exemptible IDs. Check suspected_obsolete reasons before using proposal_if_obsolete. Only propose retire_suites for obsolete failures, never replacements. Both need individual user review. For lists over 64 items page through status first and use its review_ref instead of both lists only if every item is inapplicable. End the turn on pending. Do not poll. The user can send a host receipt or you can check status.review next turn. Only installed confirms delivery. Never supply approval or permissions.",
        "test" to "After PASS/WARN check. ${caseIsolation}For mini_app chains use page steps to save + assert, then ONE summary case in that suite. " +
            "Offline: test(draft,rev,suites) groups 1-6 independent {tool_id,cases,steps?,suite_id?}, {steps,suite_id?} or {rerun_id}. " +
            "Max 48 steps and 24 cases total. No network permissions, synthetic fixture or access in a batch or rerun. " +
            "After edits check status.tests.reused_suites for unchanged independent offline tools. Set rerun_id to the original rerunnable run_id to execute its plan from this chat on current code. If absent, supply fresh tests. 1-8 cases {input,expect}. Use {path?,equals} or {code}. " +
            "${sharedRead}${invalidInput}exception: expect {code:EXECUTION_FAILED} on real script failure. Do not add throws for coverage. Matched negative-only cases count toward coverage even if NOT_RUN; also prove normal success. Page: perform a core action and assert its effect. " +
            "Omit suite_id for new tests. To retry a failure use its exact missing suite_id from status(draft). With synthetic={url,method?,status,body:{}} run offline using only a matched fixture (no steps/access). After a passing tool test, one case without steps may request " +
            "access={purpose,collection?,fields?,url?,response_fields?}. Use collection+fields for a local copy of up to 10 rows, " +
            "url+response_fields for one user-selected bearer GET under a matching provider base path. No query, headers, nested fields or tokens. " +
            "Only scalar fields. End turn on pending. Read status.review later. Never retry uncertain outcomes. " +
            "Mini App steps: 1-24 {action,selector} using CSS. wait/click/read, input/select add value, " +
            "assert adds equals (string, required at least once). Check saved rows with {action:'count',collection,equals:number}. " +
            "Follow the trigger with {action:'dialog',title,message,confirm:boolean} or a final {action:'close',equals:true} only for host navigation.close, never a DOM modal. " +
            "Add tool_id and one case to run a tool on the same storage after the page.",
        "report" to "Read evidence by run_id. Redacted failed assertions retain expected_type and expected_length (Unicode code points or item count). Repeat with cursor to page.",
        "open" to "For a page with custom tools use type=mini_app without template. Add tools[] and write your own entries. " +
            "mixed_miniapp includes a sample tools/my_tool.js. Reuse it with any tool_id or move it before writing. " +
            "Use type=tool for standalone tools. Open a current draft by draft ID. For a stale draft confirm the installed target, then use app_id and its installed version to keep the old copy and continue on that base.",
        "list" to "16 entries per page. Optional path is a file or folder.",
        "read" to "Omit rev. range={start:1,end:20} is a 1-based INCLUSIVE LINE range. Reuse filters with cursor. Binary returns metadata only.",
        "search" to "Literal, case-sensitive query up to 160 characters. Reuse query and path with cursor.",
        "write" to "Max 8192 UTF-8 bytes per write. Escape newlines inside content as \\n in JSON. A literal newline inside the string is rejected. " +
            "For long files write the first part, then use append:true with only the next fragment (no implicit newline, no manifest append). Split HTML, CSS and JS. Serialize edits using the returned rev, then check again. Never change app_id or extension_type.",
        "patch" to "old must match exactly once, including overlapping matches. Empty new removes the match.",
        "asset" to "Use status.assets. Replacing an existing file applies directly at the current revision.",
        "copy" to "Single file only. Destination must not exist.",
        "move" to "Single file only. Destination must not exist.",
        "delete" to "No manifest or directory. Delete applies directly on a draft owned by this assistant; keep rev current.",
    )
}
