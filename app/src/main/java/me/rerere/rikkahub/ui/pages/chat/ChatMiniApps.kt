package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.extensions.ExtensionRegistry
import me.rerere.rikkahub.data.extensions.ExtensionType
import me.rerere.rikkahub.ui.context.LocalNavController
import org.koin.compose.koinInject

/** Manual launches use the same route and permission checks as Extension Center.
 * Opening this list never enables tools for the current assistant. */
@Composable
internal fun ChatMiniApps(expanded: Boolean, onExpand: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val registry = koinInject<ExtensionRegistry>()
    val installed by registry.installedExtensions.collectAsStateWithLifecycle()
    val apps = remember(installed) {
        installed.filter { it.isEnabled && it.extensionType == ExtensionType.MINI_APP && it.manifest.frontend != null }
            .sortedByDescending { it.installedAt }
    }
    if (apps.isEmpty()) {
        if (expanded) LaunchedEffect(Unit) { onExpand(false) }
        return
    }
    val nav = LocalNavController.current
    BackHandler(enabled = expanded) { onExpand(false) }
    val colors = MaterialTheme.colorScheme
    val stateLabel = stringResource(
        if (expanded) R.string.chat_mini_apps_expanded else R.string.chat_mini_apps_collapsed,
    )
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            onClick = { onExpand(!expanded) },
            modifier = Modifier.semantics { stateDescription = stateLabel },
            shape = CircleShape,
            color = colors.surfaceContainer,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Rounded.Apps, null, Modifier.size(16.dp))
                Text(stringResource(R.string.extension_kind_mini_apps), style = MaterialTheme.typography.labelMedium)
                Icon(
                    if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        AnimatedVisibility(visible = expanded, enter = expandVertically(), exit = shrinkVertically()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(apps, key = { it.appId }) { app ->
                    Surface(
                        onClick = {
                            onExpand(false)
                            if (registry.getInstalled(app.appId) == app) nav.navigate(Screen.MiniApp(app.appId))
                        },
                        shape = RoundedCornerShape(18.dp),
                        color = colors.surfaceContainerHigh,
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Surface(shape = CircleShape, color = colors.secondaryContainer) {
                                Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                                    Text(app.name.ifBlank { app.appId }.let { it.take(it.offsetByCodePoints(0, 1)) },
                                        style = MaterialTheme.typography.titleSmall)
                                }
                            }
                            Text(app.name, Modifier.widthIn(max = 136.dp), style = MaterialTheme.typography.labelLarge,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
