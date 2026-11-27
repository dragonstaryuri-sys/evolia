package me.rerere.ai.provider

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

@Serializable
data class Model(
    val modelId: String = "",
    val displayName: String = "",
    val id: Uuid = Uuid.random(),
    val type: ModelType = ModelType.CHAT,
    val customHeaders: List<CustomHeader> = emptyList(),
    val customBodies: List<CustomBody> = emptyList(),
    val inputModalities: List<Modality> = listOf(Modality.TEXT),
    val outputModalities: List<Modality> = listOf(Modality.TEXT),
    val abilities: List<ModelAbility> = emptyList(),
    val tools: Set<BuiltInTools> = emptySet(),
    val providerOverwrite: ProviderSetting? = null,
    val iconUrl: String? = null, // Remote icon URL
    val providerSlug: String? = null, // Provider slug for LobeHub CDN icons (e.g., "anthropic")
    val customIconUri: String? = null, // User-selected custom icon URI
    val imageGenerationMethod: ImageGenerationMethod? = null, // Only for IMAGE type models
)

@Serializable
enum class ModelType {
    CHAT,
    IMAGE,
    EMBEDDING,
    RERANK, // 新增：重排序模型类型
}

@Serializable
enum class Modality {
    TEXT,
    IMAGE,
    AUDIO,
    VIDEO,  // 新增：视频输入/输出模态
}

@Serializable
enum class ImageGenerationMethod {
    @SerialName("diffusion")
    DIFFUSION,      // Traditional diffusion models like DALL-E, Stable Diffusion
    @SerialName("multimodal")
    MULTIMODAL,     // Chat models with image output (GPT-4o, Gemini 2.0 Flash)
}

@Serializable
enum class ModelAbility {
    /**
     * 工具调用（Function Calling）能力。
     * 模型能处理 function/tool 定义并生成 tool_calls。
     */
    TOOL,

    /**
     * 深度思考/推理能力。
     * 模型支持开启 extended thinking / reasoning mode，
     * 在生成过程中会先产生一段推理过程再输出正式回答。
     * 注意：这个能力只代表模型本身支持思考模式开启，
     * 不代表思考内容会以某种特定格式返回给用户。
     */
    REASONING,
}

// 模型(提供商)提供的内置工具选项
@Serializable
sealed class BuiltInTools {
    // https://ai.google.dev/gemini-api/docs/google-search?hl=zh-cn
    @Serializable
    @SerialName("search")
    data object Search : BuiltInTools()

    // https://ai.google.dev/gemini-api/docs/url-context?hl=zh-cn
    @Serializable
    @SerialName("url_context")
    data object UrlContext : BuiltInTools()
}
