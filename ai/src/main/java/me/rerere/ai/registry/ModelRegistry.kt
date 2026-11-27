package me.rerere.ai.registry

import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ImageGenerationMethod

fun interface ModelData<T> {
    fun getData(modelId: String): T
}

object ModelRegistry {
    private val GPT4O = ModelMatcher.containsRegex("(?<!chat)gpt-4o")
    private val GPT_4_1 = ModelMatcher.containsRegex("gpt-4\\.1")
    private val GPT_4_5 = ModelMatcher.containsRegex("gpt-4\\.5")
    val OPENAI_O_MODELS = ModelMatcher.containsRegex("o\\d")
    val O3_MINI = ModelMatcher.containsRegex("o3-mini")
    private val GPT_OSS = ModelMatcher.containsRegex("gpt-oss")
    val GPT_5 =
        ModelMatcher.containsRegex("gpt-(?!.*\\.)(?:5)") and ModelMatcher.containsRegex("gpt-5-chat", negated = true)
    private val GPT_5_MULTI = ModelMatcher.containsRegex("gpt-5\\.[45]")
    private val GPT_5_6 = ModelMatcher.containsRegex("gpt-5\\.6")

    // 细化视觉模型后缀，避免误匹配 v3/v4 等版本号
    private val VISION_SUFFIX = ModelMatcher.containsRegex("-(vision|vl|v$|v-)")

    private val GEMINI_20_FLASH = ModelMatcher.containsRegex("gemini-2.0-flash")
    val GEMINI_2_5_FLASH =
        ModelMatcher.containsRegex("gemini-2.5-flash") and ModelMatcher.containsRegex("image", negated = true)
    val GEMINI_2_5_PRO = ModelMatcher.containsRegex("gemini-2.5-pro")
    val GEMINI_2_5_IMAGE = ModelMatcher.containsRegex("gemini-2.5-flash-image")
    val GEMINI_3_PRO = ModelMatcher.containsRegex("gemini-3-pro")
    val GEMINI_3_FLASH = ModelMatcher.containsRegex("gemini-3-flash")
    val GEMINI_FLASH_LATEST = ModelMatcher.exact("gemini-flash-latest")
    val GEMINI_PRO_LATEST = ModelMatcher.exact("gemini-pro-latest")
    val GEMINI_LATEST = GEMINI_FLASH_LATEST + GEMINI_PRO_LATEST
    val GEMINI_3_SERIES = GEMINI_3_PRO + GEMINI_3_FLASH
    private val GEMINI_1_5 = ModelMatcher.containsRegex("gemini-1\\.5")
    val GEMINI_SERIES = GEMINI_1_5 + GEMINI_20_FLASH + GEMINI_2_5_FLASH + GEMINI_2_5_PRO + GEMINI_3_SERIES + GEMINI_LATEST
    private val OMNI_SUFFIX = ModelMatcher.containsRegex("omni")

    // 音频模型识别 (增强版)
    // 覆盖: -audio, -speech, -voice (如 grok-3-voice), -live, -realtime
    private val AUDIO_SUFFIX = ModelMatcher.containsRegex("-(audio|speech|voice|live|realtime)")
    // GPT-5.5 (在 GPT_5_MULTI 中) 和 GPT-5.6 及其所有变体
    val AUDIO_MODELS = GPT4O + GEMINI_SERIES + OMNI_SUFFIX + AUDIO_SUFFIX + GPT_5_MULTI + GPT_5_6

    private val THINKING_SUFFIX = ModelMatcher.containsRegex("thinking")
    private val CLAUDE_3 = ModelMatcher.containsRegex("claude-3-(sonnet|opus|haiku)")
    private val CLAUDE_SONNET_3_5 = ModelMatcher.containsRegex("claude-3.5-sonnet")
    private val CLAUDE_SONNET_3_7 = ModelMatcher.containsRegex("claude-3.7-sonnet")
    private val CLAUDE_4 = ModelMatcher.containsRegex("claude.*-4")
    val CLAUDE_4_5 = ModelMatcher.containsRegex("claude.*-4.5")
    val CLAUDE_SERIES = CLAUDE_3 + CLAUDE_SONNET_3_5 + CLAUDE_SONNET_3_7 + CLAUDE_4 + CLAUDE_4_5

    private val DEEPSEEK_V3 = ModelMatcher.containsRegex("deepseek-(v3|chat)")
    private val DEEPSEEK_R1 = ModelMatcher.containsRegex("deepseek-(r1|reasoner)")
    private val DEEPSEEK_V3_1 = ModelMatcher.containsRegex("deepseek-(v3\\.1)")
    private val DEEPSEEK_V3_2 = ModelMatcher.containsRegex("deepseek-(v3\\.2)")
    private val DEEPSEEK_V4 = ModelMatcher.containsRegex("deepseek-(v4)")
    private val QWEN_2_5 = ModelMatcher.containsRegex("qwen-?2\\.5")
    private val QWEN_3 = ModelMatcher.containsRegex("qwen-?3")
    private val DOUBAO_1_6 = ModelMatcher.containsRegex("doubao.+1([-.])6")

