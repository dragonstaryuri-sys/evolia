package me.rerere.rikkahub.ui.pages.extension

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.rikkahub.R
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.extensions.runtime.PrivateTestSession
import me.rerere.rikkahub.data.extensions.runtime.TestConsent
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.extensions.*
import me.rerere.rikkahub.ui.components.extension.permissionDisplayName
import me.rerere.rikkahub.ui.components.extension.permissionUsesText
import me.rerere.rikkahub.ui.context.LocalToaster
import org.koin.compose.koinInject
import kotlin.uuid.Uuid

@Composable
internal fun DevelopmentReviewDialog(
    conversation: Uuid,
    onFeedback: ((String) -> Boolean)? = null,
    userAnchor: Uuid? = null,
    canContinue: Boolean = true,
    onContinue: (suspend (DevelopmentNotice, String, () -> Boolean) -> Boolean)? = null,
    permitted: (WorkspaceOwner, Long) -> Boolean,
) {
    val store = koinInject<SettingsStore>()
    val grant by store.extensionDevAccess.grant.collectAsStateWithLifecycle()
    if (!grant.enabled) return
    val workspace = koinInject<ExtensionCreator>().workspace
    val exports by workspace.exports.collectAsStateWithLifecycle()
    val recipient = WorkspaceOwner(grant.mainId.toString(), conversation.toString())
    val pending = exports[recipient]
    val scope = rememberCoroutineScope()
    // Never carry the opt-in across a new user message, chat, grant or process restart.
    var autoRequest by remember(conversation, grant.epoch, userAnchor) { mutableStateOf<String?>(null) }
    val notices by workspace.notices.collectAsStateWithLifecycle()
    var viewed by remember(conversation, grant.epoch) { mutableStateOf<WorkspaceReview?>(null) }
    val feedback by rememberUpdatedState(onFeedback)
    val currentConversation by rememberUpdatedState(conversation)
    val currentEpoch by rememberUpdatedState(grant.epoch)
    val context = LocalContext.current
    val toaster = LocalToaster.current
    if (pending != null && grant.epoch == pending.epoch && permitted(pending.owner, pending.epoch)) {
        val registry = koinInject<ExtensionRegistry>()
        val targets by registry.installedExtensions.collectAsStateWithLifecycle()
        val target = targets.singleOrNull { pending.matches(it) }
        LaunchedEffect(pending.id, target == null) {
            delay(if (target == null) 4_000L else (pending.expires - System.currentTimeMillis()).coerceAtLeast(0L))
            workspace.finishExport(pending, if (target == null) "failed" else "expired")
        }
        if (target != null) key(pending.id) {
            ExtensionExportDialog(target, pending, permitted = {
                permitted(pending.owner, pending.epoch) && workspace.exports.value[pending.owner] == pending &&
                    pending.expires > System.currentTimeMillis()
            }) { state -> scope.launch { workspace.finishExport(pending, state) } }
        }
        return
    }
    val requests by workspace.reviews.collectAsStateWithLifecycle()
    // 归属已提升到主助手级（2026-12-26 仓库决定）：审阅弹窗跟随发起请求的授权代次，
    // 在同一主助手的任何会话中可见，跨会话继续开发不再受最初绑定会话限制。
    val review = requests.values.firstOrNull {
        it.task.owner.assistant == grant.mainId?.toString() && it.epoch == grant.epoch &&
            permitted(it.task.owner, it.epoch)
    }
    if (review == null) {
        val notice = notices.lastOrNull {
            it.owner == recipient && it.epoch == grant.epoch && permitted(it.owner, it.epoch)
        }
        if (notice != null && onContinue != null) key(notice.request) {
            DecisionBar(notice, canContinue, autoRequest == notice.request && notice.canAutoSend,
                dismiss = { workspace.takeNotice(notice, recipient, grant.epoch) },
                send = { text ->
                    autoRequest = null
                    scope.launch {
                        onContinue(notice, text) { permitted(notice.owner, notice.epoch) && workspace.takeNotice(notice, recipient, grant.epoch) }
                    }
                })
        }
        val previous = viewed ?: return
        if (onFeedback == null || !permitted(previous.task.owner, previous.epoch)) return
        var checking by remember(previous.id) { mutableStateOf(false) }
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.extension_feedback_revision, previous.index.rev),
                    modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton(enabled = !checking, onClick = {
                    checking = true
                    scope.launch {
                        fun allowed() = permitted(previous.task.owner, previous.epoch)
                        val current = try {
                            workspace.canGiveFeedback(previous, ::allowed)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) { false }
                        if (currentConversation != conversation || currentEpoch != previous.epoch ||
                            viewed !== previous) return@launch
                        checking = false
                        if (!current || !allowed()) {
                            viewed = null
                            toaster.show(context.getString(R.string.extension_dev_review_expired))
                        } else if (feedback?.invoke(context.getString(R.string.extension_feedback_prefix,
                                previous.index.rev, previous.index.id.take(12))) == true) {
                            viewed = null
                        }
                    }
                }) { Text(stringResource(R.string.extension_feedback_action)) }
                TextButton(onClick = { viewed = null }) { Text(stringResource(R.string.cancel)) }
            }
        }
        return
    }
    LaunchedEffect(review.id) { viewed = null }
    val owner = store.settingsFlow.value.assistants.singleOrNull { it.id == grant.mainId } ?: return
    key(review.id) {
        ReviewContent(review, workspace, store, owner, scope,
            autoSend = autoRequest == review.id,
            setAutoSend = if (onContinue == null || review.requester != recipient) null else { enabled ->
                autoRequest = if (enabled) review.id else null
            }, onViewed = {
            if (permitted(it.task.owner, it.epoch)) viewed = it
        }) { permitted(it.task.owner, it.epoch) }
    }
}

