package com.example.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Functions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlinx.coroutines.delay

sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class BulletItem(val marker: String, val text: String) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data class CodeBlock(val language: String, val code: String, val isClosed: Boolean) : MarkdownBlock
    data class MathBlock(val latex: String) : MarkdownBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
}

object StreamingMarkdownParser {

    fun parse(markdown: String): List<MarkdownBlock> {
        if (markdown.isEmpty()) return emptyList()
        val lines = markdown.replace("\r\n", "\n").split('\n')
        val blocks = mutableListOf<MarkdownBlock>()
        var i = 0
        val paragraphBuffer = mutableListOf<String>()

        fun flushParagraph() {
            if (paragraphBuffer.isNotEmpty()) {
                val joined = paragraphBuffer.joinToString("\n").trim()
                if (joined.isNotEmpty()) {
                    blocks += MarkdownBlock.Paragraph(joined)
                }
                paragraphBuffer.clear()
            }
        }

        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()

            // Fenced code block (handles unclosed fences gracefully during streaming)
            if (trimmed.startsWith("```")) {
                flushParagraph()
                val language = trimmed.removePrefix("```").trim()
                val codeLines = mutableListOf<String>()
                var closed = false
                i++
                while (i < lines.size) {
                    if (lines[i].trim().startsWith("```")) {
                        closed = true
                        i++
                        break
                    }
                    codeLines += lines[i]
                    i++
                }
                blocks += MarkdownBlock.CodeBlock(
                    language = language,
                    code = codeLines.joinToString("\n"),
                    isClosed = closed,
                )
                continue
            }

            // Display LaTeX math block: $$ ... $$
            if (trimmed.startsWith("$$")) {
                flushParagraph()
                val singleLineInner = trimmed.removePrefix("$$")
                if (singleLineInner.endsWith("$$") && singleLineInner.length >= 2) {
                    val expr = singleLineInner.removeSuffix("$$").trim()
                    if (expr.isNotEmpty()) blocks += MarkdownBlock.MathBlock(expr)
                    i++
                } else {
                    val mathLines = mutableListOf<String>()
                    if (singleLineInner.isNotBlank()) mathLines += singleLineInner
                    i++
                    while (i < lines.size) {
                        val mTrim = lines[i].trim()
                        if (mTrim.endsWith("$$")) {
                            val before = mTrim.removeSuffix("$$").trim()
                            if (before.isNotEmpty()) mathLines += before
                            i++
                            break
                        }
                        mathLines += lines[i]
                        i++
                    }
                    blocks += MarkdownBlock.MathBlock(mathLines.joinToString("\n").trim())
                }
                continue
            }

            // Markdown table: header line followed by separator line with | and -
            if (trimmed.startsWith("|") && trimmed.contains("|") &&
                i + 1 < lines.size && isTableSeparator(lines[i + 1])
            ) {
                flushParagraph()
                val headers = splitTableRow(line)
                i += 2
                val rows = mutableListOf<List<String>>()
                while (i < lines.size) {
                    val rowTrim = lines[i].trim()
                    if (!rowTrim.startsWith("|") || !rowTrim.contains("|")) break
                    val cells = splitTableRow(lines[i])
                    if (cells.isNotEmpty()) rows += cells
                    i++
                }
                blocks += MarkdownBlock.Table(headers = headers, rows = rows)
                continue
            }

            // Blank line
            if (trimmed.isEmpty()) {
                flushParagraph()
                i++
                continue
            }

            // Heading (# .. ###)
            val headingMatch = HEADING_REGEX.find(trimmed)
            if (headingMatch != null) {
                flushParagraph()
                blocks += MarkdownBlock.Heading(
                    level = headingMatch.groupValues[1].length.coerceIn(1, 4),
                    text = headingMatch.groupValues[2].trim(),
                )
                i++
                continue
            }

            // Blockquote
            if (trimmed.startsWith(">")) {
                flushParagraph()
                val quoteLines = mutableListOf<String>()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    quoteLines += lines[i].trim().removePrefix(">").trim()
                    i++
                }
                blocks += MarkdownBlock.Quote(quoteLines.joinToString("\n"))
                continue
            }

