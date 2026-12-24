package org.meshtop.android.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Map
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class MapMenuSection(val title: String, val shortTitle: String) {
    FILTERS("Node filters", "Filters"),
    MAP_OPTIONS("Map options", "Map"),
    TOOLS("Map tools", "Tools")
}

private val MenuBackground = Color(0xF5192328)
private val MenuActive = Color(0xFF28564F)
private val MenuText = Color(0xFFE5EDEF)
private val MenuAccent = Color(0xFF39C6A5)
private val MenuMuted = Color(0xFF91A4AA)
private val RailWidth = 56.dp
private val Edge = 8.dp
private val BottomClearance = 30.dp
internal val MapMenuReservedWidth = RailWidth + Edge + Edge

private fun MapMenuSection.icon(): ImageVector = when (this) {
    MapMenuSection.FILTERS -> Icons.Default.FilterList
    MapMenuSection.MAP_OPTIONS -> Icons.Default.Map
    MapMenuSection.TOOLS -> Icons.Default.Build
}

/**
 * A sibling over the full-sized map, never a row/column that consumes space
 * from the AndroidView. The collapsed overlay is only the edge rail.
 * When expanded, a transparent outside-tap target prevents a dismiss tap from
 * also selecting a native map marker underneath. The next gesture reaches
 * the map normally. No MapLibre camera/style/padding APIs are used here.
 */
@Composable
internal fun MapSideMenu(
    section: MapMenuSection,
    expanded: Boolean,
    onSelect: (MapMenuSection) -> Unit,
    onDismiss: () -> Unit,
    content: @Composable (MapMenuSection) -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        // Reserve only overlay placement space: the underlying map keeps
        // the full viewport, including behind this panel and the edge rail.
        // In a narrow split-screen window the overlay temporarily covers the
        // rail instead of compressing filter controls into an unusable strip.
        val panelCoversRail = maxWidth < 280.dp
        val panelEnd = if (panelCoversRail) Edge else MapMenuReservedWidth
        val panelWidth = minOf(300.dp, (maxWidth - panelEnd - Edge).coerceAtLeast(1.dp))
        val availableHeight = (maxHeight - Edge - BottomClearance).coerceAtLeast(1.dp)

        if (expanded) {
            Box(
                Modifier.fillMaxSize().clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = "Close map menu",
                    onClick = onDismiss
                )
            )
        }

        AnimatedVisibility(
            visible = expanded,
            modifier = Modifier.align(Alignment.TopEnd)
                .padding(top = Edge, end = panelEnd, bottom = BottomClearance),
            enter = slideInHorizontally(initialOffsetX = { it }) + fadeIn(),
            exit = slideOutHorizontally(targetOffsetX = { it }) + fadeOut()
        ) {
            Surface(
                color = MenuBackground,
                contentColor = MenuText,
                shape = RoundedCornerShape(12.dp),
                shadowElevation = 4.dp,
                modifier = Modifier.width(panelWidth).heightIn(max = availableHeight)
                    // The panel is a pointer hit target even in blank areas.
                    // Do not consume child clicks or vertical scroll gestures.
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) awaitPointerEvent()
                        }
                    }
            ) {
                key(section) {
                    // One bounded scroll container, including the header, lets
                    // every option remain reachable in short landscape windows.
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(section.title, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold,
                                color = MenuAccent, fontSize = 14.sp)
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.Default.Close, contentDescription = "Close map menu", tint = MenuText)
                            }
                        }
                        HorizontalDivider(color = MenuMuted.copy(alpha = 0.3f))
                        content(section)
                    }
                }
            }
        }

        // Always last so the rail stays above an open or animating panel.
        if (!expanded || !panelCoversRail) Column(
            Modifier.align(Alignment.TopEnd)
                .padding(top = Edge, end = Edge, bottom = BottomClearance)
                .width(RailWidth).heightIn(max = availableHeight)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            MapMenuSection.entries.forEach { item ->
                val isSelected = expanded && item == section
                Surface(
                    onClick = { onSelect(item) },
                    color = if (isSelected) MenuActive else MenuBackground,
                    contentColor = if (isSelected) MenuAccent else MenuText,
                    shape = RoundedCornerShape(10.dp),
                    shadowElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).semantics {
                        selected = isSelected
                        contentDescription = item.title
                    }
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 5.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(item.icon(), contentDescription = null, modifier = Modifier.size(21.dp))
                        Text(item.shortTitle, fontSize = 10.sp, fontWeight = FontWeight.Medium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
