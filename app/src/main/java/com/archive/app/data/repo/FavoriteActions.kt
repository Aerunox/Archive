package com.archive.app.data.repo

import android.util.Log
import com.archive.core.model.Post
import com.archive.core.store.SettingsManager
import com.archive.data.repository.AuthRepository
import com.archive.data.repository.BookmarkManager
import com.archive.data.repository.CreatorSubscriptionRepository
import com.archive.app.data.FavoriteRecord
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 统一的「收藏 / 取消收藏」动作——列表卡片与帖子详情页共用，避免两处行为不一致：
 *
 * 1. **本地收藏**（Room，无需登录，列表卡片的状态来源）；
 * 2. **云端同步**（已登录时写入账号收藏；离线时由 await 队列在联网后补写）；
 * 3. **收藏即订阅**（设置开启时自动订阅该作者）。
 *
 * 列表卡片只有摘要数据（[PostSummary]），拿不到完整正文，因此归档索引在打开帖子详情时补建；
 * 云端同步与本地收藏在卡片点击时立即执行。
 */
@Singleton
class FavoriteActions @Inject constructor(
    private val localStore: LocalStore,
    private val authRepository: AuthRepository,
    private val bookmarkManager: BookmarkManager,
    private val settingsManager: SettingsManager,
    private val creatorSubscriptionRepository: CreatorSubscriptionRepository,
) {

    /** 串行化同一进程内的收藏切换，避免双击时本地 Room / 归档缓存互相覆盖。 */
    private val toggleMutex = Mutex()

    /** @return 切换后的收藏状态（true = 已收藏）。 */
    suspend fun toggle(record: FavoriteRecord, fullPost: Post? = null): Boolean =
        toggleMutex.withLock {
            val added = try {
                localStore.toggleFavorite(record)
            } catch (e: Exception) {
                Log.w(TAG, "local favorite toggle failed: ${record.service}/${record.creatorId}/${record.postId}", e)
                return@withLock currentFavorite(record, fallback = false)
            }

            if (added) {
                fullPost?.let { post ->
                    runCatching { bookmarkManager.bookmarkPost(post) }
                        .onFailure { Log.w(TAG, "bookmark archive write failed", it) }
                }
                if (authRepository.isLoggedIn()) {
                    // 云端收藏（离线时进待补写队列，成功返回）。
                    val cloud = addToCloud(record)
                    if (cloud.isFailure) {
                        Log.w(
                            TAG,
                            "cloud favorite add failed, rolling back local state: " +
                                "${record.service}/${record.creatorId}/${record.postId}",
                            cloud.exceptionOrNull(),
                        )
                        // 回滚本地：卡片的乐观心形不能保留成“假收藏”。
                        runCatching { bookmarkManager.unbookmarkPost(record.service, record.creatorId, record.postId) }
                        runCatching { localStore.removeFavorite(record.service, record.creatorId, record.postId) }
                            .onFailure { Log.w(TAG, "local favorite rollback failed", it) }
                        return@withLock currentFavorite(record, fallback = false)
                    }
                    // 只有云端写入成功（或离线已入队、返回成功）才联动“收藏即订阅”。
                    if (settingsManager.isAutoSubscribeOnBookmarkEnabled()) {
                        try {
                            creatorSubscriptionRepository.subscribe(
                                record.service,
                                record.creatorId,
                                record.creatorName,
                                record.postId,
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // 订阅是收藏的附带动作，失败不影响已经成功的收藏。
                            Log.w(TAG, "auto-subscribe after favorite failed", e)
                        }
                    }
                }
                true
            } else {
                runCatching { bookmarkManager.unbookmarkPost(record.service, record.creatorId, record.postId) }
                    .onFailure { Log.w(TAG, "bookmark archive remove failed", it) }
                if (authRepository.isLoggedIn()) {
                    val cloud = removeFromCloud(record)
                    if (cloud.isFailure) {
                        Log.w(
                            TAG,
                            "cloud favorite remove failed, rolling back local state: " +
                                "${record.service}/${record.creatorId}/${record.postId}",
                            cloud.exceptionOrNull(),
                        )
                        // 回滚：重新写回本地收藏；有完整帖子时也恢复离线归档。
                        runCatching { localStore.toggleFavorite(record) }
                            .onFailure { Log.w(TAG, "local favorite rollback failed", it) }
                        fullPost?.let { post ->
                            runCatching { bookmarkManager.bookmarkPost(post) }
                                .onFailure { Log.w(TAG, "bookmark archive rollback failed", it) }
                        }
                        return@withLock currentFavorite(record, fallback = true)
                    }
                }
                false
            }
        }

    /** 云端收藏（离线入队成功也算成功）；捕获异常，保证不会从卡片点击协程崩溃。 */
    private suspend fun addToCloud(record: FavoriteRecord): Result<Unit> = try {
        authRepository.addPostToFavorites(record.service, record.creatorId, record.postId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    /** 云端取消收藏（离线入队成功也算成功）；捕获异常，保证不会从卡片点击协程崩溃。 */
    private suspend fun removeFromCloud(record: FavoriteRecord): Result<Unit> = try {
        authRepository.removePostFromFavorites(record.service, record.creatorId, record.postId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private suspend fun currentFavorite(record: FavoriteRecord, fallback: Boolean): Boolean =
        runCatching {
            localStore.isFavoriteOnce(record.service, record.creatorId, record.postId)
        }.getOrDefault(fallback)

    /** 打开详情页时用完整正文补写本地收藏（卡片收藏时拿不到正文）。 */
    suspend fun ensureArchived(record: FavoriteRecord, fullPost: Post) {
        // 单次查询真实判定收藏状态。此前写法是
        // runCatching { observeFavorite(...) }.isSuccess——创建 Flow 对象永远成功、
        // 且从未 collect，恒为 true，等于"只要打开详情页就把该帖写入离线归档"，
        // 未收藏的帖子也会被 archive，无论收藏与否。
        val isFav = runCatching {
            localStore.isFavoriteOnce(record.service, record.creatorId, record.postId)
        }.getOrDefault(false)
        if (!isFav) return
        runCatching { bookmarkManager.bookmarkPost(fullPost) }
    }

    private companion object {
        const val TAG = "FavoriteActions"
    }
}
