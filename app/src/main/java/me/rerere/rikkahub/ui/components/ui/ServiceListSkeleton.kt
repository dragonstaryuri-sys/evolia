package me.rerere.rikkahub.ui.components.ui

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.rikkahub.ui.theme.groupContainerColor

/**
 * 禁用态置灰 Modifier（Phase 2.1 抽取，设置页服务列表置灰家族）。
 *
 * 先强制离屏缓冲（alpha < 1 触发 saveLayer），再用饱和度黑白矩阵绘制。
 * 收敛自 SettingProviderPage / SettingMcpPage 两处逐行复制的 ColorMatrix 实现。
 */
fun Modifier.grayscale(): Modifier = this
    .graphicsLayer { alpha = 0.99f }
    .drawWithContent {
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.saveLayer(null, grayscalePaint)
            drawContent()
            canvas.nativeCanvas.restore()
        }
    }

// Paint 只读复用，仅用于每帧 saveLayer；不允许外部修改
private val grayscalePaint: Paint by lazy {
    Paint().apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
    }
}

/**
 * 设置页「服务列表项」视觉骨架（Phase 2.1 抽取）。
 *
 * 收敛自 Provider / TTS / ASR / Search 四页的列表项：图标 40dp + 名称 + 可选的
 * Tag 行（固定 24dp、右缘向容器色渐变淡出）+ 可选副标题 + 尾部操作 + 拖拽手柄。
 *
 * [animatedSelection] 仅单选器语义（TTS / ASR）传 true：选中时容器色与文字色做
 * spring 动画；Provider / Search 属于管理入口语义，禁止传 true（Q16-B 拍板）。
 */
@Composable
fun ServiceListSkeleton(
    icon: @Composable () -> Unit,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    tags: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable (contentColor: Color) -> Unit)? = null,
    dragHandle: @Composable () -> Unit = {},
    shape: Shape = RectangleShape,
    containerColor: Color = groupContainerColor(),
    contentSpacing: Dp = 8.dp,
    titleFontWeight: FontWeight = FontWeight.Normal,
    selected: Boolean = false,
    animatedSelection: Boolean = false,
    enabled: Boolean = true,
) {
    // 禁用态：透明底 + 容器色描边（对齐 Provider 现有视觉）
    val disabledContainerColor = if (LocalDarkMode.current) {
        MaterialTheme.colorScheme.surfaceContainerLowest
    } else {
        MaterialTheme.colorScheme.surface
    }

    val resolvedContainerColor = when {
        !enabled -> disabledContainerColor
        animatedSelection -> animateColorAsState(
            targetValue = if (selected) MaterialTheme.colorScheme.primaryContainer else containerColor,
            animationSpec = spring(dampingRatio = 0.6f, stiffness = 400f),
            label = "serviceSelectionBackground"
        ).value

        else -> containerColor
    }

    val resolvedContentColor = if (animatedSelection) {
        animateColorAsState(
            targetValue = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            animationSpec = spring(dampingRatio = 0.6f, stiffness = 400f),
            label = "serviceTextColor"
        ).value
    } else {
        LocalContentColor.current
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .then(
                if (!enabled) {
                    Modifier
                        .background(disabledContainerColor, shape)
                        .border(3.dp, containerColor, shape)
                } else {
                    Modifier.background(resolvedContainerColor)
                }
            )
            .clickable { onClick() }
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .then(if (enabled) Modifier else Modifier.grayscale())
        ) {
            icon()
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = if (tags == null && subtitle == null) {
                Arrangement.Center
            } else {
                Arrangement.spacedBy(contentSpacing)
            },
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = resolvedContentColor,
                fontWeight = titleFontWeight,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = resolvedContentColor.copy(alpha = 0.7f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (tags != null) {
                // 固定高度 + 右缘渐变淡出，避免长 Tag 溢出卡片
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(24.dp)
                        .clipToBounds()
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.wrapContentWidth(
                            align = Alignment.Start,
                            unbounded = true
                        ),
                        content = tags
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .size(width = 40.dp, height = 24.dp)
                            .background(
                                brush = Brush.horizontalGradient(
                                    colors = listOf(Color.Transparent, resolvedContainerColor)
                                )
                            )
                    )
                }
            }
        }

        trailing?.invoke(resolvedContentColor)

        dragHandle()
    }
}
