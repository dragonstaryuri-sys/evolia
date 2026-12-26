package me.rerere.rikkahub.ui.pages.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.extensions.ExtensionRegistry
import me.rerere.rikkahub.data.extensions.ExtensionType
import me.rerere.rikkahub.data.extensions.InstalledExtension
import me.rerere.rikkahub.ui.context.LocalNavController
import org.koin.compose.koinInject

/** Pull-down mini apps panel on Home. Manual launches use the same route and
 * permission checks as Extension Center. Opening this panel never enables tools
 * for any assistant. [fraction] (0..1) follows the finger; 1f means fully shown. */
@Composable
internal fun HomeMiniAppsOverlay(fraction: Float, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val registry = koinInject<ExtensionRegistry>()
    val installed by registry.installedExtensions.collectAsStateWithLifecycle()
    val apps = remember(installed) {
        installed.filter { it.isEnabled && it.extensionType == ExtensionType.MINI_APP && it.manifest.frontend != null }
            .sortedByDescending { it.installedAt }
    }
    val nav = LocalNavController.current
    val colors = MaterialTheme.colorScheme
    var panelHeightPx by remember { mutableIntStateOf(0) }
    Box(modifier.fillMaxSize()) {
        // 压暗背景：点击空白处收起
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = fraction }
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onDismiss() },
        )
        // 顶部面板：跟随手指落下（排版参考微信小程序页：标题 + 分区 + 图标网格）
        Surface(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .onSizeChanged { panelHeightPx = it.height }
                .graphicsLayer { translationY = -panelHeightPx * (1f - fraction) },
            shape = RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp),
            color = colors.surfaceContainer,
            shadowElevation = 6.dp,
        ) {
            Column(
                Modifier
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 16.dp),
            ) {
                Text(
                    text = stringResource(R.string.extension_kind_mini_apps),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 8.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.home_mini_apps_installed),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurfaceVariant,
                    )
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = {
                        onDismiss()
                        nav.navigate(Screen.ExtensionWorkshop)
                    }) {
                        Text(stringResource(R.string.home_mini_apps_manage), style = MaterialTheme.typography.labelLarge)
                    }
                }
                if (apps.isEmpty()) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Apps,
                            contentDescription = null,
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(28.dp),
                        )
                        Text(
                            text = stringResource(R.string.home_mini_apps_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                } else {
                    Column(
                        Modifier
                            .heightIn(max = 460.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        apps.chunked(4).forEach { rowApps ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                rowApps.forEach { app ->
                                    MiniAppGridCell(
                                        app = app,
                                        onClick = {
                                            onDismiss()
                                            if (registry.getInstalled(app.appId) == app) nav.navigate(Screen.MiniApp(app.appId))
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                repeat(4 - rowApps.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniAppGridCell(app: InstalledExtension, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        modifier = modifier.padding(vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        color = Color.Transparent,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 4.dp),
        ) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                    Text(
                        app.name.ifBlank { app.appId }.let { it.take(it.offsetByCodePoints(0, 1)) },
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
            Text(
                text = app.name.ifBlank { app.appId },
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}
