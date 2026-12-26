package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.local.entity.ModelEntity
import com.example.data.local.entity.ModelStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface ModelDao {
    @Query("SELECT * FROM models ORDER BY isCustom ASC, fileSizeGb ASC, name ASC")
    fun observeAllModels(): Flow<List<ModelEntity>>

    @Query("SELECT * FROM models WHERE status = :status ORDER BY fileSizeGb ASC")
    fun observeModelsByStatus(status: ModelStatus): Flow<List<ModelEntity>>

    @Query("SELECT * FROM models WHERE id = :id LIMIT 1")
    suspend fun getModelById(id: String): ModelEntity?

    @Query("SELECT COUNT(*) FROM models")
    suspend fun countModels(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(models: List<ModelEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertModel(model: ModelEntity)

    @Update
    suspend fun updateModel(model: ModelEntity)

    @Query(
        "UPDATE models SET status = :status, progress = :progress, localPath = :localPath WHERE id = :id",
    )
    suspend fun updateModelState(
        id: String,
        status: ModelStatus,
        progress: Float,
        localPath: String?,
    )

    @Query("UPDATE models SET status = :status, progress = :progress WHERE id = :id")
    suspend fun updateDownloadProgress(id: String, status: ModelStatus, progress: Float)

    @Query(
        """
        UPDATE models
        SET repoUrl = :repoUrl,
            fileName = :fileName,
            fileSizeGb = :fileSizeGb,
            quant = :quant,
            sha256 = :sha256,
            ramTier = :ramTier
        WHERE id = :id
        """,
    )
    suspend fun updateModelSource(
        id: String,
        repoUrl: String,
        fileName: String,
        fileSizeGb: Float,
        quant: String,
        sha256: String,
        ramTier: String,
    )

    @Query(
        """
        UPDATE models
        SET name = :newName,
            repoUrl = :newRepoUrl,
            fileName = :newFileName,
            fileSizeGb = :newFileSizeGb,
            ramTier = :newRamTier,
            description = :newDescription
        WHERE id = :id
          AND isCustom = 0
          AND status != 'READY'
          AND repoUrl IN (:legacyRepoUrls)
        """,
    )
    suspend fun repairStaleCatalogUrl(
        id: String,
        legacyRepoUrls: List<String>,
        newName: String,
        newRepoUrl: String,
        newFileName: String,
        newFileSizeGb: Float,
        newRamTier: String,
        newDescription: String,
    ): Int

    @Query("DELETE FROM models WHERE id = :id AND isCustom = 1")
    suspend fun deleteCustomModel(id: String): Int

    @Query("SELECT * FROM models WHERE localPath IS NOT NULL")
    suspend fun getModelsWithLocalPath(): List<ModelEntity>
}
