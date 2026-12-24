package com.archive.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import com.archive.app.data.toRef
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavHostController
import com.archive.data.repository.BookmarkManager
import com.archive.data.repository.SearchHistoryManager
import com.archive.app.data.local.CreatorEntity
import com.archive.app.data.repo.CreatorRepository
import com.archive.app.data.repo.PostRepository
import com.archive.app.data.toSummary
import com.archive.app.domain.DiscordHit
import com.archive.app.domain.PostSummary
import com.archive.app.ui.LocalAppSettings
import com.archive.app.ui.components.AppTabRow
import com.archive.app.ui.components.CreatorRow
import com.archive.app.ui.components.PostCard
import com.archive.app.ui.design.AppCard
import com.archive.app.ui.design.AppEmptyState
import com.archive.app.ui.design.AppErrorState
import com.archive.app.ui.design.AppIconButton
import com.archive.app.ui.design.AppListItem
import com.archive.app.ui.design.AppLoading
import com.archive.app.ui.design.AppScaffold
import com.archive.app.ui.design.AppSearchField
import com.archive.app.ui.design.AppText
import com.archive.app.ui.design.AppTextStyle
import com.archive.app.ui.design.AppTopBar
import com.archive.app.ui.design.appListModifier
import com.archive.app.ui.design.lucide.LucideIcons
import com.archive.app.ui.navigation.Routes
import com.archive.app.util.FanboxLink
import com.archive.app.util.Fmt
import com.archive.app.util.SearchRelevance
import com.archive.app.util.readClipboardText
import com.archive.app.util.FavedSeqIndex
import com.archive.app.util.PostSortMode
import com.archive.app.util.sortedFor
import com.archive.app.data.repo.FavoriteSeqRepository
import com.archive.app.ui.components.PostSortMenu
import com.archive.app.ui.components.isPostSelectionActive
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 搜索页（行为对照 Pawchive 的 SearchViewModel / SearchFragment）：
 *
 * - **只在提交时发网络请求**（键盘回车/搜索键、点历史记录、切标签）——站点限流很严，
 *   连续请求会直接返回 429，所以不做“边打边搜”的远程搜索；输入过程中只做**本地**创作者过滤。
 * - 查询为 32/64 位十六进制（可带 `0x` 前缀）时**自动路由到文件哈希反查**，
 *   结果含站点帖子与 Discord 帖子。
 * - 创作者搜索匹配**名称、ID 或 publicId**；纯数字（≥3 位）或 pixiv 主页链接里的用户 id 视为精确 pid，
 *   命中的创作者排到最前。
 * - 粘贴 **Fanbox 作者链接**（`xxx.fanbox.cc` / `fanbox.cc/@xxx` / 旧版 `pixiv.net/fanbox/creator/<id>`）
 *   视为作者查询：自动切到创作者标签并按 `publicId`（= handle）/ 数字 id 查本地作者库；
 *   旧版带数字 id 的链接提交后还可在线 profile 兜底，未收录 / 作者库未同步给出明确提示。
 * - 本地作者库没收录该 ID 时，**提交搜索**会再在线按 ID 精确查找（patreon → fanbox 依次探测）
 *   兜底：作者经常改名，ID 不变，本地库过期也不影响按 ID 找到人。
 * - 「离线归档」Tab 在**本地**收藏全文缓存（打开过详情页的收藏帖）里做包含匹配，
 *   断网也能搜。
 */
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val postRepository: PostRepository,
    private val creatorRepository: CreatorRepository,
    private val searchHistoryManager: SearchHistoryManager,
    private val favoriteSeqRepository: FavoriteSeqRepository,
    private val bookmarkManager: BookmarkManager,
    private val postSequenceStore: com.archive.app.data.PostSequenceStore,
) : ViewModel() {

    enum class Tab { POSTS, CREATORS, ARCHIVE }

    /** 创作者排序（对照 Pawchive 的 CreatorSortOption，另加相关度）。 */
    enum class CreatorSort(val label: String) {
        RELEVANCE("相关度"),
        NAME_ASC("名称 A–Z"),
        NAME_DESC("名称 Z–A"),
    }

    data class UiState(
        val query: String = "",
        val tab: Tab = Tab.POSTS,
        val postResults: List<PostSummary> = emptyList(),
        val discordHits: List<DiscordHit> = emptyList(),
        /** 离线归档 Tab 的本地全文缓存匹配结果。 */
        val archiveResults: List<PostSummary> = emptyList(),
        val creatorResults: List<CreatorEntity> = emptyList(),
        val loading: Boolean = false,
        val error: String? = null,
        val hint: String? = null,
        /** 结果来自文件哈希反查（UI 上给出来源提示）。 */
        val hashMode: Boolean = false,
        /** 帖子排序：与首页/收藏/作者页共用同一套排序方式。 */
        val postSort: PostSortMode = PostSortMode.RELEVANCE,
        val creatorSort: CreatorSort = CreatorSort.RELEVANCE,
        /**
         * 当前帖子结果对应的关键词（提交时确定）。
         *
         * 与 [query]（输入框实时值）不同即表示「结果已过期」：帖子只在提交时请求，
         * 用户改词但还没按搜索时，列表仍是上一次关键词的结果，UI 需要明确提示，
         * 否则会被误读成新关键词的搜索结果。
         */
        val postResultsQuery: String = "",
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    val history: MutableStateFlow<List<String>> = MutableStateFlow(searchHistoryManager.getHistory())

    private var searchJob: Job? = null

    /** 输入触发的本地创作者过滤任务：每次输入都取消上一次，避免旧关键词结果最后写入。 */
    private var creatorFilterJob: Job? = null

    /**
     * 最近一次**已提交**（真正发起请求）的关键词。
     *
     * 判断「是不是新的一次搜索」只能拿它比：`_state.value.query` 在输入时就已经被
     * [onQueryChange] 改成新输入了，提交时两者必然相等，用它会永远判成 false。
     */
    private var lastSubmittedQuery: String? = null

    /** 最近一次搜索的原始结果（未排序），切换排序时重新计算。 */
    private var rawPosts: List<PostSummary> = emptyList()
    private var rawArchive: List<PostSummary> = emptyList()
    private var rawCreators: List<CreatorEntity> = emptyList()

    /** 云端收藏序号索引（「按收藏时间排序」用）。 */
    private var favedIndex: FavedSeqIndex = FavedSeqIndex.EMPTY

    /** 打开详情前保存「当前结果列表的帖子顺序」：详情页滑动沿搜索结果顺序切篇。 */
    fun savePostSequence(key: String, posts: List<PostSummary>) {
        postSequenceStore.put(key, posts.map { it.toRef() })
    }

    init {
        // 索引是异步拉取的：到手后按当前排序重排一次，用户不必再点一次排序
        viewModelScope.launch {
            favoriteSeqRepository.index.collect { index ->
                favedIndex = index
                if (rawPosts.isNotEmpty() || rawArchive.isNotEmpty()) {
                    _state.value = _state.value.copy(
                        postResults = sortPosts(rawPosts, _state.value.postSort, _state.value.postResultsQuery),
                        archiveResults = sortPosts(rawArchive, _state.value.postSort, _state.value.postResultsQuery),
                    )
                }
            }
        }
    }

    fun setPostSort(sort: PostSortMode) {
        if (sort.needsFavedSeq) viewModelScope.launch { favoriteSeqRepository.ensureLoaded() }
        // 相关度按「结果对应的关键词」算：输入框里可能已经改成还没提交的新词
        _state.value = _state.value.copy(
            postSort = sort,
            postResults = sortPosts(rawPosts, sort, _state.value.postResultsQuery),
            archiveResults = sortPosts(rawArchive, sort, _state.value.postResultsQuery),
        )
    }

    fun setCreatorSort(sort: CreatorSort) {
        _state.value = _state.value.copy(
            creatorSort = sort,
            creatorResults = sortCreators(rawCreators, sort, _state.value.query),
        )
    }

    /**
     * 帖子排序：客户端排序（接口不提供排序参数），作用范围是**本次搜索返回的结果**。
     * 相关度用 [SearchRelevance]，关键词为空（哈希反查）时退化为发布时间倒序。
     */
    private fun sortPosts(list: List<PostSummary>, sort: PostSortMode, query: String): List<PostSummary> =
        list.sortedFor(sort, query, favedIndex)

    /**
     * 创作者排序。
     *
     * [CreatorSort.RELEVANCE] 是真正的「相关度」而不是「收藏数排序」：先按**名称命中质量**
     * 分档（精确 pid 命中 > 名称完全相同 > 名称前缀 > 名称包含 > 仅 id 包含），同档内再按
     * 收藏数、名称兜底。与发现页 `CreatorDao.paging` 里那套相关度分档保持一致——
     * 只按收藏数排的话，普通名称查询下「相关度」标签与实际顺序是不符的。
     */
    private fun sortCreators(
        list: List<CreatorEntity>,
        sort: CreatorSort,
        query: String,
    ): List<CreatorEntity> = when (sort) {
        CreatorSort.RELEVANCE -> {
            val pid = extractPixivPid(query)
            val keyword = query.trim().lowercase()
            if (keyword.isEmpty()) {
                list.sortedWith(compareByDescending<CreatorEntity> { it.favorited })
            } else {
                list.sortedWith(
                    compareBy<CreatorEntity> { creatorMatchRank(it, pid, keyword) }
                        .thenByDescending { it.favorited }
                        .thenBy { it.name.lowercase() },
                )
            }
        }
        CreatorSort.NAME_ASC -> list.sortedBy { it.name.lowercase() }
        CreatorSort.NAME_DESC -> list.sortedByDescending { it.name.lowercase() }
    }

    /** 相关度分档：0=pid/publicId 精确命中，1=名称完全相同，2=名称前缀，3=名称包含，4=其余（仅 id 包含）。 */
    private fun creatorMatchRank(creator: CreatorEntity, pid: String?, keyword: String): Int {
        if (pid != null && creator.id == pid) return 0
        // Fanbox handle（public_id）与 id 同级看：搜 `maruput` 时精确命中的那位排最前
        if (creator.publicId?.lowercase() == keyword) return 0
        val name = creator.name.lowercase()
        return when {
            name == keyword -> 1
            name.startsWith(keyword) -> 2
            name.contains(keyword) -> 3
            else -> 4
        }
    }

    /** 输入变化：只更新关键词并做本地创作者过滤（不发网络请求）。 */
    fun onQueryChange(text: String) {
        _state.value = _state.value.copy(query = text)
        // 贴进/输入 Fanbox 作者链接：唯一有意义的结果是「这位作者是否被收录」，
        // 直接切到创作者标签，免得用户停在帖子页看到「没有找到相关帖子」。
        if (FanboxLink.parse(text) != null && _state.value.tab != Tab.CREATORS) {
            _state.value = _state.value.copy(tab = Tab.CREATORS)
        }
        if (text.isBlank()) {
            creatorFilterJob?.cancel()
            // 清空输入 = 回到初始状态：在途请求也一并放弃，否则它的结果会被下面的守卫丢掉、
            // loading 永远停不下来。下一次提交一律按「新搜索」处理。
            searchJob?.cancel()
            lastSubmittedQuery = null
            rawPosts = emptyList()
            rawCreators = emptyList()
            _state.value = _state.value.copy(
                postResults = emptyList(),
                discordHits = emptyList(),
                archiveResults = emptyList(),
                creatorResults = emptyList(),
                loading = false,
                error = null,
                hint = null,
                hashMode = false,
                postResultsQuery = "",
            )
            return
        }
        // 输入时实时过滤本地创作者（照 Pawchive 的 onQueryTextChange）。
        // 每次输入都取消上一次过滤：数据库查询是异步的，不取消的话先发出的旧关键词
        // 可能后返回，把新关键词的结果覆盖掉。
        creatorFilterJob?.cancel()
        creatorFilterJob = viewModelScope.launch { filterCreators(text) }
    }

    fun onTabSelected(tab: Tab) {
        _state.value = _state.value.copy(tab = tab)
        val query = _state.value.query
        if (query.isNotBlank()) submit(query)
    }

    /** 提交搜索：加历史 + 按当前标签执行（网络请求只在这里发生）。 */
    fun submit(rawQuery: String) {
        val query = rawQuery.trim()
        if (query.isEmpty()) return
        searchHistoryManager.addHistory(query)
        history.value = searchHistoryManager.getHistory()
        searchJob?.cancel()
        creatorFilterJob?.cancel()
        // 换了关键词就是「新的一次搜索」：排序回到默认的「相关度」，
        // 不把上一次结果里手动挑的排序方式带过来（同一关键词重新提交则保留用户的选择）。
        // 比的是「上一次提交的词」而不是输入框里的词——后者在输入时就已更新，比不出差异。
        val isNewQuery = query != lastSubmittedQuery
        lastSubmittedQuery = query
        _state.value = _state.value.copy(
            query = query,
            loading = true,
            error = null,
            hint = null,
            postSort = if (isNewQuery) PostSortMode.RELEVANCE else _state.value.postSort,
            creatorSort = if (isNewQuery) CreatorSort.RELEVANCE else _state.value.creatorSort,
        )
        searchJob = viewModelScope.launch {
            when (_state.value.tab) {
                Tab.POSTS -> runPostsSearch(query)
                Tab.CREATORS -> filterCreators(query, finishLoading = true)
                Tab.ARCHIVE -> runArchiveSearch(query)
            }
        }
    }

    fun removeHistory(entry: String) {
        searchHistoryManager.removeHistory(entry)
        history.value = searchHistoryManager.getHistory()
    }

    fun clearHistory() {
        searchHistoryManager.clearAll()
        history.value = searchHistoryManager.getHistory()
    }

    private suspend fun runPostsSearch(query: String) {
        val hash = extractFileHash(query)
        if (hash != null) {
            val outcome = runSearch { postRepository.searchByHash(hash) }
            // 已被更新的提交取代：丢掉过期结果，也别把 loading 提前关掉（新请求还在跑）
            if (lastSubmittedQuery != query) return
            outcome
                .onSuccess { result ->
                    rawPosts = result.sitePosts
                    _state.value = _state.value.copy(
                        postResults = sortPosts(rawPosts, _state.value.postSort, query),
                        discordHits = result.discordHits,
                        loading = false,
                        hashMode = true,
                        postResultsQuery = query,
                        hint = if (result.sitePosts.isEmpty() && result.discordHits.isEmpty()) {
                            "没有帖子使用该文件"
                        } else {
                            null
                        },
                    )
                }
                .onFailure { error ->
                    _state.value = _state.value.copy(
                        loading = false,
                        error = friendlyError(error),
                        hint = "哈希反查失败",
                    )
                }
            return
        }
        val outcome = runSearch { postRepository.searchPosts(query) }
        if (lastSubmittedQuery != query) return
        outcome
            .onSuccess { posts ->
                rawPosts = posts
                _state.value = _state.value.copy(
                    postResults = sortPosts(rawPosts, _state.value.postSort, query),
                    discordHits = emptyList(),
                    loading = false,
                    hashMode = false,
                    postResultsQuery = query,
                    hint = if (posts.isEmpty()) "没有找到相关帖子" else null,
                )
            }
            .onFailure { error ->
                _state.value = _state.value.copy(
                    loading = false,
                    error = friendlyError(error),
                    hint = "搜索失败",
                )
            }
    }

    /**
     * 离线归档搜索：在本地收藏全文缓存（BookmarkManager 的 DataStore post_object JSON）
     * 里做包含匹配，纯本地、断网可用。缓存读取会现场解析全部收藏的完整 JSON，
     * 放到 Default 线程池执行，避免几百条收藏时卡主线程。
     */
    private suspend fun runArchiveSearch(query: String) {
        val outcome = runSearch {
            withContext(Dispatchers.Default) {
                bookmarkManager.searchBookmarkedPosts(query).map { it.toSummary() }
            }
        }
        if (lastSubmittedQuery != query) return
        outcome
            .onSuccess { posts ->
                rawArchive = posts
                _state.value = _state.value.copy(
                    archiveResults = sortPosts(rawArchive, _state.value.postSort, query),
                    loading = false,
                    hashMode = false,
                    postResultsQuery = query,
                    hint = if (posts.isEmpty()) {
                        "本地归档没有匹配内容\n（收藏帖在打开过详情页后才有全文缓存）"
                    } else {
                        null
                    },
                )
            }
            .onFailure { error ->
                _state.value = _state.value.copy(
                    loading = false,
                    error = friendlyError(error),
                    hint = "本地归档搜索失败",
                )
            }
    }

    /**
     * 同 `runCatching`，但**把协程取消继续抛出去**。
     *
     * `runCatching` 会把 `CancellationException` 也抓成 failure，被 `searchJob.cancel()`
     * 取消的旧请求于是照样执行 `onFailure`，把 `loading` 提前置 false（新请求其实还没回来），
     * 或者用最后一份过期数据覆盖新结果。
     */
    private suspend fun <T> runSearch(block: suspend () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Result.failure(error)
        }

    private suspend fun filterCreators(query: String, finishLoading: Boolean = false) {
        // 粘贴的 Fanbox 作者链接走专门的「按链接查收录」分支（不拿整条 URL 去 LIKE 名称）
        FanboxLink.parse(query)?.let { link ->
            // 用 trim 后的词做「结果是否已过期」比对：输入框可能带首尾空白
            resolveFanboxCreator(query.trim(), link, finishLoading)
            return
        }
        val pid = extractPixivPid(query)
        val outcome = runSearch {
            if (pid != null) {
                creatorRepository.byId(pid) + creatorRepository.searchByNameOrId(query)
            } else {
                creatorRepository.searchByNameOrId(query)
            }
        }
        // 输入框已经不是这个词了（或已有更新的提交）：丢弃过期结果
        if (_state.value.query != query) return
        // 查询失败不能当成「没有匹配」：本地库出错和关键词无结果是两回事，
        // 转成空列表会清掉 error 并显示「没有匹配的创作者」，把用户误导到关键词上。
        val failure = outcome.exceptionOrNull()
        if (failure != null) {
            _state.value = _state.value.copy(
                loading = if (finishLoading) false else _state.value.loading,
                error = "本地作者库查询失败：${friendlyError(failure)}",
                hint = null,
            )
            return
        }
        val result = outcome.getOrDefault(emptyList())
            .distinctBy { it.service to it.id }
            // 精确 id 命中排最前（照 Pawchive 的 exactId 处理）
            .sortedWith(
                compareByDescending<CreatorEntity> { pid != null && it.id == pid }
                    .thenByDescending { it.favorited },
            )
        rawCreators = result
        if (result.isNotEmpty()) {
            _state.value = _state.value.copy(
                creatorResults = sortCreators(rawCreators, _state.value.creatorSort, query),
                loading = if (finishLoading) false else _state.value.loading,
                error = null,
                hint = null,
            )
            return
        }
        // 本地库没命中：只在**提交时**（且查询像 ID）做在线按 ID 精确查找兜底。
        // 输入过程（finishLoading=false）绝不发网络请求，维持「只在提交时联网」的限流约定。
        if (!finishLoading || !looksLikeCreatorId(query)) {
            _state.value = _state.value.copy(
                creatorResults = emptyList(),
                loading = if (finishLoading) false else _state.value.loading,
                error = null,
                hint = "没有匹配的创作者（可在「发现」页同步作者库后再搜）",
            )
            return
        }
        val found = lookupOnlineById(query)
        // 探测期间用户可能已改词/重新提交：过期结果照旧丢弃
        if (_state.value.query != query) return
        rawCreators = listOfNotNull(found)
        _state.value = _state.value.copy(
            creatorResults = rawCreators,
            loading = false,
            error = null,
            hint = if (found == null) {
                "没有匹配的创作者（本地作者库与在线按 ID 查找均未命中）"
            } else {
                "已在线按 ID 找到该作者（本地作者库暂无此 ID，已加入缓存）"
            },
        )
    }

    /**
     * 粘贴的 Fanbox 作者链接 → 是否被 pawchive 收录。
     *
     * - handle（`xxx.fanbox.cc` / `@xxx`）：本地作者库按 publicId 精确查。
     *   pawchive 的 profile 端点只认数字 id，没有本地作者库就没法把 handle 换成 id，
     *   因此本地库为空时只能如实提示「先同步作者库」，不能武断说未收录。
     * - 旧版 `pixiv.net/fanbox/creator/<数字 id>`：本地按 id 查，提交时未命中再在线
     *   profile 兜底（沿用 [lookupOnlineById] 的约定：只在提交时联网）。
     * - 命中的作者 `everImported=false` 表示档案里有这号人但还没有已导入内容，界面上以
     *   「未导入」角标体现（[CreatorsResults]），这里不再额外写提示。
     */
    private suspend fun resolveFanboxCreator(
        query: String,
        link: FanboxLink.Parsed,
        finishLoading: Boolean,
    ) {
        val handle = link.handle
        val creatorId = link.creatorId
        val outcome = runSearch {
            buildList {
                handle?.let { addAll(creatorRepository.byPublicId("fanbox", it)) }
                creatorId?.let { id ->
                    addAll(creatorRepository.byId(id).filter { it.service == "fanbox" })
                }
            }.distinctBy { it.service to it.id }
        }
        // 输入框已不是这个词（或已有更新的提交）：丢弃过期结果，别把 loading 提前关掉
        if (_state.value.query.trim() != query) return
        val failure = outcome.exceptionOrNull()
        if (failure != null) {
            _state.value = _state.value.copy(
                loading = if (finishLoading) false else _state.value.loading,
                error = "本地作者库查询失败：${friendlyError(failure)}",
                hint = null,
            )
            return
        }
        val hits = outcome.getOrDefault(emptyList())
        if (hits.isNotEmpty()) {
            rawCreators = hits
            _state.value = _state.value.copy(
                creatorResults = sortCreators(rawCreators, _state.value.creatorSort, query),
                loading = if (finishLoading) false else _state.value.loading,
                error = null,
                hint = null,
            )
            return
        }
        // 本地未命中：旧版链接带数字 id 时，提交后在线 profile 端点兜底
        if (creatorId != null && finishLoading) {
            val found = runSearch { creatorRepository.lookupOnline("fanbox", creatorId) }.getOrNull()
            if (_state.value.query.trim() != query) return
            rawCreators = listOfNotNull(found)
            _state.value = _state.value.copy(
                creatorResults = rawCreators,
                loading = false,
                error = null,
                hint = if (found == null) {
                    "pawchive 未收录该 Fanbox 作者（本地作者库与在线按 ID 查找均未命中）"
                } else {
                    "已在线按 ID 找到该作者（本地作者库暂无此 ID，已加入缓存）"
                },
            )
            return
        }
        // 是否「全量同步过」不能只看 cachedCount>0：在线按 ID 查到的作者也会写进库，
        // 只有零星几行时不能把「本地没查到」当成站点未收录
        val librarySynced = runSearch { creatorRepository.isLibrarySynced() }.getOrDefault(false)
        if (_state.value.query.trim() != query) return
        rawCreators = emptyList()
        _state.value = _state.value.copy(
            creatorResults = emptyList(),
            loading = if (finishLoading) false else _state.value.loading,
            error = null,
            hint = when {
                // 本地作者库未同步：handle 无法在线反查，只能让用户先同步；数字 id 提交后可在线查
                !librarySynced && creatorId != null && !finishLoading ->
                    "本地作者库尚未同步；按搜索键可在线按 ID 查找"
                !librarySynced ->
                    "本地作者库尚未同步，无法判断是否收录：请先到「发现」页同步作者库后再试"
                // 数字 id 链接：等提交后才联网查 profile，输入过程中先不武断说未收录
                creatorId != null -> null
                else -> "pawchive 未收录该 Fanbox 作者（@${handle.orEmpty()} 在本地作者库无匹配；" +
                    "若作者库较旧，可到「发现」页下拉同步后再试）"
            },
        )
    }

    /**
     * 在线按 ID 精确查找：依次探测已知平台（与发现页的 service 筛选项一致），命中即停。
     * 每次提交最多两个请求，站点限流可承受；探测失败（无网络/404）一律折成未命中。
     */
    private suspend fun lookupOnlineById(id: String): CreatorEntity? {
        for (service in ONLINE_LOOKUP_SERVICES) {
            val found = runSearch { creatorRepository.lookupOnline(service, id) }.getOrNull()
            if (found != null) return found
        }
        return null
    }

    /** 429（站点限流）与常见网络错误给出可读提示。 */
    private fun friendlyError(error: Throwable): String {
        val raw = error.message ?: ""
        return when {
            raw.contains("429") -> "请求过于频繁，请稍后再试（站点限流）"
            raw.contains("timeout", ignoreCase = true) -> "请求超时，请检查网络"
            raw.contains("Unable to resolve host", ignoreCase = true) -> "网络不可用"
            else -> raw.ifBlank { "搜索失败，请稍后重试" }
        }
    }

    private companion object {
        /** pixiv 主页链接中的用户 id（/users/12345、/u/12345、user.php?id=12345）。 */
        val PIXIV_URL_PID = Regex(
            """pixiv\.net/(?:users/|u/|user\.php\?id=)(\d+)""",
            RegexOption.IGNORE_CASE,
        )

        /** 文件哈希：32（MD5）或 64（SHA-256）位十六进制。 */
        val FILE_HASH = Regex("""^[\da-fA-F]{32}$|^[\da-fA-F]{64}$""")

        fun extractFileHash(query: String): String? {
            val trimmed = query.trim().removePrefix("0x").removePrefix("0X")
            return if (FILE_HASH.matches(trimmed)) trimmed.lowercase() else null
        }

        /** 纯数字（≥3 位）或 pixiv 链接 → pid；其他返回 null（按普通关键词处理）。 */
        fun extractPixivPid(query: String): String? {
            PIXIV_URL_PID.find(query)?.let { return it.groupValues[1] }
            return if (query.trim().matches(Regex("""\d{3,}"""))) query.trim() else null
        }

        /** 在线按 ID 查找依次探测的平台（与发现页的 service 筛选项一致）。 */
        val ONLINE_LOOKUP_SERVICES = listOf("patreon", "fanbox")

        /** 疑似作者 ID：≥3 位、无空白的字母/数字/下划线/连字符（带空格的是普通关键词）。 */
        fun looksLikeCreatorId(query: String): Boolean =
            query.matches(Regex("""[\w-]{3,}"""))
    }
}

@Composable
fun GlobalSearchScreen(
    navController: NavHostController,
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val settings = LocalAppSettings.current
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    // 多选模式：搜索框、搜索历史、结果子标签、排序都让位（退出多选自动恢复）
    val selectionScoped = isPostSelectionActive()

    AppScaffold(
        topBar = {
            AppTopBar(
                title = "搜索",
                onBack = { navController.popBackStack() },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding()),
        ) {
            // 多选期间整块收起（搜索框 / 搜索历史 / 结果子标签 / 排序）：
            // 多选时唯一该在场的操作在多选条里，这些不在它底下、留着就是可误触控件。
            // 退出多选（选中清空）后自动恢复，无需本页记忆状态。
            AnimatedVisibility(visible = !selectionScoped) {
                AppSearchField(
                    query = state.query,
                    onQueryChange = viewModel::onQueryChange,
                    onSearch = {
                        // 键盘回车/搜索键：提交搜索并收起键盘（与 Pawchive 的 onQueryTextSubmit 一致）
                        keyboard?.hide()
                        viewModel.submit(it)
                    },
                    placeholder = "关键词 / 作者链接 / MD5 / SHA-256",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    trailing = {
                        if (state.query.isNotEmpty()) {
                            AppIconButton(
                                onClick = { viewModel.onQueryChange("") },
                                icon = LucideIcons.close,
                                contentDescription = "清空",
                            )
                        }
                    },
                )

                // 复制了 Fanbox 作者链接后不必长按粘贴：点一下直接读剪贴板查是否被收录
                // （只在用户点按时读取剪贴板，不在进页时自动读，避免 Android 13+ 反复弹系统提示）
                if (state.query.isEmpty()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppCard(
                            onClick = {
                                val text = readClipboardText(context)
                                if (text == null || FanboxLink.parse(text) == null) {
                                    android.widget.Toast.makeText(
                                        context,
                                        "剪贴板里没有 Fanbox 作者链接",
                                        android.widget.Toast.LENGTH_SHORT,
                                    ).show()
                                } else {
                                    keyboard?.hide()
                                    // 先填进输入框（会自动切到「创作者」标签），再提交触发查询
                                    viewModel.onQueryChange(text)
                                    viewModel.submit(text)
                                }
                            },
                        ) {
                            AppText(
                                "识别剪贴板里的 Fanbox 作者链接",
                                style = AppTextStyle.SMALL,
                                color = com.archive.app.ui.theme.LocalPurrColors.current.primary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }

                // 搜索历史（提交式搜索才写入历史）
                if (state.query.isEmpty() && history.isNotEmpty()) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        item {
                            AppIconButton(
                                onClick = { viewModel.clearHistory() },
                                icon = LucideIcons.delete,
                                contentDescription = "清空搜索历史",
                            )
                        }
                        items(history.size) { i ->
                            val entry = history[i]
                            AppCard(onClick = {
                                keyboard?.hide()
                                viewModel.submit(entry)
                            }) {
                                Row(
                                    Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    AppText(entry, style = AppTextStyle.SMALL)
                                    AppIconButton(
                                        onClick = { viewModel.removeHistory(entry) },
                                        icon = LucideIcons.close,
                                        contentDescription = "删除 $entry",
                                    )
                                }
                            }
                        }
                    }
                }

                AppTabRow(
                    tabs = listOf("帖子", "创作者", "离线归档"),
                    selected = state.tab.ordinal,
                    modifier = Modifier.padding(top = 4.dp),
                ) { index -> viewModel.onTabSelected(SearchViewModel.Tab.entries[index]) }

                // 排序：帖子用四个列表页共用的排序菜单（发布时间 / 收藏时间 / 相关度）
                when (state.tab) {
                    SearchViewModel.Tab.POSTS -> Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        PostSortMenu(
                            current = state.postSort,
                            onSelect = viewModel::setPostSort,
                            note = "排序作用于本次搜索返回的结果；「收藏时间」需登录后才有云端收藏序号",
                        )
                    }
                    SearchViewModel.Tab.ARCHIVE -> Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        PostSortMenu(
                            current = state.postSort,
                            onSelect = viewModel::setPostSort,
                            note = "排序作用于本次搜索返回的结果",
                        )
                    }
                    SearchViewModel.Tab.CREATORS -> SortChips(
                        options = SearchViewModel.CreatorSort.entries.map { it.label },
                        selected = state.creatorSort.ordinal,
                    ) { index -> viewModel.setCreatorSort(SearchViewModel.CreatorSort.entries[index]) }
                }

                // 帖子只在提交时请求：改了输入但还没按搜索时，列表仍是上一次关键词的结果。
                // 明确标出「这批结果对应哪个词」，否则会让人以为它们匹配当前输入。
                // （离线归档 Tab 同为提交式搜索，一并适用。）
                val currentQuery = state.query.trim()
                if (state.tab != SearchViewModel.Tab.CREATORS &&
                    state.postResultsQuery.isNotBlank() &&
                    currentQuery != state.postResultsQuery
                ) {
                    AppText(
                        "以下是「${state.postResultsQuery}」的结果，按搜索键搜索「$currentQuery」",
                        style = AppTextStyle.SMALL,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                    )
                }
            }

            if (state.hashMode) {
                AppText(
                    "文件哈希反查结果",
                    style = AppTextStyle.SMALL,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
            }

            when {
                state.loading -> AppLoading()
                state.error != null -> AppErrorState(
                    message = state.error ?: "",
                    onRetry = { viewModel.submit(state.query) },
                )
                state.query.isBlank() -> AppEmptyState(
                    "输入关键词开始搜索\n· 帖子 / 创作者关键词、作者 ID、Fanbox 作者链接（粘贴即查是否收录）\n· 文件哈希反查：MD5 / SHA-256\n· 离线归档：在收藏过的帖子全文里搜索",
                )
                else -> when (state.tab) {
                    SearchViewModel.Tab.POSTS -> PostsResults(state, viewModel, navController)
                    SearchViewModel.Tab.CREATORS -> CreatorsResults(state, settings.baseUrl, navController)
                    SearchViewModel.Tab.ARCHIVE -> ArchiveResults(state, viewModel, navController)
                    }
            }
        }
    }
}

