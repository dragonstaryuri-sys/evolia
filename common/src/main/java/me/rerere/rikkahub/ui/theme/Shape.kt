package me.rerere.rikkahub.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * M3 Expressive Shape System
 *
 * Consistent shape tokens for visual rhythm and hierarchy.
 * Shapes guide users' attention and create visual groupings.
 */
object AppShapes {
    // Large containers - cards, sheets, dialogs
    val CardLarge = RoundedCornerShape(28.dp)
    val CardMedium = RoundedCornerShape(24.dp)
    val CardSmall = RoundedCornerShape(16.dp)

    // Buttons and interactive elements
    val ButtonPill = RoundedCornerShape(50)           // Fully rounded pills
    val ButtonRounded = RoundedCornerShape(20.dp)     // Softer buttons
    val ButtonSquared = RoundedCornerShape(12.dp)     // Compact buttons

    // Input fields
    val InputField = RoundedCornerShape(16.dp)
    val SearchField = RoundedCornerShape(50)          // Search bars are pills

    // Chips and tags
    val Chip = RoundedCornerShape(12.dp)
    val Tag = RoundedCornerShape(50)                  // Tags are pill-shaped

    // Dialogs and sheets
    val Dialog = RoundedCornerShape(28.dp)
    val BottomSheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

    // Small elements
    val Avatar = RoundedCornerShape(50)               // Circular avatars
    val IconButton = RoundedCornerShape(50)           // Circular icon buttons
    val Indicator = RoundedCornerShape(8.dp)

    // List items
    val ListItem = RoundedCornerShape(16.dp)
    val ListItemSmall = RoundedCornerShape(10.dp)     // Compact list/picker rows
    val ListItemFirst = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    val ListItemLast = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)

    // Optical roundness for nested elements inside cards
    // Formula: outer radius - padding = inner radius
    // CardLarge (28dp) with 12dp padding -> 16dp inner
    // CardLarge (28dp) with 8dp padding -> 20dp inner
    val CardLargeInner12 = RoundedCornerShape(16.dp)  // For 12dp padding inside CardLarge
    val CardLargeInner8 = RoundedCornerShape(20.dp)   // For 8dp padding inside CardLarge
    val CardMediumInner12 = RoundedCornerShape(12.dp) // For 12dp padding inside CardMedium
    val CardSmallInner8 = RoundedCornerShape(8.dp)    // For 8dp padding inside CardSmall

    // Optical roundness for elements INSIDE message bubbles
    // Chat page special tokens（Phase 1.10 收编：Q1/Q8 产品拍板保留视觉特色）
    val PickerSheet = RoundedCornerShape(topStart = 40.dp, topEnd = 40.dp)  // 面板型顶层 picker（光学圆角：40 = 24 按钮角 + 16 内边距）
    val InputBar = RoundedCornerShape(35.dp)                                // 聊天悬浮输入条

    // Message bubbles use 20dp outer radius with 12dp padding
    // Formula: 20dp - 12dp = 8dp inner radius
    val MessageBubbleInner = RoundedCornerShape(8.dp)  // For code blocks, reasoning cards inside bubbles

    // Message bubbles
    val MessageOutgoing = RoundedCornerShape(
        topStart = 20.dp,
        topEnd = 20.dp,
        bottomStart = 20.dp,
        bottomEnd = 6.dp
    )
    val MessageIncoming = RoundedCornerShape(
        topStart = 20.dp,
        topEnd = 20.dp,
        bottomStart = 6.dp,
        bottomEnd = 20.dp
    )
}

// Material 3 default shapes override
val Shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)
