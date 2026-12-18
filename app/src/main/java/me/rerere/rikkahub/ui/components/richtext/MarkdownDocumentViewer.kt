package me.rerere.rikkahub.ui.components.richtext

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.List
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Divider
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.R
import me.rerere.rikkahub.common.ui.components.EmptyPlaceholder

/**
 * Markdown 文档阅读组件：章节目录 + 全文搜索 + 正文渲染 + 定位联动。
 *
 * - 目录按钮始终显示；文档无标题时抽屉内显示空状态（[R.string.md_reader_toc_empty]）。
 * - 搜索输入 300ms 防抖 + flatMapLatest，避免旧结果覆盖新结果。
 * - 正文位置映射来自 [MarkdownDocumentSync.blockOffsets]（由 [MarkdownBlock] onGloballyPositioned 上报）。
 * - 偏移空间：与 [MarkdownBlock] 渲染一致（preProcess 后文本）。
 *
 * 接入方：
 * - SandboxFileEditorPage 预览模式（md）
 * - MarkdownViewerPage 独立查看页
 */
@OptIn(FlowPreview::class)
@Composable
fun MarkdownDocumentViewer(
    /** 当前文档最新全文（原始 Markdown）。内容变化触发重新解析。 */
    content: String,
    /** 顶部栏左侧（返回按钮等）。 */
    navigationIcon: @Composable () -> Unit = {},
    /** 顶部栏标题。 */
    title: String,
    /** 顶部栏右侧追加动作（如下载按钮）。 */
    actions: @Composable () -> Unit = {},
) {
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    // 文档解析（内容变化时在后台线程重新解析）
    var document by remember { mutableStateOf<MarkdownDocument?>(null) }
    LaunchedEffect(content) {
        document = withContext(Dispatchers.Default) {
            MarkdownDocumentParser.parse(preProcess(content))
        }
    }

    // 搜索关键词
    var query by remember { mutableStateOf("") }
    var inSearchMode by remember { mutableStateOf(false) }

    // 防抖 300ms：搜索结果
    var searchResults by remember { mutableStateOf<List<MarkdownSearchResult>>(emptyList()) }
    LaunchedEffect(query, document) {
        kotlinx.coroutines.delay(300L)
        val doc = document
        searchResults = if (query.isBlank() || doc == null) emptyList()
        else withContext(Dispatchers.Default) { MarkdownDocumentParser.search(doc, query) }
    }

    // 搜索高亮 ranges（preProcess 文本空间）
    val highlightRanges = remember(searchResults) {
        searchResults.map { it.startOffset until it.endOffset }
    }

    // Sync：高亮变化时重建；blockOffsets 由 MarkdownBlock 内部维护（SnapshotStateMap）
    val highlightStyle = SpanStyle(
        background = MaterialTheme.colorScheme.tertiaryContainer,
        color = MaterialTheme.colorScheme.onTertiaryContainer,
    )
    val sync = remember(content) {
        MarkdownDocumentSync(
            highlightQuery = null,
            highlightRanges = emptyList(),
            highlightStyle = highlightStyle,
        )
    }
    val syncWithHighlight = remember(highlightRanges, sync, query) {
        if (highlightRanges.isEmpty()) sync
        else MarkdownDocumentSync(
            highlightQuery = query,
            highlightRanges = highlightRanges,
            highlightStyle = sync.highlightStyle,
        )
    }

    val scrollState = rememberScrollState()
    var currentHeadingId by remember { mutableStateOf<String?>(null) }

    // 滚动监听：根据 blockOffsets 推导当前章节
    LaunchedEffect(scrollState.value, syncWithHighlight.blockOffsets.toMap(), document) {
        val offsets = syncWithHighlight.blockOffsets.toMap()
        val headings = document?.headings ?: return@LaunchedEffect
        val currentScroll = scrollState.value.toFloat()
        var best: String? = null
        headings.forEach { h ->
            val y = offsets[h.startOffset] ?: return@forEach
            if (y <= currentScroll + 20f) best = h.id
        }
        if (best != currentHeadingId) currentHeadingId = best
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier.width(280.dp),
            ) {
                TableOfContents(
                    document = document,
                    currentHeadingId = currentHeadingId,
                    onHeadingClick = { heading ->
                        scope.launch {
                            drawerState.close()
                            scrollToOffset(scrollState, syncWithHighlight, heading.startOffset)
                            currentHeadingId = heading.id
                        }
                    },
                )
            }
        },
    ) {
        Scaffold(
            topBar = {
                ReaderTopBar(
                    title = title,
                    navigationIcon = navigationIcon,
                    inSearchMode = inSearchMode,
                    query = query,
                    onQueryChange = {
                        query = it
                    },
                    onExitSearch = {
                        inSearchMode = false
                        query = ""
                    },
                    onOpenSearch = { inSearchMode = true },
                    onOpenToc = { scope.launch { drawerState.open() } },
                    actions = actions,
                )
            },
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                if (inSearchMode) {
                    SearchResultsPanel(
                        results = searchResults,
                        query = query,
                        document = document,
                        onResultClick = { result ->
                            scope.launch {
                                inSearchMode = false
                                scrollToOffset(scrollState, syncWithHighlight, result.blockStartOffset)
                                document?.headings?.firstOrNull { it.id == result.headingId }
                                    ?.let { currentHeadingId = it.id }
                            }
                        },
                    )
                } else {
                    MarkdownBlock(
                        content = content,
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(scrollState)
                            .padding(horizontal = 16.dp),
                        documentSync = syncWithHighlight,
                    )
                }
            }
        }
    }
}

