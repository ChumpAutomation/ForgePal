package com.example.data.local

import androidx.room.TypeConverter
import com.example.data.local.entity.GovernanceMode
import com.example.data.local.entity.GovernanceStatus
import com.example.data.local.entity.InferenceProvider
import com.example.data.local.entity.MessageRole
import com.example.data.local.entity.ModelStatus
import com.example.data.local.entity.PolicyActionMode
import com.example.data.local.entity.PolicyDecision

class ForgePalConverters {
    @TypeConverter
    fun fromModelStatus(value: ModelStatus): String = value.name

    @TypeConverter
    fun toModelStatus(value: String): ModelStatus =
        runCatching { ModelStatus.valueOf(value) }.getOrDefault(ModelStatus.NOT_DOWNLOADED)

    @TypeConverter
    fun fromInferenceProvider(value: InferenceProvider): String = value.name

    @TypeConverter
    fun toInferenceProvider(value: String): InferenceProvider =
        runCatching { InferenceProvider.valueOf(value) }.getOrDefault(InferenceProvider.LOCAL)

    @TypeConverter
    fun fromGovernanceMode(value: GovernanceMode): String = value.name

    @TypeConverter
    fun toGovernanceMode(value: String): GovernanceMode =
        runCatching { GovernanceMode.valueOf(value) }.getOrDefault(GovernanceMode.OFF)

    @TypeConverter
    fun fromMessageRole(value: MessageRole): String = value.name

    @TypeConverter
    fun toMessageRole(value: String): MessageRole =
        runCatching { MessageRole.valueOf(value) }.getOrDefault(MessageRole.USER)

    @TypeConverter
    fun fromGovernanceStatus(value: GovernanceStatus): String = value.name

    @TypeConverter
    fun toGovernanceStatus(value: String): GovernanceStatus =
        runCatching { GovernanceStatus.valueOf(value) }.getOrDefault(GovernanceStatus.BYPASSED)

    @TypeConverter
    fun fromPolicyDecision(value: PolicyDecision): String = value.name

    @TypeConverter
    fun toPolicyDecision(value: String): PolicyDecision =
        runCatching { PolicyDecision.valueOf(value) }.getOrDefault(PolicyDecision.REQUIRE_APPROVAL)

    @TypeConverter
    fun fromPolicyActionMode(value: PolicyActionMode): String = value.name

    @TypeConverter
    fun toPolicyActionMode(value: String): PolicyActionMode =
        runCatching { PolicyActionMode.valueOf(value) }.getOrDefault(PolicyActionMode.ASK_HUMAN)
}
