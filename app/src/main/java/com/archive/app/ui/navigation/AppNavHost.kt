package com.archive.app.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.navArgument
import com.archive.app.ui.components.AppMenuController
import com.archive.app.ui.components.captureThenNavigate
import com.archive.app.ui.components.LocalAppMenuController
import com.archive.app.ui.components.MenuItemSpec
import com.archive.app.ui.components.RevealMenuOverlay
import androidx.hilt.navigation.compose.hiltViewModel
import com.archive.app.ui.AppViewModel
import com.archive.app.ui.screens.CreatorDetailScreen
import com.archive.app.ui.screens.AboutScreen
import com.archive.app.ui.screens.StorageScreen
import com.archive.app.ui.screens.DownloadsScreen
import com.archive.app.ui.screens.GlobalSearchScreen
import com.archive.app.ui.screens.HistoryScreen
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import com.archive.app.ui.design.lucide.LucideIcons
import com.archive.app.ui.screens.MainTabsScreen
import com.archive.app.ui.screens.HomeScreen
import com.archive.app.ui.screens.MediaViewerScreen
import com.archive.app.ui.screens.AccountScreen
import com.archive.app.ui.screens.NotificationsScreen
import com.archive.app.ui.screens.PostDetailScreen
import com.archive.app.ui.screens.SettingsScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object Routes {
    const val LOGIN = "login"
    const val HOME = "home"
    const val MAIN = "main"
    const val ABOUT = "about"
    const val STORAGE = "storage"
    const val FAVORITES = "favorites"
    const val SETTINGS = "settings"
    const val SEARCH = "search"
    const val HISTORY = "history"
    const val DOWNLOADS = "downloads"
    const val NOTIFICATIONS = "notifications"

    /** 屏蔽管理（我 → 设置 → 屏蔽管理）：集中查看 / 取消已屏蔽的作者与帖子。 */
    const val BLOCKED = "blocked"

    /** 帖子翻译设置（我 → 设置 → 帖子翻译）：AI 接口、提示词与采样参数。 */
    const val TRANSLATION = "translation"
    /**
     * 作者详情。可选查询参数仅在「发现页 / 收藏页 / 相似·关联作者」进入时携带：
     * - `seq`：作者顺序快照键（[com.archive.app.data.CreatorSequenceStore]）；
     * - `pos`：打开时该作者在快照里的下标。
     * 缺省时本页不启用左右滑动切换作者，保持原版行为（首页等入口不受影响）。
     */
    const val CREATOR = "creator/{service}/{creatorId}?seq={seq}&pos={pos}"

    /**
     * 帖子详情。可选查询参数：
     * - `seq`：打开来源的「列表顺序快照」键（PostSequenceStore），存在时详情页的
     *   左右滑动 / 前后篇按钮沿该列表顺序切篇；
     * - `pos`：打开时该帖在快照里的下标。
     * 均缺省（直接从作者页打开）时沿用站点返回的作者前后篇。
     */
    const val POST = "post/{service}/{creatorId}/{postId}?seq={seq}&pos={pos}"
    const val VIEWER = "viewer/{service}/{creatorId}/{postId}?index={index}"

    fun creator(service: String, creatorId: String) = "creator/$service/$creatorId"
    fun creator(service: String, creatorId: String, seq: String, pos: Int) =
        "creator/$service/$creatorId?seq=$seq&pos=$pos"
    fun post(service: String, creatorId: String, postId: String) = "post/$service/$creatorId/$postId"
    fun post(service: String, creatorId: String, postId: String, seq: String, pos: Int) =
        "post/$service/$creatorId/$postId?seq=$seq&pos=$pos"
    fun viewer(service: String, creatorId: String, postId: String, index: Int) =
        "viewer/$service/$creatorId/$postId?index=$index"

    /**
     * 帖子详情「滑动切前后篇」提交导航时的标记：滑动动画已在本页内播完
     * （旧屏满屏占位、新屏也是加载态），NavHost 对带标记的转场用瞬时切换，
     * 避免再叠加一次滑入滑出、中间露出空白底色。
     */
    const val KEY_SWIPE_NAVIGATED = "archive.swipe.navigated"

    /**
     * 查看器「从上往下滑动退出」标记：查看器页面自己已经把整屏跟手滑到屏幕下方，
     * 退出时不再叠加横向 pop 转场，只让上一页快速淡入，避免出现「先下滑再横滑」的两段动画。
     */
    const val KEY_VERTICAL_DISMISS = "archive.vertical.dismiss"

    /**
     * 下载中心「跟手右滑返回」标记：本页已整屏滑出，底下露出的是进入前截下的上一界面快照，
     * 与真实上一页内容一致；此时 pop 转场不再叠加滑动/淡入，避免出现两次返回动画。
     */
    const val KEY_SWIPE_BACK_DISMISS = "archive.swipeback.dismiss"
}