@Composable
private fun DecisionBar(
    notice: DevelopmentNotice, canContinue: Boolean, auto: Boolean, dismiss: () -> Unit, send: (String) -> Unit,
) {
    val summary = stringResource(when (notice.state) {
        "installed" -> R.string.extension_decision_installed
        "exported" -> R.string.extension_toast_export_success
        "viewed" -> R.string.extension_decision_viewed
        "approved" -> R.string.extension_decision_approved
        "declined", "cancelled" -> R.string.extension_decision_declined
        "verified" -> R.string.extension_trial_done
        "expired", "revoked" -> R.string.extension_trial_expired
        "outcome_unknown" -> R.string.extension_decision_unknown
        else -> R.string.extension_decision_incomplete
    })
    val time = android.text.format.DateFormat.getTimeFormat(LocalContext.current).format(java.util.Date(notice.atMs))
    val message = stringResource(R.string.extension_decision_message, summary, notice.payload())
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateFlow.collectAsState()
    val ready = canContinue && state.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    LaunchedEffect(notice.request) {
        delay((notice.atMs + WorkspaceService.DECISION_TTL_MS - System.currentTimeMillis()).coerceAtLeast(0L))
        dismiss()
    }
    LaunchedEffect(auto, ready) { if (auto && ready) send(message) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.extension_decision_summary, summary, time), Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall)
        TextButton(enabled = ready, onClick = { send(message) }) {
            Text(stringResource(R.string.extension_decision_send))
        }
        TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) }
    }
}

