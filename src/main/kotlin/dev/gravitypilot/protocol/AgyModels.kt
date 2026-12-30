package dev.gravitypilot.protocol

data class AgyUsage(
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val thinkingTokens: Long = 0,
    val cacheReadTokens: Long = 0,
    val totalTokens: Long = 0
)

sealed class AgyStreamEvent {
    data class Init(
        val conversationId: String,
        val cwd: String,
        val permissionMode: String,
        val tools: List<String>,
        val model: String?
    ) : AgyStreamEvent()

    data class StepUpdate(
        val conversationId: String,
        val stepIndex: Int,
        val state: String,
        val stepType: String,
        val toolName: String?,
        val textDelta: String?,
        val durationSeconds: Double?,
        val usage: AgyUsage?
    ) : AgyStreamEvent()

    data class Result(
        val conversationId: String,
        val status: String,
        val response: String,
        val error: String?,
        val durationSeconds: Double?,
        val numTurns: Int?,
        val usage: AgyUsage?
    ) : AgyStreamEvent()

    data class Unknown(val rawEvent: String?, val rawLine: String) : AgyStreamEvent()
}

object AgyProtocolParser {

    fun encodeUserPrompt(prompt: String): String {
        val payload = linkedMapOf(
            "event" to "user",
            "message" to linkedMapOf("content" to prompt)
        )
        return MiniJson.stringify(payload)
    }

    @Suppress("UNCHECKED_CAST")
    fun parseStreamLine(line: String): AgyStreamEvent {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return AgyStreamEvent.Unknown(null, line)

        val root = try {
            MiniJson.parseObject(trimmed)
        } catch (_: Exception) {
            return AgyStreamEvent.Unknown(null, trimmed)
        }

        val eventType = root["event"] as? String
        return when (eventType) {
            "init" -> {
                val initObj = root["init"] as? Map<String, Any?> ?: emptyMap()
                val convId = (root["conversation_id"] as? String).orEmpty()
                val cwd = (initObj["cwd"] as? String).orEmpty()
                val permMode = (initObj["permission_mode"] as? String).orEmpty()
                val toolsRaw = initObj["tools"] as? List<Any?> ?: emptyList()
                val tools = toolsRaw.mapNotNull { it as? String }
                val model = initObj["model"] as? String
                AgyStreamEvent.Init(convId, cwd, permMode, tools, model)
            }
            "step_update" -> {
                val obj = root["step_update"] as? Map<String, Any?> ?: root
                val convId = (obj["conversation_id"] as? String)
                    ?: (root["conversation_id"] as? String).orEmpty()
                val stepIndex = (obj["step_index"] as? Number)?.toInt() ?: 0
                val state = (obj["state"] as? String).orEmpty()
                val stepType = (obj["step_type"] as? String).orEmpty()
                val toolName = obj["tool_name"] as? String
                val textDelta = obj["text_delta"] as? String
                val duration = (obj["duration_seconds"] as? Number)?.toDouble()
                val usage = parseUsage(obj["usage"] as? Map<String, Any?>)
                AgyStreamEvent.StepUpdate(
                    conversationId = convId,
                    stepIndex = stepIndex,
                    state = state,
                    stepType = stepType,
                    toolName = toolName,
                    textDelta = textDelta,
                    durationSeconds = duration,
                    usage = usage
                )
            }
            "result" -> {
                val obj = root["result"] as? Map<String, Any?> ?: root
                val convId = (obj["conversation_id"] as? String)
                    ?: (root["conversation_id"] as? String).orEmpty()
                val status = (obj["status"] as? String).orEmpty()
                val response = (obj["response"] as? String).orEmpty()
                val error = obj["error"] as? String
                val duration = (obj["duration_seconds"] as? Number)?.toDouble()
                val numTurns = (obj["num_turns"] as? Number)?.toInt()
                val usage = parseUsage(obj["usage"] as? Map<String, Any?>)
                AgyStreamEvent.Result(
                    conversationId = convId,
                    status = status,
                    response = response,
                    error = error,
                    durationSeconds = duration,
                    numTurns = numTurns,
                    usage = usage
                )
            }
            else -> AgyStreamEvent.Unknown(eventType, trimmed)
        }
    }

    fun parseOneShotJson(output: String): Result<String> {
        val trimmed = output.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalStateException("Empty response from agy CLI"))
        }
        val line = trimmed.lineSequence().lastOrNull { it.trim().startsWith("{") } ?: trimmed
        return try {
            val obj = MiniJson.parseObject(line)
            val status = (obj["status"] as? String).orEmpty()
            val error = obj["error"] as? String
            val response = (obj["response"] as? String).orEmpty()
            if (status.equals("SUCCESS", ignoreCase = true) || (error.isNullOrBlank() && response.isNotBlank())) {
                Result.success(response.trim())
            } else {
                Result.failure(IllegalStateException(error ?: "agy returned status '$status'"))
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException("Failed to parse agy JSON output: ${e.message}", e))
        }
    }

    private fun parseUsage(map: Map<String, Any?>?): AgyUsage? {
        if (map == null) return null
        return AgyUsage(
            inputTokens = (map["input_tokens"] as? Number)?.toLong() ?: 0L,
            outputTokens = (map["output_tokens"] as? Number)?.toLong() ?: 0L,
            thinkingTokens = (map["thinking_tokens"] as? Number)?.toLong() ?: 0L,
            cacheReadTokens = (map["cache_read_tokens"] as? Number)?.toLong() ?: 0L,
            totalTokens = (map["total_tokens"] as? Number)?.toLong() ?: 0L
        )
    }
}

object HubUrlParser {
    private val URL_REGEX = Regex("""https?://(?:localhost|127\.0\.0\.1):\d+[^\s"'<>]*""")
    private val ANSI_REGEX = Regex("""\u001B\[[0-9;]*[A-Za-z]|\u001B\][^\u0007\u001B]*(?:\u0007|\u001B\\)""")

    fun extractBootstrapUrl(line: String): String? {
        val clean = ANSI_REGEX.replace(line, "")
        val match = URL_REGEX.find(clean) ?: return null
        return match.value.trimEnd('.', ',', ';', ')')
    }
}
