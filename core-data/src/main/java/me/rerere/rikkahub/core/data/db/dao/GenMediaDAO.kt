package me.rerere.rikkahub.core.data.db.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import me.rerere.rikkahub.core.data.db.entity.GenMediaEntity

@Dao
interface GenMediaDAO {
    @Query("SELECT * FROM genmediaentity ORDER BY create_at DESC")
    fun getAll(): PagingSource<Int, GenMediaEntity>

    @Query("SELECT * FROM genmediaentity ORDER BY create_at DESC")
    suspend fun getAllMedia(): List<GenMediaEntity>

    @Insert
    suspend fun insert(media: GenMediaEntity): Long

    @Query("DELETE FROM genmediaentity WHERE id = :id")
    suspend fun delete(id: Int)

    @Query("UPDATE genmediaentity SET path = :newPath WHERE id = :id")
    suspend fun updatePath(id: Int, newPath: String)
}
