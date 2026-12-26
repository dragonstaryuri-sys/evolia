package me.rerere.rikkahub.data.ai

import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.CustomBody
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

/**
 * FORCE_FINAL（强制最终回答）支撑逻辑（纯 Kotlin，不依赖 Android API，可单元测试）。
 *
 * 由 [ToolLoopGuard.CallDecision.Block] 触发后，生成任务进入 FORCE_FINAL 阶段：
 * 应用程序在系统层面终止工具调用阶段，不依赖 Prompt 让模型「自觉」停止。本对象提供
 * 三件事：
 *
 * 1. [FORCE_FINAL_NOTICE]：追加到系统提示的强制指令（静态提示为空时也必须注入）。
 * 2. [stripForceFinalToolCalls]：在 generateInternal 的发射边界（onUpdateMessages 之前）
 *    剥离最后一条 ASSISTANT 消息中的 Tool Call——模型若在 FORCE_FINAL 阶段仍返回
 *    Tool Call，不会执行、不会 emit 到 UI、更不会随流式增量落库，避免产生孤儿
 *    Tool Call 污染数据库与下一轮请求的协议配对。历史消息中的 Tool Call 与 ToolResult
 *    配对不受影响（只处理最后一条）。
 * 3. [filterForbiddenCustomBody]：过滤 customBody 中可能重新注入工具字段的键
 *    （tools/tool_choice/tool_config/function_call/functions），防止用户/模型配置
 *    绕过「FORCE_FINAL 不提供工具」的约束。
 */
object ToolLoopFinalizer {
    const val WAIT_FOR_DECISION_NOTICE =
        "The host is waiting for a user decision. Describe what is pending and where to review it. " +
            "Do not claim approval, execution or installation. End this turn without calling tools."


    /**
     * FORCE_FINAL 阶段追加到 SYSTEM 消息的强制指令。
     * 语气明确：工具已被系统终止、本次请求不含工具、必须基于已有信息直接回答。
     */
    const val FORCE_FINAL_NOTICE: String =
        "【系统强制指令】本次对话的工具调用阶段已被系统强制结束（检测到异常重复调用或达到轮次上限）。" +
            "本次请求不再提供任何工具定义，你无法调用任何工具。请立即基于以上对话中已有的信息和工具结果，" +
            "直接给出对用户的最终回答。不要声称将要调用工具，不要尝试输出任何工具调用。"

    /**
     * FORCE_FINAL 阶段模型只输出 Tool Call（无任何文本/思考内容）时，
     * 剥离后注入的占位文本，保证消息历史不残留空 ASSISTANT 节点。
     */
    const val FORCE_FINAL_PLACEHOLDER: String = "工具调用已被系统终止，未生成有效回答。"

    /**
     * FORCE_FINAL 阶段禁止通过 customBody 覆盖的请求体键（防御性全量）：
     * 这些键会被 Provider 层的 mergeCustomBody 直接替换/合并进请求体，
     * 可能重新引入工具定义或工具选择策略，破坏「不提供工具」的约束。
     */
    val FORBIDDEN_CUSTOM_BODY_KEYS: Set<String> = setOf(
        "tools",
        "tool_choice",
        "tool_config",
        "function_call",
        "functions",
    )

    /**
     * 过滤 customBody 中的工具相关键（仅 FORCE_FINAL 阶段调用，不影响正常请求）。
     */
    fun filterForbiddenCustomBody(bodies: List<CustomBody>): List<CustomBody> {
        if (bodies.isEmpty()) return bodies
        return bodies.filter { it.key !in FORBIDDEN_CUSTOM_BODY_KEYS }
    }

    /**
     * 剥离最后一条 ASSISTANT 消息中的全部 Tool Call part。
     *
     * - 仅处理列表最后一条消息；若其不是 ASSISTANT 或不含 Tool Call，原样返回。
     * - 剥离后若消息不含任何可渲染内容（Text/Reasoning/Thinking）且
     *   [injectPlaceholderIfEmpty] = true，注入 [FORCE_FINAL_PLACEHOLDER] 占位文本，
     *   避免空 ASSISTANT 消息；流式中间增量传 false（后续文本增量仍可能到达，
     *   过早注入会导致占位文本与真实回答重复）。
     * - 其余字段（id/usage/skipContext/messageSource 等）经 copy 原样保留。
     */
    fun stripForceFinalToolCalls(
        messages: List<UIMessage>,
        injectPlaceholderIfEmpty: Boolean = false,
    ): List<UIMessage> {
        val lastIndex = messages.lastIndex
        if (lastIndex < 0) return messages
        val last = messages[lastIndex]
        if (last.role != MessageRole.ASSISTANT) return messages
        val remainingParts = last.parts.filterNot { it is UIMessagePart.ToolCall }.map { part ->
            if (part !is UIMessagePart.Text) return@map part
            // Suppress a provider's unsolicited transport envelope only on a no-tools final response.
            // Fenced examples, quoted fragments and normal text are not executable and must survive.
            val marker = "<｜｜DSML｜｜ calls>"
            val start = part.text.indexOf(marker).takeIf { it >= 0 } ?: run {
                if (injectPlaceholderIfEmpty) return@map part
                val possible = part.text.lastIndexOf('<')
                if (possible < 0 || part.text.length - possible >= marker.length ||
                    !marker.startsWith(part.text.substring(possible))) return@map part
                possible
            }
            if (part.text.substring(0, start).trimEnd().endsWith("```") ||
                part.text.take(start).split("```").size % 2 == 0 ||
                (start > 0 && !part.text[start - 1].isWhitespace())) return@map part
            val close = "</｜｜DSML｜｜ calls>"
            val end = part.text.indexOf(close, start)
            val suffix = if (end < 0) "" else part.text.substring(end + close.length)
            part.copy(text = (part.text.take(start) + suffix).trim())
        }
        val hasRenderableContent = remainingParts.any { part ->
            when (part) {
                is UIMessagePart.Text -> part.text.isNotBlank()
                is UIMessagePart.Reasoning, is UIMessagePart.Thinking -> true
                else -> false
            }
        }
        val finalParts = if (!hasRenderableContent && injectPlaceholderIfEmpty) {
            // 注入占位文本前过滤空白 Text 部件，避免残留无意义的空白内容
            remainingParts.filterNot { it is UIMessagePart.Text && it.text.isBlank() } +
                UIMessagePart.Text(FORCE_FINAL_PLACEHOLDER)
        } else {
            remainingParts
        }
        return messages.subList(0, lastIndex) + last.copy(parts = finalParts)
    }
}
