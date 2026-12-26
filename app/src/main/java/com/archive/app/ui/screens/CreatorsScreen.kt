package com.archive.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavHostController
import androidx.paging.LoadState
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import com.archive.app.data.CreatorRef
import com.archive.app.data.CreatorSequenceStore
import com.archive.app.data.SettingsRepository
import com.archive.app.data.local.CreatorEntity
import com.archive.app.data.repo.CreatorRepository
import com.archive.app.ui.LocalAppSettings
import com.archive.app.ui.components.CreatorRow
import com.archive.app.ui.components.ScrollToTopButton
import com.archive.app.ui.components.rememberListScrollToTopState
import com.archive.app.ui.design.AppButton
import com.archive.app.ui.design.AppCard
import com.archive.app.ui.design.AppEmptyState
import com.archive.app.ui.design.AppErrorState
import com.archive.app.ui.design.AppIconButton
import com.archive.app.ui.design.AppLoadingItem
import com.archive.app.ui.design.AppPullToRefresh
import com.archive.app.ui.design.AppScaffold
import com.archive.app.ui.design.LocalBottomBarScrollState
import com.archive.app.ui.design.AppSearchField
import com.archive.app.ui.design.AppText
import com.archive.app.ui.design.AppTextStyle
import com.archive.app.ui.design.AppTopBar
import com.archive.app.ui.design.appListModifier
import com.archive.app.ui.design.hideBottomBarOnScroll
import com.archive.app.ui.design.lucide.LucideIcons
import com.archive.app.ui.design.rememberAppBottomBarScrollState
import com.archive.app.ui.navigation.Routes
import com.archive.app.util.Fmt
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import com.archive.app.ui.components.CreatorSortMenu
import com.archive.app.util.CreatorSortMode
import com.archive.app.util.FanboxLink
import com.archive.app.util.readClipboardText

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class CreatorsViewModel @Inject constructor(
    private val creatorRepository: CreatorRepository,
    private val settingsRepository: SettingsRepository,
    private val creatorSequenceStore: CreatorSequenceStore,
) : ViewModel() {

    /** 保存当前发现页作者顺序快照，供作者页左右滑动沿同一顺序切换。 */
    fun saveCreatorSequence(key: String, creators: List<CreatorEntity>) {
        creatorSequenceStore.put(key, creators.map { CreatorRef(it.service, it.id) })
    }

    val service = MutableStateFlow<String?>(null)
    val query = MutableStateFlow("")
    /** 排序方式（创作者列表共用一套）：本地库直接按它 ORDER BY，翻页顺序也是对的。 */
    val sortMode = MutableStateFlow(CreatorSortMode.UPDATED_DESC)
    val refreshing = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)

    /** 输入时防抖生效；按下输入法回车/搜索键时通过 [submittedQuery] 立即生效（跳过防抖）。 */
    private val submittedQuery = MutableStateFlow("")

    /**
     * 在线按 ID 查找的结果（发现页兜底）：本地库没收录该 ID 时，提交搜索会依次探测
     * patreon / fanbox 的 profile 接口。null = 无结果；加载中用 [onlineLookingUp] 表示。
     * 命中的作者已写入本地库，下次搜索直接走本地。
     */
    val onlineLookup = MutableStateFlow<CreatorEntity?>(null)
    /** 命中来源："本地库" / "在线" / "Fanbox 链接"（决定置顶行的提示文案）。 */
    val onlineLookupSource = MutableStateFlow<String?>(null)
    val onlineLookingUp = MutableStateFlow(false)
    /**
     * 明确「是否收录」的说明（只在本页列表为空时展示）：
     * 例如粘贴 Fanbox 链接本地库没有匹配时给出「未收录 / 作者库尚未同步」的结论。
     */
    val lookupHint = MutableStateFlow<String?>(null)

    /** 最近一次触发在线查找的 ID；避免同一 ID 重复探测。 */
    private var lastLookupId: String? = null

    private val effectiveQuery: Flow<String> =
        merge(query.debounce(200), submittedQuery)
            // 粘贴 Fanbox 作者链接：把查询词归一成链接里的 handle / 数字 id 再查本地库
            // （SQL 的 name/id/publicId 匹配因此能直接命中，不必等提交）
            .map { raw -> FanboxLink.parse(raw)?.let { it.handle ?: it.creatorId } ?: raw }
            .distinctUntilChanged()

    val creators: Flow<PagingData<CreatorEntity>> = combine(
        service,
        effectiveQuery,
        sortMode,
    ) { s, q, mode -> Triple(s, q, mode) }
        .flatMapLatest { (s, q, mode) ->
            androidx.paging.Pager(
                PagingConfig(pageSize = 60, prefetchDistance = 30, enablePlaceholders = false),
            ) {
                creatorRepository.paging(
                    service = s,
                    query = q,
                    sortKey = mode.localSortKey,
                    ascending = mode.ascending,
                    // 相关度由 SQL 里的命中质量分档实现，翻页顺序同样是正确的
                    relevance = mode.isRelevance,
                )
            }.flow
        }
        .cachedIn(viewModelScope)

    /** 点键盘上的回车/搜索键：立即应用当前关键词。 */
    fun submitSearch(raw: String) {
        val trimmed = raw.trim()
        // 粘贴的是 Fanbox 作者链接：清掉来源筛选，避免结果被「Patreon」等筛选条件藏掉
        if (FanboxLink.parse(trimmed) != null && service.value != null) service.value = null
        if (trimmed == query.value) {
            submittedQuery.value = trimmed
        } else {
            query.value = trimmed
            submittedQuery.value = trimmed
        }
        applyDefaultSortForKeyword(trimmed)
        maybeLookupOnline(trimmed)
    }

    fun onServiceChange(value: String?) { service.value = value }

    fun onQueryChange(value: String) {
        val wasBlank = query.value.isBlank()
        query.value = value
        lookupHint.value = null
        if (value.isBlank()) {
            // 清空输入：之前的「ID 直查 / 链接命中」置顶行一并撤掉
            onlineLookup.value = null
            onlineLookupSource.value = null
            lastLookupId = null
        }
        // 粘贴 Fanbox 链接时清掉来源筛选（链接已经指明作者在 fanbox；若还停在 Patreon 筛选，
        // 归一后的 handle 查询会被 service 条件过滤掉，看起来像「没收录」）
        if (FanboxLink.parse(value) != null && service.value != null) service.value = null
        // 从「空」开始输入 = 一次新的搜索 → 默认排序切到相关度；清空 → 回到默认的最新更新。
        // 已经有关键词时继续改写它**不动排序**：用户手动挑的排序不该被后续打字冲掉。
        when {
            value.isBlank() && sortMode.value.isRelevance -> sortMode.value = CreatorSortMode.UPDATED_DESC
            wasBlank && value.isNotBlank() -> sortMode.value = CreatorSortMode.RELEVANCE
        }
    }

    /**
     * 搜索结果的默认排序：有关键词就是「相关度」（**每提交一次搜索都回到默认**，
     * 不继承上一次浏览/搜索时手动挑的排序）；清空关键词则回到「最新更新」——
     * 那时没有关键词，相关度无从计算，标签留着只会与实际顺序不符。
     */
    private fun applyDefaultSortForKeyword(keyword: String) {
        sortMode.value = if (keyword.isBlank()) {
            if (sortMode.value.isRelevance) CreatorSortMode.UPDATED_DESC else sortMode.value
        } else {
            CreatorSortMode.RELEVANCE
        }
    }

    fun onSortChange(mode: CreatorSortMode) { sortMode.value = mode }

    /**
     * 提交搜索后，保证用户总能看到明确的命中 / 未收录结论：
     *
     * 1. **Fanbox 作者链接** → [resolveFanboxLookup]：按 publicId / 数字 id 查本地库，
     *    旧版带数字 id 的链接本地没命中再在线 profile 兜底；
     * 2. 纯作者 ID（≥3 位）→ 本地库有则置顶「本地库」，没有则在线依次探测 patreon / fanbox
     *    的 profile 接口，命中即停并写入本地库；
     * 3. 两头都没有 → 清掉展示行（空态文案说明未命中）。
     *
     * 同一 ID 且上次已有结果时不重复探测；关键词清空时清掉展示行。
     */
    private fun maybeLookupOnline(keyword: String) {
        viewModelScope.launch {
            lookupHint.value = null
            if (keyword.isEmpty()) {
                onlineLookup.value = null
                onlineLookupSource.value = null
                lastLookupId = null
                return@launch
            }
            FanboxLink.parse(keyword)?.let { link ->
                resolveFanboxLookup(keyword, link)
                return@launch
            }
            if (!keyword.matches(Regex("[\\w-]{3,}"))) {
                onlineLookup.value = null
                onlineLookupSource.value = null
                return@launch
            }
            val localHit = runCatching { creatorRepository.byId(keyword) }.getOrNull()
            val localExact = localHit?.firstOrNull()
            if (localExact != null) {
                // 本地精确命中：直接置顶展示，不再联网
                onlineLookup.value = localExact
                onlineLookupSource.value = "本地库"
                lastLookupId = keyword
                return@launch
            }
            if (keyword == lastLookupId && onlineLookup.value != null) return@launch
            lastLookupId = keyword
            onlineLookingUp.value = true
            val found = ONLINE_LOOKUP_SERVICES.firstNotNullOfOrNull { service ->
                runCatching { creatorRepository.lookupOnline(service, keyword) }.getOrNull()
            }
            // 用户可能已改词再提交：只展示与当前关键词一致的探测结果
            if (query.value.trim() == keyword) {
                onlineLookup.value = found
                onlineLookupSource.value = if (found != null) "在线" else null
            }
            onlineLookingUp.value = false
        }
    }

    /**
     * Fanbox 作者链接 → 是否被 pawchive 收录。
     *
     * pawchive 的 fanbox 作者记录里 `publicId` 就是链接里的 handle（`xxx.fanbox.cc` 的 xxx），
     * 但 profile 端点只认数字 `id`：handle 只能靠本地作者库反查，所以库为空/过期时必须
     * 如实说明「无法判断 / 可能过期」，不能把本地没查到直接说成站点未收录。
     * 旧版 `pixiv.net/fanbox/creator/<数字 id>` 链接带了数字 id，本地没命中可在线 profile 兜底。
     */
    private suspend fun resolveFanboxLookup(keyword: String, link: FanboxLink.Parsed) {
        val handle = link.handle
        val creatorId = link.creatorId
        val local = runCatching {
            buildList {
                handle?.let { addAll(creatorRepository.byPublicId("fanbox", it)) }
                creatorId?.let { id ->
                    addAll(creatorRepository.byId(id).filter { it.service == "fanbox" })
                }
            }.distinctBy { it.service to it.id }
        }.getOrNull()
        if (query.value.trim() != keyword) return
        if (!local.isNullOrEmpty()) {
            onlineLookup.value = local.first()
            onlineLookupSource.value = "Fanbox 链接"
            lastLookupId = keyword
            return
        }
        // 不能只看 cachedCount>0：在线按 ID 查到的作者也会写进库，只有零星几行时不算「同步过」
        val librarySynced = runCatching { creatorRepository.isLibrarySynced() }.getOrDefault(false)
        if (!creatorId.isNullOrEmpty()) {
            // 旧版链接带数字 id：在线 profile 兜底（命中会写入本地库，列表随后也能搜到）
            onlineLookingUp.value = true
            val found = runCatching { creatorRepository.lookupOnline("fanbox", creatorId) }.getOrNull()
            onlineLookingUp.value = false
            if (query.value.trim() != keyword) return
            onlineLookup.value = found
            onlineLookupSource.value = if (found != null) "在线" else null
            if (found == null) {
                lookupHint.value = if (!librarySynced) {
                    "本地作者库尚未同步，且在线按 ID 未查到该 Fanbox 作者"
                } else {
                    "pawchive 未收录该 Fanbox 作者（本地作者库与在线按 ID 查找均未命中）"
                }
            }
            lastLookupId = keyword
            return
        }
        onlineLookup.value = null
        onlineLookupSource.value = null
        lookupHint.value = if (!librarySynced) {
            "本地作者库尚未同步，无法判断是否收录：请先同步作者库后再试"
        } else {
            "pawchive 未收录该 Fanbox 作者（@${handle.orEmpty()} 在本地作者库无匹配；" +
                "若作者库较旧，可下拉同步后再试）"
        }
    }

    private var syncing = false

    /**
     * 进入页面时调用：本地作者库为空则自动同步一次（首次使用无需手动点按钮），
     * 已有数据则直接用本地缓存——全量同步是 ~15MB JSON，不宜每次进页都拉。
     */
    fun onEnter() {
        viewModelScope.launch {
            // 未做过全量同步就自动拉一次：库里只有零星在线查到的行时也应补全，
            // 否则 Fanbox 链接按 publicId 反查会漏人
            if (!creatorRepository.isLibrarySynced()) refresh()
        }
    }

    /** 同步全量作者列表（单次 ~15MB JSON）到 Room；下拉刷新也走这里。 */
    fun refresh() {
        if (syncing) return
        syncing = true
        viewModelScope.launch {
            refreshing.value = true
            // 这个接口一次返回约 15MB、9 万多行全量数据，实测同一网络下 11s~109s 都出现过。
            // 进行中不加文字提示：由 AppPullToRefresh 的下拉加载动画承载（与首页一致），
            // 以免既转圈又叠一行"正在同步…"文字。
            runCatching { creatorRepository.refresh() }
                .onSuccess {
                    // 0 行时本地库不会被清空（见 replaceAllInChunks 的空列表保护），文案要如实说明
                    message.value = if (it > 0) {
                        "已同步 $it 位作者"
                    } else {
                        "服务端返回 0 位作者，本地数据保持不变"
                    }
                }
                .onFailure { message.value = "同步失败：${it.message ?: "网络错误"}（可下拉重试）" }
            refreshing.value = false
            syncing = false
        }
    }

    fun baseUrlOnce(): String = settingsRepository.baseUrlOnce()

    private companion object {
        /** 在线按 ID 查找依次探测的平台（与发现页的 service 筛选项一致）。 */
        val ONLINE_LOOKUP_SERVICES = listOf("patreon", "fanbox")
    }
}

