package tools.rea.android

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import androidx.core.content.ContextCompat

object MarkdownRenderer {
    private val fence = Regex("^\\s*```\\s*(\\S*)\\s*$")
    private val heading = Regex("^\\s{0,3}(#{1,6})\\s+(.*?)\\s*#*\\s*$")
    private val bullet = Regex("^(\\s*)[-*+]\\s+(.*)$")
    private val ordered = Regex("^(\\s*)(\\d+)[.)]\\s+(.*)$")
    private val rule = Regex("^\\s{0,3}([-*_])\\s*(\\1\\s*){2,}$")
    private val blockquote = Regex("^\\s{0,3}>\\s?(.*)$")
    private val tableDivider = Regex("^\\s*\\|?[\\s:|-]+\\|[\\s:|-]*$")
    private val inlinePattern = Regex(
        "`([^`\\n]+)`|\\*\\*(.+?)\\*\\*|__(.+?)__|\\[([^\\]\\n]+)]\\(([^)\\s]+)\\)|\\*(?!\\s)([^*\\n]+?)(?<!\\s)\\*|(?<![\\w])_(?!\\s)([^_\\n]+?)(?<!\\s)_(?![\\w])",
    )
    private val keywordPattern = Regex(
        "\\b(fun|val|var|class|object|interface|data|sealed|enum|return|if|else|when|for|while|do|import|package|public|private|protected|internal|override|suspend|const|let|function|async|await|export|default|def|from|lambda|fn|struct|impl|pub|use|mod|match|new|this|super|true|false|null|None|True|False|and|or|not|in|is|as|try|catch|finally|throw|throws|switch|case|break|continue|void|int|long|float|double|boolean|char|byte|string|String|Int|Boolean|Unit)\\b",
    )
    private val stringPattern = Regex("\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*'")
    private val numberPattern = Regex("\\b(?:0x[0-9a-fA-F]+|\\d+(?:\\.\\d+)?)\\b")
    private val commentLinePattern = Regex("^\\s*(?://|#|;|--).*$", RegexOption.MULTILINE)