private suspend fun scrollToOffset(
    scrollState: androidx.compose.foundation.ScrollState,
    sync: MarkdownDocumentSync,
    offset: Int,
) {
    val offsets = sync.blockOffsets.toMap()
    val targetY = offsets.filterKeys { it <= offset }.values.maxOrNull() ?: return
    scrollState.animateScrollTo(targetY.toInt())
}

// ===== 顶栏 =====

@Composable
private fun ReaderTopBar(
    title: String,
    navigationIcon: @Composable () -> Unit,
    inSearchMode: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onExitSearch: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenToc: () -> Unit,
    actions: @Composable () -> Unit,
) {
    Surface(tonalElevation = 2.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(56.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            navigationIcon()
            // 目录按钮紧跟返回按钮（标题左侧）
            IconButton(onClick = onOpenToc) {
                Icon(
                    Icons.Rounded.List,
                    contentDescription = stringResource(R.string.md_reader_toc_cd),
                )
            }
            if (inSearchMode) {
                TextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                    placeholder = { Text(stringResource(R.string.md_reader_search_hint)) },
                    singleLine = true,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                    trailingIcon = {
                        Row {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { onQueryChange("") }) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.md_reader_search_clear_cd),
                                    )
                                }
                            }
                            IconButton(onClick = onExitSearch) {
                                Icon(
                                    Icons.Rounded.ArrowBack,
                                    contentDescription = stringResource(R.string.md_reader_search_exit_cd),
                                )
                            }
                        }
                    },
                )
            } else {
                Text(
                    text = title,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                IconButton(onClick = onOpenSearch) {
                    Icon(
                        Icons.Rounded.Search,
                        contentDescription = stringResource(R.string.md_reader_search_cd),
                    )
                }
                actions()
            }
        }
    }
}

// ===== 目录 =====

