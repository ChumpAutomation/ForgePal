package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.local.entity.PolicyRuleEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PolicyRuleDao {
    @Query("SELECT * FROM policy_rules ORDER BY displayName ASC")
    fun observeAllRules(): Flow<List<PolicyRuleEntity>>

    @Query("SELECT * FROM policy_rules WHERE toolName = :toolName LIMIT 1")
    suspend fun getRuleByToolName(toolName: String): PolicyRuleEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(rules: List<PolicyRuleEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRule(rule: PolicyRuleEntity)
}
