package me.rerere.ai.provider.providers.npud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import kotlin.uuid.Uuid

/**
 * On-device Gemma through npud (Tensor NPU). Non-streaming by nature: one `GEN` call returns the whole
 * answer, which [streamText] then emits as a single text part. No tools, no images, no embeddings here.
 */
class NpudProvider(
    private val client: (ProviderSetting.Npud) -> NpudClient = { NpudClient(it.socketPath) },
) : Provider<ProviderSetting.Npud> {

    override suspend fun listModels(providerSetting: ProviderSetting.Npud): List<Model> =
        withContext(Dispatchers.IO) {
            client(providerSetting).list()
                .filter { it.kind == NpudClient.KIND_LLM }
                .map { Model(modelId = it.name, displayName = it.name, contextLength = npudContextLength(it.name)) }
        }

    override suspend fun generateText(
        providerSetting: ProviderSetting.Npud,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): TextGenerationResult {
        val body = complete(providerSetting, messages, params)
        return TextGenerationResult(
            id = Uuid.random().toString(),
            model = params.model.modelId,
            message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text(body))),
            finishReason = "stop",
        )
    }

    override suspend fun streamText(
        providerSetting: ProviderSetting.Npud,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): Flow<StreamChunk> = flow {
        val body = complete(providerSetting, messages, params)
        val id = Uuid.random().toString()
        emit(StreamChunk.TextStart(id))
        emit(StreamChunk.TextDelta(id, body))
        emit(StreamChunk.TextEnd(id))
        emit(StreamChunk.Finish(finishReason = "stop", responseId = id, model = params.model.modelId))
    }

    private suspend fun complete(
        setting: ProviderSetting.Npud,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): String = withContext(Dispatchers.IO) {
        client(setting).generate(NpudClient.KIND_LLM, params.model.modelId, buildNpudPrompt(messages))
    }
}
