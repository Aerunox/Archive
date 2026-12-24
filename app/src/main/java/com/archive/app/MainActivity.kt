package com.archive.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import com.archive.app.data.localizedForAppLanguage
import com.archive.core.util.ContentUpdateConstants
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    /**
     * 来自「内容更新」系统通知的一次性跳转请求。
     *
     * 这里只负责把 Intent extra 读出来（onCreate 冷启动 / onNewIntent 复用实例），
     * 真正的导航由 Compose 根在「设置已加载、年龄门 / BaseUrl 门都通过」之后消费并回写 false，
     * 避免门还没过就导航，或同一份 Intent 在 Activity 重建时被重复处理。
     */
    private val openContentUpdates = mutableStateOf(false)

    /**
     * 界面语言在这里落地：Activity 自身成为「已套用所选语言」的 Context，
     * 于是 `stringResource` 按该语言解析，而 `LocalContext` 仍然是 Activity —— Hilt 需要这一点
     * （早先换成 `createConfigurationContext` 生成的 ContextImpl 会让 `hiltViewModel()` 抛异常）。
     */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase.localizedForAppLanguage())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        openContentUpdates.value = intent?.getBooleanExtra(
            ContentUpdateConstants.EXTRA_OPEN_CONTENT_UPDATES,
            false,
        ) == true
        setContent {
            com.archive.app.ui.ArchiveRoot(
                openContentUpdates = openContentUpdates.value,
                onOpenContentUpdatesHandled = {
                    // 已导航：清掉状态，并把 extra 从当前 Intent 里移除（重建时不会再次触发）
                    openContentUpdates.value = false
                    intent?.removeExtra(ContentUpdateConstants.EXTRA_OPEN_CONTENT_UPDATES)
                },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // 复用已有实例时（通知 PendingIntent 带 CLEAR_TOP / SINGLE_TOP 等旗标）以新 Intent 为准
        setIntent(intent)
        if (intent.getBooleanExtra(ContentUpdateConstants.EXTRA_OPEN_CONTENT_UPDATES, false)) {
            openContentUpdates.value = true
        }
    }
}
