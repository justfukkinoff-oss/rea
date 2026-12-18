package tools.rea.android

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView

class ChatAdapter(private val maxBubbleWidth: Int) : ListAdapter<ChatMessage, RecyclerView.ViewHolder>(DIFF) {
    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = getItem(position).id

    override fun getItemViewType(position: Int): Int = when (getItem(position).role) {
        MessageRole.USER -> TYPE_USER
        MessageRole.ASSISTANT -> TYPE_ASSISTANT
        MessageRole.TOOL -> TYPE_TOOL
        MessageRole.ERROR -> TYPE_ERROR
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_USER -> UserHolder(inflater.inflate(R.layout.item_message_user, parent, false))
            TYPE_ASSISTANT -> AssistantHolder(inflater.inflate(R.layout.item_message_assistant, parent, false))
            TYPE_TOOL -> ToolHolder(inflater.inflate(R.layout.item_message_tool, parent, false))
            else -> ErrorHolder(inflater.inflate(R.layout.item_message_error, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val message = getItem(position)
        when (holder) {
            is UserHolder -> {
                holder.messageText.text = message.text
                holder.messageText.maxWidth = maxBubbleWidth
            }
            is AssistantHolder -> {
                holder.messageText.text = MarkdownRenderer.render(holder.itemView.context, message.text.ifEmpty { "…" })
            }
            is ToolHolder -> {
                val tool = message.tool ?: return
                val context = holder.itemView.context
                val color = when {
                    tool.isRunning -> ContextCompat.getColor(context, R.color.rea_amber)
                    tool.isError -> ContextCompat.getColor(context, R.color.rea_error_strong)
                    else -> ContextCompat.getColor(context, R.color.rea_success)
                }
                holder.toolName.text = tool.name
                holder.toolState.text = tool.state
                holder.toolState.setTextColor(color)
                holder.toolDot.backgroundTintList = ColorStateList.valueOf(color)
                holder.toolDetail.text = tool.detail
                holder.toolDetail.visibility = if (tool.detail.isBlank()) View.GONE else View.VISIBLE
            }
            is ErrorHolder -> holder.messageText.text = message.text
        }
    }

    private class UserHolder(view: View) : RecyclerView.ViewHolder(view) {
        val messageText: TextView = view.findViewById(R.id.messageText)
    }

    private class AssistantHolder(view: View) : RecyclerView.ViewHolder(view) {
        val messageText: TextView = view.findViewById(R.id.messageText)
    }

    private class ToolHolder(view: View) : RecyclerView.ViewHolder(view) {
        val toolDot: View = view.findViewById(R.id.toolDot)
        val toolName: TextView = view.findViewById(R.id.toolName)
        val toolState: TextView = view.findViewById(R.id.toolState)
        val toolDetail: TextView = view.findViewById(R.id.toolDetail)
    }

    private class ErrorHolder(view: View) : RecyclerView.ViewHolder(view) {
        val messageText: TextView = view.findViewById(R.id.messageText)
    }

    companion object {
        private const val TYPE_USER = 0
        private const val TYPE_ASSISTANT = 1
        private const val TYPE_TOOL = 2
        private const val TYPE_ERROR = 3

        private val DIFF = object : DiffUtil.ItemCallback<ChatMessage>() {
            override fun areItemsTheSame(oldItem: ChatMessage, newItem: ChatMessage): Boolean = oldItem.id == newItem.id
            override fun areContentsTheSame(oldItem: ChatMessage, newItem: ChatMessage): Boolean = oldItem == newItem
        }
    }
}
