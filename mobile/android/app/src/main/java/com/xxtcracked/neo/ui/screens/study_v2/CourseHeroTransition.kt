package com.xxtcracked.neo.ui.screens.study_v2

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp

private val OverlayCoverShape = RoundedCornerShape(14.dp)

/**
 * Lightweight pure-Canvas pill progress bar.
 * Replaces heavy M3 Expressive LinearProgressIndicator on scrolling course cards and overlay
 * (0 allocations, 2 drawRoundRect calls, identical rounded pill appearance).
 */
@Composable
fun FastLinearProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.secondaryContainer,
) {
    val clamped = progress.coerceIn(0f, 1f)
    Canvas(modifier = modifier) {
        val radius = size.height / 2f
        val corner = CornerRadius(radius, radius)
        drawRoundRect(
            color = trackColor,
            size = size,
            cornerRadius = corner,
        )
        val fillWidth = size.width * clamped
        if (fillWidth > 0.5f) {
            drawRoundRect(
                color = color,
                size = Size(fillWidth, size.height),
                cornerRadius = corner,
            )
        }
    }
}

/**
 * Plain (non-State) LayoutCoordinates holder for a course's 5 circled shared elements.
 *
 * CRITICAL FOR 120FPS SCROLLING:
 * During LazyColumn scroll, onGloballyPositioned only performs a single pointer store
 * (0 matrix transforms, 0 Rect allocations, 0 recompositions). Relative Rects are computed
 * lazily ONLY once at tap/return time via [snapshot].
 */
class CourseElementBounds {
    var cardCoords: LayoutCoordinates? = null
    var coverCoords: LayoutCoordinates? = null
    var titleCoords: LayoutCoordinates? = null
    var metaCoords: LayoutCoordinates? = null
    var progressRowCoords: LayoutCoordinates? = null
    var progressBarCoords: LayoutCoordinates? = null

    fun clear() {
        cardCoords = null
        coverCoords = null
        titleCoords = null
        metaCoords = null
        progressRowCoords = null
        progressBarCoords = null
    }

    fun snapshot(root: LayoutCoordinates?): CourseElementBoundsSnapshot? {
        if (root == null || !root.isAttached) return null
        fun measure(coords: LayoutCoordinates?): Rect? {
            if (coords == null || !coords.isAttached) return null
            return runCatching {
                root.localBoundingBoxOf(coords, clipBounds = false)
            }.getOrNull()?.takeIf { it.width > 1f && it.height > 1f }
        }
        val c = measure(coverCoords) ?: return null
        val t = measure(titleCoords) ?: return null
        return CourseElementBoundsSnapshot(
            card = measure(cardCoords),
            cover = c,
            title = t,
            meta = measure(metaCoords),
            progressRow = measure(progressRowCoords),
            progressBar = measure(progressBarCoords),
        )
    }
}

data class CourseElementBoundsSnapshot(
    val card: Rect? = null,
    val cover: Rect,
    val title: Rect,
    val meta: Rect?,
    val progressRow: Rect?,
    val progressBar: Rect?,
)

@Stable
class CourseBoundsRegistry {
    var rootCoords: LayoutCoordinates? = null
    val activeCardBounds = CourseElementBounds()
    val detailHeroBounds = CourseElementBounds()

    fun snapshotActiveCard(): CourseElementBoundsSnapshot? =
        activeCardBounds.snapshot(rootCoords)

    fun snapshotDetailHero(): CourseElementBoundsSnapshot? =
        detailHeroBounds.snapshot(rootCoords)
}

fun Modifier.recordCoordsInto(
    registry: CourseBoundsRegistry?,
    setter: (LayoutCoordinates) -> Unit,
): Modifier {
    if (registry == null) return this
    return this.onGloballyPositioned(setter)
}

/**
 * Pure GPU draw-phase shared element overlay flying the 5 circled elements
 * (cover, title, teacher/class meta, progress row, progress bar) between the exact
 * measured coordinates of [cardBounds] (at progress = 0f) and [heroBounds] (at progress = 1f).
 */
