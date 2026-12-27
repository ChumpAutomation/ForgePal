package com.chumpautomation.forgepal.theforge.faq

data class FaqEntry(
    val id: String,
    val sectionId: String,
    val question: String,
    val bodyMarkdown: String,
    val codeBlocks: List<String>,
    val tags: List<String>,
)

data class FaqSection(
    val id: String,
    val title: String,
    val entries: List<FaqEntry>,
)

object ForgeFaqEntryPoint {
    const val ROUTE = "forge_faq"
    const val ARG_SECTION = "section"

    fun routeFor(sectionId: String? = null): String =
        if (sectionId.isNullOrBlank()) {
            ROUTE
        } else {
            "$ROUTE?$ARG_SECTION=$sectionId"
        }
}

object ForgeFaqParser {
    private val SECTION_HEADER = Regex("^##\\s+\\[([a-z0-9-]+)\\]\\s+(.+)$")
    private val ENTRY_HEADER = Regex("^###\\s+Q:\\s+(.+)$")

    fun parse(markdown: String): List<FaqSection> {
        val sections = mutableListOf<FaqSection>()
        var currentSectionId: String? = null
        var currentSectionTitle = ""
        val currentEntries = mutableListOf<FaqEntry>()

        var currentQuestion: String? = null
        val currentTags = mutableListOf<String>()
        val bodyLines = mutableListOf<String>()
        val codeBlocks = mutableListOf<String>()
        var inCodeBlock = false
        val codeBuf = StringBuilder()

        fun flushEntry() {
            val q = currentQuestion ?: return
            val secId = currentSectionId ?: return
            val entryIdx = currentEntries.size + 1
            currentEntries += FaqEntry(
                id = "${secId}_$entryIdx",
                sectionId = secId,
                question = q.trim(),
                bodyMarkdown = bodyLines.joinToString("\n").trim(),
                codeBlocks = codeBlocks.toList(),
                tags = currentTags.toList(),
            )
            currentQuestion = null
            currentTags.clear()
            bodyLines.clear()
            codeBlocks.clear()
        }

        fun flushSection() {
            flushEntry()
            val secId = currentSectionId ?: return
            sections += FaqSection(
                id = secId,
                title = currentSectionTitle.trim(),
                entries = currentEntries.toList(),
            )
            currentEntries.clear()
        }

        for (rawLine in markdown.lines()) {
            val line = rawLine.trimEnd()
            if (inCodeBlock) {
                if (line.trim().startsWith("```")) {
                    codeBlocks += codeBuf.toString().trimEnd()
                    codeBuf.clear()
                    inCodeBlock = false
                } else {
                    codeBuf.appendLine(rawLine)
                }
                continue
            }

            if (line.trim().startsWith("```")) {
                inCodeBlock = true
                codeBuf.clear()
                continue
            }

            val secMatch = SECTION_HEADER.matchEntire(line)
            if (secMatch != null) {
                flushSection()
                currentSectionId = secMatch.groupValues[1]
                currentSectionTitle = secMatch.groupValues[2]
                continue
            }

            val entryMatch = ENTRY_HEADER.matchEntire(line)
            if (entryMatch != null) {
                flushEntry()
                currentQuestion = entryMatch.groupValues[1]
                continue
            }

            if (currentQuestion != null) {
                if (line.startsWith("tags:", ignoreCase = true) && bodyLines.isEmpty()) {
                    line.substringAfter(":").split(',')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .let(currentTags::addAll)
                } else {
                    bodyLines += line
                }
            }
        }
        flushSection()
        return sections
    }

    fun filter(
        sections: List<FaqSection>,
        query: String,
        selectedSectionId: String? = null,
    ): List<FaqSection> {
        val q = query.trim().lowercase()
        return sections
            .filter { selectedSectionId == null || it.id == selectedSectionId }
            .mapNotNull { section ->
                if (q.isEmpty()) {
                    section
                } else {
                    val matching = section.entries.filter { entry ->
                        entry.question.lowercase().contains(q) ||
                            entry.bodyMarkdown.lowercase().contains(q) ||
                            entry.tags.any { it.lowercase().contains(q) } ||
                            entry.codeBlocks.any { it.lowercase().contains(q) } ||
                            section.title.lowercase().contains(q)
                    }
                    if (matching.isEmpty()) null else section.copy(entries = matching)
                }
            }
    }
}
