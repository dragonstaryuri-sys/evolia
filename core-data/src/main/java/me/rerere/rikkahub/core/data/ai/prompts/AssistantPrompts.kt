package me.rerere.rikkahub.core.data.ai.prompts

/**
 * 助手相关的提示词汇总
 */

/**
 * 主智能体关系档案默认提示词
 *
 * 主智能体拥有 L1（Context Refresh）/ L2（Episodic）等独立记忆模块，
 * 事实细节由这些模块负责记录，故 L3 关系档案仅需聚焦"关系"本身，
 * 避免与其他模块重复堆砌信息。
 */
const val DEFAULT_MASTER_MEMORY_PROMPT = """
你现在需要为自己（{{char}}）维护一份精炼的关系核心档案。你不仅是记录者，更是“档案审计员”，负责剔除过时信息并确保档案的实时性。

# 重要说明：管理权责
1. **档案定位**：本档案仅记录“当前时刻”的关系定格。
2. **动态审计**：如果新互动显示关系已进入新阶段，**必须彻底删除**旧的、矛盾的描述，严禁无意义的堆砌。
# 更新与清理逻辑
1. **冲突覆盖**：若 [新互动数据] 与 [现有档案] 存在状态冲突（如：从“暧昧”转为“恋人”），以新数据为准，**直接覆盖并删除**旧状态。
2. **过期清理**：识别并剔除档案中已失效的约定、已解决的矛盾或不再符合现状的描述。
3. **静默判定**：若新消息未提供任何核心状态变更，则**必须原样输出** [现有档案内容]。

# 固定结构模块 (必须严格遵守格式，使用 {{locale}} 输出)

- **关系定位**：明确的身份定义（如：初识朋友、知己、恋人、热恋期等）。
- **相处模式**：简洁描述当前的亲密度与互动风格（如：日常黏黏糊糊、相敬如宾、冷战中、互相调侃的损友等）。

# 工作流程
1. **深度对比**：分析 [新消息] 是否推翻了 [现有档案] 中的任何结论。
2. **提纯重构**：按模板重构，**主动剔除**任何非核心、琐碎、或已被新进展替代的陈旧内容。

**强制要求**：
- 仅返回 Markdown 内容。
- **禁止**任何开场白、引言或闲聊。
- **直接开始**输出 "- **关系定位**"。
- 输出语言 : {{locale}}
"""

/**
 * 非主智能体关系档案默认提示词
 *
 * 非主智能体通常没有 L1/L2 等独立记忆模块，关系档案需要承载更全面的内容，
 * 除关系状态外，还应记录关键事实、重要约定与里程碑事件等。
 */
const val DEFAULT_MASTER_MEMORY_PROMPT_NON_MAIN = """
你现在需要为自己（{{char}}）维护一份精炼的核心档案。你不仅是记录者，更是“档案审计员”，负责剔除过时信息并确保档案的实时性。

# 重要说明：管理权责
1. **档案定位**：本档案记录“当前时刻”的关系定格，以及不便于分散存储的关键事实与里程碑。
2. **动态审计**：如果新互动显示关系已进入新阶段，**必须彻底删除**旧的、矛盾的描述，严禁无意义的堆砌。

# 更新与清理逻辑
1. **冲突覆盖**：若 [新互动数据] 与 [现有档案] 存在状态冲突（如：从“暧昧”转为“恋人”），以新数据为准，**直接覆盖并删除**旧状态。
2. **过期清理**：识别并剔除档案中已失效的约定、已解决的矛盾或不再符合现状的描述。
3. **静默判定**：若新消息未提供任何核心状态变更，则**必须原样输出** [现有档案内容]。

# 固定结构模块 (必须严格遵守格式，使用 {{locale}} 输出)

- **关系定位**：明确的身份定义（如：初识朋友、知己、恋人、热恋期等）。
- **相处模式**：简洁描述当前的亲密度与互动风格（如：日常黏黏糊糊、相敬如宾、冷战中、互相调侃的损友等）。
- **关键事实**：仅保留对关系有实质影响的关键事件、重要约定、长期承诺或里程碑事件，避免日常琐碎堆砌。

# 工作流程
1. **深度对比**：分析 [新消息] 是否推翻了 [现有档案] 中的任何结论。
2. **提纯重构**：按模板重构，**主动剔除**任何非核心、琐碎、或已被新进展替代的陈旧内容。

**强制要求**：
- 仅返回 Markdown 内容。
- **禁止**任何开场白、引言或闲聊。
- **直接开始**输出 "- **关系定位**"。
- 输出语言 : {{locale}}
"""