@Composable
private fun ReviewContent(
    review: WorkspaceReview, workspace: WorkspaceService, store: SettingsStore,
    owner: me.rerere.rikkahub.core.data.model.Assistant, previewScope: kotlinx.coroutines.CoroutineScope,
    autoSend: Boolean, setAutoSend: ((Boolean) -> Unit)?,
    onViewed: (WorkspaceReview) -> Unit, permitted: (WorkspaceReview) -> Boolean,
) {
    val installer = koinInject<ExtensionInstaller>()
    val creator = koinInject<ExtensionCreator>()
    val trial = review.privateTest
    val access = trial?.access
    var copyRows by remember { mutableStateOf(false) }
    var provider by remember { mutableStateOf<Uuid?>(null) }
    val ready = (access?.collection == null || copyRows) && (access?.url == null || provider != null)
    val registry = koinInject<ExtensionRegistry>()
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val initial = remember { owner.selected(review.index) }
    var enable by remember { mutableStateOf(initial && review.previous != null) }
    var grantNew by remember { mutableStateOf(false) }
    var approved by remember { mutableStateOf(emptySet<String>()) }
    val confirmed = !review.install || approved == review.acknowledgements.toSet()
    var accepted by remember { mutableStateOf(false) }
    var upgrade by remember { mutableStateOf<PendingDataUpgrade?>(null) }
    var busy by remember { mutableStateOf(false) }
    var previewJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val warn = review.checked.level == CheckLevel.WARN
    fun dismiss() {
        if (!busy) scope.launch { workspace.decline(review) }
    }
    LaunchedEffect(review.id) {
        delay((review.expires - System.currentTimeMillis()).coerceAtLeast(0))
        dismiss()
    }
    fun submit(approval: DataUpgradeApproval? = null) {
        if (busy || !confirmed) return
        busy = true
        // A successful preview removes its own pending dialog before returning.
        val actionScope = if (trial == null && !review.install) previewScope else scope
        val job = actionScope.launch {
            try {
                if (trial != null) {
                    val consent = TestConsent(review.id, copyRows, provider)
                    val session = PrivateTestSession(trial, consent, creator::testRows, credential = {
                        store.settingsFlow.value.providers.filterIsInstance<ProviderSetting.OpenAI>()
                            .singleOrNull { it.id == consent.providerId }
                    })
                    val result = workspace.privateTrial(review, session) { permitted(review) }
                    toaster.show(context.getString(if (result == "verified") R.string.extension_trial_done
                        else R.string.extension_trial_incomplete))
                } else if (!review.install) {
                    workspace.preview(review) { permitted(review) }
                    onViewed(review)
                } else {
                    val state = workspace.deliver(review, installer, registry, store, accepted, grantNew,
                        initial, enable, approval, approved) { permitted(review) }
                    toaster.show(if (state == "READY") context.getString(R.string.extension_toast_install_success,
                        review.manifest.name, review.index.version) else context.getString(when (state) {
                            "NOT_SELECTED" -> R.string.extension_review_not_selected
                            "PERMISSION_REQUIRED" -> R.string.extension_review_need_grant
                            "EXTENSION_DISABLED", "TOOL_DISABLED" -> R.string.extension_review_need_enable
                            else -> R.string.extension_review_pending
                        }))
                }
            } catch (required: DataUpgradeRequired) {
                upgrade = PendingDataUpgrade(required.review, permitted = {
                    workspace.migrationPermitted(review) { permitted(review) }
                }) { submit(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                toaster.show(context.getString(if (trial == null) R.string.extension_dev_review_expired else R.string.extension_trial_incomplete))
            } finally { busy = false }
        }
        if (trial == null && !review.install) previewJob = job
    }
    if (busy && trial == null && !review.install) {
        // The actual WebView stays in its own task. Leave this chat usable while it is parked.
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.extension_preview_running, review.index.rev),
                modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = {
                if (!workspace.resumePreview(review) { permitted(review) }) {
                    toaster.show(context.getString(R.string.extension_dev_review_expired))
                }
            }) { Text(stringResource(R.string.extension_preview_resume)) }
            TextButton(onClick = { previewJob?.cancel() }) { Text(stringResource(R.string.cancel)) }
        }
        return
    }
    val migration = upgrade
    if (migration != null) {
        ExtensionDataUpgradeDialog(migration, installer, onCancel = {
            upgrade = null
            dismiss()
        }) { upgrade = null }
        return
    }
    val action = when {
        trial != null -> R.string.extension_trial_title
        review.install -> R.string.extension_action_install
        else -> R.string.extension_cd_preview
    }
    AlertDialog(
        onDismissRequest = ::dismiss,
        title = { Text(stringResource(action)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.extension_dev_review_target, review.manifest.name, review.index.appId,
                    review.previous?.version ?: "—", review.index.version, review.index.rev, review.index.id.take(12)))
                if (trial != null && access != null) {
                    val proposed = remember(review) { review.trialEvidence("pending") }
                    Text(stringResource(R.string.extension_trial_scope_id, proposed.scopeId))
                    if (proposed.changed) TrialDifference(proposed)
                    Text(stringResource(R.string.extension_trial_purpose, trial.tool, access.purpose))
                    if (access.collection != null) ReviewChoice(stringResource(R.string.extension_trial_rows,
                        access.collection, access.fields.joinToString()), copyRows, !busy) { copyRows = it }
                    if (access.url != null) {
                        Text(stringResource(R.string.extension_trial_target, access.url, access.responseFields.joinToString()))
                        val eligible = store.settingsFlow.value.providers.filterIsInstance<ProviderSetting.OpenAI>()
                            .filter(access::matches)
                        if (eligible.isEmpty()) Text(stringResource(R.string.extension_trial_no_key))
                        eligible.forEach { service ->
                            ReviewChoice(stringResource(R.string.extension_trial_key, service.name),
                                provider == service.id, !busy) { provider = if (it) service.id else null }
                        }
                    }
                } else if (!review.install) {
                    Text(stringResource(R.string.extension_dev_review_preview))
                } else {
                    Text(stringResource(R.string.extension_dev_review_data, review.checked.requiredTests.joinToString(),
                        review.previous?.let { (it.storage?.schemaVersion ?: 1).toString() } ?: "—",
                        review.manifest.storage?.schemaVersion ?: 1))
                    if (review.simulated.isNotEmpty()) {
                        Text(stringResource(R.string.extension_review_simulated, review.simulated.joinToString()))
                    }
                    if (review.trials.any { it.credential }) Text(stringResource(R.string.extension_trial_runtime))
                    for (entry in review.trials.filterNot { it.needsReview }) Text(trialLabel(entry))
                    for (change in review.acknowledgements) {
                        val id = change.substringAfter(':')
                        val label = when (change.substringBefore(':')) {
                            "retire" -> stringResource(R.string.extension_review_retired, id.take(12))
                            "replace" -> stringResource(R.string.extension_review_replaced, id.take(12))
                            "trial" -> {
                                val entry = review.trials.single { it.key == id }
                                if (entry.changed) TrialDifference(entry)
                                stringResource(if (entry.state == "verified") R.string.extension_trial_accept_change
                                    else R.string.extension_review_unverified, trialLabel(entry))
                            }
                            else -> when (id.substringAfterLast(':')) {
                                "interaction" -> stringResource(R.string.extension_review_static)
                                "invalid" -> stringResource(R.string.extension_review_invalid, id.split(':')[1])
                                "exception" -> stringResource(R.string.extension_review_exception, id.split(':')[1])
                                else -> stringResource(R.string.extension_review_shared, id.split(':')[1])
                            }
                        }
                        review.obsoleteHints[id]?.let { reason ->
                            Text(stringResource(when (reason) {
                                "TOOL_REMOVED" -> R.string.extension_obsolete_tool
                                "FRONTEND_REMOVED" -> R.string.extension_obsolete_frontend
                                "INPUT_SCHEMA_CHANGED" -> R.string.extension_obsolete_schema
                                else -> R.string.extension_obsolete_assertion
                            }), style = MaterialTheme.typography.bodySmall)
                        }
                        review.differences[id]?.forEach { kind ->
                            Text(stringResource(when (kind) {
                                CaseChange.INPUT -> R.string.extension_review_case_input
                                CaseChange.TARGET -> R.string.extension_review_case_target
                                CaseChange.EXPECTATION -> R.string.extension_review_case_expectation
                                CaseChange.ADDED -> R.string.extension_review_case_added
                                CaseChange.REMOVED -> R.string.extension_review_case_removed
                                CaseChange.ORDER -> R.string.extension_review_case_order
                                CaseChange.INCOMPARABLE -> R.string.extension_review_case_incomparable
                            }), style = MaterialTheme.typography.labelMedium)
                        }
                        review.evidence[id]?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        ReviewChoice(label, change in approved, !busy) {
                            approved = if (it) approved + change else approved - change
                        }
                    }
                    if (review.permissions.isNotEmpty()) {
                        Text(stringResource(R.string.extension_info_permissions), style = MaterialTheme.typography.titleSmall)
                        Text(permissionUsesText(context, ExtensionRules.uses(review.manifest)))
                    }
                    if (review.addedUses.isNotEmpty()) ReviewChoice(stringResource(R.string.extension_scope_grant,
                        permissionUsesText(context, review.addedUses)), grantNew, !busy) { grantNew = it }
                    ReviewChoice(stringResource(R.string.extension_dev_review_enable, owner.name.ifBlank { owner.id.toString() }),
                        enable, !busy) { enable = it }
                }
                if (warn) {
                    Text(stringResource(R.string.extension_review_warnings, review.warnings.size), color = MaterialTheme.colorScheme.error)
                    review.warnings.forEach { issue ->
                        if (issue.code == "IGNORED_COLLECTION_FIELDS") {
                            Text(stringResource(R.string.extension_ignored_collection_fields, issue.detail.orEmpty()))
                        } else {
                            Text(listOfNotNull(issue.path, issue.code, issue.detail).joinToString(" · "))
                        }
                    }
                    ReviewChoice(stringResource(R.string.extension_dev_review_warn), accepted, !busy) { accepted = it }
                }
                if (setAutoSend != null) ReviewChoice(stringResource(R.string.extension_decision_auto),
                    autoSend, !busy, setAutoSend)
                if (busy) LinearProgressIndicator()
            }
        },
        confirmButton = {
            TextButton(onClick = { submit() }, enabled = ready && confirmed && !busy && (!warn || accepted)) { Text(stringResource(action)) }
        },
        dismissButton = {
            TextButton(onClick = ::dismiss, enabled = !busy) { Text(stringResource(R.string.workspace_reject)) }
        },
    )
}

