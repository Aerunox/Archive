package com.archive.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavHostController
import androidx.paging.LoadState
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.filter
import androidx.paging.map
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import com.archive.core.store.SettingsManager
import com.archive.app.data.toRef
import com.archive.data.repository.BookmarkManager
import com.archive.data.repository.CreatorSubscriptionRepository
import com.archive.app.data.repo.FavoriteSeqRepository
import com.archive.app.data.repo.PostRepository
import com.archive.app.domain.PostSummary
import com.archive.app.ui.components.PostSortMenu
import com.archive.app.util.FavedSeqIndex
import com.archive.app.util.PostSortMode
import com.archive.app.util.sortedFor
import com.archive.app.ui.components.LocalAppMenuController
import com.archive.app.ui.components.ExpandableSearchField
import com.archive.app.ui.components.isPostSelectionActive
import com.archive.app.ui.components.selectionChromeHidden
import com.archive.app.ui.components.ScrollToTopButton
import com.archive.app.ui.components.rememberGridScrollToTopState
import com.archive.app.ui.components.PostCard
import com.archive.app.ui.design.AppButton
import com.archive.app.ui.design.AppEmptyState
import com.archive.app.ui.design.AppIconButton
import com.archive.app.ui.design.AppErrorState
import com.archive.app.ui.design.AppLoadingItem
import com.archive.app.ui.design.AppPullToRefresh
import com.archive.app.ui.design.AppText
import com.archive.app.ui.design.AppTextStyle
import com.archive.app.ui.design.AppScaffold
import com.archive.app.ui.design.LocalBottomBarScrollState
import com.archive.app.ui.theme.LocalPurrColors
import com.archive.app.ui.design.ProvideBottomBarScrollState
import com.archive.app.ui.design.hideBottomBarOnScroll
import com.archive.app.ui.design.rememberAppBottomBarScrollState
import com.archive.app.ui.design.appListModifier
import com.archive.app.ui.design.lucide.LucideIcons
import com.archive.app.ui.navigation.Routes
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val postRepository: PostRepository,
    private val bookmarkManager: BookmarkManager,
    private val settingsManager: SettingsManager,
    private val favoriteSeqRepository: FavoriteSeqRepository,
    creatorSubscriptionRepository: CreatorSubscriptionRepository,
    private val postSequenceStore: com.archive.app.data.PostSequenceStore,
) : ViewModel() {

    /** 打开详情前保存「当前列表的帖子顺序」：详情页滑动沿打开它的那个列表切篇。 */
    fun savePostSequence(key: String, posts: List<PostSummary>) {
        postSequenceStore.put(key, posts.map { it.toRef() })
    }


    val unreadNotifications: StateFlow<Int> =
        creatorSubscriptionRepository.observeUnreadCount()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    /** 排序方式（四个列表页共用一套）；只作用于**已加载**的内容，翻页仍走 Paging。 */
    val sortMode = MutableStateFlow(PostSortMode.PUBLISHED_DESC)

    /** 云端收藏序号索引（「按收藏时间排序」用）。 */
    private val favedIndex: StateFlow<FavedSeqIndex> = favoriteSeqRepository.index

    /** 已加载的帖子（按加载次序追加，刷新时清空）——排序的数据源。
     *  写方（Paging 的 map，可能在后台协程）与读方（combine 里排序遍历）并发：
     *  同一把锁保护的可变列表 + 读侧取快照。此前用 CopyOnWriteArrayList——每次
     *  append 都复制整个底层数组，列表越长一页的写放大越大（500 条时每条复制
     *  ~4KB、一页 50 条白拷 200KB）；普通列表加锁是 O(1) 摊还写入，安全性等价。 */
    private val postsLock = Any()
    private val loadedPosts = ArrayList<PostSummary>()
    private fun snapshotPosts(): List<PostSummary> = synchronized(postsLock) { loadedPosts.toList() }
    private val loadedTick = MutableStateFlow(0)

    /** 首页信息流选项（Pawchive 对齐）：同作者仅显示一条 / 隐藏已收藏创作者。 */
    val posts: Flow<PagingData<PostSummary>> = postRepository
        .recentPager()
        .cachedIn(viewModelScope)
        .map { pagingData ->
            synchronized(postsLock) { loadedPosts.clear() }
            loadedTick.value++
            val hideBookmarked = settingsManager.isHideBookmarkedCreatorsEnabled()
            val dedupe = settingsManager.isDedupeByCreatorEnabled()
            val bookmarked = if (hideBookmarked) bookmarkManager.getBookmarkedCreators() else emptySet()
            val seenCreators = mutableSetOf<String>()
            pagingData
                .filter { post ->
                    if (hideBookmarked && (post.service to post.creatorId) in bookmarked) {
                        return@filter false
                    }
                    if (dedupe && !seenCreators.add(post.service + "/" + post.creatorId)) {
                        return@filter false
                    }
                    true
                }
                // Paging 负责加载与预取；这里把加载出来的条目录下来，交给排序后的列表渲染
                .map { post ->
                    synchronized(postsLock) { loadedPosts += post }
                    loadedTick.value++
                    post
                }
        }

    /** 已加载的首页内容按当前排序方式排好序的结果（渲染用它，翻页仍由 Paging 驱动）。 */
    val sortedPosts: StateFlow<List<PostSummary>> =
        combine(loadedTick, sortMode, favedIndex) { _, mode, faved ->
            snapshotPosts().sortedFor(mode, favedSeq = faved)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val query = MutableStateFlow("")
    val currentQuery: StateFlow<String> = query

    /** 站内搜索的已加载结果（同样支持排序；相关度需要关键词，所以排序时带上 query）。
     *  同 loadedPosts：锁保护列表 + 读侧快照（写方与 combine 读方并发）。 */
    private val searchLock = Any()
    private val loadedSearch = ArrayList<PostSummary>()
    private fun snapshotSearch(): List<PostSummary> = synchronized(searchLock) { loadedSearch.toList() }
    private val searchTick = MutableStateFlow(0)

    val searchResults: Flow<PagingData<PostSummary>> = query
        .debounce(500)
        .filter { it.trim().length >= 3 }
        .flatMapLatest { q ->
            postRepository.globalSearchPager(q.trim())
                .cachedIn(viewModelScope)
                .map { pagingData ->
                    synchronized(searchLock) { loadedSearch.clear() }
                    searchTick.value++
                    pagingData.map { post ->
                        synchronized(searchLock) { loadedSearch += post }
                        searchTick.value++
                        post
                    }
                }
        }

    val sortedSearchResults: StateFlow<List<PostSummary>> =
        combine(searchTick, sortMode, favedIndex, query) { _, mode, faved, q ->
            snapshotSearch().sortedFor(mode, q, faved)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun onQueryChange(value: String) {
        query.value = value
    }

    /** 切换排序；需要收藏序号时按需拉一次云端收藏索引。 */
    fun onSortChange(mode: PostSortMode) {
        sortMode.value = mode
        if (mode.needsFavedSeq) viewModelScope.launch { favoriteSeqRepository.ensureLoaded() }
    }

    /** 帖子流视图（网格 / 列表）全局固定：切换即保存，所有列表页与重启后一致。 */
    fun isPostViewGrid(): Boolean = settingsManager.isPostViewGrid()

    fun setPostViewGrid(grid: Boolean) = settingsManager.setPostViewGrid(grid)
}

@Composable
fun HomeScreen(
    navController: NavHostController,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val items = viewModel.posts.collectAsLazyPagingItems()
    val sortedPosts by viewModel.sortedPosts.collectAsStateWithLifecycle()
    val sortedSearch by viewModel.sortedSearchResults.collectAsStateWithLifecycle()
    val sortMode by viewModel.sortMode.collectAsStateWithLifecycle()

    val query by viewModel.currentQuery.collectAsStateWithLifecycle()
    val menuController = LocalAppMenuController.current

    var searchActive by rememberSaveable { mutableStateOf(false) }
    // 视图切换（网格 / 列表）全局固定：跟随上次选择，所有列表页与重启后一致
    var isGrid by remember { mutableStateOf(viewModel.isPostViewGrid()) }
    var menuCenter by remember { mutableStateOf(Offset.Zero) }

    // 多选模式：顶栏与多选无关的控件一律让位（搜索、通知、视图切换、全屏菜单、排序）。
    // 状态取自根组件，退出多选即自动恢复。
    val selectionScoped = isPostSelectionActive()

    // 回到顶部 / 返回刷新判定都要用滚动状态，先于 EnterRefreshEffect 声明。
    // 信息流与站内搜索结果各自独立一份滚动状态：共用的话，搜索里滚过的位置会
    // 污染信息流（关掉搜索后信息流跳到搜索的滚动位置），反之亦然。
    val gridState = rememberLazyGridState()
    val searchGridState = rememberLazyGridState()
    // 站内搜索模式：输入满 3 字即展示搜索结果（回到顶部按钮也要按它切换绑定）
    val searching = searchActive && query.trim().length >= 3
    // 每次进入（切回本标签 / 从帖子详情返回）自动刷新。**仅当停留在列表顶部时才刷新**：
    // 无占位分页整页重载后只呈现第一页，深处看完作品返回会把阅读位置打回开头，非常打断阅读；
    // 深处返回保持已加载内容与位置不动，想看新内容回到顶部再进或用下拉刷新。
    EnterRefreshEffect {
        if (gridState.firstVisibleItemIndex == 0) items.refresh()
    }
    val bottomBarState = LocalBottomBarScrollState.current
        ?: rememberAppBottomBarScrollState()
    val scrollToTop = rememberGridScrollToTopState(gridState, onReachTop = { bottomBarState?.show() })
    // 搜索结果独立的回到顶部状态（与独立滚动状态配套）
    val searchScrollToTop = rememberGridScrollToTopState(searchGridState, onReachTop = { bottomBarState?.show() })
    AppScaffold(
    ) { padding ->
        ProvideBottomBarScrollState(bottomBarState) {
        Box(Modifier.fillMaxSize()) {
            Column(
                Modifier
                    .fillMaxSize()
                    // Status-bar inset: the header must sit below the clock,
                    // not underneath it (the scaffold reports it via
                    // PaddingValues).
                    .padding(top = padding.calculateTopPadding()),
            ) {
                // In-place expanding search (requirement 1); grid/list view
                // toggle (requirement 8); fullscreen menu trigger with
                // hamburger→close morph (requirements 10 + 4).
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        // 多选时整行隐去并停止响应：多选条正压在这一带上，
                        // 留下半截按钮既难看，也仍然点得着（误触的来源之一）
                        .selectionChromeHidden(selectionScoped),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 搜索展开时让出整行：标题、通知与视图切换一起淡出，
                    // 只留搜索框（占满剩余宽度）、排序入口与全屏菜单按钮
                    AnimatedVisibility(
                        visible = !searchActive,
                        enter = fadeIn() + expandHorizontally(),
                        exit = fadeOut() + shrinkHorizontally(),
                    ) {
                        AppText("Archive", style = AppTextStyle.TITLE)
                    }
                    // 展开搜索时撤掉这个占位，把整行剩余宽度让给搜索框
                    if (!searchActive) {
                        Box(Modifier.weight(1f))
                    }
                    AnimatedVisibility(
                        visible = !searchActive,
                        enter = fadeIn() + expandHorizontally(),
                        exit = fadeOut() + shrinkHorizontally(),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // 顶栏图标随主题取色：浅色主题用主文字色（黑），深色主题保持亮色
                            val topBarIconTint = LocalPurrColors.current.textPrimary
                            // 通知铃铛
                            AppIconButton(
                                onClick = { navController.navigate(Routes.NOTIFICATIONS) },
                                icon = LucideIcons.alarm,
                                contentDescription = "通知中心",
                                tint = topBarIconTint,
                            )
                            // 网格 / 列表预览切换：图标与当前预览模式一致（网格预览显示网格，条形预览显示列表）
                            AppIconButton(
                                onClick = {
                                    isGrid = !isGrid
                                    viewModel.setPostViewGrid(isGrid)
                                },
                                icon = if (isGrid) LucideIcons.gridView else LucideIcons.listView,
                                contentDescription = if (isGrid) "当前网格预览，切换为条形预览" else "当前条形预览，切换为网格预览",
                                tint = topBarIconTint,
                            )
                        }
                    }
                    ExpandableSearchField(
                        expanded = searchActive,
                        onExpandedChange = {
                            searchActive = it
                            if (!it) viewModel.onQueryChange("")
                        },
                        query = query,
                        onQueryChange = viewModel::onQueryChange,
                        onSearch = { },
                        // 收起时只占图标一格，展开时吃满剩余宽度
                        modifier = if (searchActive) Modifier.weight(1f) else Modifier,
                        iconTint = LocalPurrColors.current.textPrimary,
                    )
                    // 原汉堡菜单位置（紧邻排序胶囊）：改为齿轮图标，仍打开全屏菜单（功能不变）
                    AppIconButton(
                        onClick = { menuController.open(menuCenter) },
                        icon = LucideIcons.settings,
                        contentDescription = "打开菜单",
                        modifier = Modifier.onGloballyPositioned { coords ->
                            menuCenter = coords.positionInRoot() +
                                Offset(coords.size.width / 2f, coords.size.height / 2f)
                        },
                        tint = LocalPurrColors.current.textPrimary,
                    )
                    // 排序入口放在标题行最右端（全屏菜单按钮之后）：只作用于**已加载**的内容
                    // （站点接口没有排序参数），站内搜索的结果同样按它排列。
                    // 多选期间随整行一起让位（行上有 selectionChromeHidden），退出多选自动回来
                    PostSortMenu(
                        current = sortMode,
                        onSelect = viewModel::onSortChange,
                        modifier = Modifier.padding(start = 4.dp),
                        note = "排序作用于已加载的帖子；「收藏时间」需登录后才有云端收藏序号",
                    )
                }

                if (searching) {
                    val results = viewModel.searchResults.collectAsLazyPagingItems()
                    PostsGridOrList(
                        gridState = searchGridState,
                        items = results,
                        sorted = sortedSearch,
                        isGrid = isGrid,
                        bottomPadding = padding.calculateBottomPadding(),
                        modifier = Modifier.weight(1f),
                        onOpen = { post ->
                            // 保存搜索结果顺序快照：详情页滑动沿搜索结果顺序切篇
                            val list = if (sortedSearch.isNotEmpty()) {
                                sortedSearch
                            } else {
                                results.itemSnapshotList.items
                            }
                            viewModel.savePostSequence("home-search", list)
                            val pos = list.indexOfFirst {
                                it.service == post.service &&
                                    it.creatorId == post.creatorId && it.postId == post.postId
                            }
                            navController.navigate(
                                Routes.post(post.service, post.creatorId, post.postId, "home-search", pos),
                            )
                        },
                        onOpenCreator = { post ->
                            navController.navigate(Routes.creator(post.service, post.creatorId))
                        },
                        emptyHint = "没有匹配的帖子",
                        errorHint = "搜索失败，请重试",
                    )
                } else {
                    AppPullToRefresh(
                        isRefreshing = items.loadState.refresh is LoadState.Loading,
                        // 此前调用 retry()：上次加载成功时它是空操作，下拉刷新形同虚设
                        onRefresh = { items.refresh() },
                        modifier = Modifier.weight(1f),
                    ) {
                        PostsGridOrList(
                            gridState = gridState,
                            items = items,
                            sorted = sortedPosts,
                            isGrid = isGrid,
                            bottomPadding = padding.calculateBottomPadding(),
                            modifier = Modifier.fillMaxSize(),
                            onOpen = { post ->
                                // 保存当前信息流的帖子顺序快照：详情页滑动沿首页顺序
                                // 切篇（而不是站点返回的作者前后篇）
                                val list = if (sortedPosts.isNotEmpty()) {
                                    sortedPosts
                                } else {
                                    items.itemSnapshotList.items
                                }
                                viewModel.savePostSequence("home-feed", list)
                                val pos = list.indexOfFirst {
                                    it.service == post.service &&
                                        it.creatorId == post.creatorId && it.postId == post.postId
                                }
                                navController.navigate(
                                    Routes.post(post.service, post.creatorId, post.postId, "home-feed", pos),
                                )
                            },
                            onOpenCreator = { post ->
                                navController.navigate(Routes.creator(post.service, post.creatorId))
                            },
                            emptyHint = "暂无内容",
                            errorHint = "加载失败，请检查网络或 Base URL",
                        )
                    }
                }
            }

            // 回到顶部：向下滚过若干行后出现在右下角（底栏之上）；
            // 搜索模式绑定搜索结果的滚动状态，与信息流各自独立
            ScrollToTopButton(
                state = if (searching) searchScrollToTop else scrollToTop,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = padding.calculateBottomPadding() + 12.dp),
            )
        }
        }
    }
}