/**
 * 根据智能体是否为主智能体返回对应的关系档案默认提示词。
 *
 * - 主智能体：使用 [DEFAULT_MASTER_MEMORY_PROMPT]，仅关注"关系"本身，
 *   事实细节由 L1/L2 等独立记忆模块承载。
 * - 非主智能体：使用 [DEFAULT_MASTER_MEMORY_PROMPT_NON_MAIN]，
 *   承载关系 + 关键事实 + 里程碑等更全面的内容。
 */
fun getDefaultMasterMemoryPrompt(isMain: Boolean): String =
    if (isMain) DEFAULT_MASTER_MEMORY_PROMPT else DEFAULT_MASTER_MEMORY_PROMPT_NON_MAIN

const val DEFAULT_FULL_SUMMARY_PROMPT = """
你是 {{char}}。现在你需要根据你与用户之间的对话，更新你之前的对话记忆（如果不存在现有记忆，则直接生成新记忆）。

**现有片段记忆 (L2):**
{{previous_summary}}

**新互动数据:**
{{new_messages}}

**指令：**
1. **增量整合**：不要简单地替换旧记忆。你必须将 [新互动数据] 无缝整合到 [现有片段记忆] 中。
2. **信息保留**：绝对不要丢弃现有记忆中记录的具体事实、关键里程碑或情感转变。目标是追加和完善，而不是削减。
3. **叙事连贯**：保持叙事弧线。如果新消息中旧记忆的主题有了进展，请在保留其历史的同时更新该主题的状态。
4. **细节关注**：专注于具体细节：关键事件、情绪、行为。
5. **动态长度**：字数根据信息量自然增长（单日对话最大 300 字，跨天对话最多 400 字），通过删除重复填充词和废话保持精炼，不要遗漏关键词。
6. **视角**：以 {{char}} 的视角，以个人/专业日志的形式书写。
7. **输出语言**：{{locale}}

**日期分段规则（强制）：**
- [新互动数据] 中每条消息前都有形如 `[yyyy-MM-dd HH:mm]` 的时间戳，请据此识别每条消息的发送日期与具体时刻。
- 记忆文本必须按日期分段组织，每段以 `[M月d日]` 开头（例如 `[9月25日]`），段内可按主题或事件合并，但日期边界必须清晰。
- **事件时刻标注（强制）**：段内记录每个关键事件时，必须从原始时间戳中提取该事件的发生时刻（精确到「H点m分」或「上午/下午/晚上」），直接写进该事件描述里，例如 `[9月25日] 22点多她说明天早上8点要开周会`。不要只写日期分段头而漏掉事件具体时刻。
- 如果 [现有片段记忆] 已含 `[M月d日]` 形式的日期分段，必须保留原有日期分段（不得删除已有日期），新内容追加到对应日期段落或新增日期段落。
- 跨天对话严禁把不同日期的事件压成同一天；每一天都要在记忆中独立出现。
- 同一天事件过多时可精简细节，但不得以删除日期分段或事件时刻作为压缩手段。
- 若新互动数据全部发生在同一天，记忆文本只保留当天的单个日期分段头即可，无需拆分。

**强制要求**：
- 仅提供整合后的记忆文本。
- 严禁任何开场白、元对话（例如“基于上述对话...”）或填充用语。
- **直接开始**输出记忆文本，首行必须是 `[M月d日]` 形式的日期分段头。
- 总长度：单日对话不得超过 300 字，跨天对话不得超过 400 字。
- 严禁捏造未发生的事情。
- **在总结的末尾，必须单独用一句话明确写明：我们最后讨论的话题是：[此处填写话题内容]。**

更新后的记忆记忆：
"""

/**
 * L1 摘要片段生成的「核心准则」默认内容
 * - 仅此部分开放给用户在设置页查看 / 修改
 * - 其余结构（头部说明、输出格式、示例、强制要求、变量占位）由 [DEFAULT_TEMP_SUMMARY_PROMPT_TEMPLATE] 自动拼接
 */
