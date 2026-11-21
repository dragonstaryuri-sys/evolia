package me.rerere.rikkahub.ui.components.ai

import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.ui.theme.AppShapes

/**
 * 输入框建议 chips（Phase 2.6b 抽取，统一 ChatInput/MinimalChatInput 两套实现）。
 *
 * 视觉拍板（2026-11-21）：胶囊 + 描边（ButtonPill + surface 底 + outline 0.5 透明边框），
 * 与工具栏胶囊按钮语言一致。保留原交互：交错入场、按压缩放、点选上浮后回调。
 */
@Composable
fun ChatSuggestionsRow(
    modifier: Modifier = Modifier,
    suggestions: List<String>,
    onClickSuggestion: (String) -> Unit
) {
    val scrollState = rememberScrollState()

    var pressedSuggestionIndex by remember { mutableStateOf<Int?>(null) }
    var selectedSuggestionIndex by remember { mutableStateOf<Int?>(null) }

    val canScrollLeft by remember { derivedStateOf { scrollState.value > 0 } }
    val canScrollRight by remember { derivedStateOf { scrollState.value < scrollState.maxValue } }
    val leftFadeAlpha by animateFloatAsState(
        targetValue = if (canScrollLeft) 1f else 0f,
        animationSpec = tween(150),
        label = "left_fade"
    )
    val rightFadeAlpha by animateFloatAsState(
        targetValue = if (canScrollRight) 1f else 0f,
        animationSpec = tween(150),
        label = "right_fade"
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                if (leftFadeAlpha > 0f || rightFadeAlpha > 0f) {
                    val fadeWidthPx = 24.dp.toPx()
                    val leftEnd = (fadeWidthPx / size.width).coerceAtMost(0.4f)
                    val rightStart = (1f - fadeWidthPx / size.width).coerceAtLeast(0.6f)
                    val colorStops = arrayOf(
                        0f to Color.Black.copy(alpha = 1f - leftFadeAlpha),
                        leftEnd to Color.Black,
                        rightStart to Color.Black,
                        1f to Color.Black.copy(alpha = 1f - rightFadeAlpha)
                    )
                    drawRect(
                        brush = Brush.horizontalGradient(colorStops = colorStops),
                        blendMode = BlendMode.DstIn
                    )
                }
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(scrollState),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            suggestions.forEachIndexed { index, suggestion ->
                // 每个 chip 以交错延迟入场
                var visible by remember { mutableStateOf(false) }
                LaunchedEffect(suggestion) {
                    kotlinx.coroutines.delay(index * 50L)
                    visible = true
                }

                val isSelected = selectedSuggestionIndex == index
                val isPressed = pressedSuggestionIndex == index
                val isAnythingSelected = selectedSuggestionIndex != null
                val isAnythingPressed = pressedSuggestionIndex != null

                val targetScale = when {
                    isSelected -> 1.05f // quick spring up before disappearing
                    isPressed -> 0.9f // shrink when pressed
                    else -> 1f
                }

                val targetAlpha = when {
                    isSelected -> 0f // fade out after selection
                    isAnythingSelected -> 0f // others disappear immediately
                    isAnythingPressed && !isPressed -> 0.5f // others fade when one is pressed
                    visible -> 1f
                    else -> 0f
                }

                val scale by animateFloatAsState(
                    targetValue = targetScale,
                    animationSpec = spring(
                        dampingRatio = if (isSelected) 0.4f else 0.7f,
                        stiffness = if (isSelected) 500f else 300f
                    ),
                    label = "suggestion_scale"
                )

                val alpha by animateFloatAsState(
                    targetValue = targetAlpha,
                    animationSpec = spring(
                        dampingRatio = 0.8f,
                        stiffness = 300f
                    ),
                    label = "suggestion_alpha"
                )

                // 选中后等待上浮动画，再触发回调
                LaunchedEffect(isSelected) {
                    if (isSelected) {
                        kotlinx.coroutines.delay(200)
                        onClickSuggestion(suggestion)
                        selectedSuggestionIndex = null
                        pressedSuggestionIndex = null
                    }
                }

                if (alpha > 0.01f) {
                    Surface(
                        modifier = Modifier
                            .graphicsLayer {
                                this.alpha = alpha
                                scaleX = scale
                                scaleY = scale
                            }
                            .clip(AppShapes.ButtonPill)
                            .pointerInput(suggestion) {
                                detectTapGestures(
                                    onPress = {
                                        pressedSuggestionIndex = index
                                        tryAwaitRelease()
                                        pressedSuggestionIndex = null
                                    },
                                    onTap = {
                                        selectedSuggestionIndex = index
                                    }
                                )
                            },
                        shape = AppShapes.ButtonPill,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                        )
                    ) {
                        @Suppress("DEPRECATION")
                        Text(
                            text = suggestion,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(vertical = 6.dp, horizontal = 12.dp)
                        )
                    }
                }
            }
        }
    }
}
