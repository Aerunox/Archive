package com.archive.app.data.repo

import android.content.Context
import androidx.paging.PagingSource
import com.archive.app.data.toEntity
import com.archive.app.data.local.AppDatabase
import com.archive.app.data.local.CreatorEntity
import com.archive.app.data.remote.PawchiveApi
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Creators are ~96k rows (15MB JSON) — fetched wholesale and cached in Room;
 * search/sort/filter/paging all run locally.
 */
@Singleton
class CreatorRepository @Inject constructor(
    private val api: PawchiveApi,
    db: AppDatabase,
    @ApplicationContext private val context: Context,
) {
    private val dao = db.creatorDao()

    /**
     * 本地作者库是否已完成过一次全量同步（刷新成功且写入非空）。
     *
     * 仅靠 `cachedCount() > 0` 判断会漏：在线按 ID 查到的作者也会被 [lookupOnline] 写进库，
     * 库里只有零星几行时，「按 publicId 没查到」就不能武断说站点未收录（详见 Fanbox 链接查收录）。
     */
    private val syncPrefs by lazy {
        context.getSharedPreferences("creator_library", Context.MODE_PRIVATE)
    }

    /** 本地作者库是否可用于判断「是否收录」（全量同步过且当前有数据）。 */
    suspend fun isLibrarySynced(): Boolean =
        syncPrefs.getBoolean(KEY_FULL_SYNCED, false) && dao.count() > 0

    /**
     * 全量拉取作者列表并**整体替换**本地库（服务端已移除的作者会一起删掉），返回拉到的行数。
     *
     * 9 万+ 行的 map 与入库全部放到 IO 线程：调用方是 viewModelScope（主线程调度器），
     * 不切走的话这一整段会占住主线程，界面在刷新期间完全没响应。
     *
     * 注意：这个接口一次返回约 15MB / 9 万多行全量数据，服务端不分页、也拿不到增量，
     * 所以刷新的耗时基本由网络决定（实测同一接口 11s / 59s / 109s 都出现过）。
     * 代码侧能做的只有「单事务写入避免列表反复重建」和「失败可重试」，救不了网络。
     */
    suspend fun refresh(): Int {
        val entities = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            api.creators().map { it.toEntity() }
        }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            dao.replaceAllInChunks(entities)
        }
        // 只有真正写入全量快照才算「同步过」：空响应不覆盖旧数据，也不该把标志置真
        if (entities.isNotEmpty()) {
            syncPrefs.edit().putBoolean(KEY_FULL_SYNCED, true).apply()
        }
        return entities.size
    }

    suspend fun cachedCount(): Int = dao.count()

    /** 按 service+id 查本地作者记录（相似/关联列表补全收藏数与更新时间）。 */
    suspend fun lookup(service: String, id: String): CreatorEntity? = dao.find(service, id)

    /** 线上兜底：读取作者昵称（帖子接口不返回昵称，只有 id）。 */
    suspend fun profileName(service: String, creatorId: String): String? =
        runCatching { api.profile(service, creatorId).name?.takeIf { it.isNotBlank() } }.getOrNull()

    /** 名称或 ID 匹配（搜索页创作者 Tab）。 */
    suspend fun searchByNameOrId(query: String): List<CreatorEntity> = dao.searchByNameOrId(query)

    /** 按 ID 精确匹配（pixiv pid / 纯数字查询时把精确命中排最前）。 */
    suspend fun byId(id: String): List<CreatorEntity> = dao.byId(id)

    /**
     * 按 publicId 精确匹配（Fanbox 链接里的 handle → public_id）。
     * 链接本身只带 handle 时，本地作者库是唯一能把它换成数字 id 的索引。
     */
    suspend fun byPublicId(service: String, publicId: String): List<CreatorEntity> =
        dao.byPublicId(service, publicId)

    /**
     * 线上按 service+id 精确查找作者（搜索页兜底：本地作者库未同步或没收录该 ID 时用）。
     *
     * profile 端点不依赖本地库，直接按 id 查询；作者不存在时接口 404，此处折成 null。
     * 命中后顺手写入本地库（[CreatorDao.upsertAll]），之后发现页与离线搜索都能用到。
     * favorited 拿不到（profile 不下发）记 0；updated 是 ISO 字符串，为免解析分歧记 null。
     */
    suspend fun lookupOnline(service: String, id: String): CreatorEntity? {
        val dto = runCatching { api.profile(service, id) }.getOrNull() ?: return null
        val name = dto.name?.takeIf { it.isNotBlank() } ?: return null
        val entity = CreatorEntity(
            service = service,
            id = dto.id?.takeIf { it.isNotBlank() } ?: id,
            name = name,
            publicId = dto.publicId,
            indexed = null,
            updated = null,
            favorited = 0,
            everImported = dto.everImported ?: false,
        )
        runCatching { dao.upsertAll(listOf(entity)) }
        return entity
    }

    /** 本地作者库关键词搜索（搜索页创作者 Tab 用）。 */
    suspend fun searchAll(query: String): List<CreatorEntity> = dao.searchAll(query)

    suspend fun clearCache() {
        dao.clear()
        syncPrefs.edit().putBoolean(KEY_FULL_SYNCED, false).apply()
    }

    /** 发现页本地作者库分页（排序键 + 升降序，见 [com.archive.app.util.CreatorSortMode]）。 */
    fun paging(
        service: String?,
        query: String,
        sortKey: String,
        ascending: Boolean,
        relevance: Boolean = false,
    ): PagingSource<Int, CreatorEntity> = dao.paging(service, query, sortKey, ascending, relevance)

    private companion object {
        const val KEY_FULL_SYNCED = "full_synced"
    }
}
