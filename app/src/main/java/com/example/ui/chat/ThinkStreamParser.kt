package com.example.ui.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

enum class ThinkStreamPhase {
    NORMAL,
    THINKING,
}

data class ThinkStreamState(
    val reasoningText: String = "",
    val visibleAnswer: String = "",
    val phase: ThinkStreamPhase = ThinkStreamPhase.NORMAL,
    val thinkDepth: Int = 0,
    val pendingTagBuffer: String = "",
    val hasReasoning: Boolean = false,
    val isUnclosedAtEnd: Boolean = false,
    val trimNextVisibleLeadingNewlines: Boolean = false,
)

/**
 * Deterministic streaming reducer separating `<think>...</think>` reasoning spans
 * from user-facing assistant text across arbitrary token chunk boundaries.
 */
object ThinkStreamReducer {
    const val OPEN_TAG = "<think>"
    const val CLOSE_TAG = "</think>"

    private val RAW_TAG_REGEX = Regex("</?think>", RegexOption.IGNORE_CASE)

    fun initialState(): ThinkStreamState = ThinkStreamState()

    fun reduce(state: ThinkStreamState, chunk: String): ThinkStreamState {
        if (chunk.isEmpty() && state.pendingTagBuffer.isEmpty()) return state

        val input = state.pendingTagBuffer + chunk
        val visibleBuf = StringBuilder(state.visibleAnswer)
        val reasoningBuf = StringBuilder(state.reasoningText)
        var depth = state.thinkDepth.coerceAtLeast(if (state.phase == ThinkStreamPhase.THINKING) 1 else 0)
        var phase = if (depth > 0) ThinkStreamPhase.THINKING else ThinkStreamPhase.NORMAL
        var hasReasoning = state.hasReasoning
        var trimLeadingNewlines = state.trimNextVisibleLeadingNewlines
        var pending = ""
        var pos = 0

        fun emitVisibleChar(ch: Char) {
            if (trimLeadingNewlines && visibleBuf.isEmpty() && (ch == '\r' || ch == '\n')) {
                return
            }
            trimLeadingNewlines = false
            visibleBuf.append(ch)
        }

        while (pos < input.length) {
            val nextLt = input.indexOf('<', startIndex = pos)
            if (nextLt == -1) {
                if (phase == ThinkStreamPhase.THINKING) {
                    reasoningBuf.append(input, pos, input.length)
                } else {
                    for (i in pos until input.length) {
                        emitVisibleChar(input[i])
                    }
                }
                break
            }

            if (nextLt > pos) {
                if (phase == ThinkStreamPhase.THINKING) {
                    reasoningBuf.append(input, pos, nextLt)
                } else {
                    for (i in pos until nextLt) {
                        emitVisibleChar(input[i])
                    }
                }
                pos = nextLt
            }

            val remaining = input.substring(pos)
            when (phase) {
                ThinkStreamPhase.NORMAL -> {
                    when {
                        remaining.startsWith(OPEN_TAG, ignoreCase = true) -> {
                            depth = 1
                            phase = ThinkStreamPhase.THINKING
                            hasReasoning = true
                            if (reasoningBuf.isNotEmpty()) {
                                reasoningBuf.append("\n\n")
                            }
                            pos += OPEN_TAG.length
                        }
                        remaining.startsWith(CLOSE_TAG, ignoreCase = true) -> {
                            // Stray closing tag in normal output; consume silently.
                            pos += CLOSE_TAG.length
                        }
                        isStrictPrefixOfTag(remaining, OPEN_TAG) ||
                            isStrictPrefixOfTag(remaining, CLOSE_TAG) -> {
                            pending = remaining
                            break
                        }
                        else -> {
                            emitVisibleChar('<')
                            pos += 1
                        }
                    }
                }

                ThinkStreamPhase.THINKING -> {
                    when {
                        remaining.startsWith(CLOSE_TAG, ignoreCase = true) -> {
                            depth = (depth - 1).coerceAtLeast(0)
                            if (depth == 0) {
                                phase = ThinkStreamPhase.NORMAL
                                trimLeadingNewlines = visibleBuf.isEmpty()
                            }
                            pos += CLOSE_TAG.length
                        }
                        remaining.startsWith(OPEN_TAG, ignoreCase = true) -> {
                            // Nested open tag; increment depth so inner </think> does not leak tail reasoning.
                            depth += 1
                            pos += OPEN_TAG.length
                        }
                        isStrictPrefixOfTag(remaining, CLOSE_TAG) ||
                            isStrictPrefixOfTag(remaining, OPEN_TAG) -> {
                            pending = remaining
                            break
                        }
                        else -> {
                            reasoningBuf.append('<')
                            pos += 1
                        }
                    }
                }
            }
        }

        return state.copy(
            reasoningText = reasoningBuf.toString(),
            visibleAnswer = visibleBuf.toString(),
            phase = phase,
            thinkDepth = depth,
            pendingTagBuffer = pending,
            hasReasoning = hasReasoning,
            trimNextVisibleLeadingNewlines = trimLeadingNewlines,
        )
    }