@Composable
fun CourseHeroTransitionOverlay(
    course: StudyCourse,
    completed: Int,
    unfinished: Int,
    total: Int,
    cardBounds: CourseElementBoundsSnapshot,
    heroBounds: CourseElementBoundsSnapshot,
    progressProvider: () -> Float,
    visibleProvider: () -> Boolean = { true },
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val personPainter: Painter = rememberVectorPainter(Icons.Rounded.Person)
    val fraction = if (total > 0) (completed.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 1f
    val pct = (fraction * 100).toInt()
    val detailInfo = listOf(course.teacher, course.className)
        .filter { it.isNotBlank() }
        .joinToString(" · ")

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer { alpha = if (visibleProvider()) 1f else 0f },
    ) {
        // 1. Course Cover (pure GPU matrix scale + translate from 104x68dp <-> 78x52dp)
        val fromCover = cardBounds.cover
        val toCover = heroBounds.cover
        val coverBaseW = fromCover.width.coerceAtLeast(1f)
        val coverBaseH = fromCover.height.coerceAtLeast(1f)
        CourseCoverThumbnail(
            coverUrl = course.coverUrl,
            courseTitle = course.name,
            modifier = Modifier
                .graphicsLayer {
                    val t = progressProvider().coerceIn(0f, 1f)
                    transformOrigin = TransformOrigin(0f, 0f)
                    translationX = lerp(fromCover.left, toCover.left, t)
                    translationY = lerp(fromCover.top, toCover.top, t)
                    scaleX = lerp(fromCover.width, toCover.width, t) / coverBaseW
                    scaleY = lerp(fromCover.height, toCover.height, t) / coverBaseH
                }
                .width(with(density) { coverBaseW.toDp() })
                .height(with(density) { coverBaseH.toDp() })
                .clip(OverlayCoverShape),
        )

        // 2. Course Title (cross-fade SemiBold <-> Bold at exact interpolated top-left, zero text stretch)
        val fromTitle = cardBounds.title
        val toTitle = heroBounds.title
        Text(
            text = course.name,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .width(with(density) { fromTitle.width.toDp() })
                .graphicsLayer {
                    val t = progressProvider().coerceIn(0f, 1f)
                    translationX = lerp(fromTitle.left, toTitle.left, t)
                    translationY = lerp(fromTitle.top, toTitle.top, t)
                    alpha = (1f - t).coerceIn(0f, 1f)
                },
        )
        Text(
            text = course.name,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .width(with(density) { toTitle.width.toDp() })
                .graphicsLayer {
                    val t = progressProvider().coerceIn(0f, 1f)
                    translationX = lerp(fromTitle.left, toTitle.left, t)
                    translationY = lerp(fromTitle.top, toTitle.top, t)
                    alpha = t
                },
        )

        // 3. Teacher & Class Meta (gentle full-span cross-fade from card 2-line block <-> detail 1-line text)
        val fromMeta = cardBounds.meta
        val toMeta = heroBounds.meta
        if (fromMeta != null && toMeta != null) {
            Column(
                modifier = Modifier
                    .width(with(density) { fromMeta.width.toDp() })
                    .graphicsLayer {
                        val t = progressProvider().coerceIn(0f, 1f)
                        translationX = lerp(fromMeta.left, toMeta.left, t)
                        translationY = lerp(fromMeta.top, toMeta.top, t)
                        alpha = (1f - t).coerceIn(0f, 1f)
                    },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        painter = personPainter,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = course.teacher.ifBlank { "未标注教师" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (course.metaText.isNotBlank()) {
                    Text(
                        text = course.metaText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (detailInfo.isNotBlank()) {
                Text(
                    text = detailInfo,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .width(with(density) { toMeta.width.toDp() })
                        .graphicsLayer {
                            val t = progressProvider().coerceIn(0f, 1f)
                            translationX = lerp(fromMeta.left, toMeta.left, t)
                            translationY = lerp(fromMeta.top, toMeta.top, t)
                            alpha = t
                        },
                )
            }
        }

        // 4. Progress Text Row (left label glides left-edge <-> left-edge, right pct glides right-edge <-> right-edge)
        val fromRow = cardBounds.progressRow
        val toRow = heroBounds.progressRow
        if (total > 0 && fromRow != null && toRow != null) {
            val progressColor = if (unfinished > 0) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.tertiary
            }
            Text(
                text = "已完成 $completed · 未完成 $unfinished",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = progressColor,
                maxLines = 1,
                modifier = Modifier.graphicsLayer {
                    val t = progressProvider().coerceIn(0f, 1f)
                    val curCenterY = lerp(fromRow.center.y, toRow.center.y, t)
                    translationX = lerp(fromRow.left, toRow.left, t)
                    translationY = curCenterY - size.height / 2f
                },
            )
            Text(
                text = "$pct% ($completed/$total)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.graphicsLayer {
                    val t = progressProvider().coerceIn(0f, 1f)
                    val curRight = lerp(fromRow.right, toRow.right, t)
                    val curCenterY = lerp(fromRow.center.y, toRow.center.y, t)
                    translationX = curRight - size.width
                    translationY = curCenterY - size.height / 2f
                },
            )
        }

        // 5. Progress Bar (pure GPU scale + translate from 6dp <-> 5dp bar)
        val fromBar = cardBounds.progressBar
        val toBar = heroBounds.progressBar
        if (total > 0 && fromBar != null && toBar != null) {
            val barBaseW = toBar.width.coerceAtLeast(1f)
            val barBaseH = toBar.height.coerceAtLeast(1f)
            FastLinearProgressBar(
                progress = fraction,
                modifier = Modifier
                    .graphicsLayer {
                        val t = progressProvider().coerceIn(0f, 1f)
                        transformOrigin = TransformOrigin(0f, 0f)
                        translationX = lerp(fromBar.left, toBar.left, t)
                        translationY = lerp(fromBar.top, toBar.top, t)
                        scaleX = lerp(fromBar.width, toBar.width, t) / barBaseW
                        scaleY = lerp(fromBar.height, toBar.height, t) / barBaseH
                    }
                    .width(with(density) { barBaseW.toDp() })
                    .height(with(density) { barBaseH.toDp() }),
            )
        }
    }
}