@Composable
private fun TableOfContents(
    document: MarkdownDocument?,
    currentHeadingId: String?,
    onHeadingClick: (MarkdownHeading) -> Unit,
) {
    Column(modifier = Modifier.fillMaxHeight()) {
        Text(
            text = stringResource(R.string.md_reader_toc_title),
            modifier = Modifier.padding(16.dp),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        Divider()
        val headings = document?.headings ?: emptyList()
        if (headings.isEmpty()) {
            EmptyPlaceholder(
                text = stringResource(R.string.md_reader_toc_empty),
                modifier = Modifier.fillMaxWidth().padding(32.dp),
            )
        } else {
            // 折叠状态统一由顶层管理，所有层级节点共享同一个 collapsedIds
            var collapsedIds by remember { mutableStateOf(setOf<String>()) }
            val toggle: (String) -> Unit = { id ->
                collapsedIds = if (id in collapsedIds) collapsedIds - id else collapsedIds + id
            }
            val childrenMap = remember(headings) {
                headings.filter { it.parentId != null }.groupBy { it.parentId!! }
            }
            val topLevel = headings.filter { it.parentId == null }
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                topLevel.forEach { h ->
                    item(key = h.id) {
                        TocNode(
                            heading = h,
                            depth = 0,
                            childrenMap = childrenMap,
                            collapsedIds = collapsedIds,
                            onToggleCollapse = toggle,
                            currentHeadingId = currentHeadingId,
                            onHeadingClick = onHeadingClick,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TocNode(
    heading: MarkdownHeading,
    depth: Int,
    childrenMap: Map<String, List<MarkdownHeading>>,
    collapsedIds: Set<String>,
    onToggleCollapse: (String) -> Unit,
    currentHeadingId: String?,
    onHeadingClick: (MarkdownHeading) -> Unit,
) {
    val hasChildren = (childrenMap[heading.id]?.isNotEmpty()) == true
    val collapsed = heading.id in collapsedIds
    val isCurrent = heading.id == currentHeadingId
    val bgColor = if (isCurrent) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f) else Color.Transparent

    Surface(color = bgColor) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onHeadingClick(heading) }
                .padding(start = (depth * 16).dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 折叠按钮区域：独立 clickable，不冒泡到 Row 的跳转 clickable
            if (hasChildren) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clickable { onToggleCollapse(heading.id) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        modifier = Modifier.graphicsLayer { rotationZ = if (collapsed) 0f else 90f },
                    )
                }
            } else {
                Spacer(modifier = Modifier.size(24.dp))
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = heading.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
    if (!collapsed) {
        childrenMap[heading.id]?.forEach { child ->
            TocNode(
                heading = child,
                depth = depth + 1,
                childrenMap = childrenMap,
                collapsedIds = collapsedIds,
                onToggleCollapse = onToggleCollapse,
                currentHeadingId = currentHeadingId,
                onHeadingClick = onHeadingClick,
            )
        }
    }
}

// ===== 搜索结果面板 =====

@Composable
private fun SearchResultsPanel(
    results: List<MarkdownSearchResult>,
    query: String,
    document: MarkdownDocument?,
    onResultClick: (MarkdownSearchResult) -> Unit,
) {
    val highlightColor = MaterialTheme.colorScheme.tertiaryContainer
    val highlightTextColor = MaterialTheme.colorScheme.onTertiaryContainer
    Column(modifier = Modifier.fillMaxSize()) {
        Text(
            text = stringResource(R.string.md_reader_search_count, results.size),
            modifier = Modifier.padding(16.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.outline,
        )
        Divider()
        if (results.isEmpty()) {
            EmptyPlaceholder(
                text = stringResource(R.string.md_reader_search_empty),
                modifier = Modifier.fillMaxWidth().padding(32.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(results, key = { it.startOffset }) { result ->
                    val headingTitle = document?.headings?.firstOrNull { it.id == result.headingId }?.title
                    Surface(
                        onClick = { onResultClick(result) },
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    ) {
                        Column(modifier = Modifier.padding(16.dp).fillMaxWidth()) {
                            if (headingTitle != null) {
                                Text(
                                    text = headingTitle,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                            }
                            Text(
                                text = buildHighlightedSnippet(result.snippet, query, highlightColor, highlightTextColor),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun buildHighlightedSnippet(
    snippet: String,
    query: String,
    highlightColor: Color,
    highlightTextColor: Color,
): AnnotatedString {
    if (query.isBlank()) return AnnotatedString(snippet)
    return buildAnnotatedString {
        var startIndex = 0
        var index = snippet.indexOf(query, startIndex, ignoreCase = true)
        while (index >= 0) {
            append(snippet.substring(startIndex, index))
            withStyle(SpanStyle(background = highlightColor, color = highlightTextColor)) {
                append(snippet.substring(index, index + query.length))
            }
            startIndex = index + query.length
            index = snippet.indexOf(query, startIndex, ignoreCase = true)
        }
        if (startIndex < snippet.length) append(snippet.substring(startIndex))
    }
}