            // Bullet or numbered list item
            val bulletMatch = BULLET_REGEX.find(trimmed)
            if (bulletMatch != null) {
                flushParagraph()
                blocks += MarkdownBlock.BulletItem(
                    marker = "•",
                    text = bulletMatch.groupValues[1].trim(),
                )
                i++
                continue
            }
            val orderedMatch = ORDERED_LIST_REGEX.find(trimmed)
            if (orderedMatch != null) {
                flushParagraph()
                blocks += MarkdownBlock.BulletItem(
                    marker = "${orderedMatch.groupValues[1]}.",
                    text = orderedMatch.groupValues[2].trim(),
                )
                i++
                continue
            }

            paragraphBuffer += line
            i++
        }

        flushParagraph()
        return blocks
    }

    private fun isTableSeparator(line: String): Boolean {
        val trimmed = line.trim().trim('|')
        if (trimmed.isEmpty()) return false
        return trimmed.split('|').all { cell ->
            val c = cell.trim()
            c.isNotEmpty() && c.all { it == '-' || it == ':' || it == ' ' } && c.contains('-')
        }
    }

    private fun splitTableRow(line: String): List<String> {
        return line.trim()
            .removePrefix("|")
            .removeSuffix("|")
            .split('|')
            .map { it.trim() }
    }

    fun renderLatexToUnicode(rawLatex: String): String {
        var result = rawLatex.trim()
        // Convert simple \frac{a}{b} -> (a)/(b)
        result = FRAC_REGEX.replace(result) { "(${it.groupValues[1]})/(${it.groupValues[2]})" }
        // Convert \sqrt{a} -> √(a)
        result = SQRT_REGEX.replace(result) { "√(${it.groupValues[1]})" }
        for ((cmd, sym) in LATEX_SYMBOLS) {
            result = result.replace(cmd, sym)
        }
        result = result.replace(Regex("""\^(\d)""")) { m ->
            SUPERSCRIPTS[m.groupValues[1].first()]?.toString() ?: m.value
        }
        result = result.replace(Regex("""_(\d)""")) { m ->
            SUBSCRIPTS[m.groupValues[1].first()]?.toString() ?: m.value
        }
        return result
            .replace("\\left", "")
            .replace("\\right", "")
            .replace("\\,", " ")
            .replace("\\;", " ")
            .replace("{", "")
            .replace("}", "")
            .trim()
    }

    private val HEADING_REGEX = Regex("""^(#{1,4})\s+(.+)$""")
    private val BULLET_REGEX = Regex("""^[-*+]\s+(.+)$""")
    private val ORDERED_LIST_REGEX = Regex("""^(\d+)\.\s+(.+)$""")
    private val FRAC_REGEX = Regex("""\\frac\{([^{}]+)\}\{([^{}]+)\}""")
    private val SQRT_REGEX = Regex("""\\sqrt\{([^{}]+)\}""")

    private val SUPERSCRIPTS = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
        '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
    )
    private val SUBSCRIPTS = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
        '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
    )

    private val LATEX_SYMBOLS = listOf(
        "\\sum" to "∑", "\\prod" to "∏", "\\int" to "∫", "\\partial" to "∂",
        "\\nabla" to "∇", "\\infty" to "∞", "\\approx" to "≈", "\\neq" to "≠",
        "\\leq" to "≤", "\\geq" to "≥", "\\le" to "≤", "\\ge" to "≥",
        "\\pm" to "±", "\\times" to "×", "\\cdot" to "·", "\\div" to "÷",
        "\\rightarrow" to "→", "\\to" to "→", "\\leftarrow" to "←",
        "\\Rightarrow" to "⇒", "\\forall" to "∀", "\\exists" to "∃",
        "\\in" to "∈", "\\notin" to "∉", "\\subset" to "⊂",
        "\\alpha" to "α", "\\beta" to "β", "\\gamma" to "γ", "\\delta" to "δ",
        "\\epsilon" to "ε", "\\theta" to "θ", "\\lambda" to "λ", "\\mu" to "μ",
        "\\pi" to "π", "\\sigma" to "σ", "\\phi" to "φ", "\\omega" to "ω",
        "\\Delta" to "Δ", "\\Sigma" to "Σ", "\\Omega" to "Ω", "\\Theta" to "Θ",
    )
}