@Composable
private fun PostsResults(
    state: SearchViewModel.UiState,
    viewModel: SearchViewModel,
    navController: NavHostController,
) {
    val listState = rememberLazyListState()
    LazyColumn(
        Modifier.fillMaxSize().appListModifier(),
        state = listState,
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        if (state.postResults.isEmpty() && state.discordHits.isEmpty()) {
            item { AppEmptyState(state.hint ?: "没有找到相关帖子") }
        }
        items(
            state.postResults.size,
            key = { i ->
                val p = state.postResults[i]
                p.service + "/" + p.creatorId + "/" + p.postId + "#" + i
            },
        ) { i ->
            val post = state.postResults[i]
            PostCard(post = post) {
                // 保存搜索结果顺序快照：详情页滑动沿搜索结果顺序切篇
                viewModel.savePostSequence("global-posts", state.postResults)
                val pos = state.postResults.indexOfFirst {
                    it.service == post.service &&
                        it.creatorId == post.creatorId && it.postId == post.postId
                }
                navController.navigate(
                    Routes.post(post.service, post.creatorId, post.postId, "global-posts", pos),
                )
            }
        }
        if (state.discordHits.isNotEmpty()) {
            item {
                AppText(
                    "Discord 结果（${state.discordHits.size}）",
                    style = AppTextStyle.TITLE,
                    modifier = Modifier.padding(16.dp),
                )
            }
            items(state.discordHits.size, key = { i -> "discord-" + state.discordHits[i].id + "#" + i }) { i ->
                val hit = state.discordHits[i]
                AppListItem(
                    title = hit.excerpt ?: hit.id,
                    summary = buildString {
                        append("discord · ").append(hit.server).append(" / ").append(hit.channel)
                        hit.published?.let { append(" · ").append(Fmt.relativeIso(it)) }
                    },
                    onClick = null,
                )
            }
        }
    }
}

