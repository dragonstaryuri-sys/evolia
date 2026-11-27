package me.rerere.ai.provider.providers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.provider.ImageGenerationParams
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.RerankResult
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.registry.ModelRegistry
import me.rerere.ai.provider.providers.openai.ChatCompletionsAPI
import me.rerere.ai.provider.providers.openai.ResponseAPI
import me.rerere.ai.ui.ImageAspectRatio
import me.rerere.ai.ui.ImageGenerationItem
import me.rerere.ai.ui.ImageGenerationResult
import me.rerere.ai.ui.ImageSizeRules
import me.rerere.ai.ui.MessageChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.util.KeyRoulette
import me.rerere.ai.util.configureClientWithProxy
import me.rerere.ai.util.json
import me.rerere.ai.util.mergeCustomBody
import me.rerere.ai.util.toHeaders
import me.rerere.common.http.await
import me.rerere.common.http.getByKey
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import android.util.Base64

class OpenAIProvider(
    private val client: OkHttpClient
) : Provider<ProviderSetting.OpenAI> {
    private val keyRoulette = KeyRoulette.default()

    private val chatCompletionsAPI = ChatCompletionsAPI(client = client, keyRoulette = keyRoulette)
    private val responseAPI = ResponseAPI(client = client)

    // 嵌入模型名称关键词，覆盖主流嵌入模型系列
    // 注意：bge / gte 系列同时存在 reranker 变体（如 bge-reranker-v2-m3、gte-rerank），
    // 这些 reranker 会在识别时被 isRerank 优先排除，因此 bge / gte 作为 embedding 关键词是安全的
    private val embeddingKeywords = listOf(
        "embed",      // text-embedding-3, jina-embeddings, nomic-embed, cohere/embed-*
        "bge",        // BAAI/bge-m3, bge-large-zh-v1.5, bge-base-zh-v1.5
        "gte",        // gte-large-zh, gte-Qwen2-7B-instruct, gte-multilingual-base
        "m3e",        // m3e-base, m3e-large
        "e5-",        // e5-large-v2, multilingual-e5-large, intfloat/e5-mistral-7b-instruct
        "voyage",     // voyage-3, voyage-code-2, voyage-finance-2（voyage 的 rerank 模型 id 不含 voyage）
        "stella",     // infgrad/stella-base-zh-v2, stella-large-zh-v2
        "piccolo",    // sensenova/piccolo-base-zh, piccolo-large-zh
        "text2vec",   // shibing624/text2vec-base-chinese
        "uae-"        // WhereIsAI/UAE-Large-V1
    )


    override suspend fun listModels(providerSetting: ProviderSetting.OpenAI): List<Model> =
        withContext(Dispatchers.IO) {
            val key = keyRoulette.next(providerSetting.apiKey)

            // Fetch regular models
            val regularModels = fetchModelsFromUrl(
                url = "${providerSetting.baseUrl}/models",
                key = key,
                providerSetting = providerSetting
            )

            // For OpenRouter, also fetch embedding models using output_modalities filter
            val isOpenRouter = providerSetting.baseUrl.contains("openrouter.ai", ignoreCase = true)
            val embeddingModels = if (isOpenRouter) {
                fetchModelsFromUrl(
                    url = "${providerSetting.baseUrl}/models?output_modalities=embeddings",
                    key = key,
                    providerSetting = providerSetting,
                    forceEmbeddingType = true
                )
            } else {
                emptyList()
            }

            // Combine and deduplicate by model ID
            val allModels = (regularModels + embeddingModels)
                .distinctBy { it.modelId }

            allModels
        }

    private suspend fun fetchModelsFromUrl(
        url: String,
        key: String,
        providerSetting: ProviderSetting.OpenAI,
        forceEmbeddingType: Boolean = false
    ): List<Model> {
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $key")
            .get()
            .build()

        val response = client.configureClientWithProxy(providerSetting.proxy).newCall(request).await()
        if (!response.isSuccessful) {
            if (forceEmbeddingType) {
                return emptyList()
            }
            error("Failed to get models: ${response.code} ${response.body?.string()}")
        }

        val bodyStr = response.body?.string() ?: ""
        val bodyJson = json.parseToJsonElement(bodyStr).jsonObject
        val data = bodyJson["data"]?.jsonArray ?: return emptyList()

        return data.mapNotNull { modelJson ->
            val modelObj = modelJson.jsonObject
            val id = modelObj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null

            val architecture = modelObj["architecture"]?.jsonObject
            val modality = architecture?.get("modality")?.jsonPrimitive?.contentOrNull
            val outputModalities = architecture?.get("output_modalities")?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?: emptyList()

            // --- 解析官方输入模态 ---
            // OpenAI / OpenRouter 的 architecture.modality 格式如 "text", "image,text", "audio,text"
            val officialInputModalities = modality?.let { modalityStr ->
                modalityStr.split(',')
                    .mapNotNull { it.trim().lowercase().toInputModalityOrNull() }
                    .toSet()
            }

            // --- 解析官方输出模态 ---
            // OpenRouter 的 architecture.output_modalities: ["text"], ["image", "text"] 等
            val officialOutputModalities = outputModalities.mapNotNull { raw ->
                raw.lowercase().toOutputModalityOrNull()
            }.toSet().takeIf { it.isNotEmpty() }

            // --- 解析官方能力字段 ---
            // OpenRouter 等可能在顶层或 architecture 下提供能力标识
            val officialAbilities = mutableSetOf<ModelAbility>()
            // 检查 function/tool calling 能力
            val supportsFunctionCalling = modelObj["supports_function_calling"]?.jsonPrimitive?.booleanOrNull
                ?: architecture?.get("supports_function_calling")?.jsonPrimitive?.booleanOrNull
            if (supportsFunctionCalling == true) {
                officialAbilities.add(ModelAbility.TOOL)
            } else if (supportsFunctionCalling == false) {
                // 官方明确返回不支持 → 保留空集标记
            }
            // 检查 reasoning / extended thinking 能力
            val supportsReasoning = modelObj["supports_reasoning"]?.jsonPrimitive?.booleanOrNull
                ?: architecture?.get("supports_reasoning")?.jsonPrimitive?.booleanOrNull
            if (supportsReasoning == true) {
                officialAbilities.add(ModelAbility.REASONING)
            }
            // 官方确实提供了某些能力字段（无论 true 还是 false）才保留 officialAbilities；
            // 如果官方完全没提供任何能力字段，返回 null 让正则兜底
            val resolvedOfficialAbilities = if (
                supportsFunctionCalling != null || supportsReasoning != null
            ) officialAbilities.toSet() else null

            // 识别逻辑：rerank 优先于 embedding 判断
            val isRerank = id.contains("rerank", ignoreCase = true)

            val isEmbedding = !isRerank && (
                forceEmbeddingType ||
                    id.contains("embed", ignoreCase = true) ||
                    modality?.contains("embedding", ignoreCase = true) == true ||
                    outputModalities.any { it.contains("embedding", ignoreCase = true) } ||
                    embeddingKeywords.any { id.contains(it, ignoreCase = true) }
            )

            val iconUrl = modelObj["icon"]?.jsonPrimitive?.contentOrNull
                ?: architecture?.get("icon")?.jsonPrimitive?.contentOrNull

            val providerSlug = if (id.contains("/")) id.substringBefore("/") else null

            // 用官方能力 + 正则匹配合并得到最终能力集
            val capabilities = ModelRegistry.resolveCapabilities(
                modelId = id,
                officialInputModalities = officialInputModalities,
                officialOutputModalities = officialOutputModalities,
                officialAbilities = resolvedOfficialAbilities,
            )

            Model(
                modelId = id,
                displayName = modelObj["name"]?.jsonPrimitive?.contentOrNull ?: id,
                type = when {
                    isEmbedding -> ModelType.EMBEDDING
                    isRerank -> ModelType.RERANK
                    else -> ModelType.CHAT
                },
                inputModalities = capabilities.inputModalities,
                outputModalities = capabilities.outputModalities,
                abilities = capabilities.abilities,
                iconUrl = iconUrl,
                providerSlug = providerSlug
            )
        }
    }

    override suspend fun getBalance(providerSetting: ProviderSetting.OpenAI): String = withContext(Dispatchers.IO) {
        val key = if (providerSetting.balanceOption.authorizeKey.isNotBlank()) {
            providerSetting.balanceOption.authorizeKey
        } else {
            keyRoulette.next(providerSetting.apiKey)
        }

        val is4sApi = providerSetting.baseUrl.contains("4sapi.com", ignoreCase = true)

        val apiPath = if (is4sApi && providerSetting.balanceOption.apiPath == "/credits") {
            "https://4sapi.com/api/user/self"
        } else {
            providerSetting.balanceOption.apiPath
        }

        val resultPath = if (is4sApi && providerSetting.balanceOption.resultPath == "data.total_usage") {
            "data.quota"
        } else {
            providerSetting.balanceOption.resultPath
        }

        val url = if (apiPath.startsWith("http")) apiPath else "${providerSetting.baseUrl}$apiPath"

        val requestBuilder = Request.Builder().url(url).get()

        val finalAuthValue = if (key.startsWith("Bearer ", ignoreCase = true)) key else "Bearer $key"
        requestBuilder.addHeader("Authorization", finalAuthValue)

        if (providerSetting.balanceOption.userId.isNotBlank()) {
            requestBuilder.addHeader("New-Api-User", providerSetting.balanceOption.userId)
        }

        val request = requestBuilder.build()
        val response = client.configureClientWithProxy(providerSetting.proxy).newCall(request).await()
        if (!response.isSuccessful) {
            error("Failed to get balance: ${response.code} ${response.body?.string()}")
        }

        val bodyStr = response.body.string()
        val bodyJson = json.parseToJsonElement(bodyStr).jsonObject
        val value = bodyJson.getByKey(resultPath)

        val digitalValue = value.toDoubleOrNull()
        if (digitalValue != null) {
            val finalValue = if (is4sApi && resultPath.contains("quota")) digitalValue * 0.000002 else digitalValue
            "%.2f".format(finalValue)
        } else {
            value
        }
    }

    override suspend fun streamText(
        providerSetting: ProviderSetting.OpenAI,
        messages: List<UIMessage>,
        params: TextGenerationParams
    ): Flow<MessageChunk> = if (providerSetting.useResponseApi) {
        responseAPI.streamText(providerSetting, messages, params)
    } else {
        chatCompletionsAPI.streamText(providerSetting, messages, params)
    }

    override suspend fun generateText(
        providerSetting: ProviderSetting.OpenAI,
        messages: List<UIMessage>,
        params: TextGenerationParams
    ): MessageChunk = if (providerSetting.useResponseApi) {
        responseAPI.generateText(providerSetting, messages, params)
    } else {
        chatCompletionsAPI.generateText(providerSetting, messages, params)
    }

    override suspend fun generateImage(
        providerSetting: ProviderSetting,
        params: ImageGenerationParams
    ): ImageGenerationResult = withContext(Dispatchers.IO) {
        require(providerSetting is ProviderSetting.OpenAI) { "Expected OpenAI provider setting" }
        val key = keyRoulette.next(providerSetting.apiKey)
        val isSiliconFlow = providerSetting.baseUrl.contains("siliconflow", ignoreCase = true)
        val isDalle3 = params.model.modelId.contains("dall-e-3", ignoreCase = true)
        val isQwenImageEdit = params.model.modelId.contains("Qwen-Image-Edit", ignoreCase = true)

        // 显式宽高：两者同时提供才生效，优先于 aspectRatio
        val explicitWidth = params.width
        val explicitHeight = params.height
        val hasExplicitSize = explicitWidth != null && explicitHeight != null

        val requestBody = buildJsonObject {
            put("model", params.model.modelId)
            put("prompt", params.prompt)

            if (isSiliconFlow) {
                // SiliconFlow 格式
                // batch_size 仅对 Kolors 系列有效
                if (params.model.modelId.contains("Kolors", ignoreCase = true)) {
                    put("batch_size", params.numOfImages.coerceIn(1, 4))
                }
                // image 字段：图生图/图片编辑模型需要
                params.image?.let { put("image", it) }
                // image_size：Qwen-Image-Edit 系列不支持此字段
                if (!isQwenImageEdit) {
                    if (hasExplicitSize) {
                        // SiliconFlow 接受任意 WxH 字符串，直接透传
                        put("image_size", "${explicitWidth}x${explicitHeight}")
                    } else {
                        val isQwenImage = params.model.modelId.contains("Qwen-Image", ignoreCase = true)
                        put("image_size", when (params.aspectRatio) {
                            ImageAspectRatio.SQUARE -> if (isQwenImage) "1328x1328" else "1024x1024"
                            ImageAspectRatio.LANDSCAPE -> if (isQwenImage) "1584x1056" else "1024x1024"
                            ImageAspectRatio.PORTRAIT -> if (isQwenImage) "1056x1584" else "1024x1024"
                        })
                    }
                }
            } else {
                // OpenAI DALL-E 格式
                put("n", if (isDalle3) 1 else params.numOfImages.coerceIn(1, 10))
                put("response_format", "b64_json")
                put(
                    "size", when {
                        // DALL·E 3 只认固定尺寸档位，不支持的宽高按纵横比就近映射（透传必 400）
                        isDalle3 && hasExplicitSize ->
                            ImageSizeRules.snapToDalle3Size(explicitWidth, explicitHeight)
                        isDalle3 -> when (params.aspectRatio) {
                            ImageAspectRatio.SQUARE -> "1024x1024"
                            ImageAspectRatio.LANDSCAPE -> "1792x1024"
                            ImageAspectRatio.PORTRAIT -> "1024x1792"
                        }

                        // 其他 OpenAI 兼容端点接受 WxH 字符串，直接透传；不支持时服务端报错回传
                        hasExplicitSize -> "${explicitWidth}x${explicitHeight}"

                        else -> "1024x1024"
                    }
                )
            }
        }.mergeCustomBody(params.customBody)

        val request = Request.Builder()
            .url("${providerSetting.baseUrl}/images/generations")
            .headers(params.customHeaders.toHeaders())
            .addHeader("Authorization", "Bearer $key")
            .addHeader("Content-Type", "application/json")
            .post(json.encodeToString(requestBody).toRequestBody("application/json".toMediaType()))
            .build()

        val response = client.configureClientWithProxy(providerSetting.proxy).newCall(request).await()
        val bodyStr = response.body?.string() ?: ""
        if (!response.isSuccessful) {
            error("图像生成失败 (HTTP ${response.code})。服务端返回：$bodyStr")
        }

        val bodyJson = json.parseToJsonElement(bodyStr).jsonObject
        // 兼容 OpenAI (data) 和 SiliconFlow (images) 两种响应格式
        val data = (bodyJson["data"] ?: bodyJson["images"])?.jsonArray
            ?: error("响应中没有 data/images 字段: $bodyStr")

        val items = data.map { imageJson ->
            val imageObj = imageJson.jsonObject
            val b64Json = imageObj["b64_json"]?.jsonPrimitive?.contentOrNull

            if (b64Json != null) {
                ImageGenerationItem(
                    data = b64Json,
                    mimeType = "image/png"
                )
            } else {
                // 如果没有 b64_json，尝试获取 url 并下载转换为 base64
                val imageUrl = imageObj["url"]?.jsonPrimitive?.contentOrNull
                    ?: error("No b64_json or url in response")

                val imageRequest = Request.Builder().url(imageUrl).get().build()
                val imageResponse = client.newCall(imageRequest).await()
                if (!imageResponse.isSuccessful) error("Failed to download image from URL: $imageUrl")

                val bytes = imageResponse.body?.bytes() ?: error("Empty image body")
                val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)

                ImageGenerationItem(
                    data = base64,
                    mimeType = "image/png"
                )
            }
        }
        ImageGenerationResult(items = items)
    }

    override suspend fun createEmbedding(
        providerSetting: ProviderSetting.OpenAI,
        input: List<String>,
        model: Model
    ): List<List<Float>> = withContext(Dispatchers.IO) {
        // 分批处理，防止输入过多导致请求失败（如 413 Payload Too Large 或 超过模型限制）
        // 大多数 Provider 至少支持 16-32 个批次，这里保守取 16
        input.chunked(16).flatMap { batch ->
            val key = keyRoulette.next(providerSetting.apiKey)
            val requestBody = json.encodeToString(
                buildJsonObject {
                    put("model", model.modelId)
                    // 优化点：单条输入发送字符串，多条输入发送数组，提高对 SiliconFlow 等供应商的兼容性
                    if (batch.size == 1) {
                        put("input", batch[0])
                    } else {
                        put(
                            "input",
                            kotlinx.serialization.json.JsonArray(batch.map { kotlinx.serialization.json.JsonPrimitive(it) })
                        )
                    }
                }
            )

            val request = Request.Builder()
                .url("${providerSetting.baseUrl}/embeddings")
                .addHeader("Authorization", "Bearer $key")
                .addHeader("Content-Type", "application/json")
                .post(requestBody.toRequestBody("application/json".toMediaType()))
                .build()

            val response = client.configureClientWithProxy(providerSetting.proxy).newCall(request).await()
            if (!response.isSuccessful) error("Failed to create embedding: ${response.code} ${response.body?.string()}")

            val bodyStr = response.body?.string() ?: ""
            val bodyJson = json.parseToJsonElement(bodyStr).jsonObject
            val data = bodyJson["data"]?.jsonArray ?: emptyList()
            data.map { item ->
                item.jsonObject["embedding"]?.jsonArray?.mapNotNull {
                    it.jsonPrimitive.floatOrNull
                } ?: emptyList()
            }
        }
    }

    override suspend fun rerank(
        providerSetting: ProviderSetting.OpenAI,
        query: String,
        documents: List<String>,
        model: Model
    ): List<RerankResult> = withContext(Dispatchers.IO) {
        val key = keyRoulette.next(providerSetting.apiKey)
        val requestBody = json.encodeToString(
            buildJsonObject {
                put("model", model.modelId)
                put("query", query)
                put(
                    "documents",
                    kotlinx.serialization.json.JsonArray(documents.map { kotlinx.serialization.json.JsonPrimitive(it) })
                )
            }
        )

        val normalizedBaseUrl = providerSetting.baseUrl.removeSuffix("/")
        val url = if (normalizedBaseUrl.endsWith("/v1")) {
            "$normalizedBaseUrl/rerank"
        } else {
            // 兼容 SiliconFlow 等 provider 常见的 /v1/rerank 路径
            "$normalizedBaseUrl/v1/rerank".takeIf { !normalizedBaseUrl.contains("/v1") }
                ?: "$normalizedBaseUrl/rerank"
        }

        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $key")
            .addHeader("Content-Type", "application/json")
            .post(requestBody.toRequestBody("application/json".toMediaType()))
            .build()

        val response = client.configureClientWithProxy(providerSetting.proxy).newCall(request).await()
        if (!response.isSuccessful) {
            error("Failed to rerank: ${response.code} ${response.body?.string()}")
        }

        val bodyStr = response.body?.string() ?: ""
        val bodyJson = json.parseToJsonElement(bodyStr).jsonObject

        val results = bodyJson["results"]?.jsonArray ?: return@withContext emptyList()
        results.map {
            val obj = it.jsonObject
            RerankResult(
                index = obj["index"]?.jsonPrimitive?.intOrNull ?: 0,
                score = (obj["relevance_score"] ?: obj["score"])?.jsonPrimitive?.floatOrNull ?: 0f
            )
        }
    }
}

/**
 * 将 OpenAI/OpenRouter 官方返回的 modality 字符串映射为 Modality 枚举。
 * OpenRouter 的 architecture.modality 格式: "text", "image,text", "audio,text", "image,text,audio" 等
 */
private fun String.toInputModalityOrNull(): Modality? = when (this) {
    "text" -> Modality.TEXT
    "image" -> Modality.IMAGE
    "audio" -> Modality.AUDIO
    else -> null  // video 等暂不映射（视频输入能力不对外暴露）
}

/**
 * 将 OpenRouter architecture.output_modalities 数组中的字符串映射为 Modality 枚举。
 * 格式: "text", "image", "audio", "embedding" 等
 */
private fun String.toOutputModalityOrNull(): Modality? = when (this) {
    "text" -> Modality.TEXT
    "image" -> Modality.IMAGE
    "audio" -> Modality.AUDIO
    else -> null  // embedding, classification 等不映射为 Modality
}
