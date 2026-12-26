package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "policy_rules")
data class PolicyRuleEntity(
    @PrimaryKey val toolName: String,
    val displayName: String,
    val description: String,
    val actionMode: PolicyActionMode = PolicyActionMode.ASK_HUMAN,
    val allowedPatternsJson: String = "[]",
    val maxCallsPerTurn: Int = 3,
    val requireSemanticJudge: Boolean = false,
)