@Composable
fun AppNavHost(
    navController: NavHostController,
    /** 来自「内容更新」系统通知的一次性跳转请求；为 true 时在导航栈就绪后跳到通知中心并回调已处理。 */
    openContentUpdates: Boolean = false,
    onOpenContentUpdatesHandled: () -> Unit = {},
) {
    val appViewModel: AppViewModel = hiltViewModel()
    val menuController = remember { AppMenuController() }
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    CompositionLocalProvider(LocalAppMenuController provides menuController) {
        Box(Modifier.fillMaxSize()) {
            NavHost(
                navController = navController,
                startDestination = Routes.MAIN,
                // 进入二级页面：新页从右滑入，旧页向左退让（视差），形成明确的层级推进感
                enterTransition = {
                    if (initialState.savedStateHandle.get<Boolean>(Routes.KEY_SWIPE_NAVIGATED) == true) {
                        // 滑动切篇：旧屏已在本页内滑出（只剩底色），新屏内容快速淡入直接上屏；
                        // 退出保持 None 让旧屏原地不动直到被盖住，全程无加载帧、无空白闪动
                        fadeIn(tween(durationMillis = 120))
                    } else {
                        slideInHorizontally(animationSpec = tween(300, easing = FastOutSlowInEasing)) { it } +
                            fadeIn(tween(240))
                    }
                },
                exitTransition = {
                    if (initialState.savedStateHandle.get<Boolean>(Routes.KEY_SWIPE_NAVIGATED) == true) {
                        // 被滑动离开的屏保持满屏占位不动，等待被新屏盖住后移除
                        ExitTransition.None
                    } else {
                        slideOutHorizontally(animationSpec = tween(300, easing = FastOutSlowInEasing)) { -it / 4 } +
                            fadeOut(tween(240))
                    }
                },
                // 普通返回（点返回箭头 / 非手势返回）：当前页向右滑出，上一页从左滑回
                popEnterTransition = {
                    when {
                        initialState.savedStateHandle
                            .get<Boolean>(Routes.KEY_SWIPE_BACK_DISMISS) == true -> {
                            // 下载中心跟手右滑返回：快照已经是上一页，直接切到真实上一页
                            EnterTransition.None
                        }
                        initialState.savedStateHandle
                            .get<Boolean>(Routes.KEY_VERTICAL_DISMISS) == true -> {
                            // 查看器已整屏下滑退出：上一页只做快速淡入，不再从左侧滑入
                            fadeIn(tween(140))
                        }
                        else -> {
                            slideInHorizontally(
                                animationSpec = tween(300, easing = FastOutSlowInEasing),
                            ) { -it / 3 } + fadeIn(tween(240))
                        }
                    }
                },
                popExitTransition = {
                    when {
                        initialState.savedStateHandle
                            .get<Boolean>(Routes.KEY_SWIPE_BACK_DISMISS) == true -> {
                            // 当前页和快照都已经滑出，保持原位等待被移除
                            ExitTransition.None
                        }
                        initialState.savedStateHandle
                            .get<Boolean>(Routes.KEY_VERTICAL_DISMISS) == true -> {
                            // 已经滑到屏幕下方，保持原位等它被移除，不重复播放横向退出动画
                            ExitTransition.None
                        }
                        else -> {
                            slideOutHorizontally(
                                animationSpec = tween(300, easing = FastOutSlowInEasing),
                            ) { it } + fadeOut(tween(240))
                        }
                    }
                },
                // 预测式返回（系统返回手势，需 android:enableOnBackInvokedCallback="true"）：
                // 这是一套独立于 pop* 的转场，只在这套里跟手生效。默认实现只是
                // “上一页淡入 + 当前页缩到 0.7”，观感很弱，所以这里改为标准跟手滑动——
                // 当前页随手指右滑出、上一页从左滑入，手势中途松手会沿原路回退。
                predictivePopEnterTransition = {
                    slideInHorizontally(
                        animationSpec = tween(300, easing = LinearEasing),
                    ) { -it / 3 } + fadeIn(tween(300, easing = LinearEasing))
                },
                predictivePopExitTransition = {
                    slideOutHorizontally(
                        animationSpec = tween(300, easing = LinearEasing),
                    ) { it } + fadeOut(tween(300, easing = LinearEasing))
                },
            ) {
        composable(Routes.MAIN) { MainTabsScreen(navController) }
        composable(Routes.SETTINGS) { SettingsScreen(navController) }
        composable(Routes.ABOUT) { AboutScreen(navController) }
        composable(Routes.STORAGE) { StorageScreen(navController) }
        composable(Routes.SEARCH) { GlobalSearchScreen(navController) }
        composable(Routes.HISTORY) { HistoryScreen(navController) }
        composable(Routes.DOWNLOADS) { DownloadsScreen(navController) }
        composable(Routes.LOGIN) { AccountScreen(navController) }
        composable(Routes.NOTIFICATIONS) { NotificationsScreen(navController) }
        // 屏蔽管理：集中查看/取消已屏蔽的作者与帖子（入口在「我 → 设置」）
        composable(Routes.BLOCKED) { com.archive.app.ui.screens.BlockedContentScreen(navController) }
        // 帖子翻译设置（入口在「我 → 设置」）
        composable(Routes.TRANSLATION) {
            com.archive.app.ui.screens.TranslationSettingsScreen(navController)
        }
        composable(
            Routes.CREATOR,
            arguments = listOf(
                navArgument("service") { type = NavType.StringType },
                navArgument("creatorId") { type = NavType.StringType },
                navArgument("seq") { type = NavType.StringType; defaultValue = "" },
                navArgument("pos") { type = NavType.IntType; defaultValue = -1 },
            ),
        ) { entry ->
            CreatorDetailScreen(
                navController = navController,
                service = entry.arguments?.getString("service").orEmpty(),
                creatorId = entry.arguments?.getString("creatorId").orEmpty(),
            )
        }

        composable(
            Routes.POST,
            arguments = listOf(
                navArgument("service") { type = NavType.StringType },
                navArgument("creatorId") { type = NavType.StringType },
                navArgument("postId") { type = NavType.StringType },
                navArgument("seq") { type = NavType.StringType; defaultValue = "" },
                navArgument("pos") { type = NavType.IntType; defaultValue = -1 },
            ),
        ) { entry ->
            PostDetailScreen(
                navController = navController,
                service = entry.arguments?.getString("service").orEmpty(),
                creatorId = entry.arguments?.getString("creatorId").orEmpty(),
                postId = entry.arguments?.getString("postId").orEmpty(),
            )
        }

        composable(
            Routes.VIEWER,
            arguments = listOf(
                navArgument("service") { type = NavType.StringType },
                navArgument("creatorId") { type = NavType.StringType },
                navArgument("postId") { type = NavType.StringType },
                navArgument("index") { type = NavType.IntType; defaultValue = 0 },
            ),
        ) { entry ->
            MediaViewerScreen(
                navController = navController,
                service = entry.arguments?.getString("service").orEmpty(),
                creatorId = entry.arguments?.getString("creatorId").orEmpty(),
                postId = entry.arguments?.getString("postId").orEmpty(),
                initialIndex = entry.arguments?.getInt("index") ?: 0,
            )
        }
            }

            // 从「内容更新」系统通知点进来：等 NavHost 把 graph 挂好（当前目的地出现）后，
            // 一次性跳到通知中心。launchSingleTop 保证不会在栈顶叠出第二个通知页；
            // 跳完立刻回调「已处理」，Activity 侧把 extra 清掉，重建/重进都不会重复导航。
            // 放在 NavHost 之后声明，确保它的 effect 排在 NavHost 自身的初始化之后执行。
            val backStackEntry by navController.currentBackStackEntryAsState()
            LaunchedEffect(openContentUpdates, backStackEntry) {
                if (!openContentUpdates || backStackEntry == null) return@LaunchedEffect
                if (backStackEntry?.destination?.route != Routes.NOTIFICATIONS) {
                    navController.navigate(Routes.NOTIFICATIONS) { launchSingleTop = true }
                }
                onOpenContentUpdatesHandled()
            }

            // Fullscreen reveal menu, rendered above every screen and bar; it
            // expands from the trigger button and retracts the same way.
            // 全屏菜单只放底栏之外的入口（首页/发现/收藏/我 已在底部导航栏）
            RevealMenuOverlay(
                controller = menuController,
                items = listOf(
                    MenuItemSpec("全站搜索", LucideIcons.search) { navController.navigate(Routes.SEARCH) },
                    MenuItemSpec("浏览历史", LucideIcons.tasks) { navController.navigate(Routes.HISTORY) },
                    MenuItemSpec("下载管理", LucideIcons.downloads) {
                        // 等菜单收回动画播完再给页面前一屏截图并跳转（避免把菜单截进快照）
                        scope.launch {
                            delay(300)
                            context.captureThenNavigate { navController.navigate(Routes.DOWNLOADS) }
                        }
                    },
                    // AI 功能设置：与「我 → 设置 → AI 功能 → 帖子翻译」同一个页面
                    MenuItemSpec("AI 设置", LucideIcons.sparkles) { navController.navigate(Routes.TRANSLATION) },
                    MenuItemSpec("一键清理缓存", LucideIcons.delete) { clearCache(context) },
                ),
            )
        }
    }
}

/**
 * 首页菜单的「一键清理缓存」：与设置页/Hilt 的清理走同一个 CacheRepository.clearCache，
 * 只清 cacheDir 与 externalCacheDir（含 Coil 图片缓存），不碰下载文件。
 * 清理可能删不少文件，放到 IO 线程做，完成后在主线程 Toast 反馈。
 */
private fun clearCache(context: android.content.Context) {
    val appContext = context.applicationContext
    CoroutineScope(Dispatchers.IO).launch {
        val repository = dagger.hilt.android.EntryPointAccessors
            .fromApplication(appContext, com.archive.app.ui.AppEntryPoint::class.java)
            .cacheRepository()
        val ok = runCatching { repository.clearCache() }.isSuccess
        withContext(Dispatchers.Main) {
            android.widget.Toast.makeText(
                appContext,
                if (ok) "缓存已清理" else "清理缓存失败，请稍后重试",
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }
}
