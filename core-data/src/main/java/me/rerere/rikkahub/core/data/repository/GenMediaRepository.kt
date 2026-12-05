package me.rerere.rikkahub.core.data.db.repository

import androidx.paging.PagingSource
import me.rerere.rikkahub.core.data.db.dao.GenMediaDAO
import me.rerere.rikkahub.core.data.db.entity.GenMediaEntity

class GenMediaRepository(private val dao: GenMediaDAO) {
    fun getAllMedia(): PagingSource<Int, GenMediaEntity> = dao.getAll()

    /** 一次性列表查询（Agent list 工具按路径匹配提示词用） */
    suspend fun getAllMediaList(): List<GenMediaEntity> = dao.getAllMedia()

    suspend fun insertMedia(media: GenMediaEntity): Long = dao.insert(media)

    suspend fun deleteMedia(id: Int) = dao.delete(id)

    suspend fun updateMediaPath(id: Int, newPath: String) = dao.updatePath(id, newPath)
}
