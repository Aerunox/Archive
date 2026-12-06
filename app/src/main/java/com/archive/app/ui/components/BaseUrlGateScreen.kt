package com.archive.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.archive.app.R
import com.archive.app.ui.design.AppButton
import com.archive.app.ui.design.AppText
import com.archive.app.ui.design.AppTextField
import com.archive.app.ui.design.AppTextStyle
import com.archive.app.ui.theme.LocalPurrColors

/**
 * Base URL 未填写时的**全屏引导页**（不是弹窗）。
 *
 * 放全屏的原因：Miuix 的 OverlayDialog 依赖 AppScaffold 提供的 popup 宿主，
 * 这里没有 Scaffold，弹窗会静默不显示（表现为白屏）。整页排版与 AgeGateScreen
 * 同一风格：图标 + 标题 + 说明 + 输入框 + 主/次按钮。
 */
@Composable
fun BaseUrlGateScreen(
    onSave: (String) -> Unit,
) {
    val colors = LocalPurrColors.current
    var text by remember { mutableStateOf("") }
    Box(
        Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 28.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(20.dp)),
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_app_logo),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            AppText(
                "填写站点地址",
                style = AppTextStyle.TITLE,
                modifier = Modifier.padding(top = 16.dp),
            )

            AppText(
                "首次使用请填写 Pawchive 站点地址（例如 https://pawchive.pw）。\n" +
                    "仅 API 与媒体地址跟随此设置；Cloudflare 过盾、哈希反查与订阅仍走 pawchive.pw。",
                style = AppTextStyle.SECONDARY,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 12.dp),
            )

            AppTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier
                    .padding(top = 20.dp)
                    .fillMaxWidth(),
                singleLine = true,
            )

            AppButton(
                text = "保存并开始使用",
                onClick = { onSave(text.trim()) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 24.dp),
            )

            AppText(
                "未填写时应用不会加载任何内容；可随时在 设置 → 网络 → Base URL 补填。",
                style = AppTextStyle.SMALL,
                color = colors.textTertiary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    }
}
