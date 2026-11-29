package me.rerere.rikkahub.ui.components.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.R

/**
 * 「Beta」小徽章：标注尚处内测、功能可能不完善的入口（如拓展中心 / 小应用）。
 * 文案走 strings.xml（common_beta_badge，各语言统一显示 Beta），不在调用处硬编码。
 */
@Composable
fun BetaBadge(modifier: Modifier = Modifier) {
    Text(
        text = stringResource(R.string.common_beta_badge),
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                shape = RoundedCornerShape(6.dp),
            )
            .padding(horizontal = 6.dp, vertical = 1.dp)
    )
}