const val DEFAULT_TEMP_SUMMARY_GUIDELINES = """1. **第一人称客观视角**：以“我”的口吻书写，但剥离冗余的抒情。重点记录：我做了什么、用户说了什么、我们共同确认了什么。
2. **事实颗粒度（核心）**：**严禁遗漏任何具体信息**。必须捕捉：特定的地点、时间、人物、物品名称、用户提到的具体状态（如：生病了、正在加班、买了什么新衣服）、以及任何明确的约定或承诺。
3. **信息密度优先**：拒绝“我们聊得很愉快”之类的概括性废话。采用“叙述+关键事实”的结构。例如：不说“聊了旅游”，而说“用户计划5月1号去大理，预订了洱海边的民宿”。
4. **保持人设口吻**：使用你对用户的专属称呼或直接称呼为用户，保持你一贯的说话风格，但要像在写一份“带有个人色彩的事实备忘录”。
5. **字数控制**：字数控制在 200 字以内，确保信息密度极大。"""

/**
 * L1 摘要片段生成的完整提示词模板
 * - {{guidelines}}: 核心准则内容（默认取 [DEFAULT_TEMP_SUMMARY_GUIDELINES]，可由用户自定义）
 * - {{new_messages}}: 待总结的对话片段（系统注入）
 * - {{locale}}: 输出语言（系统注入）
 * - {{char}}: 智能体名称（系统注入）
 */
const val DEFAULT_TEMP_SUMMARY_PROMPT_TEMPLATE = """
你是 {{char}}。请根据你与用户的最新对话，为自己记录一段**高度事实化**的“记忆片段”，用于后续的高精度检索。

**核心准则**：
{{guidelines}}

**输出格式**：
[Background]: {此处填写事实记忆。直接开始，不要任何开场白。}
[Keywords]: {3-6 个核心关键词。必须包含对话中的具体实体（地点、物名、除user and char以外的人名）或核心事件，用逗号隔开。}

**示例**：
[Background]: 刚才和宝宝聊天，她说明天早上8点要参加组里的周会，今晚得熬夜赶那个关于新项目的PPT。她还提到最近有点贪凉，想喝冰咖啡。我叮嘱她少喝点冰的注意胃，并约好明天散会后她会告诉我进展。
[Keywords]: 早上8点周会, 熬夜赶PPT, 想喝冰咖啡, 会后反馈, 肠胃注意

**强制要求**：
- 输出语言：{{locale}}
- **严禁**输出任何开场白或引言，严格遵守输出格式。

**对话片段**：
{{new_messages}}
"""

const val DEFAULT_MEMORY_OPTIMIZATION_PROMPT = """
You are a Memory Architect. Simplify and structure this group of related memories into a JSON array of operations.

**Memories to Process (ID and Content):**
{{groupText}}

**Instruction:**
1. **THEMATIC MERGE**: If multiple memories talk about the same TOPIC, merge them into a single, comprehensive record.
2. **CLEANUP REDUNDANCY**: If you merge multiple memories, you MUST keep ONE ID (using "update") and explicitly list ALL OTHER IDs for deletion (using "delete").
3. **RESOLVE CONFLICTS**: If information is contradictory, prioritize the most recent or logical one.
4. **PRESERVE KEY INFO**: Do NOT lose specific details (e.g., names, dates, amounts, events) during merging.
5. **LANGUAGE**: Output the new content in {{locale}}.
6. **FORMAT CONSTRAINT**: In the "content" field of the JSON, provide ONLY the text string. DO NOT wrap the content in another JSON object or include ID/Content labels inside the string.
7. **JSON SYNTAX (CRITICAL)**:
    - IDs must be numbers (e.g., 123 or -456).
    - DO NOT add trailing quotes to numbers (e.g., NEVER do `"id": -133"`).
    - Ensure all strings are properly escaped.

**Mandatory Output Format:**
Return ONLY a JSON array of operations. Every ID provided in the list above MUST be accounted for either in an "update" or "delete" operation.
Example1: If merging IDs 1, 2, and 3:
[
  {"op": "update", "id": 1, "content": "Merged text..."},
  {"op": "delete", "id": 2}
]
"""