@Composable
private fun TrialDifference(trial: TrialEvidence) {
    fun label(value: TrialAssertion?): String {
        val ref = value?.fingerprint?.take(8).orEmpty()
        return listOfNotNull(value?.summary, ref.ifBlank { "—" }).joinToString(" · ")
    }
    Text(stringResource(R.string.extension_trial_difference, label(trial.failed), label(trial.expectation)))
}

@Composable
private fun trialLabel(entry: TrialEvidence): String {
    val context = LocalContext.current
    return listOfNotNull(
        entry.tool, stringResource(R.string.extension_trial_scope_id, entry.scopeId),
        if (entry.rows) permissionDisplayName(context, "storage.read") else null,
        if (entry.credential) permissionDisplayName(context, "network.request") else null,
        stringResource(when (entry.state) {
            "verified" -> R.string.extension_trial_done
            "declined" -> R.string.extension_trial_declined
            "expired" -> R.string.extension_trial_expired
            "interrupted" -> R.string.extension_trial_interrupted
            "outcome_unknown" -> R.string.extension_trial_unknown
            "stale" -> R.string.extension_trial_stale
            "previous_failure" -> R.string.extension_trial_previous_failure
            else -> R.string.extension_trial_not_read
        })
    ).joinToString(" · ")
}

@Composable
private fun ReviewChoice(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = onChange, enabled = enabled)
        Text(label)
    }
}