    fun render(context: Context, source: String): CharSequence {
        val normalized = source.replace("\r\n", "\n").replace('\r', '\n')
        if (normalized.isBlank()) return ""
        val accent = ContextCompat.getColor(context, R.color.rea_accent)
        val textColor = ContextCompat.getColor(context, R.color.rea_text)
        val muted = ContextCompat.getColor(context, R.color.rea_text_muted)
        val codeBg = ContextCompat.getColor(context, R.color.rea_code_bg)
        val out = SpannableStringBuilder()
        val lines = normalized.split('\n')
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val fenceMatch = fence.matchEntire(line)
            if (fenceMatch != null) {
                val code = StringBuilder()
                i++
                while (i < lines.size && fence.matchEntire(lines[i]) == null) {
                    if (code.isNotEmpty()) code.append('\n')
                    code.append(lines[i])
                    i++
                }
                if (i < lines.size) i++
                if (code.isNotBlank()) {
                    if (out.isNotEmpty()) {
                        ensureLineBreak(out)
                        if (!endsWithBlankLine(out)) out.append('\n')
                    }
                    appendCodeBlock(out, code.toString(), codeBg)
                    ensureLineBreak(out)
                }
                continue
            }
            if (line.isBlank()) {
                appendBlankLine(out)
                i++
                continue
            }
            if (rule.matches(line)) {
                ensureLineBreak(out)
                val start = out.length
                out.append("────────────────────")
                out.setSpan(ForegroundColorSpan(muted), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.append('\n')
                i++
                continue
            }
            val headingMatch = heading.matchEntire(line)
            if (headingMatch != null) {
                ensureLineBreak(out)
                val level = headingMatch.groupValues[1].length
                val title = headingMatch.groupValues[2].trim()
                val start = out.length
                out.append(title)
                val end = out.length
                if (end > start) {
                    out.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(ForegroundColorSpan(textColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    val scale = when (level) {
                        1 -> 1.3f
                        2 -> 1.22f
                        3 -> 1.12f
                        else -> 1.05f
                    }
                    out.setSpan(RelativeSizeSpan(scale), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                out.append('\n')
                i++
                continue
            }
            if (tableDivider.matches(line) && line.contains('-') && line.contains('|')) {
                i++
                continue
            }
            val quoteMatch = blockquote.matchEntire(line)
            if (quoteMatch != null) {
                ensureLineBreak(out)
                val barStart = out.length
                out.append("│ ")
                out.setSpan(ForegroundColorSpan(muted), barStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val contentStart = out.length
                out.append(inline(context, quoteMatch.groupValues[1], textColor, muted, accent, codeBg))
                if (out.length > contentStart) {
                    out.setSpan(ForegroundColorSpan(muted), contentStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                out.append('\n')
                i++
                continue
            }
            val bulletMatch = bullet.matchEntire(line)
            if (bulletMatch != null) {
                ensureLineBreak(out)
                val indent = "  ".repeat(bulletMatch.groupValues[1].length / 2)
                out.append(indent)
                val markerStart = out.length
                out.append("• ")
                out.setSpan(ForegroundColorSpan(accent), markerStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.append(inline(context, bulletMatch.groupValues[2], textColor, muted, accent, codeBg))
                out.append('\n')
                i++
                continue
            }
            val orderedMatch = ordered.matchEntire(line)
            if (orderedMatch != null) {
                ensureLineBreak(out)
                val indent = "  ".repeat(orderedMatch.groupValues[1].length / 2)
                out.append(indent)
                out.append(orderedMatch.groupValues[2]).append(". ")
                out.append(inline(context, orderedMatch.groupValues[3], textColor, muted, accent, codeBg))
                out.append('\n')
                i++
                continue
            }
            ensureLineBreak(out)
            out.append(inline(context, line, textColor, muted, accent, codeBg))
            out.append('\n')
            i++
        }
        while (out.isNotEmpty() && out[out.length - 1] == '\n') out.delete(out.length - 1, out.length)
        return out
    }

    private fun ensureLineBreak(out: SpannableStringBuilder) {
        if (out.isNotEmpty() && out[out.length - 1] != '\n') out.append('\n')
    }

    private fun endsWithBlankLine(out: SpannableStringBuilder): Boolean =
        out.length >= 2 && out[out.length - 1] == '\n' && out[out.length - 2] == '\n'

    private fun appendBlankLine(out: SpannableStringBuilder) {
        if (out.isEmpty()) return
        if (endsWithBlankLine(out)) return
        ensureLineBreak(out)
        out.append('\n')
    }

    private fun appendCodeBlock(out: SpannableStringBuilder, code: String, codeBg: Int) {
        val trimmed = code.trimEnd('\n')
        if (trimmed.isEmpty()) return
        val base = SpannableStringBuilder(trimmed)
        base.setSpan(BackgroundColorSpan(codeBg), 0, base.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        base.setSpan(ForegroundColorSpan(Color.parseColor("#D7E5FF")), 0, base.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        base.setSpan(TypefaceSpan("monospace"), 0, base.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        for (match in keywordPattern.findAll(trimmed)) {
            base.setSpan(
                ForegroundColorSpan(Color.parseColor("#C792EA")),
                match.range.first,
                match.range.last + 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        for (match in stringPattern.findAll(trimmed)) {
            base.setSpan(
                ForegroundColorSpan(Color.parseColor("#A5D6A7")),
                match.range.first,
                match.range.last + 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        for (match in numberPattern.findAll(trimmed)) {
            base.setSpan(
                ForegroundColorSpan(Color.parseColor("#F6C453")),
                match.range.first,
                match.range.last + 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        for (match in commentLinePattern.findAll(trimmed)) {
            base.setSpan(
                ForegroundColorSpan(Color.parseColor("#7F93B0")),
                match.range.first,
                match.range.last + 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        out.append(base)
    }

    private fun inline(
        context: Context,
        text: String,
        textColor: Int,
        muted: Int,
        accent: Int,
        codeBg: Int,
    ): CharSequence {
        val out = SpannableStringBuilder()
        var last = 0
        for (match in inlinePattern.findAll(text)) {
            if (match.range.first > last) out.append(text, last, match.range.first)
            val value = match.value
            val groups = match.groupValues
            when {
                value.startsWith("`") -> appendStyled(
                    out,
                    groups[1],
                    bg = codeBg,
                    color = Color.parseColor("#FFD8A8"),
                    monospace = true,
                )
                value.startsWith("**") -> appendStyled(out, groups[2], color = textColor, monospace = false, bold = true)
                value.startsWith("__") -> appendStyled(out, groups[3], color = textColor, monospace = false, bold = true)
                value.startsWith("[") -> {
                    val label = groups[4]
                    val url = groups[5]
                    val start = out.length
                    out.append(label)
                    if (out.length > start) {
                        out.setSpan(ForegroundColorSpan(accent), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        out.setSpan(UnderlineSpan(), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    if (url.isNotEmpty() && url != label) {
                        val urlStart = out.length
                        out.append(" (").append(url).append(")")
                        out.setSpan(ForegroundColorSpan(muted), urlStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        out.setSpan(RelativeSizeSpan(0.88f), urlStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                value.startsWith("*") -> appendStyled(out, groups[6], color = textColor, monospace = false, italic = true)
                else -> appendStyled(out, groups[7], color = textColor, monospace = false, italic = true)
            }
            last = match.range.last + 1
        }
        if (last < text.length) out.append(text, last, text.length)
        return out
    }

    private fun appendStyled(
        out: SpannableStringBuilder,
        content: String,
        color: Int,
        monospace: Boolean,
        bg: Int? = null,
        bold: Boolean = false,
        italic: Boolean = false,
    ) {
        if (content.isEmpty()) return
        val start = out.length
        out.append(content)
        val end = out.length
        out.setSpan(ForegroundColorSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (bg != null) {
            out.setSpan(BackgroundColorSpan(bg), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (monospace) {
            out.setSpan(TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (bold) {
            out.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (italic) {
            out.setSpan(StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}