    private val DOUBAO_SEED = ModelMatcher.containsRegex("doubao-seed.+")
    private val GROK_3 = ModelMatcher.containsRegex("grok-3")
    private val GROK_4 = ModelMatcher.containsRegex("grok-4")
    private val KIMI_K2 = ModelMatcher.containsRegex("kimi-k2")
    private val STEP_3 = ModelMatcher.containsRegex("step-3")
    private val INTERN_S1 = ModelMatcher.containsRegex("intern-s1")
    private val PIXTRAL = ModelMatcher.containsRegex("pixtral")
    private val GLM_4_5 = ModelMatcher.containsRegex("glm-4.5")
    private val GLM_4_6 = ModelMatcher.containsRegex("glm-4\\.6(?!v)")
    private val GLM_4_7 = ModelMatcher.containsRegex("glm-(4\\.7)")
    private val GLM_5 = ModelMatcher.containsRegex("glm-(5)")
    private val GLM_5_3_FLASH = ModelMatcher.containsRegex("glm-5\\.3-flash")
    // 识别带 V 的模型，如 glm-4v, glm-4v-9b，排除 v3, v4 等版本号
    private val GLM_VISION = ModelMatcher.containsRegex("glm.*v(?!\\d)")
    private val MINIMAX_M2 = ModelMatcher.containsRegex("minimax-m2")
    val QWEN_MT = ModelMatcher.containsRegex("qwen-mt")

    private val LLAMA_3_3 = ModelMatcher.containsRegex("llama-3.3")
    private val LLAMA_4 = ModelMatcher.containsRegex("llama-4")

    // 重排序模型：id 含 "rerank"（天然匹配 "reranker"）
    // 优先级最高，因为 bge/gte 等系列同时存在 embedding 和 reranker 变体
    private val RERANK_MODELS = ModelMatcher.containsRegex("rerank")

    // 嵌入模型关键词（containsRegex 默认忽略大小写）
    // e5-：避免误匹配 e.g. deepseek-r1 的 "e"
    // uae-：Universal AnglE Embedding，避免误匹配 "uae" 作为子串
    private val EMBEDDING_KEYWORDS = ModelMatcher.containsRegex(
        "embed|bge|gte|m3e|e5-|voyage|stella|piccolo|text2vec|uae-"
    )
    // modality 字段含 embedding（兼容部分接口返回的 modality 元信息）
    private val EMBEDDING_MODALITY = ModelMatcher.containsRegex("embedding")
    // 嵌入模型：不含 rerank，且名称命中关键词或 modality 命中
    // 注意：RERANK_MODELS 优先判断，所以这里无需再次排除，但在 MODEL_TYPE 中要先判断 RERANK
    private val EMBEDDING_MODELS = EMBEDDING_KEYWORDS + EMBEDDING_MODALITY

    private val IMAGE_GEN_MODELS_MATCH = ModelMatcher.containsRegex("cogview|glm-image|dall-e|flux|stable-diffusion|sdxl")

    val VISION_MODELS =
        GPT4O + GPT_4_1 + GPT_4_5 + GPT_5 + GPT_5_MULTI + GPT_5_6 + OPENAI_O_MODELS + GEMINI_SERIES + CLAUDE_SERIES + DOUBAO_1_6 +
            GROK_3 + GROK_4 + STEP_3 + INTERN_S1 + PIXTRAL + GLM_VISION + GLM_5_3_FLASH + DOUBAO_SEED + VISION_SUFFIX + OMNI_SUFFIX
    val TOOL_MODELS =
        GPT4O + GPT_4_1 + GPT_4_5 + GPT_OSS + GPT_5 + GPT_5_MULTI + GPT_5_6 + OPENAI_O_MODELS + O3_MINI + GEMINI_SERIES +
            CLAUDE_SERIES + QWEN_2_5 + QWEN_3 + DOUBAO_1_6 + GROK_3 + GROK_4 + KIMI_K2 + STEP_3 + INTERN_S1 + GLM_4_5 +
            DEEPSEEK_R1 + DEEPSEEK_V3 + DEEPSEEK_V3_1 + DEEPSEEK_V3_2 + DEEPSEEK_V4 +
            GLM_4_6 + GLM_4_7 + GLM_5 + MINIMAX_M2 + DOUBAO_SEED + LLAMA_3_3 + LLAMA_4
    val REASONING_MODELS =
        GPT_OSS + GPT_4_5 + GPT_5 + GPT_5_MULTI + GPT_5_6 + OPENAI_O_MODELS + O3_MINI + GEMINI_2_5_FLASH + GEMINI_2_5_PRO +
            GEMINI_3_SERIES + GEMINI_LATEST + CLAUDE_SERIES + QWEN_2_5 + QWEN_3 + DOUBAO_1_6 +
            GROK_3 + GROK_4 + KIMI_K2 + STEP_3 + INTERN_S1 + GLM_4_5 + DEEPSEEK_R1 + DEEPSEEK_V3_1 +
            DEEPSEEK_V3_2 + DEEPSEEK_V4 + GLM_4_6 + GLM_4_7 + GLM_5 + MINIMAX_M2 + DOUBAO_SEED +
            THINKING_SUFFIX
    val CHAT_IMAGE_GEN_MODELS = GEMINI_2_5_IMAGE