    /**
     * Appends trusted UI/governance text directly to visible output without scanning `<think>` tags,
     * flushing any partial pending buffer safely first so untrusted tool output cannot flip phase.
     */
    fun appendRawVisible(state: ThinkStreamState, literal: String): ThinkStreamState {
        val flushed = if (state.pendingTagBuffer.isNotEmpty()) {
            val isFullTag = state.pendingTagBuffer.equals(OPEN_TAG, ignoreCase = true) ||
                state.pendingTagBuffer.equals(CLOSE_TAG, ignoreCase = true)
            if (isFullTag) {
                state.copy(pendingTagBuffer = "")
            } else if (state.phase == ThinkStreamPhase.THINKING) {
                state.copy(
                    reasoningText = state.reasoningText + state.pendingTagBuffer,
                    pendingTagBuffer = "",
                )
            } else {
                state.copy(
                    visibleAnswer = state.visibleAnswer + state.pendingTagBuffer,
                    pendingTagBuffer = "",
                )
            }
        } else {
            state
        }
        val cleanLiteral = stripRawThinkTags(literal)
        return flushed.copy(
            visibleAnswer = flushed.visibleAnswer + cleanLiteral,
            phase = ThinkStreamPhase.NORMAL,
            thinkDepth = 0,
            trimNextVisibleLeadingNewlines = false,
        )
    }

    fun finalize(state: ThinkStreamState): ThinkStreamState {
        val visibleBuf = StringBuilder(state.visibleAnswer)
        val reasoningBuf = StringBuilder(state.reasoningText)
        val leftover = state.pendingTagBuffer
        var trimLeadingNewlines = state.trimNextVisibleLeadingNewlines

        if (leftover.isNotEmpty() &&
            !leftover.equals(OPEN_TAG, ignoreCase = true) &&
            !leftover.equals(CLOSE_TAG, ignoreCase = true)
        ) {
            if (state.phase == ThinkStreamPhase.THINKING) {
                reasoningBuf.append(leftover)
            } else {
                for (ch in leftover) {
                    if (trimLeadingNewlines && visibleBuf.isEmpty() && (ch == '\r' || ch == '\n')) {
                        continue
                    }
                    trimLeadingNewlines = false
                    visibleBuf.append(ch)
                }
            }
        }

        val unclosed = state.isUnclosedAtEnd || state.phase == ThinkStreamPhase.THINKING || state.thinkDepth > 0
        return state.copy(
            reasoningText = reasoningBuf.toString(),
            visibleAnswer = visibleBuf.toString(),
            phase = ThinkStreamPhase.NORMAL,
            thinkDepth = 0,
            pendingTagBuffer = "",
            hasReasoning = state.hasReasoning || reasoningBuf.isNotEmpty(),
            isUnclosedAtEnd = unclosed,
            trimNextVisibleLeadingNewlines = trimLeadingNewlines,
        )
    }

    fun parseComplete(raw: String): ThinkStreamState =
        finalize(reduce(initialState(), raw))

    fun stripRawThinkTags(text: String): String =
        text.replace(RAW_TAG_REGEX, "")

    private fun isStrictPrefixOfTag(candidate: String, tag: String): Boolean =
        candidate.length < tag.length && tag.startsWith(candidate, ignoreCase = true)
}

object AssistantMessageMetadata {
    private val json = Json { ignoreUnknownKeys = true }

    data class ReasoningMetadata(
        val reasoning: String,
        val isUnclosed: Boolean = false,
    )

    fun encodeReasoning(reasoning: String, isUnclosed: Boolean = false): String? {
        val trimmed = reasoning.trim()
        if (trimmed.isEmpty()) return null
        return buildJsonObject {
            put("reasoning", trimmed)
            put("reasoningUnclosed", isUnclosed)
        }.toString()
    }

    fun decodeReasoning(rawJson: String?): ReasoningMetadata? {
        if (rawJson.isNullOrBlank()) return null
        return runCatching {
            val obj = json.parseToJsonElement(rawJson).jsonObject
            val reasoning = obj["reasoning"]?.jsonPrimitive?.content.orEmpty().trim()
            if (reasoning.isEmpty()) return null
            val unclosed = obj["reasoningUnclosed"]?.jsonPrimitive?.booleanOrNull ?: false
            ReasoningMetadata(reasoning = reasoning, isUnclosed = unclosed)
        }.getOrNull()
    }
}