@Composable
fun CreatorsScreen(
    navController: NavHostController,
    viewModel: CreatorsViewModel = hiltViewModel(),
) {
    val service by viewModel.service.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val sortMode by viewModel.sortMode.collectAsStateWithLifecycle()
    var expandedCreatorKey by remember { mutableStateOf<String?>(null) }
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val onlineLookup by viewModel.onlineLookup.collectAsStateWithLifecycle()
    val onlineLookupSource by viewModel.onlineLookupSource.collectAsStateWithLifecycle()
    val onlineLookingUp by viewModel.onlineLookingUp.collectAsStateWithLifecycle()
    val lookupHint by viewModel.lookupHint.collectAsStateWithLifecycle()
    val settings = LocalAppSettings.current
    val context = LocalContext.current
    val items = viewModel.creators.collectAsLazyPagingItems()

    // 每次进入自动刷新：本地作者库为空时自动同步（否则仅用本地数据，避免每次进页下载全量）
    EnterRefreshEffect { viewModel.onEnter() }
    val listState = rememberLazyListState()
    val bottomBarState = LocalBottomBarScrollState.current
    val scrollToTop = rememberListScrollToTopState(listState, onReachTop = { bottomBarState?.show() })

    // 点击进入作者页时保存当前发现页（含筛选/排序）的作者顺序快照，
    // 作者页左右滑动就沿这份顺序切上一位 / 下一位作者。
    fun openCreator(entity: CreatorEntity) {
        val snapshot = items.itemSnapshotList.items.filterNotNull()
        val refs = snapshot.map { CreatorRef(it.service, it.id) }
        val pos = refs.indexOfFirst { it.service == entity.service && it.id == entity.id }
        if (pos >= 0) {
            viewModel.saveCreatorSequence("discover", snapshot)
            navController.navigate(Routes.creator(entity.service, entity.id, "discover", pos))
        } else {
            navController.navigate(Routes.creator(entity.service, entity.id))
        }
    }

    AppScaffold(
        // 不接可折叠大标题：折叠栏会让顶栏高度随滚动变化、contentPadding 跟着变，
        // 列表反复重新测量；下拉刷新后数据整体重建时这一步会叠加成明显卡顿。
        topBar = {
            AppTopBar(
                title = "发现",
                actions = {
                    // 复制 Fanbox 作者链接后点一下：读剪贴板 → 识别链接 → 直接查是否被 pawchive 收录。
                    // 只在用户主动点按时读取剪贴板（不在进页时自动读，避免 Android 13+ 反复弹系统提示）
                    AppIconButton(
                        onClick = {
                            val text = readClipboardText(context)
                            if (text == null || FanboxLink.parse(text) == null) {
                                android.widget.Toast.makeText(
                                    context,
                                    "剪贴板里没有 Fanbox 作者链接",
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            } else {
                                viewModel.onQueryChange(text)
                                viewModel.submitSearch(text)
                            }
                        },
                        icon = LucideIcons.link,
                        contentDescription = "识别剪贴板中的 Fanbox 作者链接",
                    )
                },
            )
        },
    ) { padding ->
        // 本页的下拉容器全屏铺底（顶栏盖在内容上面）：scaffold 的 top padding 通过
        // 内置组件的 contentPadding 传给刷新指示器本身，让它露在顶栏下方；
        // 内部列表的让位仍由下面 Column 自己的 padding 负责。
        AppPullToRefresh(
            isRefreshing = refreshing,
            onRefresh = { viewModel.refresh() },
            contentPadding = PaddingValues(top = padding.calculateTopPadding()),
        ) {
            Box(Modifier.fillMaxSize()) {
                if (items.loadState.refresh is LoadState.Error && items.itemCount == 0) {
                    AppErrorState(
                        "本地作者库为空且同步失败，请重试或下拉刷新",
                        onRetry = { viewModel.refresh() },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = padding.calculateTopPadding()),
                    )
                } else {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .padding(top = padding.calculateTopPadding()),
                    ) {
                        val keyboard = LocalSoftwareKeyboardController.current
                        AppSearchField(
                            query = query,
                            onQueryChange = viewModel::onQueryChange,
                            onSearch = {
                                viewModel.submitSearch(it)
                                keyboard?.hide()
                            },
                            placeholder = "搜索创作者（名称 / ID / Fanbox 链接）",
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                        )
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip("全部", service == null) { viewModel.onServiceChange(null) }
                            FilterChip("Patreon", service == "patreon") { viewModel.onServiceChange("patreon") }
                            FilterChip("Fanbox", service == "fanbox") { viewModel.onServiceChange("fanbox") }
                            // 排序：本地作者库（9 万+ 条）直接按它 ORDER BY，翻页顺序也是对的
                            CreatorSortMenu(
                                current = sortMode,
                                onSelect = viewModel::onSortChange,
                                // 没有关键词时「相关度」无从计算，不列出来（列了点了也只是退化成时间序）
                                hiddenModes = if (query.isBlank()) {
                                    setOf(CreatorSortMode.RELEVANCE)
                                } else {
                                    emptySet()
                                },
                                note = "排序作用在本地作者库，翻页顺序同步正确；" +
                                    "「相关度」按名称命中质量排序（精确 > 前缀 > 包含）",
                            )
                        }
                        message?.let {
                            AppText(
                                it,
                                style = AppTextStyle.SMALL,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                            )
                        }
                        LazyColumn(
                            Modifier
                                .fillMaxSize()
                                .appListModifier()
                                .hideBottomBarOnScroll(),
                            state = listState,
                            contentPadding = PaddingValues(
                                bottom = padding.calculateBottomPadding() + 12.dp,
                            ),
                        ) {
                            // 在线按 ID 查找（本地库没收录该 ID 时的兜底）：加载中/命中都显示在列表顶部。
                            // 命中的作者已写入本地库，之后按名称或 ID 的本地搜索都能直接找到。
                            if (onlineLookingUp) {
                                item(key = "online-lookup-loading") { AppLoadingItem() }
                            }
                            onlineLookup?.let { found ->
                                item(key = "online-lookup-" + found.service + found.id) {
                                    Column {
                                        AppText(
                                            when {
                                                onlineLookupSource == "Fanbox 链接" && !found.everImported ->
                                                    "Fanbox 链接命中：pawchive 已收录该作者（站点暂未导入其内容）"
                                                onlineLookupSource == "Fanbox 链接" ->
                                                    "Fanbox 链接命中：pawchive 已收录该作者"
                                                onlineLookupSource == "在线" -> "在线按 ID 找到（已加入本地缓存）"
                                                else -> "ID 精确命中（本地库）"
                                            },
                                            style = AppTextStyle.SMALL,
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                        )
                                        CreatorRow(
                                            name = found.name,
                                            service = found.service,
                                            creatorId = found.id,
                                            baseUrl = settings.baseUrl,
                                            favorited = found.favorited,
                                            updatedText = Fmt.relative(found.updated),
                                            extraSuffix = if (!found.everImported) "未导入" else null,
                                            onClick = {
                                                navController.navigate(Routes.creator(found.service, found.id))
                                            },
                                        )
                                    }
                                }
                            }
                            if (items.itemCount == 0 && items.loadState.refresh is LoadState.NotLoading) {
                                item {
                                    AppEmptyState(
                                        lookupHint ?: if (query.isBlank()) "本地还没有作者数据，下拉即可同步"
                                        else "没有匹配的创作者（名称 / ID）；粘贴 Fanbox 作者链接或输入作者 ID 提交后会自动在线查找",
                                    )
                                }
                            }
                            items(
                                count = items.itemCount,
                                key = items.itemKey { it.service + it.id },
                            ) { index ->
                                val creator = items[index] ?: return@items
                                val itemKey = creator.service + "/" + creator.id
                                val expanded = expandedCreatorKey == itemKey
                                val chevronRotation by animateFloatAsState(
                                    targetValue = if (expanded) 180f else 0f,
                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                    label = "chevron",
                                )
                                Column(Modifier.fillMaxWidth()) {
                                    CreatorRow(
                                        name = creator.name,
                                        service = creator.service,
                                        creatorId = creator.id,
                                        baseUrl = settings.baseUrl,
                                        favorited = creator.favorited,
                                        updatedText = Fmt.relative(creator.updated),
                                        extraSuffix = if (!creator.everImported) "未导入" else null,
                                        chevronRotation = chevronRotation,
                                        // 一步直达：点击作者行直接进作者主页；
                                        // ID / 收藏数等详情改为长按行展开，不再挡在中间
                                        onClick = { openCreator(creator) },
                                        onLongClick = {
                                            expandedCreatorKey = if (expanded) null else itemKey
                                        },
                                    )
                                    // 长按展开详情：ID / 收藏数 / 索引与「查看主页」入口
                                    //（点按已直达主页，这里保留给需要核对信息的场景）
                                    AnimatedVisibility(
                                        visible = expanded,
                                        enter = expandVertically() + fadeIn(),
                                        exit = shrinkVertically() + fadeOut(),
                                    ) {
                                        Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 20.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            Column(Modifier.weight(1f)) {
                                                AppText(
                                                    "ID：" + creator.id +
                                                        (creator.publicId?.let { " · " + it } ?: ""),
                                                    style = AppTextStyle.SMALL,
                                                )
                                                AppText(
                                                    "收藏 " + creator.favorited + " · 索引 " +
                                                        Fmt.relative(creator.indexed),
                                                    style = AppTextStyle.SMALL,
                                                    modifier = Modifier.padding(top = 2.dp),
                                                )
                                            }
                                            AppButton(
                                                "查看主页",
                                                { openCreator(creator) },
                                                primary = false,
                                            )
                                        }
                                    }
                                }
                            }
                            when (items.loadState.append) {
                                is LoadState.Loading -> item { AppLoadingItem() }
                                else -> Unit
                            }
                        }
                    }
                }

                // 回到顶部：向下滚过若干行后出现在右下角（底栏之上）
                ScrollToTopButton(
                    state = scrollToTop,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = padding.calculateBottomPadding() + 12.dp),
                )
            }
        }
    }
}

@Composable
private fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = com.archive.app.ui.theme.LocalPurrColors.current
    AppCard(
        modifier = Modifier,
        onClick = onClick,
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            AppText(
                label,
                style = AppTextStyle.SMALL,
                color = if (selected) colors.primary else colors.textSecondary,
            )
        }
    }
}