@Composable
fun StreamingMarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    isStreaming: Boolean = false,
) {
    val blocks = remember(markdown) { StreamingMarkdownParser.parse(markdown) }
    val baseColor = MaterialTheme.colorScheme.onSurface
    val codeBg = MaterialTheme.colorScheme.surfaceContainerHighest
    val accent = MaterialTheme.colorScheme.primary

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Heading -> {
                    val style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    }
                    Text(
                        text = buildInlineAnnotatedString(block.text, baseColor, codeBg, accent),
                        style = style,
                        color = baseColor,
                    )
                }

                is MarkdownBlock.Paragraph -> {
                    Text(
                        text = buildInlineAnnotatedString(block.text, baseColor, codeBg, accent),
                        style = MaterialTheme.typography.bodyMedium,
                        color = baseColor,
                    )
                }

                is MarkdownBlock.BulletItem -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = block.marker,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = accent,
                        )
                        Text(
                            text = buildInlineAnnotatedString(block.text, baseColor, codeBg, accent),
                            style = MaterialTheme.typography.bodyMedium,
                            color = baseColor,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                is MarkdownBlock.Quote -> {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(modifier = Modifier.padding(10.dp)) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .background(accent, RoundedCornerShape(2.dp))
                                    .padding(vertical = 8.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = buildInlineAnnotatedString(block.text, baseColor, codeBg, accent),
                                style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                is MarkdownBlock.CodeBlock -> {
                    HighlightedCodeBlockCard(
                        language = block.language,
                        code = block.code,
                        isClosed = block.isClosed,
                    )
                }

                is MarkdownBlock.MathBlock -> {
                    MathBlockCard(latex = block.latex)
                }

                is MarkdownBlock.Table -> {
                    MarkdownTableCard(headers = block.headers, rows = block.rows)
                }
            }
        }
        if (isStreaming) {
            Text(
                text = "▍",
                style = MaterialTheme.typography.bodyMedium,
                color = accent,
            )
        }
    }
}

@Composable
private fun HighlightedCodeBlockCard(
    language: String,
    code: String,
    isClosed: Boolean,
) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    val darkScheme = MaterialTheme.colorScheme.background.red < 0.5f

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_800)
            copied = false
        }
    }

    val highlighted = remember(code, language, darkScheme) {
        highlightSyntax(code = code, language = language, isDark = darkScheme)
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (darkScheme) Color(0xFF0E1117) else Color(0xFFF3F5F9),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().testTag("code_block_card"),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = (language.ifBlank { "code" }).uppercase() + if (!isClosed) " · streaming" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                IconButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Code block", code))
                        copied = true
                    },
                    modifier = Modifier.testTag("copy_code_button"),
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                        contentDescription = if (copied) "Copied code" else "Copy code block",
                        tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(12.dp),
            ) {
                Text(
                    text = highlighted,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                )
            }
        }
    }
}

