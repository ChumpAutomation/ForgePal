package com.example.data.local.entity

enum class ModelStatus {
    NOT_DOWNLOADED,
    DOWNLOADING,
    PAUSED,
    READY,
    CORRUPT,
}

enum class InferenceProvider {
    LOCAL,
    CLOUD,
}

enum class GovernanceMode {
    OFF,
    STRICT,
    CUSTOM,
}

enum class MessageRole {
    SYSTEM,
    USER,
    ASSISTANT,
    TOOL,
}

enum class GovernanceStatus {
    BYPASSED,
    ALLOWED,
    PENDING_APPROVAL,
    APPROVED,
    DENIED,
}

enum class PolicyDecision {
    ALLOW,
    REQUIRE_APPROVAL,
    BLOCK,
}

enum class PolicyActionMode {
    AUTO_ALLOW,
    ASK_HUMAN,
    BLOCK,
}
