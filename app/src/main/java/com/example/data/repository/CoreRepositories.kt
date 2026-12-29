package com.example.data.repository

import com.example.core.security.AuditHashChain
import com.example.data.local.dao.AuditLogDao
import com.example.data.local.dao.ChatDao
import com.example.data.local.dao.PersonaDao
import com.example.data.local.entity.AuditLogEntity
import com.example.data.local.entity.ChatMessageEntity
import com.example.data.local.entity.ChatSessionEntity
import com.example.data.local.entity.GovernanceMode
import com.example.data.local.entity.InferenceProvider
import com.example.data.local.entity.PersonaEntity
import com.example.data.local.entity.PolicyDecision
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class PersonaRepository(
    private val personaDao: PersonaDao,
) {
    val personas: Flow<List<PersonaEntity>> = personaDao.observeAllPersonas()

    suspend fun ensureDefaultPersonasSeeded() {
        personaDao.insertAllIgnore(DEFAULT_PERSONAS)
        personaDao.clearAllModelBindings()
    }

    suspend fun upsertPersona(persona: PersonaEntity) {
        personaDao.upsertPersona(persona)
    }

    suspend fun deletePersona(id: String) {
        personaDao.deletePersonaById(id)
    }

    companion object {
        val DEFAULT_PERSONAS = listOf(
            PersonaEntity(
                id = "persona-offline-general",
                name = "Forge Core",
                systemPrompt = "You are ForgePal, a concise offline-first assistant. Prioritize factual accuracy, local privacy, and explicit uncertainty.",
                preferredProvider = InferenceProvider.LOCAL,
                modelId = null,
                temperature = 0.6f,
                governanceMode = GovernanceMode.OFF,
            ),
            PersonaEntity(
                id = "persona-strict-governor",
                name = "Strict Tool Guard",
                systemPrompt = "Operate with deterministic tool arguments. Request explicit user approval before any side-effecting action.",
                preferredProvider = InferenceProvider.LOCAL,
                modelId = null,
                temperature = 0.2f,
                governanceMode = GovernanceMode.STRICT,
                isAirGapped = true,
            ),
            PersonaEntity(
                id = "persona-code-architect",
                name = "Code Architect",
                systemPrompt = "Provide minimal, production-grade Kotlin and architecture solutions without fluff.",
                preferredProvider = InferenceProvider.LOCAL,
                modelId = null,
                temperature = 0.3f,
                governanceMode = GovernanceMode.CUSTOM,
            ),
        )
    }
}

class ChatRepository(
    private val chatDao: ChatDao,
) {
    val sessions: Flow<List<ChatSessionEntity>> = chatDao.observeSessions()

    fun observeMessages(sessionId: String): Flow<List<ChatMessageEntity>> =
        chatDao.observeMessages(sessionId)

    suspend fun createOrUpdateSession(session: ChatSessionEntity) {
        val insertedId = chatDao.insertSessionIgnore(session)
        if (insertedId == -1L) {
            chatDao.updateSessionMeta(
                id = session.id,
                title = session.title,
                personaId = session.personaId,
                updatedAt = session.updatedAt,
            )
        }
    }

    suspend fun appendMessage(message: ChatMessageEntity): Long {
        val id = chatDao.insertMessage(message)
        chatDao.touchSession(message.sessionId, message.createdAt)
        return id
    }

    suspend fun deleteSession(sessionId: String) {
        chatDao.deleteSession(sessionId)
    }
}

class AuditLogRepository(
    private val auditLogDao: AuditLogDao,
) {
    private val appendMutex = Mutex()

    val logs: Flow<List<AuditLogEntity>> = auditLogDao.observeAllLogs()

    fun observeSessionLogs(sessionId: String): Flow<List<AuditLogEntity>> =
        auditLogDao.observeLogsForSession(sessionId)

    suspend fun appendEntry(
        sessionId: String,
        toolName: String,
        argumentsJson: String,
        policyDecision: PolicyDecision,
        userApproved: Boolean?,
    ): AuditLogEntity = appendMutex.withLock {
        val timestamp = System.currentTimeMillis()
        val previousHash = auditLogDao.getLatestLog()?.entryHash ?: AuditHashChain.GENESIS_HASH
        val entryHash = AuditHashChain.computeEntryHash(
            timestamp = timestamp,
            previousHash = previousHash,
            sessionId = sessionId,
            toolName = toolName,
            argumentsJson = argumentsJson,
            policyDecision = policyDecision,
            userApproved = userApproved,
        )
        val entry = AuditLogEntity(
            timestamp = timestamp,
            previousHash = previousHash,
            entryHash = entryHash,
            sessionId = sessionId,
            toolName = toolName,
            argumentsJson = argumentsJson,
            policyDecision = policyDecision,
            userApproved = userApproved,
        )
        val id = auditLogDao.insertLog(entry)
        entry.copy(id = id)
    }

    suspend fun verifyIntegrity(): ChainVerificationReport {
        val entries = auditLogDao.getAllLogsAscending()
        val isValid = AuditHashChain.verifyChain(entries)
        return ChainVerificationReport(
            totalEntries = entries.size,
            isValid = isValid,
            headHash = entries.lastOrNull()?.entryHash ?: AuditHashChain.GENESIS_HASH,
        )
    }

    data class ChainVerificationReport(
        val totalEntries: Int,
        val isValid: Boolean,
        val headHash: String,
    )
}