@Composable
private fun MathBlockCard(latex: String) {
    val rendered = remember(latex) { StreamingMarkdownParser.renderLatexToUnicode(latex) }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().testTag("math_block_card"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Functions,
                contentDescription = "LaTeX math expression",
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = rendered,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun MarkdownTableCard(
    headers: List<String>,
    rows: List<List<String>>,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().testTag("markdown_table_card"),
    ) {
        Column(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .width(IntrinsicSize.Max),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                headers.forEach { h ->
                    Text(
                        text = h,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .widthIn(min = 96.dp, max = 200.dp)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            rows.forEachIndexed { idx, row ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            if (idx % 2 == 1) {
                                MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.4f)
                            } else {
                                Color.Transparent
                            },
                        ),
                ) {
                    headers.indices.forEach { colIdx ->
                        Text(
                            text = row.getOrNull(colIdx).orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .widthIn(min = 96.dp, max = 200.dp)
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun buildInlineAnnotatedString(
    raw: String,
    baseColor: Color,
    codeBg: Color,
    accent: Color,
): AnnotatedString {
    return buildAnnotatedString {
        var i = 0
        while (i < raw.length) {
            when {
                raw.startsWith("**", i) -> {
                    val end = raw.indexOf("**", i + 2)
                    if (end > i + 2) {
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = baseColor)) {
                            append(raw.substring(i + 2, end))
                        }
                        i = end + 2
                    } else {
                        append("**"); i += 2
                    }
                }

                raw[i] == '`' -> {
                    val end = raw.indexOf('`', i + 1)
                    if (end > i + 1) {
                        withStyle(
                            SpanStyle(
                                fontFamily = JetBrainsMonoFontFamily,
                                background = codeBg,
                                color = accent,
                                fontSize = 12.sp,
                            ),
                        ) {
                            append(" ${raw.substring(i + 1, end)} ")
                        }
                        i = end + 1
                    } else {
                        append('`'); i++
                    }
                }

                raw[i] == '$' && (i == 0 || raw[i - 1] != '\\') -> {
                    val end = raw.indexOf('$', i + 1)
                    if (end > i + 1 && !raw.substring(i + 1, end).contains('\n')) {
                        val rendered = StreamingMarkdownParser.renderLatexToUnicode(raw.substring(i + 1, end))
                        withStyle(
                            SpanStyle(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontStyle = FontStyle.Italic,
                                color = accent,
                            ),
                        ) {
                            append(rendered)
                        }
                        i = end + 1
                    } else {
                        append('$'); i++
                    }
                }

                raw[i] == '*' && (i + 1 < raw.length && raw[i + 1] != ' ') -> {
                    val end = raw.indexOf('*', i + 1)
                    if (end > i + 1) {
                        withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                            append(raw.substring(i + 1, end))
                        }
                        i = end + 1
                    } else {
                        append('*'); i++
                    }
                }

                else -> {
                    append(raw[i])
                    i++
                }
            }
        }
    }
}

private val CODE_KEYWORDS = setOf(
    "fun", "val", "var", "class", "object", "interface", "data", "sealed", "enum",
    "if", "else", "when", "for", "while", "return", "try", "catch", "finally",
    "import", "package", "private", "public", "internal", "suspend", "override",
    "def", "async", "await", "lambda", "from", "with", "as", "in", "is", "not", "and", "or",
    "const", "let", "function", "export", "true", "false", "null", "None", "True", "False",
    "SELECT", "FROM", "WHERE", "INSERT", "UPDATE", "DELETE", "CREATE", "TABLE",
)

private val TOKEN_REGEX = Regex(
    """(//[^\n]*|#[^\n]*|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\b\d+(?:\.\d+)?\b|@[A-Za-z_]\w*|\b[A-Za-z_]\w*\b)""",
)

private fun highlightSyntax(code: String, language: String, isDark: Boolean): AnnotatedString {
    val defaultColor = if (isDark) Color(0xFFE6EDF3) else Color(0xFF1F2328)
    val keywordColor = if (isDark) Color(0xFFFF7B72) else Color(0xFFCF222E)
    val stringColor = if (isDark) Color(0xFFA5D6FF) else Color(0xFF0A3069)
    val commentColor = if (isDark) Color(0xFF8B949E) else Color(0xFF6E7781)
    val numberColor = if (isDark) Color(0xFF79C0FF) else Color(0xFF0550AE)
    val annotationColor = if (isDark) Color(0xFFD2A8FF) else Color(0xFF8250DF)
    val isHashCommentLang = language.lowercase() in setOf("python", "py", "bash", "sh", "yaml", "yml")

    return buildAnnotatedString {
        var cursor = 0
        for (match in TOKEN_REGEX.findAll(code)) {
            if (match.range.first > cursor) {
                withStyle(SpanStyle(color = defaultColor)) {
                    append(code.substring(cursor, match.range.first))
                }
            }
            val token = match.value
            val color = when {
                token.startsWith("//") -> commentColor
                token.startsWith("#") && isHashCommentLang -> commentColor
                token.startsWith("\"") || token.startsWith("'") -> stringColor
                token.startsWith("@") -> annotationColor
                token[0].isDigit() -> numberColor
                token in CODE_KEYWORDS -> keywordColor
                else -> defaultColor
            }
            withStyle(SpanStyle(color = color, fontWeight = if (color == keywordColor) FontWeight.SemiBold else FontWeight.Normal)) {
                append(token)
            }
            cursor = match.range.last + 1
        }
        if (cursor < code.length) {
            withStyle(SpanStyle(color = defaultColor)) {
                append(code.substring(cursor))
            }
        }
    }
}
