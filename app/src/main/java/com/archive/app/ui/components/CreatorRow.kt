package com.archive.app.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.archive.app.data.remote.UrlProvider
import com.archive.app.ui.design.AppListItem
import com.archive.app.ui.design.lucide.LucideIcons
import com.archive.app.ui.theme.LocalPurrColors

/**
 * 创作者行（发现页统一样式）：圆形头像 + 名称 + 「服务 · 收藏 N · 更新 X」+ 右侧箭头。
 *
 * 发现页、作者详情的「相似」「关联」标签共用这一个组件，保证三处观感一致。
 *
 * @param chevronRotation 传入角度即可让箭头旋转（发现页展开态用），null 表示静态箭头。
 * @param end 额外的行尾内容（显示在箭头之前）。
 * @param trailingLabel 非 null 时用它替代右侧箭头，渲染成主题色文字按钮（如「查看」）——
 *   适用于行点击是「跳转查看」语义的场景，避免「展开」箭头造成误导。
 * @param onLongClick 非 null 时用「点击 + 长按」接管整行手势（点击走 [onClick]、
 *   长按走 [onLongClick]，如发现页的展开详情）；此时底层列表组件不再自带点击，
 *   由这里的组合手势统一处理。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CreatorRow(
    name: String,
    service: String,
    creatorId: String,
    baseUrl: String,
    modifier: Modifier = Modifier,
    favorited: Int? = null,
    updatedText: String? = null,
    extraSuffix: String? = null,
    chevronRotation: Float? = null,
    trailingLabel: String? = null,
    end: (@Composable RowScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
) {
    val colors = LocalPurrColors.current
    // 需要长按时改由组合手势接管整行（点击 + 长按），底层列表组件不再自带点击，
    // 避免「内层消费单击、外层收不到长按」的分层冲突。
    val rowModifier = if (onLongClick != null) {
        modifier.combinedClickable(
            onClick = { onClick?.invoke() },
            onLongClick = onLongClick,
        )
    } else {
        modifier
    }
    AppListItem(
        title = name,
        summary = buildString {
            append(service)
            favorited?.let { append(" · 收藏 ").append(com.archive.app.util.Fmt.count(it)) }
            updatedText?.let { append(" · 更新 ").append(it) }
            extraSuffix?.let { append(" · ").append(it) }
        },
        modifier = rowModifier,
        start = {
            // CreatorAvatar：头像固定不模糊（之前这里直接用了 ThumbImage，
            // 于是「模糊缩略图」开关会把整个列表的作者头像一起糊掉）
            CreatorAvatar(
                url = UrlProvider.iconUrl(baseUrl, service, creatorId),
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape),
                contentDescription = null,
            )
        },
        end = {
            end?.invoke(this)
            if (trailingLabel != null) {
                // 行尾按钮走 Miuix 的 TextButton（AppButton 的 Miuix 实现）：
                // 与行点击同动作，视觉上是一个明确的「查看」按钮。
                com.archive.app.ui.design.AppButton(
                    text = trailingLabel,
                    onClick = { onClick?.invoke() },
                    primary = false,
                    modifier = Modifier
                        .padding(start = if (end != null) 4.dp else 0.dp),
                )
            } else {
                Icon(
                    imageVector = LucideIcons.expander,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier
                        .padding(start = if (end != null) 4.dp else 0.dp)
                        .graphicsLayer { rotationZ = chevronRotation ?: 0f },
                )
            }
        },
        onClick = if (onLongClick != null) null else onClick,
    )
}

/** 行尾小按钮容器（取消收藏等）。 */
@Composable
fun CreatorRowAction(content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.Row(
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        content()
    }
}
