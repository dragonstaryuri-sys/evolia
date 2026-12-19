package me.rerere.rikkahub.data.extensions.development

/** Model-facing protocol reference. Only expose capabilities implemented by the respective SDK. */
internal object DevSdkHelp {
    data class Topic(val usage: String, val example: String)
    val topics = mapOf(
        "manifest" to Topic(
            "manifest_version=1. Host owns app_id, extension_type and version. mini_app needs frontend.entry. " +
                "Add tools[] to either type. Every new tool needs an object schema (inline or local JSON).",
            """{"tool_id":"total","name":"Total","entry":"tools/total.js","schema":{"type":"object","properties":{}}}"""),
        "mini_app.sdk" to Topic(
            "window.Evolia is asynchronous. storage.*, ui.toast(message), ui.dialog(options), navigation.close(), " +
                "lifecycle.onReady/onPause/onResume/onDestroy(fn), network.request(options) for public HTTPS GET/HEAD. " +
                "Use paths relative to the page. Script dialog choices in steps and expect close as the last step.",
            "Evolia.lifecycle.onReady(function(){ Evolia.storage.list('records',1,20).then(render); });"),
        "tool.sdk" to Topic(
            "QuickJS script, synchronous lowercase evolia. Read global arguments. Last expression returns JSON. " +
                "storage.*, network.request/get/postJson, ui.toast. No DOM, dialog or Promise return.",
            "({total: Number(arguments.amount || 0)})"),
        "storage" to Topic(
            "Declare storage.collections[].name. storage.read for get(collection,id), list(collection,page,pageSize); " +
                "storage.write for insert(collection,data), update(collection,id,data), delete(collection,id).",
            "evolia.storage.list('records',1,20)"),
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
        "status" to "Use status(request_id) for takeover only. After review read review.state. Never retry outcome_unknown. Page tests with the returned cursor for the same draft. history maps suite IDs to report run IDs, preserving the first failure.",
        "request_export" to "Use discover(scope=export) and the installed version only. End turn on pending. User chooses modification policy and destination. Later check status(app_id,version). Never retry outcome_unknown.",
        "preview" to "Request offline user preview of checked page. No test credit. On pending end the turn and await feedback.",
        "discover" to "Find installed apps and drafts before creating. Use name to filter. Confirm ambiguous targets with the user. For exports set scope=export to see installations only, including those that disallow edits.",
        "check" to "Static check. PASS/WARN freezes a candidate. NOT_RUN is incomplete. Page issues with cursor, same draft and rev.",
        "request_install" to "After check and complete tests. Inspect status.tests. Only if inapplicable propose exemptions from exemptible or retire_suites from obsolete failures; each requires separate user approval. For lists over 64 items page through status first and use its review_ref instead of both lists only if every item is inapplicable. On pending end the turn. Read status.review next turn. Only installed confirms delivery. Never supply approval or permissions.",
        "test" to "After PASS/WARN check. 1-8 cases {input,expect}. Use {path?,equals} or {code}. " +
            "Synthetic storage per case. Cover success, invalid input and execution error. Page: perform a core action and assert its effect. " +
            "For a corrected failure reuse suite_id from status.tests. With synthetic={url,method?,status,body:{}} run offline using only a matched fixture (no steps/access). After a passing tool test, one case without steps may request " +
            "access={purpose,collection?,fields?,url?,response_fields?}. Use collection+fields for a local copy of up to 10 rows, " +
            "url+response_fields for one user-selected bearer GET under a matching provider base path. No query, headers, nested fields or tokens. " +
            "Only scalar fields. End turn on pending. Read status.review later. Never retry uncertain outcomes. " +
            "Mini App steps: 1-24 {action,selector} using CSS. wait/click/read, input/select add value, " +
            "assert adds equals (string, required at least once). Check saved rows with {action:'count',collection,equals:number}. " +
            "Follow the trigger with {action:'dialog',title,message,confirm:boolean} or a final {action:'close',equals:true}. " +
            "Add tool_id and one case to run a tool on the same storage after the page.",
        "report" to "Read redacted evidence by run_id. Repeat with cursor to page. Only the current candidate counts for release.",
        "open" to "Choose mini_app or tool. Use mixed_miniapp for a page with tools. Open a current draft by draft ID. For a stale draft confirm the installed target, then use app_id and its installed version to keep the old copy and continue on that base.",
        "list" to "16 entries per page. Optional path is a file or folder.",
        "read" to "range={start:1,end:20} inclusive. Reuse filters with cursor. Binary returns metadata only.",
        "search" to "Literal, case-sensitive query up to 160 characters. Reuse query and path with cursor.",
        "write" to "UTF-8 text only. For large files use patch. Never change app_id or type.",
        "patch" to "old must match exactly once, including overlapping matches. Empty new removes the match.",
        "asset" to "Use status.assets. Replacing nonempty files requires a user decision.",
        "copy" to "Single file only. Destination must not exist.",
        "move" to "Single file only. Destination must not exist.",
        "delete" to "No manifest or directory. Nonempty files need confirmation. Retry only after user approval.",
    )
}
