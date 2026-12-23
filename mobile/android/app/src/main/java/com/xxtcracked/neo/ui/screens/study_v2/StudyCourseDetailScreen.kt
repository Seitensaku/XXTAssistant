package com.xxtcracked.neo.ui.screens.study_v2

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Quiz
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xxtcracked.neo.runtime.ExamPluginLauncher
import com.xxtcracked.neo.ui.theme.NeoMotion
import com.xxtcracked.neo.webview.ChaoxingBrowserMode
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudyCourseDetailScreen(
    course: StudyCourse,
    state: StudyV2StateHolder,
    onJumpToSignAndDetect: () -> Unit = {},
    boundsRegistry: CourseBoundsRegistry? = null,
    hideHeroForOverlayProvider: (() -> Boolean)? = null,
    detailProgressProvider: (() -> Float)? = null,
    isCollapsingReturnProvider: (() -> Boolean)? = null,
    active: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val detail = state.currentCourseDetail(course.key)

    LaunchedEffect(course.key, active) {
        if (active && detail == null && !state.courseDetailLoading) {
            delay(220L)
            if (active && state.currentCourseDetail(course.key) == null && !state.courseDetailLoading) {
                state.loadCourseDetail(course, force = true)
            }
        }
    }

    val completed = detail?.completedTasks ?: course.completedTasks
    val unfinished = detail?.unfinishedTasks ?: course.unfinishedTasks
    val total = detail?.totalTasks ?: course.totalTasks
    val fraction = if (total > 0) (completed.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 1f
    val animatedFraction by animateFloatAsState(
        targetValue = fraction,
        animationSpec = NeoMotion.defaultSpatialSpring(),
        label = "courseDetailHeroProgress",
    )

    val hideHeroModifier = Modifier.graphicsLayer {
        alpha = if (hideHeroForOverlayProvider?.invoke() == true) 0f else 1f
    }

    // Mount the heavy tab body AFTER the ~240ms shared element flight settles so Frames 1-30
    // stay completely free of LazyColumn / PullToRefresh composition stutters.
    // Also unmount the heavy tab body immediately when the detail screen is closed so the
    // kept-warm Hero+TabRow shell uses near-zero memory while on Home.
    var tabBodyMounted by remember(course.key, active) { mutableStateOf(false) }
    LaunchedEffect(course.key, active) {
        if (!active) {
            tabBodyMounted = false
        } else if (!tabBodyMounted) {
            delay(260L)
            tabBodyMounted = true
        }
    }

    val splitOffsetPx = with(LocalDensity.current) { 200.dp.toPx() }
    val collapsePullUpPx = with(LocalDensity.current) { 120.dp.toPx() }
    val heroFadeModifier = if (detailProgressProvider != null) {
        Modifier.graphicsLayer {
            compositingStrategy = CompositingStrategy.ModulateAlpha
            val t = detailProgressProvider().coerceIn(0f, 1f)
            if (isCollapsingReturnProvider?.invoke() == true) {
                // Keep Hero's surfaceContainerLow backdrop steady while the uniform cardSurfaceColor
                // veil washes in over the lower half — prevents dark-then-light Hero brightness flicker!
                alpha = 1f
            } else {
                alpha = ((t - 0.15f) / 0.85f).coerceIn(0f, 1f)
            }
        }
    } else {
        Modifier
    }
    val lowerDetailSlideModifier = if (detailProgressProvider != null) {
        Modifier.graphicsLayer {
            compositingStrategy = CompositingStrategy.ModulateAlpha
            val t = detailProgressProvider().coerceIn(0f, 1f)
            val inv = 1f - t
            if (isCollapsingReturnProvider?.invoke() == true) {
                // Pure linear upward pull behind Hero's clipToBounds pocket while dissolving
                val u = 1f - t
                translationY = -collapsePullUpPx * u
                alpha = (1f - u * 1.35f).coerceIn(0f, 1f)
            } else {
                // Open enter: rises smoothly from below after Home curtains clear
                translationY = splitOffsetPx * inv
                alpha = ((t - 0.38f) / 0.62f).coerceIn(0f, 1f)
            }
        }
    } else {
        Modifier
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Course hero card + 1-tap jump to top-most unfinished progress point
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 1.dp,
            modifier = Modifier
                .fillMaxWidth()
                .then(heroFadeModifier),
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CourseCoverThumbnail(
                        coverUrl = course.coverUrl,
                        courseTitle = course.name,
                        modifier = Modifier
                            .recordCoordsInto(boundsRegistry) { boundsRegistry?.detailHeroBounds?.coverCoords = it }
                            .then(hideHeroModifier)
                            .width(78.dp)
                            .height(52.dp)
                            .clip(RoundedCornerShape(12.dp)),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = course.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .recordCoordsInto(boundsRegistry) { boundsRegistry?.detailHeroBounds?.titleCoords = it }
                                .then(hideHeroModifier),
                        )
                        val info = listOf(course.teacher, course.className)
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                        if (info.isNotBlank()) {
                            Text(
                                text = info,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .recordCoordsInto(boundsRegistry) { boundsRegistry?.detailHeroBounds?.metaCoords = it }
                                    .then(hideHeroModifier),
                            )
                        } else {
                            boundsRegistry?.detailHeroBounds?.metaCoords = null
                        }
                    }
                }

                if (total > 0) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .recordCoordsInto(boundsRegistry) { boundsRegistry?.detailHeroBounds?.progressRowCoords = it }
                            .then(hideHeroModifier),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "已完成 $completed · 未完成 $unfinished",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            color = if (unfinished > 0) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.tertiary
                            },
                        )
                        Text(
                            text = "${(fraction * 100).toInt()}% ($completed/$total)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(5.dp))
                    FastLinearProgressBar(
                        progress = animatedFraction,
                        modifier = Modifier
                            .fillMaxWidth()
                            .recordCoordsInto(boundsRegistry) { boundsRegistry?.detailHeroBounds?.progressBarCoords = it }
                            .then(hideHeroModifier)
                            .height(5.dp),
                    )
                } else {
                    boundsRegistry?.detailHeroBounds?.progressRowCoords = null
                    boundsRegistry?.detailHeroBounds?.progressBarCoords = null
                }

                // Quick links to teacher-published extras (通知 / 资料 / 讨论 / 统计 / 课程主页)
                val extras = detail?.extraLinks.orEmpty()
                if (extras.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        extras.forEach { link ->
                            AssistChip(
                                onClick = {
                                    state.openWebPage(
                                        title = "${course.name} · ${link.label}",
                                        url = link.url,
                                        fromCourse = course,
                                    )
                                },
                                label = { Text(link.label) },
                            )
                        }
                    }
                }
            }
        }

        // Primary 4-tab bar + lower content:
        // Wrapped in a clipToBounds Box starting strictly below the Hero so during Upward Container
        // Collapse the tab bar & task list visibly tuck UPWARD behind the Hero's bottom edge with
        // zero text colliding into the Hero progress row!
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(lowerDetailSlideModifier),
            ) {
        val tabBadges = remember(detail, unfinished) {
            mapOf(
                CourseDetailTab.TASKS to (detail?.tasks?.count { it.ongoing } ?: 0),
                CourseDetailTab.CHAPTERS to unfinished,
                CourseDetailTab.HOMEWORK to (detail?.homeworks?.count { it.statusGroup in 0..1 } ?: 0),
                CourseDetailTab.EXAMS to (detail?.exams?.size ?: 0),
            )
        }
        PrimaryTabRow(selectedTabIndex = state.activeCourseTab.ordinal) {
            CourseDetailTab.entries.forEach { tab ->
                val countBadge = tabBadges[tab] ?: 0
                Tab(
                    selected = state.activeCourseTab == tab,
                    onClick = {
                        state.activeCourseTab = tab
                    },
                    text = {
                        Text(
                            text = if (countBadge > 0) "${tab.label} ($countBadge)" else tab.label,
                            maxLines = 1,
                        )
                    },
                )
            }
        }

        // Pull-to-refresh refreshes ONLY the currently active tab; avoid center loader when pull-refreshing an empty tab
        val showInitialDetailCenterLoader = state.courseDetailLoading && detail == null && !state.courseTabRefreshing
        val isCourseRefreshing = state.courseTabRefreshing || (state.courseDetailLoading && !showInitialDetailCenterLoader)
        var wasCourseRefreshing by remember { mutableStateOf(false) }
        var scrollTopTrigger by remember { mutableStateOf(0) }
        LaunchedEffect(isCourseRefreshing) {
            if (wasCourseRefreshing && !isCourseRefreshing) {
                scrollTopTrigger++
            }
            wasCourseRefreshing = isCourseRefreshing
        }

        val detailStage = when {
            showInitialDetailCenterLoader -> 0
            state.courseDetailError != null && detail == null -> 1
            detail != null -> 2
            else -> 3
        }
        val pullRefreshEnabled = state.isCourseTabPullRefreshEnabled(course.key, state.activeCourseTab)
        // Keep StudyPullToRefreshBox + Indicator warm inside the kept-alive detail shell so
        // reopening a course NEVER pays a ~40ms first-draw Skia/Indicator rasterization spike!
        StudyPullToRefreshBox(
            isRefreshing = isCourseRefreshing,
            enabled = pullRefreshEnabled && tabBodyMounted,
            onRefresh = { state.refreshCurrentCourseTab(course, state.activeCourseTab) },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            if (!tabBodyMounted) {
                Spacer(modifier = Modifier.fillMaxSize())
            } else {
                when (detailStage) {
                    0 -> LoadingCenter("正在同步课程任务、章节、作业与考试...")
                    1 -> ErrorRetryCard(
                        message = state.courseDetailError.orEmpty(),
                        onOpenWeb = {
                            state.openWebPage(
                                title = course.name,
                                url = course.courseUrl,
                                fromCourse = course,
                            )
                        },
                    )
                    2 -> {
                        val currentDetail = detail
                        if (currentDetail != null) {
                            AnimatedContent(
                                targetState = state.activeCourseTab,
                                transitionSpec = {
                                    NeoMotion.lateralTabSwitch(
                                        movingRight = targetState.ordinal > initialState.ordinal,
                                    )
                                },
                                label = "courseDetailTabLateralSwitch",
                                modifier = Modifier.fillMaxSize(),
                            ) { activeTab ->
                                when (activeTab) {
                                    CourseDetailTab.TASKS -> CourseTasksSection(
                                        course = course,
                                        detail = currentDetail,
                                        state = state,
                                        scrollTopTrigger = scrollTopTrigger,
                                        onJumpToSignAndDetect = onJumpToSignAndDetect,
                                    )
                                    CourseDetailTab.CHAPTERS -> CourseChaptersSection(
                                        course = course,
                                        detail = currentDetail,
                                        state = state,
                                        scrollTopTrigger = scrollTopTrigger,
                                    )
                                    CourseDetailTab.HOMEWORK -> CourseHomeworksSection(
                                        course = course,
                                        detail = currentDetail,
                                        state = state,
                                        scrollTopTrigger = scrollTopTrigger,
                                    )
                                    CourseDetailTab.EXAMS -> CourseExamsSection(
                                        course = course,
                                        detail = currentDetail,
                                        state = state,
                                        scrollTopTrigger = scrollTopTrigger,
                                    )
                                }
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }
        } // end lowerDetailSlideModifier Column
        } // end lowerDetailSlideModifier clipToBounds Box
    }
}

private val DetailTaskCardShape = RoundedCornerShape(18.dp)
private val DetailTaskBadgeShape = RoundedCornerShape(8.dp)

@Composable
private fun CourseTasksSection(
    course: StudyCourse,
    detail: CourseDetailData,
    state: StudyV2StateHolder,
    scrollTopTrigger: Int,
    onJumpToSignAndDetect: () -> Unit,
) {
    if (detail.tasks.isEmpty()) {
        EmptyCenter(
            title = "暂无老师发布的课堂任务",
            subtitle = "签到、投票、主题讨论、问卷与随堂练习会展示在这里；下拉可刷新当前页",
        )
        return
    }
    val listState = rememberLazyListState()
    var lastHandledTrigger by remember { mutableStateOf(scrollTopTrigger) }
    LaunchedEffect(scrollTopTrigger) {
        if (scrollTopTrigger > lastHandledTrigger) {
            lastHandledTrigger = scrollTopTrigger
            listState.animateScrollToItem(0)
        }
    }
    val cs = MaterialTheme.colorScheme
    val ty = MaterialTheme.typography
    val activeBorderColor = cs.outlineVariant.copy(alpha = 0.45f)
    val endedBorderColor = cs.outlineVariant.copy(alpha = 0.30f)
    val activeBg = cs.surfaceContainerLow
    val endedBg = cs.surfaceContainerLowest
    val endedTitleColor = cs.onSurface.copy(alpha = 0.62f)

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(
            items = detail.tasks,
            key = { it.id },
            contentType = { "task_card" },
        ) { task ->
            val isEndedSign = task.isSignActivity && !task.ongoing
            var itemCoords by remember(task.id) { mutableStateOf<LayoutCoordinates?>(null) }
            val cardModifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { itemCoords = it }
                .clip(DetailTaskCardShape)
                .background(if (isEndedSign) endedBg else activeBg)
                .border(0.5.dp, if (isEndedSign) endedBorderColor else activeBorderColor, DetailTaskCardShape)
                .then(
                    if (isEndedSign) {
                        Modifier
                    } else {
                        Modifier.clickable {
                            if (task.isSignActivity && task.ongoing) {
                                onJumpToSignAndDetect()
                            } else {
                                val srcRect = itemCoords?.takeIf { it.isAttached }?.boundsInWindow()
                                state.openWebPage(
                                    title = task.title,
                                    subtitle = "${course.name} · ${task.typeLabel}",
                                    url = task.url,
                                    browserMode = ChaoxingBrowserMode.MOBILE_PHONE,
                                    fromCourse = course,
                                    sourceRectInWindow = srcRect,
                                )
                            }
                        }
                    },
                )
                .padding(14.dp)

            Column(modifier = cardModifier) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "${task.typeLabel} · ${task.statusLabel}",
                        style = ty.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (task.ongoing) cs.onPrimaryContainer else cs.onSurfaceVariant,
                        modifier = Modifier
                            .clip(DetailTaskBadgeShape)
                            .background(if (task.ongoing) cs.primaryContainer else cs.surfaceVariant)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                    Spacer(Modifier.weight(1f))
                    if (task.timeText.isNotBlank()) {
                        Text(
                            text = task.timeText,
                            style = ty.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    text = task.title,
                    style = ty.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isEndedSign) endedTitleColor else cs.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp),
                )
                if (task.subtitle.isNotBlank()) {
                    Text(
                        text = task.subtitle,
                        style = ty.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CourseChaptersSection(
    course: StudyCourse,
    detail: CourseDetailData,
    state: StudyV2StateHolder,
    scrollTopTrigger: Int,
) {
    val listState = rememberLazyListState()
    var lastHandledTrigger by remember { mutableStateOf(scrollTopTrigger) }
    LaunchedEffect(scrollTopTrigger) {
        if (scrollTopTrigger > lastHandledTrigger) {
            lastHandledTrigger = scrollTopTrigger
            listState.animateScrollToItem(0)
        }
    }
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        // Prominent action banner: auto-jump to top-most unfinished progress point
        item(key = "chapter_jump_banner", contentType = "chapter_banner") {
            ElevatedCard(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = if (detail.firstUnfinishedChapterTitle.isNotBlank()) {
                            "最上方未完成：${detail.firstUnfinishedChapterTitle}"
                        } else if (detail.unfinishedTasks > 0) {
                            "还有 ${detail.unfinishedTasks} 个未完成任务点"
                        } else {
                            "本课程任务点已全部完成"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    val showJumpBtn = detail.unfinishedTasks > 0
                    val showWebCatalogBtn = detail.chapterListUrl.isNotBlank()
                    if (showJumpBtn || showWebCatalogBtn) {
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (showJumpBtn) {
                                Button(
                                    onClick = { state.openFirstUnfinishedChapter(course) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("跳转未完成进度点")
                                }
                            }
                            if (showWebCatalogBtn) {
                                OutlinedButton(
                                    onClick = {
                                        state.openWebPage(
                                            title = "${course.name} · 章节网页",
                                            url = detail.chapterListUrl,
                                            fromCourse = course,
                                            isChapter = true,
                                        )
                                    },
                                ) {
                                    Text("网页目录")
                                }
                            }
                        }
                    }
                }
            }
        }

        if (detail.chapters.isEmpty()) {
            item(key = "chapter_empty", contentType = "chapter_empty") {
                EmptyCenter(
                    title = "未解析到章节列表",
                    subtitle = "下拉可重新加载章节，或直接点击上方按钮进入网页版章节",
                    actionLabel = "打开课程网页版",
                    onAction = {
                        state.openWebPage(
                            title = course.name,
                            url = detail.chapterListUrl.ifBlank { course.courseUrl },
                            fromCourse = course,
                            isChapter = true,
                        )
                    },
                    scrollable = false,
                )
            }
        } else {
            items(
                items = detail.chapters,
                key = { it.chapterId },
                contentType = { "chapter_row" },
            ) { ch ->
                val indentDp = ((ch.layer - 1).coerceIn(0, 2) * 14).dp
                var chCoords by remember(ch.chapterId) { mutableStateOf<LayoutCoordinates?>(null) }
                Surface(
                    onClick = {
                        val srcRect = chCoords?.takeIf { it.isAttached }?.boundsInWindow()
                        state.openWebPage(
                            title = course.name,
                            subtitle = ch.displayTitle,
                            url = ch.studyUrl,
                            browserMode = ChaoxingBrowserMode.DESKTOP,
                            fromCourse = course,
                            isChapter = true,
                            sourceRectInWindow = srcRect,
                        )
                    },
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = indentDp)
                        .onGloballyPositioned { chCoords = it },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = ch.displayTitle,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (ch.layer == 1) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        when {
                            ch.unfinishedCount > 0 -> {
                                Surface(
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                    shape = RoundedCornerShape(999.dp),
                                ) {
                                    Text(
                                        text = "未完成 ${ch.unfinishedCount}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                            }
                            ch.completed -> {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = "已完成",
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CourseHomeworksSection(
    course: StudyCourse,
    detail: CourseDetailData,
    state: StudyV2StateHolder,
    scrollTopTrigger: Int,
) {
    val activeHighlight = state.pendingCourseHighlight?.takeIf {
        it.courseKey == course.key && it.tab == CourseDetailTab.HOMEWORK
    }
    val isTabBusy = state.courseDetailLoading || state.courseTabRefreshing

    if (detail.homeworks.isEmpty()) {
        LaunchedEffect(activeHighlight?.requestId, isTabBusy) {
            val req = activeHighlight ?: return@LaunchedEffect
            if (!isTabBusy) {
                state.clearCourseHighlight(req.requestId)
            }
        }
        EmptyCenter(
            title = "本课程暂无作业",
            subtitle = "下拉刷新当前页，也可直接打开网页版作业列表核对",
            actionLabel = if (detail.workListUrl.isNotBlank()) "打开网页版作业列表" else null,
            onAction = if (detail.workListUrl.isNotBlank()) {
                {
                    state.openWebPage(
                        title = "${course.name} · 作业",
                        url = detail.workListUrl,
                        browserMode = ChaoxingBrowserMode.MOBILE_PHONE,
                        fromCourse = course,
                        isHomework = true,
                    )
                }
            } else {
                null
            },
        )
        return
    }
    val listState = rememberLazyListState()
    var lastHandledTrigger by remember { mutableStateOf(scrollTopTrigger) }
    LaunchedEffect(scrollTopTrigger) {
        if (scrollTopTrigger > lastHandledTrigger) {
            lastHandledTrigger = scrollTopTrigger
            val hasPending = state.pendingCourseHighlight?.let {
                it.courseKey == course.key && it.tab == CourseDetailTab.HOMEWORK
            } == true
            if (!hasPending) {
                listState.animateScrollToItem(0)
            }
        }
    }

    val matchIdx = remember(activeHighlight?.requestId, detail.homeworks) {
        activeHighlight?.let { findMatchingHomeworkIndex(detail.homeworks, it) } ?: -1
    }
    var highlightedIdx by remember { mutableStateOf(-1) }
    val highlightAnim = remember { Animatable(0f) }
    LaunchedEffect(activeHighlight?.requestId, matchIdx) {
        val req = activeHighlight ?: return@LaunchedEffect
        if (matchIdx < 0) return@LaunchedEffect
        val scrollIndex = if (matchIdx > 0) matchIdx - 1 else 0
        listState.animateScrollToItem(scrollIndex)
        delay(140L)
        highlightedIdx = matchIdx
        highlightAnim.snapTo(0f)
        try {
            highlightAnim.animateTo(1f, tween(durationMillis = 220))
            delay(180L)
            highlightAnim.animateTo(0.2f, tween(durationMillis = 220))
            highlightAnim.animateTo(1f, tween(durationMillis = 200))
            delay(260L)
            highlightAnim.animateTo(0f, tween(durationMillis = 450))
        } finally {
            highlightedIdx = -1
            state.clearCourseHighlight(req.requestId)
        }
    }
    LaunchedEffect(activeHighlight?.requestId, matchIdx, isTabBusy) {
        val req = activeHighlight ?: return@LaunchedEffect
        if (matchIdx < 0 && !isTabBusy) {
            state.clearCourseHighlight(req.requestId)
        }
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        itemsIndexed(
            items = detail.homeworks,
            key = { idx, hw -> "${hw.courseId}|${hw.classId}|${hw.id}|$idx" },
            contentType = { _, _ -> "homework_card" },
        ) { idx, hw ->
            var hwCoords by remember(hw.id, idx) { mutableStateOf<LayoutCoordinates?>(null) }
            HomeworkCard(
                homework = hw,
                highlightProgress = if (idx == highlightedIdx) highlightAnim.value else 0f,
                modifier = Modifier.onGloballyPositioned { hwCoords = it },
                onClick = {
                    val srcRect = hwCoords?.takeIf { it.isAttached }?.boundsInWindow()
                    state.openWebPage(
                        title = hw.title,
                        subtitle = "${course.name} · ${hw.statusLabel}",
                        url = hw.url,
                        browserMode = ChaoxingBrowserMode.MOBILE_PHONE,
                        fromCourse = course,
                        isHomework = true,
                        sourceRectInWindow = srcRect,
                    )
                },
            )
        }
    }
}

@Composable
private fun CourseExamsSection(
    course: StudyCourse,
    detail: CourseDetailData,
    state: StudyV2StateHolder,
    scrollTopTrigger: Int,
) {
    val activeHighlight = state.pendingCourseHighlight?.takeIf {
        it.courseKey == course.key && it.tab == CourseDetailTab.EXAMS
    }
    val isTabBusy = state.courseDetailLoading || state.courseTabRefreshing

    if (detail.exams.isEmpty()) {
        LaunchedEffect(activeHighlight?.requestId, isTabBusy) {
            val req = activeHighlight ?: return@LaunchedEffect
            if (!isTabBusy) {
                state.clearCourseHighlight(req.requestId)
            }
        }
        EmptyCenter(
            title = "暂未解析到考试项目",
            subtitle = "下拉刷新当前页，也可直接打开网页版考试列表查看",
            actionLabel = if (detail.examListUrl.isNotBlank()) "打开网页版考试列表" else null,
            onAction = if (detail.examListUrl.isNotBlank()) {
                {
                    state.openWebPage(
                        title = "${course.name} · 考试",
                        url = detail.examListUrl,
                        browserMode = ChaoxingBrowserMode.MOBILE_PHONE,
                        fromCourse = course,
                        isExam = true,
                    )
                }
            } else {
                null
            },
        )
        return
    }
    val listState = rememberLazyListState()
    var lastHandledTrigger by remember { mutableStateOf(scrollTopTrigger) }
    LaunchedEffect(scrollTopTrigger) {
        if (scrollTopTrigger > lastHandledTrigger) {
            lastHandledTrigger = scrollTopTrigger
            val hasPending = state.pendingCourseHighlight?.let {
                it.courseKey == course.key && it.tab == CourseDetailTab.EXAMS
            } == true
            if (!hasPending) {
                listState.animateScrollToItem(0)
            }
        }
    }

    val matchIdx = remember(activeHighlight?.requestId, detail.exams) {
        activeHighlight?.let { findMatchingExamIndex(detail.exams, it) } ?: -1
    }
    var highlightedIdx by remember { mutableStateOf(-1) }
    val highlightAnim = remember { Animatable(0f) }
    LaunchedEffect(activeHighlight?.requestId, matchIdx) {
        val req = activeHighlight ?: return@LaunchedEffect
        if (matchIdx < 0) return@LaunchedEffect
        val scrollIndex = if (matchIdx > 0) matchIdx - 1 else 0
        listState.animateScrollToItem(scrollIndex)
        delay(140L)
        highlightedIdx = matchIdx
        highlightAnim.snapTo(0f)
        try {
            highlightAnim.animateTo(1f, tween(durationMillis = 220))
            delay(180L)
            highlightAnim.animateTo(0.2f, tween(durationMillis = 220))
            highlightAnim.animateTo(1f, tween(durationMillis = 200))
            delay(260L)
            highlightAnim.animateTo(0f, tween(durationMillis = 450))
        } finally {
            highlightedIdx = -1
            state.clearCourseHighlight(req.requestId)
        }
    }
    LaunchedEffect(activeHighlight?.requestId, matchIdx, isTabBusy) {
        val req = activeHighlight ?: return@LaunchedEffect
        if (matchIdx < 0 && !isTabBusy) {
            state.clearCourseHighlight(req.requestId)
        }
    }

    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val defaultCardBorder = remember(colorScheme.outlineVariant) {
        BorderStroke(0.5.dp, colorScheme.outlineVariant.copy(alpha = 0.45f))
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        itemsIndexed(
            items = detail.exams,
            key = { idx, exam -> "${exam.id}|$idx" },
            contentType = { _, _ -> "exam_card" },
        ) { idx, exam ->
            val hp = if (idx == highlightedIdx) highlightAnim.value.coerceIn(0f, 1f) else 0f
            val cardContainer = if (hp > 0f) {
                lerp(colorScheme.surfaceContainerLow, colorScheme.primaryContainer, hp)
            } else {
                colorScheme.surfaceContainerLow
            }
            val cardBorder = if (hp > 0f) {
                BorderStroke(
                    width = (0.5f + 1.5f * hp).dp,
                    color = lerp(colorScheme.outlineVariant.copy(alpha = 0.45f), colorScheme.primary, hp),
                )
            } else {
                defaultCardBorder
            }
            var examCoords by remember(exam.id, idx) { mutableStateOf<LayoutCoordinates?>(null) }
            val openExamWeb: () -> Unit = {
                val srcRect = examCoords?.takeIf { it.isAttached }?.boundsInWindow()
                state.openWebPage(
                    title = exam.title,
                    subtitle = "${course.name} · ${exam.statusLabel}",
                    url = exam.url,
                    browserMode = ChaoxingBrowserMode.MOBILE_PHONE,
                    fromCourse = course,
                    isExam = true,
                    sourceRectInWindow = srcRect,
                )
            }
            Card(
                onClick = openExamWeb,
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(
                    containerColor = cardContainer,
                ),
                border = cardBorder,
                modifier = Modifier
                    .fillMaxWidth()
                    .onGloballyPositioned { examCoords = it },
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Quiz,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Text(
                                text = exam.statusLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = exam.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (exam.timeText.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = exam.timeText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        FilledTonalButton(
                            onClick = openExamWeb,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("本软件作答", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                ExamPluginLauncher.launchQuickExamHelper(context)
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("学习通作答", maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}