@Composable
private fun PostsGridOrList(
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState,
    items: LazyPagingItems<PostSummary>,
    /** 已加载内容按当前排序方式排好序的结果；为空时退回 Paging 原始顺序。 */
    sorted: List<PostSummary> = emptyList(),
    isGrid: Boolean,
    bottomPadding: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
    onOpen: (PostSummary) -> Unit,
    onOpenCreator: (PostSummary) -> Unit,
    emptyHint: String,
    errorHint: String,
) {
    if (items.loadState.refresh is LoadState.Error && items.itemCount == 0) {
        AppErrorState(message = errorHint, onRetry = { items.retry() }, modifier = modifier)
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(if (isGrid) 2 else 1),
        state = gridState,
        modifier = modifier.appListModifier().hideBottomBarOnScroll(),
        contentPadding = PaddingValues(
            top = 4.dp,
            bottom = bottomPadding + 88.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (items.itemCount == 0 && items.loadState.refresh is LoadState.NotLoading) {
            item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(if (isGrid) 2 else 1) }) {
                AppEmptyState(emptyHint)
            }
        }
        items(
            count = items.itemCount,
            // key 与下方渲染内容用同一个取数规则：刷新窗口里 sorted 尚未同步时，
            // 不会出现「key 属于帖子 A、渲染的却是帖子 B」的错位。
            key = { index ->
                val p = sorted.getOrNull(index) ?: items.peek(index)
                if (p != null) "p/${p.service}/${p.creatorId}/${p.postId}" else "paging/$index"
            },
        ) { index ->
            // 必须无条件触碰 Paging 条目：翻页与预取由对条目的访问驱动。此前只在
            // sorted 缺项时才触碰，滚到已加载末尾后不再加载后续页 —— 表现为
            // 「浏览作品只能浏览一部分」（1.0.9 回归）
            items[index]
            // 触碰 Paging 的条目只为让它继续预取下一页；渲染顺序用排序后的列表
            val post = sorted.getOrNull(index) ?: items[index] ?: return@items
            Box(Modifier.animateItem()) {
                PostCard(
                    post = post,
                    compact = isGrid,
                    onOpenCreator = { onOpenCreator(post) },
                ) { onOpen(post) }
            }
        }
        when (items.loadState.append) {
            is LoadState.Loading -> item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(if (isGrid) 2 else 1) }) {
                AppLoadingItem()
            }
            is LoadState.Error -> item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(if (isGrid) 2 else 1) }) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        AppText("加载更多失败", style = AppTextStyle.SECONDARY)
                        AppButton("重试", { items.retry() }, Modifier.padding(top = 8.dp), primary = false)
                    }
                }
            }
            else -> Unit
        }
    }
}
