package com.archive.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavHostController
import com.archive.core.model.FavoriteCreator
import com.archive.core.model.FavoritePost
import com.archive.core.api.ApiConstants
import com.archive.data.repository.AuthRepository
import com.archive.app.data.SettingsRepository
import com.archive.app.data.remote.UrlProvider
import com.archive.app.data.repo.LocalStore
import com.archive.app.domain.Attachment
import com.archive.app.domain.PostSummary
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import com.archive.app.ui.components.CreatorAvatar
import com.archive.app.ui.components.ScrollToTopButton
import com.archive.app.ui.components.ScrollToTopState
import com.archive.app.ui.components.rememberGridScrollToTopState
import com.archive.app.ui.components.postSelection
import com.archive.app.ui.components.AppTabRow
import com.archive.app.ui.components.PostCard
import com.archive.app.ui.components.ThumbImage
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.archive.app.ui.design.AppCard
import com.archive.app.ui.design.AppButton
import com.archive.app.ui.design.AppEmptyState
import com.archive.app.ui.design.AppErrorState
import com.archive.app.ui.design.AppIconButton
import com.archive.app.ui.design.AppListItem
import com.archive.app.ui.design.AppLoading
import com.archive.app.ui.design.AppLoadingItem
import com.archive.app.ui.design.AppPullToRefresh
import com.archive.app.ui.design.AppScaffold
import com.archive.app.ui.design.LocalBottomBarScrollState
import com.archive.app.ui.design.hideBottomBarOnScroll
import com.archive.app.ui.design.rememberAppBottomBarScrollState
import com.archive.app.ui.design.AppSearchField
import com.archive.app.ui.design.AppText
import com.archive.app.ui.design.AppTextStyle
import com.archive.app.ui.design.AppTopBar
import com.archive.app.ui.design.appListModifier
import com.archive.app.ui.design.lucide.LucideIcons
import com.archive.app.ui.navigation.Routes
import com.archive.app.ui.theme.LocalPurrColors
import com.archive.app.util.Fmt
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import com.archive.app.util.PostSortMode
import com.archive.app.util.sortedFor
import com.archive.app.util.CreatorSortMode
import com.archive.app.util.publishedEpoch
import com.archive.app.util.sortedForCreators
import com.archive.app.ui.components.CreatorSortMenu
import com.archive.app.ui.components.PostSortMenu
import com.archive.app.ui.components.isPostSelectionActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch

/**
 * 收藏：帖子收藏 / 作者收藏，**数据均来自账号云端收藏**（需登录）。
 *
 * 未登录时展示登录引导；无需登录的本地收藏仍保留在本地库中。
 */
