package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.local.entity.ForgeCheckpointEntity
import com.example.data.local.entity.ForgePatchEntity
import com.example.data.local.entity.ForgeRunEntity
import kotlinx.coroutines.flow.Flow

import androidx.room.Transaction
import androidx.room.Update

@Dao
interface ForgeOrchestratorDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRunIgnore(run: ForgeRunEntity): Long

    @Update
    suspend fun updateRun(run: ForgeRunEntity): Int

    @Transaction
    suspend fun upsertRun(run: ForgeRunEntity) {
        if (updateRun(run) == 0) {
            insertRunIgnore(run)
        }
    }

    @Query("SELECT * FROM forge_runs WHERE runId = :runId LIMIT 1")
    suspend fun getRunById(runId: String): ForgeRunEntity?

    @Query("SELECT * FROM forge_runs WHERE runId = :runId LIMIT 1")
    fun observeRun(runId: String): Flow<ForgeRunEntity?>

    @Query("SELECT * FROM forge_runs WHERE workspaceId = :workspaceId ORDER BY updatedAtEpochMs DESC")
    fun observeRunsForWorkspace(workspaceId: String): Flow<List<ForgeRunEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCheckpoint(checkpoint: ForgeCheckpointEntity)

    @Query("SELECT * FROM forge_stage_checkpoints WHERE runId = :runId ORDER BY updatedAtEpochMs ASC")
    suspend fun getCheckpointsForRun(runId: String): List<ForgeCheckpointEntity>

    @Query("SELECT * FROM forge_stage_checkpoints WHERE runId = :runId ORDER BY updatedAtEpochMs ASC")
    fun observeCheckpointsForRun(runId: String): Flow<List<ForgeCheckpointEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPatch(patch: ForgePatchEntity)

    @Query("SELECT * FROM forge_patches WHERE patchId = :patchId LIMIT 1")
    suspend fun getPatchById(patchId: String): ForgePatchEntity?

    @Query("SELECT * FROM forge_patches WHERE runId = :runId ORDER BY attemptNumber ASC, createdAtEpochMs ASC")
    fun observePatchesForRun(runId: String): Flow<List<ForgePatchEntity>>

    @Query("UPDATE forge_patches SET status = :status, resolvedAtEpochMs = :resolvedAtEpochMs WHERE patchId = :patchId")
    suspend fun updatePatchStatus(patchId: String, status: String, resolvedAtEpochMs: Long?)

    @Query("DELETE FROM forge_runs WHERE runId = :runId")
    suspend fun deleteRun(runId: String)
}