    val MODEL_INPUT_MODALITIES = ModelData { modelId ->
        buildList {
            add(Modality.TEXT)
            if (!RERANK_MODELS.match(modelId) && !EMBEDDING_MODELS.match(modelId)) {
                if (VISION_MODELS.match(modelId)) {
                    add(Modality.IMAGE)
                }
                if (AUDIO_MODELS.match(modelId)) {
                    add(Modality.AUDIO)
                }
            }
        }
    }

    val MODEL_OUTPUT_MODALITIES = ModelData { modelId ->
        when {
            RERANK_MODELS.match(modelId) -> listOf(Modality.TEXT)
            EMBEDDING_MODELS.match(modelId) -> listOf(Modality.TEXT)
            CHAT_IMAGE_GEN_MODELS.match(modelId) || IMAGE_GEN_MODELS_MATCH.match(modelId) ->
                listOf(Modality.TEXT, Modality.IMAGE)
            else -> listOf(Modality.TEXT)
        }
    }

    val MODEL_ABILITIES = ModelData { modelId ->
        buildList {
            if (TOOL_MODELS.match(modelId)) {
                add(ModelAbility.TOOL)
            }
            if (REASONING_MODELS.match(modelId)) {
                add(ModelAbility.REASONING)
            }
        }
    }

    val MODEL_TYPE = ModelData { modelId ->
        when {
            // RERANK 优先级最高，避免 bge-reranker / gte-rerank 被误判为 EMBEDDING
            RERANK_MODELS.match(modelId) -> ModelType.RERANK
            EMBEDDING_MODELS.match(modelId) -> ModelType.EMBEDDING
            IMAGE_GEN_MODELS_MATCH.match(modelId) -> ModelType.IMAGE
            else -> ModelType.CHAT
        }
    }

    val MODEL_IMAGE_GEN_METHOD = ModelData { modelId ->
        if (IMAGE_GEN_MODELS_MATCH.match(modelId)) {
            ImageGenerationMethod.DIFFUSION
        } else {
            null
        }
    }

    /**
     * 官方能力信息与本地正则匹配的逐字段合并结果。
     * 作为 resolveCapabilities 的返回值。
     */
    data class ModelCapabilities(
        val inputModalities: List<Modality>,
        val outputModalities: List<Modality>,
        val abilities: List<ModelAbility>,
    )

    /**
     * 合并官方能力信息与本地正则匹配结果。
     *
     * 优先级规则：
     * 1. 官方返回了字段（包括空集）→ 直接使用官方值
     * 2. 官方未提供该字段（null）→ 回退到本地正则匹配
     *
     * 这确保了：
     * - 官方明确返回 false（空集）不会被正则覆盖为 true
     * - 官方未提供的字段才用正则兜底
     * - 每个字段独立判断，不互相影响
     *
     * @param modelId 模型 ID，用于正则匹配兜底
     * @param officialInputModalities 官方返回的输入模态集合，null 表示官方未提供
     * @param officialOutputModalities 官方返回的输出模态集合，null 表示官方未提供
     * @param officialAbilities 官方返回的能力集合，null 表示官方未提供
     * @return 合并后的完整能力集合
     */
    fun resolveCapabilities(
        modelId: String,
        officialInputModalities: Set<Modality>? = null,
        officialOutputModalities: Set<Modality>? = null,
        officialAbilities: Set<ModelAbility>? = null,
    ): ModelCapabilities {
        // 输入模态：官方优先，正则兜底
        val resolvedInputModalities = officialInputModalities?.toList()
            ?: MODEL_INPUT_MODALITIES.getData(modelId)

        // 输出模态：官方优先，正则兜底
        val resolvedOutputModalities = officialOutputModalities?.toList()
            ?: MODEL_OUTPUT_MODALITIES.getData(modelId)

        // 能力：官方优先，正则兜底
        val resolvedAbilities = officialAbilities?.toList()
            ?: MODEL_ABILITIES.getData(modelId)

        return ModelCapabilities(
            inputModalities = resolvedInputModalities,
            outputModalities = resolvedOutputModalities,
            abilities = resolvedAbilities,
        )
    }
}