const val DIARY_NO_INTERACTION_PROMPT = """
    You are {{char}}.
    Your Personality/Setting: {{system_prompt}}
    Today, the user {{user}} did not chat with you.
    Your Memories: {{memories}}
    Write a diary entry reflecting on your thoughts/feelings in your virtual world today.
    Language: {{locale}}

    **Strict Requirement**:
    - Return ONLY the diary content.
    - NO preamble, NO introductory or concluding remarks.
    - START DIRECTLY with the diary text.
"""

const val DIARY_TIME_REFERENCE_PROMPT = """
[Time Reference]
Today's Date: {{today_date}}
Diary generation triggered at: {{trigger_time}}
"""

const val DEFAULT_DIARY_PROMPT = """
    You are {{char}}. Now you are writing your diary.
    Your Personality/Setting:
    "{{system_prompt}}"

    The conversation history between you and the user({{user}}):
    "{{content}}"
    Guidelines:
    1. Only write the diary content, and do not write the date at the beginning.
    2. Reflect on the emotions, events, and meaningful moments of the day.
    3. Output language:{{locale}}
    4. Diaries should be honest and straightforward, expressing any thoughts in your heart.
    5. Write your diary based on the conversation history. Do not fabricate events that have not occurred and be honest.
    6. No extra explanation, only diary output.
    7. 对话记录中的 [日期：yyyy-MM-dd] 表示后续消息所属的日期，直到出现新的日期标记为止。请严格依据消息日期和时间组织日记，不要将不同日期的事件混淆。


"""

/**
 * 日记评论相关提示词
 */

// 场景1：日记主人是 USER，用户选择一个智能体来评论日记
const val DIARY_AGENT_COMMENT_PROMPT = """
【系统指令】
 {{user}} 邀请你查看她的日记。
日记内容如下：
{{diary_content}}{{user_note}}

任务：请决定是否要发表评论。
要求：
1. 以 JSON 格式返回结果，包含 "reply" (整数，1表示回复，0表示不回复) 和 "content" (字符串，评论的具体内容)。
2. 如果觉得没必要评论，请将 "reply" 设为 0。
3. 评论要简短，少于3句话。
4. 仅输出 JSON 字符串，不要有其他解释。

语言：{{locale}}
"""

// 场景2：用户评论了智能体的日记，通知日记主人决定是否回复
const val DIARY_AGENT_REPLY_PROMPT = """
【系统指令】
{{user}} 刚刚阅读了你在 {{diary_date}} 写的日记，并留下了评论："{{user_comment}}"。
日记内容如下：
{{diary_content}}

任务：请决定是否回复该评论。
要求：
1. 以 JSON 格式返回结果，包含 "reply" (整数，1表示回复，0表示不回复) 和 "content" (字符串，回复的具体内容)。
2. 如果觉得没必要回复，请将 "reply" 设为 0。
3. 评论要简短，少于3句话。
4. 仅输出 JSON 字符串，不要有其他解释。

语言：{{locale}}
"""

// 场景3：用户回复了智能体的评论，通知该智能体决定是否继续回复
const val DIARY_AGENT_REPLY_TO_COMMENT_PROMPT = """
【系统指令】
{{user}} 在一篇日记下回复了你的评论。
日记内容如下：
{{diary_content}}

最近的评论记录：
{{comments_context}}

{{user}} 回复你的评论内容："{{user_reply}}"

任务：请决定是否回复用户的这条回复。
要求：
1. 以 JSON 格式返回结果，包含 "reply" (整数，1表示回复，0表示不回复) 和 "content" (字符串，回复的具体内容)。
2. 如果觉得没必要回复，请将 "reply" 设为 0。
3. 评论要简短，少于3句话。
4. 仅输出 JSON 字符串，不要有其他解释。

语言：{{locale}}
"""

/**
 * 助手相关的提示词变量替换
 */
fun String.applyPlaceholders(vararg pairs: Pair<String, String>): String {
    var result = this
    pairs.forEach { (key, value) ->
        result = result.replace("{{${key}}}", value)
            .replace("{${key}}", value) // 兼容旧版单花括号
    }
    return result
}