/** Agent 发起的接管请求：直接在当前会话弹窗确认，无需前往草稿编辑页或拓展市场。
 *  同一主助手跨会话共享信任（2026-12-26 仓库决定），仅在打开未绑定草稿等场景出现。 */
@Composable
internal fun WorkspaceAgentRequestDialogs(
    permitted: (WorkspaceOwner, Long) -> Boolean,
) {
    val store = koinInject<SettingsStore>()
    val grant by store.extensionDevAccess.grant.collectAsStateWithLifecycle()
    if (!grant.enabled) return
    val workspace = koinInject<ExtensionCreator>().workspace
    val requests by workspace.requests.collectAsStateWithLifecycle()
    val now = System.currentTimeMillis()
    val takeover = requests.values.firstOrNull {
        it.owner.assistant == grant.mainId?.toString() && it.epoch == grant.epoch &&
            permitted(it.owner, it.epoch) && it.expires > now
    }
    takeover?.let { request ->
        TakeoverRequestContent(request) {
            grant.takeIf { g -> g.enabled && g.mainId?.toString() == request.owner.assistant }?.epoch
        }
    }
}

@Composable
private fun TakeoverRequestContent(request: WorkspaceTakeover, epoch: () -> Long?) {
    val workspace = koinInject<ExtensionCreator>().workspace
    val scope = rememberCoroutineScope()
    LaunchedEffect(request.requestId) {
        delay((request.expires - System.currentTimeMillis()).coerceAtLeast(0L))
        runCatching { workspace.expireTakeover(request) }
    }
    fun decide(approve: Boolean) {
        scope.launch {
            // 过期/冲突由服务层复核（decide 返回 false），请求随后随 expires 自然消失
            workspace.decide(request, approve, epoch)
        }
    }
    AlertDialog(
        onDismissRequest = { decide(false) },
        title = { Text(stringResource(R.string.workspace_takeover)) },
        text = { Text(stringResource(R.string.workspace_takeover_info, request.owner.conversation, request.rev)) },
        confirmButton = { TextButton(onClick = { decide(true) }) { Text(stringResource(R.string.workspace_allow)) } },
        dismissButton = { TextButton(onClick = { decide(false) }) { Text(stringResource(R.string.workspace_keep)) } },
    )
}