@HiltViewModel
class FavoritesViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val localStore: LocalStore,
    settingsRepository: SettingsRepository,
    private val settingsManager: com.archive.core.store.SettingsManager,
    private val creatorSequenceStore: com.archive.app.data.CreatorSequenceStore,
) : ViewModel() {

    /** 保存收藏作者列表顺序快照，供作者页左右滑动沿同一顺序切换。 */
    fun saveCreatorSequence(key: String, creators: List<FavoriteCreator>) {
        creatorSequenceStore.put(
            key,
            creators.map { com.archive.app.data.CreatorRef(it.service, it.id) },
        )
    }

    /** 帖子流视图（方形网格 / 条形列表）：与首页、作者页共用同一偏好。 */
    fun isPostViewGrid(): Boolean = settingsManager.isPostViewGrid()
    fun setPostViewGrid(grid: Boolean) = settingsManager.setPostViewGrid(grid)

    /** 收藏作者视图（方形网格 / 条形列表）：独立持久化。 */
    fun isCreatorViewGrid(): Boolean = settingsManager.isCreatorViewGrid()
    fun setCreatorViewGrid(grid: Boolean) = settingsManager.setCreatorViewGrid(grid)

    data class ListState<T>(
        val items: List<T> = emptyList(),
        val loading: Boolean = false,
        val loadingMore: Boolean = false,
        val endReached: Boolean = false,
        val error: String? = null,
    )

    val loggedIn = MutableStateFlow(authRepository.isLoggedIn())
    val username = MutableStateFlow(authRepository.getUsername())

    val baseUrl = settingsRepository.settings
        .map { it.baseUrl }
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    val posts = MutableStateFlow(ListState<FavoritePost>())
    val creators = MutableStateFlow(ListState<FavoriteCreator>())

    /** 排序方式：只作用于**已加载**的收藏内容（站点接口没有排序参数）。
     *  持久化到 DataStore：退出 / 返回收藏页后保持上次选择，不重置回默认。 */
    val sortMode = MutableStateFlow(
        PostSortMode.entries[
            settingsManager.getPostSortMode(PostSortMode.PUBLISHED_DESC.ordinal)
                .coerceIn(0, PostSortMode.entries.lastIndex),
        ],
    )

    /** 已加载的收藏帖子按当前排序方式排好序（渲染用；「加载更多」拿到的仍是云端顺序）。 */
    val sortedPosts: StateFlow<List<FavoritePost>> =
        combine(posts, sortMode) { state, mode -> state.items.sortedFor(mode) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setSortMode(mode: PostSortMode) {
        sortMode.value = mode
        settingsManager.setPostSortMode(mode.ordinal)
    }

    init {
        refreshAll()
    }

    /**
     * 进入页面 / 下拉时的刷新入口。
     *
     * [refreshPosts] = 是否重置帖子流。同账号从帖子详情深处返回时传 false：
     * 重置会把已加载的多页内容缩回第一页（无占位分页），阅读位置被打回开头；
     * 换号/退出后列表刚清空，必须整页重置，不受该开关影响。
     */
    fun refreshAll(refreshPosts: Boolean = true) {
        loggedIn.value = authRepository.isLoggedIn()
        val newUser = authRepository.getUsername()
        // 只有换了账号（或退出登录）才清空：上一个账号的收藏不能在刷新期间继续展示。
        // 同一账号重进页面保留已加载内容，后台刷新的进行状态由下拉指示器承载
        // （内置组件的 refresh-on-entry 设计，与发现页一致）。
        val accountChanged = newUser != username.value
        username.value = newUser
        if (!loggedIn.value || accountChanged) {
            posts.value = ListState()
            creators.value = ListState()
            rawCreators = emptyList()
            serverOffset = 0
            // 退出 / 换号：让上一个账号仍在途的帖子、作者请求全部作废（回调按代际丢弃），
            // 不能等它们返回后再把旧账号的数据写进刚清空的列表。
            requestGen++
            creatorRequestGen++
        }
        if (!loggedIn.value) return
        if (accountChanged) {
            // 换号 / 退出后的首次加载：列表已清空，必须整页重置
            loadPosts(reset = true)
            loadCreators()
            return
        }
        loadCreators()
        if (refreshPosts) loadPosts(reset = true)
    }

    /** 请求代际号：reset 会清空列表，在途的 loadMore 回调晚于 reset 时
     *  若不校验，旧页数据会被 append 进刷新后的空列表。回调时校验代际即可挡掉。 */
    private var requestGen = 0

    /**
     * 收藏帖子的**服务端**分页游标（原始行数，不是去重后的条数）。
     *
     * 站点每页固定返回 [ApiConstants.PAGE_SIZE] 行，其中可能出现同一帖的多条 faved_seq；
     * 本地展示会按帖去重，但下一次请求的 `o` 必须按「服务端已消费的原始行数」推进，
     * 否则会重复取到上一页尾部，甚至整页都是已见条目而提前判定到底。失败时保持原值不动。
     */
    private var serverOffset = 0

    fun loadPosts(reset: Boolean) {
        val current = posts.value
        if (!reset && (current.loading || current.loadingMore || current.endReached)) return
        val gen = ++requestGen
        // 状态同步置位：自动续页与手动点击可能落在同一帧，靠它把重复请求挡掉。
        // reset **不清空已加载的列表**：下拉刷新时内容保持可见，刷新状态由
        // AppPullToRefresh 的内置指示器承载（与首页/发现页一致）；整屏加载占位
        // 只由 Tab 里「loading 且无内容」的分支负责（真·首次加载）。
        posts.value = if (reset) {
            current.copy(loading = true, error = null, endReached = false)
        } else {
            current.copy(loadingMore = true, error = null)
        }
        viewModelScope.launch {
            authRepository.syncFavoritePosts(
                offset = if (reset) null else serverOffset,
                forceRefresh = reset,
            ).onSuccess { page ->
                // 已被更新的请求取代（如 loadMore 在途时来了 reset），丢弃本次结果
                if (gen != requestGen) return@onSuccess
                val existing = posts.value.items
                // 站点按 offset 分页时会返回重复条目（同一帖两条 faved_seq），
                // 而 LazyColumn 的 key 重复会直接抛异常 —— 这里按「服务/作者/帖」去重。
                // reset（首屏加载 / 下拉刷新）是**整页替换**：只对本页去重，
                // 绝不能拿状态里残留的旧列表当前缀过滤 —— reset 不清 items（为了刷新时
                // 内容保持可见），若还拿旧 items 参与去重，服务端返回同一页时每条都会被
                // 判成「已存在」，列表被刷成空 → 界面显示「账号「xxx」还没有收藏的帖子」，
                // 必须再手动下拉一次（此时 items 已空、去重不再过滤）才恢复。
                val seen = if (reset) {
                    HashSet<String>(page.size)
                } else {
                    existing.mapTo(HashSet(existing.size)) { it.identityKey() }
                }
                val fresh = page.filter { seen.add(it.identityKey()) }
                // 分页游标按原始页长度推进；到底只由「返回不足一页」判断。
                // 整页都是重复条目只代表本地没有新帖可展示，不代表服务端没有下一页。
                serverOffset = if (reset) page.size else serverOffset + page.size
                posts.value = posts.value.copy(
                    items = if (reset) fresh else existing + fresh,
                    loading = false,
                    loadingMore = false,
                    endReached = page.size < ApiConstants.PAGE_SIZE,
                    error = null,
                )
            }.onFailure { error ->
                if (gen != requestGen) return@onFailure
                posts.value = posts.value.copy(
                    loading = false,
                    loadingMore = false,
                    error = error.message ?: "加载收藏帖子失败",
                )
            }
        }
    }

    /** 作者列表请求代际：换号 / 退出 / 新一次加载都会自增，旧账号的响应到达时被丢弃。 */
    private var creatorRequestGen = 0

    fun loadCreators() {
        val current = creators.value
        val gen = ++creatorRequestGen
        // 登录态是这次请求是否还有意义的前提：已退出就清空并作废在途请求。
        val loggedInNow = authRepository.isLoggedIn()
        loggedIn.value = loggedInNow
        if (!loggedInNow) {
            rawCreators = emptyList()
            creators.value = ListState()
            return
        }
        // 不再用 `current.loading` 早退：账号切换 / 重进页面时旧请求可能仍在途，
        // 若直接 return 会连新账号的请求都不发；这里强制发新请求并以代际淘汰旧的。
        creators.value = current.copy(loading = true, error = null)
        viewModelScope.launch {
            authRepository.syncFavoriteCreators(forceRefresh = true)
                .onSuccess { list ->
                    // 过期请求（更新的加载 / 换号 / 退出）或已退出登录：结果一律丢弃
                    if (gen != creatorRequestGen || !authRepository.isLoggedIn()) return@onSuccess
                    rawCreators = list
                    creators.value = ListState(items = sortCreators(list, creatorSortMode.value))
                }
                .onFailure { error ->
                    if (gen != creatorRequestGen || !authRepository.isLoggedIn()) return@onFailure
                    // 失败**不清空已有列表**（错误行内联在列表末尾展示）：
                    // 下拉重试时内容保持可见，与 posts 的失败路径一致
                    creators.value = creators.value.copy(
                        loading = false,
                        error = error.message ?: "加载收藏作者失败",
                    )
                }
        }
    }

    /** 云端收藏创作者的原始顺序（切换排序时重排用）。 */
    private var rawCreators: List<FavoriteCreator> = emptyList()

    /** 收藏页优先显示的标签（0 = 帖子，1 = 作者）：跟随上次浏览的选择。 */
    fun initialTab(): Int = settingsManager.getFavoritesInitialTab().coerceIn(0, 1)

    fun setInitialTab(tab: Int) = settingsManager.setFavoritesInitialTab(tab)

    /** 收藏作者的排序方式（收藏序号 / 更新时间）。同样持久化，退出后不重置。 */
    val creatorSortMode = MutableStateFlow(
        CreatorSortMode.entries[
            settingsManager.getCreatorSortMode(CreatorSortMode.UPDATED_DESC.ordinal)
                .coerceIn(0, CreatorSortMode.entries.lastIndex),
        ],
    )

    fun setCreatorSort(mode: CreatorSortMode) {
        creatorSortMode.value = mode
        settingsManager.setCreatorSortMode(mode.ordinal)
        creators.value = creators.value.copy(items = sortCreators(rawCreators, mode))
    }

    /** 云端 `updated` 是 ISO 字符串、`faved_seq` 是收藏序号，两者都是「越大越靠前/越新」。 */
    private fun sortCreators(list: List<FavoriteCreator>, mode: CreatorSortMode): List<FavoriteCreator> =
        list.sortedForCreators(
            mode,
            updatedOf = { publishedEpoch(it.updated) },
            favedOf = { it.favedSeq },
        )

    /** 取消收藏帖子（云端 + 本地归档索引 + 本地收藏一起清理）。 */
    fun unfavoritePost(post: FavoritePost) {
        viewModelScope.launch {
            authRepository.removePostFromFavorites(post.service, post.user, post.id)
                .onSuccess {
                    posts.value = posts.value.copy(
                        items = posts.value.items.filterNot { it.id == post.id && it.user == post.user },
                    )
                    localStore.removeFavorite(post.service, post.user, post.id)
                }
                .onFailure { posts.value = posts.value.copy(error = it.message ?: "取消收藏失败") }
        }
    }

    /** 取消收藏作者（云端）。 */
    fun unfavoriteCreator(creator: FavoriteCreator) {
        viewModelScope.launch {
            authRepository.removeCreatorFromFavorites(creator.service, creator.id)
                .onSuccess {
                    // 同步更新「原始顺序」的数据源，否则 setCreatorSort 会用旧 rawCreators
                    // 重排，把刚取消的作者复活。之后统一按当前排序方式重建展示列表。
                    rawCreators = rawCreators.filterNot {
                        it.id == creator.id && it.service == creator.service
                    }
                    creators.value = creators.value.copy(
                        items = sortCreators(rawCreators, creatorSortMode.value),
                    )
                }
                .onFailure { creators.value = creators.value.copy(error = it.message ?: "取消收藏失败") }
        }
    }
}

/** 收藏帖的稳定标识：云端可能把同一帖返回两次（两条 faved_seq），用它去重。 */
private fun FavoritePost.identityKey(): String = "$service/$user/$id"

private fun FavoritePost.fileOrNull(): com.archive.core.model.PostFile? = file

private fun FavoritePost.postCover(): Attachment? {
    val f = fileOrNull()
    val path = f?.path
    if (path != null) return Attachment(f.name, path)
    val attachment = attachments?.firstOrNull { !it.path.isNullOrBlank() } ?: return null
    return Attachment(attachment.name, attachment.path.orEmpty())
}

private fun FavoritePost.toSummary(): PostSummary = PostSummary(
    service = service,
    creatorId = user,
    postId = id,
    title = title?.ifBlank { null } ?: "(无标题)",
    excerpt = com.archive.app.util.HtmlParser.htmlToPlainText(content)
        .take(160)
        .takeIf { it.isNotBlank() },
    published = published,
    cover = postCover(),
    previewOnly = fileOrNull()?.previewOnly ?: false,
)

@Composable
fun FavoritesScreen(
    navController: NavHostController,
    viewModel: FavoritesViewModel = hiltViewModel(),
) {
    val loggedIn by viewModel.loggedIn.collectAsStateWithLifecycle()
    val username by viewModel.username.collectAsStateWithLifecycle()
    val postsState by viewModel.posts.collectAsStateWithLifecycle()
    val creatorsState by viewModel.creators.collectAsStateWithLifecycle()
    val baseUrl by viewModel.baseUrl.collectAsStateWithLifecycle()
    val sortMode by viewModel.sortMode.collectAsStateWithLifecycle()
    val sortedPosts by viewModel.sortedPosts.collectAsStateWithLifecycle()
    val creatorSortMode by viewModel.creatorSortMode.collectAsStateWithLifecycle()
    // 优先显示的标签跟随上次浏览的选择（持久化，冷启动也生效）
    var tab by rememberSaveable { mutableIntStateOf(viewModel.initialTab()) }

    // 顶栏搜索：左上角放大镜进入搜索态，顶栏原位变成搜索栏过滤**已加载**的收藏内容；
    // 帖子标签按帖子标题过滤，作者标签按作者名称 / ID 过滤（各自独立关键词）。
    // 点 ❌（或「取消」）清空当前标签关键词并退出搜索态，顶栏恢复原状。
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var postQuery by rememberSaveable { mutableStateOf("") }
    var creatorQuery by rememberSaveable { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    val filteredPosts = remember(sortedPosts, postQuery) {
        val q = postQuery.trim()
        if (q.isEmpty()) sortedPosts
        else sortedPosts.filter { (it.title ?: "").contains(q, ignoreCase = true) }
    }
    val filteredCreators = remember(creatorsState.items, creatorQuery) {
        val q = creatorQuery.trim()
        if (q.isEmpty()) creatorsState.items
        else creatorsState.items.filter {
            it.name.contains(q, ignoreCase = true) || it.id.contains(q, ignoreCase = true)
        }
    }

    val postsGridState = rememberLazyGridState()
    val creatorsGridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    // 视图切换（网格/列表）后直接回顶：条目顺序没变，立即滚即可
    fun scrollCurrentTabToTop() {
        scope.launch {
            if (tab == 0) postsGridState.scrollToItem(0) else creatorsGridState.scrollToItem(0)
        }
    }
    // 排序切换后的回顶：不能立刻滚 —— 重排后 LazyGrid 会按 key 保住「旧的第一项」在
    // 新顺序里的位置，看起来就像没回到第一行。这里先记下当前列表，等重排后的新列表
    // 真正进入组合（或 300ms 兜底，兼容选了同一项没触发重排的情况）并布局一帧后再归零。
    var pendingSortScroll by remember { mutableStateOf(false) }
    var sortScrollTab by remember { mutableIntStateOf(0) }
    var sortScrollFrom by remember { mutableStateOf<Any?>(null) }
    fun scrollCurrentTabToTopAfterSort() {
        sortScrollTab = tab
        sortScrollFrom = if (tab == 0) filteredPosts else filteredCreators
        pendingSortScroll = true
    }
    LaunchedEffect(pendingSortScroll, tab, filteredPosts, filteredCreators) {
        if (!pendingSortScroll) return@LaunchedEffect
        val current = if (sortScrollTab == 0) filteredPosts else filteredCreators
        if (current === sortScrollFrom) {
            // 新的排序结果还没到（或选了同一项不会重排）：最多等 300ms；
            // 新列表一到本 effect 会以新参数重启，立刻往下走
            withTimeoutOrNull(300) { delay(300) }
            if (!pendingSortScroll) return@LaunchedEffect
        }
        withFrameNanos { }
        withFrameNanos { }
        if (sortScrollTab == 0) {
            postsGridState.scrollToItem(0)
        } else {
            creatorsGridState.scrollToItem(0)
        }
        pendingSortScroll = false
    }
    // 方形网格 / 条形列表切换：帖子与首页共用偏好，作者独立一份
    var isPostsGrid by remember { mutableStateOf(viewModel.isPostViewGrid()) }
    var isCreatorsGrid by remember { mutableStateOf(viewModel.isCreatorViewGrid()) }
    // 每次进入自动刷新账号收藏。**帖子流只有停留在顶部才重置**：重置后只保留
    // 第一页，深处看完作品返回会把阅读位置打回开头；深处返回保持原样，
    // 想看最新收藏回到顶部重进或下拉刷新。作者列表为全量刷新（key 稳定不丢位置）。
    EnterRefreshEffect {
        viewModel.refreshAll(refreshPosts = postsGridState.firstVisibleItemIndex == 0)
    }

    // 多选模式：与多选无关的排序控件让位（退出多选自动恢复）
    val selectionScoped = isPostSelectionActive()
    val bottomBarState = LocalBottomBarScrollState.current
        ?: rememberAppBottomBarScrollState()
    val postsScrollToTop = rememberGridScrollToTopState(postsGridState, onReachTop = { bottomBarState?.show() })
    val creatorsScrollToTop = rememberGridScrollToTopState(creatorsGridState, onReachTop = { bottomBarState?.show() })
    AppScaffold(
        topBar = {
            if (searchActive) {
                // 搜索态：顶栏原位变成搜索栏（自带状态栏内边距，与正常顶栏同高对齐）
                AppSearchField(
                    query = if (tab == 0) postQuery else creatorQuery,
                    onQueryChange = { if (tab == 0) postQuery = it else creatorQuery = it },
                    onSearch = { keyboard?.hide() },
                    placeholder = if (tab == 0) "搜索已收藏的帖子（标题）" else "搜索已收藏的作者（名称 / ID）",
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    trailing = {
                        // ❌：清空关键词并退出搜索态，顶栏恢复原状
                        AppIconButton(
                            onClick = {
                                if (tab == 0) postQuery = "" else creatorQuery = ""
                                searchActive = false
                                keyboard?.hide()
                            },
                            icon = LucideIcons.close,
                            contentDescription = "退出搜索",
                        )
                    },
                )
            } else {
                // 自定义顶栏：Box 叠加布局 —— 标题以**整条顶栏宽度**为基准绝对居中，
                // 搜索按钮悬浮左上、排序菜单悬浮右侧；两侧控件宽度不对称时标题也不偏移。
                // 状态栏内边距自己补，高度与 AppTopBar 对齐。
                Box(
                    Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                ) {
                    // 居中标题（第二层：不受两侧控件宽度影响）
                    AppText(
                        "收藏",
                        style = AppTextStyle.TITLE,
                        modifier = Modifier.align(Alignment.Center),
                    )
                    // 左上角搜索入口（未登录无可搜内容、多选期间让位，退出多选自动恢复）
                    if (loggedIn && !selectionScoped) {
                        AppIconButton(
                            onClick = { searchActive = true },
                            icon = LucideIcons.search,
                            contentDescription = if (tab == 0) "搜索收藏帖子" else "搜索收藏作者",
                            modifier = Modifier.align(Alignment.CenterStart),
                        )
                    }
                    // 排序入口收进标题行右侧：只影响展示顺序（云端「加载更多」拿到的仍是接口顺序）；
                    // 未登录没有可排序的内容，多选期间让位（退出多选自动恢复）
                    if (loggedIn && !selectionScoped) {
                        Row(
                            Modifier.align(Alignment.CenterEnd),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // 方形网格 / 条形列表切换：与首页右上角同款图标、同尺寸，纯白，紧邻排序胶囊
                            IconButton(
                                onClick = {
                                    if (tab == 0) {
                                        isPostsGrid = !isPostsGrid
                                        viewModel.setPostViewGrid(isPostsGrid)
                                    } else {
                                        isCreatorsGrid = !isCreatorsGrid
                                        viewModel.setCreatorViewGrid(isCreatorsGrid)
                                    }
                                    scrollCurrentTabToTop()
                                },
                            ) {
                                val grid = if (tab == 0) isPostsGrid else isCreatorsGrid
                                Icon(
                                    imageVector = if (grid) LucideIcons.listView else LucideIcons.gridView,
                                    contentDescription = if (grid) "切换为列表视图" else "切换为网格视图",
                                    tint = Color.White,
                                )
                            }
                            if (tab == 0) {
                                PostSortMenu(
                                    current = sortMode,
                                    onSelect = {
                                        viewModel.setSortMode(it)
                                        scrollCurrentTabToTopAfterSort()
                                    },
                                    // 收藏页没有搜索关键词，「相关度」没有意义，不列出来
                                    hiddenModes = setOf(PostSortMode.RELEVANCE),
                                    note = "排序作用于已加载的收藏；「收藏时间」用的是云端收藏序号",
                                )
                            } else {
                                CreatorSortMenu(
                                    current = creatorSortMode,
                                    onSelect = {
                                        viewModel.setCreatorSort(it)
                                        scrollCurrentTabToTopAfterSort()
                                    },
                                    // 收藏作者列表没有搜索关键词，「相关度」在这里无从计算
                                    hiddenModes = setOf(CreatorSortMode.RELEVANCE),
                                    note = "排序作用于已加载的收藏作者",
                                )
                            }
                        }
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding()),
        ) {
            if (!loggedIn) {
                AppEmptyState(
                    "收藏来自账号云端收藏\n登录后可查看收藏的帖子与作者",
                )
                AppButton(
                    text = "去登录",
                    onClick = { navController.navigate(Routes.LOGIN) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 32.dp)
                        .padding(bottom = padding.calculateBottomPadding() + 24.dp),
                )
                return@Column
            }

            AppTabRow(
                tabs = listOf(
                    "帖子（${postsState.items.size}）",
                    "作者（${creatorsState.items.size}）",
                ),
                selected = tab,
                modifier = Modifier.padding(top = 4.dp),
            ) {
                tab = it
                viewModel.setInitialTab(it)
            }

            AppPullToRefresh(
                isRefreshing = if (tab == 0) postsState.loading else creatorsState.loading,
                onRefresh = {
                    if (tab == 0) viewModel.loadPosts(reset = true) else viewModel.loadCreators()
                },
            ) {
            when (tab) {
                0 -> PostsTab(
                    bottomBarState = bottomBarState,
                    gridState = postsGridState,
                    scrollToTop = postsScrollToTop,
                    state = postsState.copy(items = filteredPosts),
                    isGrid = isPostsGrid,
                    searchQuery = postQuery.takeIf { it.isNotBlank() },
                    baseUrl = baseUrl,
                    username = username,
                    bottomPadding = padding.calculateBottomPadding(),
                    onOpen = { post ->
                        navController.navigate(Routes.post(post.service, post.user, post.id))
                    },
                    onRemove = { viewModel.unfavoritePost(it) },
                    onRetry = { viewModel.loadPosts(reset = true) },
                    onLoadMore = { viewModel.loadPosts(reset = false) },
                )
                else -> CreatorsTab(
                    bottomBarState = bottomBarState,
                    gridState = creatorsGridState,
                    scrollToTop = creatorsScrollToTop,
                    state = creatorsState.copy(items = filteredCreators),
                    isGrid = isCreatorsGrid,
                    searchQuery = creatorQuery.takeIf { it.isNotBlank() },
                    baseUrl = baseUrl,
                    bottomPadding = padding.calculateBottomPadding(),
                    onOpen = { creator ->
                        val refs = filteredCreators.map {
                            com.archive.app.data.CreatorRef(it.service, it.id)
                        }
                        val pos = refs.indexOfFirst {
                            it.service == creator.service && it.id == creator.id
                        }
                        if (pos >= 0) {
                            viewModel.saveCreatorSequence("favorites-creators", filteredCreators)
                            navController.navigate(
                                Routes.creator(creator.service, creator.id, "favorites-creators", pos),
                            )
                        } else {
                            navController.navigate(Routes.creator(creator.service, creator.id))
                        }
                    },
                    onRemove = { viewModel.unfavoriteCreator(it) },
                    onRetry = { viewModel.loadCreators() },
                )
            }
            }
        }

        // 回到顶部：绑定当前标签的列表
        if (loggedIn) {
            ScrollToTopButton(
                state = if (tab == 0) postsScrollToTop else creatorsScrollToTop,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = padding.calculateBottomPadding() + 12.dp),
            )
        }
        }
    }
}

@Composable
private fun PostsTab(
    bottomBarState: com.archive.app.ui.design.AppBottomBarScrollState,
    gridState: LazyGridState,
    scrollToTop: ScrollToTopState,
    state: FavoritesViewModel.ListState<FavoritePost>,
    isGrid: Boolean,
    searchQuery: String? = null,
    baseUrl: String,
    username: String?,
    bottomPadding: androidx.compose.ui.unit.Dp,
    onOpen: (FavoritePost) -> Unit,
    onRemove: (FavoritePost) -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
) {
    // 「加载更多」：滚到已加载内容的末尾就自动续页；按钮只在**没法靠滚动再触发**时才出现
    // （内容不足一屏，或上一次续页失败需要手动重试）——那才是「界面已加载到上限」的状态
    val itemCount = state.items.size
    val atLoadedEnd by remember(itemCount) {
        derivedStateOf {
            val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            itemCount > 0 && lastVisible >= itemCount - 1
        }
    }
    LaunchedEffect(atLoadedEnd, state.loadingMore, state.endReached, state.error, itemCount) {
        // 失败时不再自动重试，交给下面的按钮
        if (atLoadedEnd && !state.loadingMore && !state.endReached && state.error == null) onLoadMore()
    }
    when {
        // 整屏加载占位只用于真·首次加载（无内容可显示）；下拉刷新/重进页面时
        // 列表保持可见，刷新状态由 AppPullToRefresh 的内置指示器承载
        state.loading && state.items.isEmpty() -> AppLoading()
        state.error != null && state.items.isEmpty() -> PullableState {
            AppErrorState(
                message = "加载失败：${state.error}",
                onRetry = onRetry,
            )
        }
        state.items.isEmpty() -> PullableState {
            AppEmptyState(
                if (searchQuery != null) "没有匹配「$searchQuery」的收藏帖子"
                else "账号「${username ?: ""}」还没有收藏的帖子",
            )
        }
        else -> LazyVerticalGrid(
            columns = GridCells.Fixed(if (isGrid) 2 else 1),
            modifier = bottomBarState.attach(Modifier.fillMaxSize().appListModifier()),
            state = gridState,
            contentPadding = PaddingValues(bottom = bottomPadding + 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (isGrid) 4.dp else 0.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(
                state.items.size,
                key = { state.items[it].let { f -> "${f.service}/${f.user}/${f.id}" } },
                
            ) { i ->
                val post = state.items[i]
                if (isGrid) {
                    FavoritePostSquareCard(
                        post = post,
                        baseUrl = baseUrl,
                        onOpen = { onOpen(post) },
                        onRemove = { onRemove(post) },
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PostCard(
                            post = post.toSummary(),
                            isFavorite = true,
                            onFavorite = { onRemove(post) },
                            onClick = { onOpen(post) },
                        )
                    }
                }
            }
            if (state.loadingMore) {
                item() { AppLoadingItem() }
            } else if (!state.endReached && (!gridState.canScrollForward || state.error != null)) {
                item() {
                    AppButton(
                        text = "加载更多",
                        onClick = onLoadMore,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        primary = false,
                    )
                }
            }
            state.error?.let { message ->
                item() {
                    AppText(
                        message,
                        style = AppTextStyle.SMALL,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CreatorsTab(
    bottomBarState: com.archive.app.ui.design.AppBottomBarScrollState,
    gridState: LazyGridState,
    scrollToTop: ScrollToTopState,
    state: FavoritesViewModel.ListState<FavoriteCreator>,
    isGrid: Boolean,
    searchQuery: String? = null,
    baseUrl: String,
    bottomPadding: androidx.compose.ui.unit.Dp,
    onOpen: (FavoriteCreator) -> Unit,
    onRemove: (FavoriteCreator) -> Unit,
    onRetry: () -> Unit,
) {
    when {
        // 与 PostsTab 同一套约定：整屏占位仅限「loading 且无内容」
        state.loading && state.items.isEmpty() -> AppLoading()
        state.error != null && state.items.isEmpty() -> PullableState {
            AppErrorState(
                message = "加载失败：${state.error}",
                onRetry = onRetry,
            )
        }
        state.items.isEmpty() -> PullableState {
            // 搜索过滤到 0 条与「真的没有收藏」区分开：给可行动的提示
            AppEmptyState(
                if (searchQuery != null) "没有匹配「$searchQuery」的收藏作者"
                else "还没有收藏的作者",
            )
        }
        else -> LazyVerticalGrid(
            columns = GridCells.Fixed(if (isGrid) 2 else 1),
            modifier = bottomBarState.attach(Modifier.fillMaxSize().appListModifier()),
            state = gridState,
            contentPadding = PaddingValues(
                start = if (isGrid) 4.dp else 0.dp,
                end = if (isGrid) 4.dp else 0.dp,
                bottom = bottomPadding + 12.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(if (isGrid) 4.dp else 0.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(state.items.size, key = { state.items[it].let { c -> "${c.service}/${c.id}" } }, ) { i ->
                val creator = state.items[i]
                if (isGrid) {
                    FavoriteCreatorSquareCard(
                        creator = creator,
                        baseUrl = baseUrl,
                        onOpen = { onOpen(creator) },
                        onRemove = { onRemove(creator) },
                    )
                } else {
                    FavoriteCreatorCard(
                        creator = creator,
                        baseUrl = baseUrl,
                        onOpen = { onOpen(creator) },
                        onRemove = { onRemove(creator) },
                    )
                }
            }
            state.error?.let { message ->
                item() {
                    AppText(
                        message,
                        style = AppTextStyle.SMALL,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

/**
 * 网格卡片缩放系数：按卡片可用宽度等比缩放（手机 ≈170dp 基准为 1x，1.6x 封顶）。
 * 平板固定 2 列时卡片变宽，头像 / 名字 / 作品名等同步放大，避免「大卡片配小字」。
 */
@Composable
private fun GridCardScale(content: @Composable (Float) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = (maxWidth / 170.dp).coerceIn(1f, 1.6f)
        content(scale)
    }
}

/**
 * 收藏帖子方形网格卡片：1:1 作品封面 + 单行标题 / 作者与日期 + 取消收藏。
 * 沿用 postSelection，长按多选与方块预览同时可用。
 */
@Composable
private fun FavoritePostSquareCard(
    post: FavoritePost,
    baseUrl: String,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = LocalPurrColors.current
    val title = post.title?.ifBlank { null } ?: "(无标题)"
    val date = Fmt.isoDate(post.published).take(10).drop(5).ifBlank { Fmt.relativeIso(post.published) }
    val coverUrl = post.postCover()?.path?.let { UrlProvider.thumbnailUrl(baseUrl, it) }
    AppCard(modifier = Modifier.padding(4.dp)) {
        GridCardScale { scale ->
            Column(Modifier.postSelection(post.toSummary(), onOpen)) {
                Box(Modifier.fillMaxWidth()) {
                    if (coverUrl != null) {
                        ThumbImage(
                            url = coverUrl,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)),
                            contentDescription = title,
                            cornerRadius = 0,
                        )
                    } else {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .background(colors.surfaceContainerHigh),
                        )
                    }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(
                            start = (8 * scale).dp,
                            end = (6 * scale).dp,
                            top = (6 * scale).dp,
                            bottom = (6 * scale).dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            title,
                            color = colors.textPrimary,
                            fontSize = (12 * scale).sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${post.user} · $date",
                            color = colors.textSecondary,
                            fontSize = (10 * scale).sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = (2 * scale).dp),
                        )
                    }
                    IconButton(
                        onClick = onRemove,
                        modifier = Modifier.size((20 * scale).dp),
                    ) {
                        Icon(
                            imageVector = LucideIcons.favoritesFill,
                            contentDescription = "取消收藏",
                            tint = colors.primary,
                            modifier = Modifier.size((16 * scale).dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 收藏作者方形网格卡片：1:1 方形封面 + 右上平台徽标 + 左下悬浮圆角头像 + 名称 / ID。
 */
@Composable
private fun FavoriteCreatorSquareCard(
    creator: FavoriteCreator,
    baseUrl: String,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = LocalPurrColors.current
    AppCard(
        modifier = Modifier.padding(4.dp),
        onClick = onOpen,
    ) {
        GridCardScale { scale ->
            val avatarShape = RoundedCornerShape((13 * scale).dp)
            Column {
            Box(Modifier.fillMaxWidth()) {
                ThumbImage(
                    url = UrlProvider.bannerUrl(baseUrl, creator.service, creator.id),
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)),
                    contentDescription = null,
                    blurredOverride = false,
                    cornerRadius = 0,
                )
                val brand = com.archive.app.ui.theme.serviceBrandColor(creator.service)
                    ?: colors.primary
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding((7 * scale).dp)
                        .clip(RoundedCornerShape(50))
                        .background(brand.copy(alpha = 0.20f))
                        .padding(horizontal = (7 * scale).dp, vertical = (2 * scale).dp),
                ) {
                    Text(
                        com.archive.app.ui.theme.servicePlatformLabel(creator.service),
                        color = brand,
                        fontSize = (9 * scale).sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                CreatorAvatar(
                    url = UrlProvider.iconUrl(baseUrl, creator.service, creator.id),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = (9 * scale).dp)
                        .offset(y = (23 * scale).dp)
                        .size((46 * scale).dp)
                        .clip(avatarShape)
                        .border((2 * scale).dp, colors.surfaceContainer, avatarShape),
                    contentDescription = creator.name,
                    cornerRadius = (13 * scale).roundToInt(),
                )
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(
                        start = (8 * scale).dp,
                        end = (6 * scale).dp,
                        top = (25 * scale).dp,
                        bottom = (6 * scale).dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    // 名字 + 更新时间同一行：名字过长省略号截断，时间始终完整可见
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            creator.name,
                            color = colors.textPrimary,
                            fontSize = (12 * scale).sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Fmt.shortDateTime(creator.updated)?.let { stamp ->
                            Row(
                                Modifier.padding(start = (5 * scale).dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = LucideIcons.clock,
                                    contentDescription = null,
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size((10 * scale).dp),
                                )
                                Text(
                                    stamp,
                                    color = colors.textSecondary,
                                    fontSize = (9 * scale).sp,
                                    modifier = Modifier.padding(start = (3 * scale).dp),
                                )
                            }
                        }
                    }
                    Text(
                        creator.id,
                        color = colors.textSecondary,
                        fontSize = (10 * scale).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = (2 * scale).dp),
                    )
                }
                IconButton(
                    onClick = onRemove,
                    modifier = Modifier.size((20 * scale).dp),
                ) {
                    Icon(
                        imageVector = LucideIcons.favoritesFill,
                        contentDescription = "取消收藏",
                        tint = colors.primary,
                        modifier = Modifier.size((16 * scale).dp),
                    )
                }
            }
            }
        }
    }
}

/**
 * 作者收藏卡片：横幅 + 右上平台徽标 + 左下悬浮头像 + 名称 / ID / 收藏序号 / 更新时间。
 * 颜色与圆角全部取自当前主题令牌（LocalPurrColors + AppCard），不写死品牌色。
 */
@Composable
private fun FavoriteCreatorCard(
    creator: FavoriteCreator,
    baseUrl: String,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = LocalPurrColors.current
    val avatarShape = RoundedCornerShape(18.dp)
    AppCard(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        onClick = onOpen,
    ) {
        Column {
            Box(Modifier.fillMaxWidth()) {
                ThumbImage(
                    url = UrlProvider.bannerUrl(baseUrl, creator.service, creator.id),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(132.dp),
                    contentDescription = null,
                    blurredOverride = false,
                    cornerRadius = 0,
                )
                // 平台徽标（右上）：文字与底色取**该平台品牌色** ——
                // Patreon 红字红底、Fanbox 蓝字蓝底；未知平台才回退主题色。
                // 之前两者都用主题蓝，Patreon 作者会顶着一个「蓝色标签」，
                // 看上去就像平台标错了（数据本身是对的，见 FavoriteCreator.service）。
                val brand = com.archive.app.ui.theme.serviceBrandColor(creator.service)
                    ?: colors.primary
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(50))
                        .background(brand.copy(alpha = 0.20f))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text(
                        com.archive.app.ui.theme.servicePlatformLabel(creator.service),
                        color = brand,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                // 头像（左下，压住横幅底边）：CreatorAvatar 固定不模糊
                CreatorAvatar(
                    url = UrlProvider.iconUrl(baseUrl, creator.service, creator.id),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 16.dp)
                        .offset(y = 34.dp)
                        .size(76.dp)
                        .clip(avatarShape)
                        .border(3.dp, colors.surfaceContainer, avatarShape),
                    contentDescription = creator.name,
                    cornerRadius = 18,
                )
            }
            Column(
                Modifier.padding(start = 16.dp, end = 8.dp, top = 42.dp, bottom = 12.dp),
            ) {
                Text(
                    creator.name,
                    color = colors.textPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("ID: ${creator.id}", color = colors.textSecondary, fontSize = 13.sp)
                    Box(
                        Modifier
                            .padding(horizontal = 8.dp)
                            .size(3.dp)
                            .clip(CircleShape)
                            .background(colors.textTertiary),
                    )
                    Text(
                        "收藏序号: ${creator.favedSeq ?: "-"}",
                        color = colors.textSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = onRemove,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = LucideIcons.favoritesFill,
                            contentDescription = "取消收藏",
                            tint = colors.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                creator.updated?.let { updated ->
                    // 条形预览：更新于 + 完整年月日与时分，带小时钟图标
                    Row(
                        Modifier.padding(top = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = LucideIcons.clock,
                            contentDescription = null,
                            tint = colors.textSecondary,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            "更新于 ${Fmt.isoDate(updated)}",
                            color = colors.textSecondary,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 空 / 错误状态放进一个可滚动列表：列表为空时下拉刷新依然可用（与首页一致）。 */
@Composable
private fun PullableState(content: @Composable () -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize().appListModifier(),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        item {
            Box(
                Modifier
                    .fillParentMaxHeight(0.85f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                content()
            }
        }
    }
}