@Composable
private fun ArchiveResults(
    state: SearchViewModel.UiState,
    viewModel: SearchViewModel,
    navController: NavHostController,
) {
    val listState = rememberLazyListState()
    LazyColumn(
        Modifier.fillMaxSize().appListModifier(),
        state = listState,
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        if (state.archiveResults.isEmpty()) {
            item { AppEmptyState(state.hint ?: "本地归档没有匹配内容") }
        }
        items(
            state.archiveResults.size,
            key = { i ->
                val p = state.archiveResults[i]
                "archive-" + p.service + "/" + p.creatorId + "/" + p.postId + "#" + i
            },
        ) { i ->
            val post = state.archiveResults[i]
            PostCard(post = post) {
                // 保存离线归档匹配顺序快照：详情页滑动沿该顺序切篇
                viewModel.savePostSequence("global-archive", state.archiveResults)
                val pos = state.archiveResults.indexOfFirst {
                    it.service == post.service &&
                        it.creatorId == post.creatorId && it.postId == post.postId
                }
                navController.navigate(
                    Routes.post(post.service, post.creatorId, post.postId, "global-archive", pos),
                )
            }
        }
    }
}

@Composable
private fun CreatorsResults(
    state: SearchViewModel.UiState,
    baseUrl: String,
    navController: NavHostController,
) {
    LazyColumn(
        Modifier.fillMaxSize().appListModifier(),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        if (state.creatorResults.isEmpty()) {
            item { AppEmptyState(state.hint ?: "没有匹配的创作者") }
        }
        items(
            state.creatorResults.size,
            key = { i -> state.creatorResults[i].service + "/" + state.creatorResults[i].id + "#" + i },
        ) { i ->
            val creator = state.creatorResults[i]
            CreatorRow(
                name = creator.name,
                service = creator.service,
                creatorId = creator.id,
                baseUrl = baseUrl,
                favorited = creator.favorited,
                updatedText = Fmt.relative(creator.updated),
                // 档案里有这号人但还没有导入内容：与发现页同一套「未导入」标记
                extraSuffix = if (!creator.everImported) "未导入" else null,
                onClick = { navController.navigate(Routes.creator(creator.service, creator.id)) },
            )
        }
    }
}

/** 结果排序选项（横向 chip，与发现页的筛选 chip 同款观感）。 */
@Composable
private fun SortChips(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
    ) {
        items(options.size) { i ->
            val colors = com.archive.app.ui.theme.LocalPurrColors.current
            AppCard(onClick = { onSelect(i) }) {
                AppText(
                    options[i],
                    style = AppTextStyle.SMALL,
                    color = if (i == selected) colors.primary else colors.textSecondary,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}
