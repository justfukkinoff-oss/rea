package tools.rea.android

enum class MessageRole {
    USER,
    ASSISTANT,
    TOOL,
    ERROR,
}

data class ToolInfo(
    val callId: String,
    val name: String,
    val state: String,
    val detail: String,
    val isError: Boolean = false,
    val isRunning: Boolean = true,
)

data class ChatMessage(
    val id: Long,
    val role: MessageRole,
    val text: String = "",
    val tool: ToolInfo? = null,
)
