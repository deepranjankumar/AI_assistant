package com.deepranjan.ai.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY active DESC, name COLLATE NOCASE") fun observe(): Flow<List<ProjectEntity>>
    @Query("SELECT * FROM projects") suspend fun all(): List<ProjectEntity>
    @Insert suspend fun insert(e: ProjectEntity): Long
    @Update suspend fun update(e: ProjectEntity)
    @Delete suspend fun delete(e: ProjectEntity)
}

@Dao
interface GoalDao {
    @Query("SELECT * FROM goals ORDER BY active DESC, targetDate IS NULL, targetDate") fun observe(): Flow<List<GoalEntity>>
    @Query("SELECT * FROM goals") suspend fun all(): List<GoalEntity>
    @Insert suspend fun insert(e: GoalEntity): Long
    @Update suspend fun update(e: GoalEntity)
    @Delete suspend fun delete(e: GoalEntity)
    @Query("UPDATE goals SET projectId = NULL WHERE projectId = :projectId") suspend fun clearProject(projectId: Long)
}

@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks ORDER BY id DESC") fun observe(): Flow<List<TaskEntity>>
    @Query("SELECT * FROM tasks") suspend fun all(): List<TaskEntity>
    @Query("SELECT * FROM tasks WHERE id = :id") suspend fun byId(id: Long): TaskEntity?
    @Insert suspend fun insert(e: TaskEntity): Long
    @Update suspend fun update(e: TaskEntity)
    @Delete suspend fun delete(e: TaskEntity)
    @Query("UPDATE tasks SET projectId = NULL WHERE projectId = :projectId") suspend fun clearProject(projectId: Long)
    @Query("UPDATE tasks SET goalId = NULL WHERE goalId = :goalId") suspend fun clearGoal(goalId: Long)
}

@Dao
interface MeetingDao {
    @Query("SELECT * FROM meetings ORDER BY start DESC") fun observe(): Flow<List<MeetingEntity>>
    @Query("SELECT * FROM meetings") suspend fun all(): List<MeetingEntity>
    @Query("SELECT * FROM meetings WHERE id = :id") suspend fun byId(id: Long): MeetingEntity?
    @Query("SELECT * FROM meetings WHERE id = :id") fun observeById(id: Long): Flow<MeetingEntity?>
    @Query("SELECT * FROM meetings WHERE status IN ('RECORDED','PROCESSING')") suspend fun unprocessed(): List<MeetingEntity>
    @Query("UPDATE meetings SET processedSamples = :samples, partialSegments = :segments WHERE id = :id") suspend fun setProgress(id: Long, samples: Long, segments: String)
    @Insert suspend fun insert(e: MeetingEntity): Long
    @Update suspend fun update(e: MeetingEntity)
    @Delete suspend fun delete(e: MeetingEntity)
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memories ORDER BY updatedAt DESC") fun observe(): Flow<List<MemoryEntity>>
    @Query("SELECT * FROM memories") suspend fun all(): List<MemoryEntity>
    @Query("SELECT * FROM memories WHERE id = :id") suspend fun byId(id: Long): MemoryEntity?
    @Insert suspend fun insert(e: MemoryEntity): Long
    @Update suspend fun update(e: MemoryEntity)
    @Delete suspend fun delete(e: MemoryEntity)
    @Query("UPDATE memories SET embedding = :embedding, embeddingModel = :model WHERE id = :id")
    suspend fun setEmbedding(id: Long, embedding: ByteArray?, model: String?)
    @Query("SELECT COUNT(*) FROM memories WHERE embedding IS NULL OR embeddingModel IS NOT :model") suspend fun countNeedingEmbedding(model: String): Int
}

@Dao
interface DecisionDao {
    @Query("SELECT * FROM decisions ORDER BY decidedAt DESC") fun observe(): Flow<List<DecisionEntity>>
    @Query("SELECT * FROM decisions") suspend fun all(): List<DecisionEntity>
    @Insert suspend fun insert(e: DecisionEntity): Long
    @Delete suspend fun delete(e: DecisionEntity)
}

@Dao
interface ReminderDao {
    @Query("SELECT * FROM reminders ORDER BY at") fun observe(): Flow<List<ReminderEntity>>
    @Query("SELECT * FROM reminders") suspend fun all(): List<ReminderEntity>
    @Insert suspend fun insert(e: ReminderEntity): Long
    @Update suspend fun update(e: ReminderEntity)
    @Delete suspend fun delete(e: ReminderEntity)
}

@Dao
interface RoutineDao {
    @Query("SELECT * FROM routines ORDER BY time") fun observe(): Flow<List<RoutineEntity>>
    @Query("SELECT * FROM routines") suspend fun all(): List<RoutineEntity>
    @Insert suspend fun insert(e: RoutineEntity): Long
    @Update suspend fun update(e: RoutineEntity)
    @Delete suspend fun delete(e: RoutineEntity)
}

@Dao
interface ChatDao {
    @Query("SELECT * FROM (SELECT * FROM chat ORDER BY id DESC LIMIT :limit) ORDER BY id") fun observeRecent(limit: Int = 200): Flow<List<ChatEntity>>
    @Query("SELECT * FROM (SELECT * FROM chat ORDER BY id DESC LIMIT :limit) ORDER BY id") suspend fun recent(limit: Int): List<ChatEntity>
    @Insert suspend fun insert(e: ChatEntity): Long
    @Query("DELETE FROM chat") suspend fun clear()
}

@Dao
interface ReportDao {
    @Query("SELECT * FROM reports ORDER BY date DESC, id DESC") fun observe(): Flow<List<ReportEntity>>
    @Query("SELECT * FROM reports WHERE id = :id") suspend fun byId(id: Long): ReportEntity?
    @Query("SELECT * FROM reports WHERE type = :type AND date = :date ORDER BY id DESC LIMIT 1") suspend fun latest(type: String, date: String): ReportEntity?
    @Query("SELECT * FROM reports WHERE type = :type AND date = :date ORDER BY id DESC LIMIT 1") fun observeLatest(type: String, date: String): Flow<ReportEntity?>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insert(e: ReportEntity): Long
    @Delete suspend fun delete(e: ReportEntity)
    @Query("DELETE FROM reports WHERE type = :type AND date = :date") suspend fun deleteFor(type: String, date: String)
}
