package com.idanariav.timetracker.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.MutablePreferences
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.lifecycle.lifecycleScope
import com.composables.icons.lucide.Circle
import com.composables.icons.lucide.Lucide
import com.idanariav.timetracker.ui.AppTheme
import com.idanariav.timetracker.data.Group
import com.idanariav.timetracker.domain.OTHER_GROUP
import com.idanariav.timetracker.tracking.Graph
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import com.idanariav.timetracker.ui.Palette
import kotlinx.coroutines.launch

private enum class WidgetKind(val title: String, val hasTiles: Boolean, val hasGrouping: Boolean) {
    ACTIVITIES("Activities widget", true, true),
    SMART("Smart suggestions widget", true, false),
    QUICK("Quick pick widget", false, false),
}

/**
 * Shown when a widget is placed and again from the widget's "edit/settings" long-press option
 * (the providers declare it as reconfigurable). Settings are per widget instance.
 */
class WidgetConfigActivity : ComponentActivity() {
    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setResult(Activity.RESULT_CANCELED) // backing out of first placement adds no widget
        appWidgetId = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return finish()

        val provider = AppWidgetManager.getInstance(this).getAppWidgetInfo(appWidgetId)?.provider?.className.orEmpty()
        val kind = when {
            provider.endsWith("QuickWidgetReceiver") -> WidgetKind.QUICK
            provider.endsWith("SmartWidgetReceiver") -> WidgetKind.SMART
            else -> WidgetKind.ACTIVITIES
        }

        lifecycleScope.launch {
            // Seed from the widget's current state so reconfiguring shows real values.
            val prefs = runCatching {
                val glanceId = GlanceAppWidgetManager(this@WidgetConfigActivity).getGlanceIdBy(appWidgetId)
                getAppWidgetState(this@WidgetConfigActivity, PreferencesGlanceStateDefinition, glanceId)
            }.getOrNull()
            val opacity = prefs?.get(WidgetPrefs.OPACITY) ?: WidgetPrefs.DEFAULT_OPACITY
            val compact = prefs?.get(WidgetPrefs.COMPACT) ?: false
            val transparency = prefs?.get(WidgetPrefs.TILE_TRANSPARENCY) ?: 0
            val grouped = prefs?.get(WidgetPrefs.GROUPED) ?: true
            val colorIcons = prefs?.get(WidgetPrefs.COLOR_ICONS) ?: false
            val groupIds = prefs?.get(WidgetPrefs.GROUP_IDS).orEmpty().split(',').mapNotNull { it.toLongOrNull() }.toSet()
            val groups = Graph.dao.groupsOnce()
            setContent {
                AppTheme {
                    ConfigScreen(kind, opacity, transparency, compact, grouped, colorIcons, groups, groupIds, onCancel = { finish() }) { o, tr, c, g, ci, ids ->
                        commit(kind, o, tr, c, g, ci, ids)
                    }
                }
            }
        }
    }

    private fun commit(
        kind: WidgetKind, opacity: Int, transparency: Int, compact: Boolean, grouped: Boolean, colorIcons: Boolean, groupIds: Set<Long>,
    ) {
        lifecycleScope.launch {
            val glanceId = GlanceAppWidgetManager(this@WidgetConfigActivity).getGlanceIdBy(appWidgetId)
            updateAppWidgetState(this@WidgetConfigActivity, glanceId) { p: MutablePreferences ->
                p[WidgetPrefs.OPACITY] = opacity
                p[WidgetPrefs.TILE_TRANSPARENCY] = transparency
                p[WidgetPrefs.COMPACT] = compact
                p[WidgetPrefs.GROUPED] = grouped
                p[WidgetPrefs.COLOR_ICONS] = colorIcons
                p[WidgetPrefs.GROUP_IDS] = groupIds.joinToString(",")
            }
            val widget: GlanceAppWidget = when (kind) {
                WidgetKind.ACTIVITIES -> ActivityWidget()
                WidgetKind.SMART -> SmartWidget()
                WidgetKind.QUICK -> QuickWidget()
            }
            widget.update(this@WidgetConfigActivity, glanceId)
            setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
            finish()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConfigScreen(
    kind: WidgetKind,
    initOpacity: Int,
    initTransparency: Int,
    initCompact: Boolean,
    initGrouped: Boolean,
    initColorIcons: Boolean,
    groups: List<Group>,
    initGroupIds: Set<Long>,
    onCancel: () -> Unit,
    onSave: (opacity: Int, transparency: Int, compact: Boolean, grouped: Boolean, colorIcons: Boolean, groupIds: Set<Long>) -> Unit,
) {
    var groupIds by remember { mutableStateOf(initGroupIds) }
    var opacity by remember { mutableIntStateOf(initOpacity) }
    var transparency by remember { mutableIntStateOf(initTransparency) }
    var compact by remember { mutableStateOf(initCompact) }
    var grouped by remember { mutableStateOf(initGrouped) }
    var colorIcons by remember { mutableStateOf(initColorIcons) }

    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f))
            .clickable(remember { MutableInteractionSource() }, null, onClick = onCancel)
            .systemBarsPadding().padding(16.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.clickable(remember { MutableInteractionSource() }, null) {},
        ) {
            Column(Modifier.fillMaxWidth().padding(20.dp).verticalScroll(rememberScrollState())) {
                Text(kind.title, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(16.dp))
                Preview(opacity, if (kind.hasTiles) transparency else 0, compact, colorIcons)
                Spacer(Modifier.height(16.dp))
                Text("Background opacity: $opacity%", style = MaterialTheme.typography.labelLarge)
                Slider(value = opacity.toFloat(), onValueChange = { opacity = it.toInt() }, valueRange = 0f..100f)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Color icons instead of tiles")
                        Text(
                            "Activity-colored icons on a clear background",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(colorIcons, { colorIcons = it })
                }
                if (kind.hasTiles) {
                    // Tile transparency has no effect when tiles have no background.
                    if (!colorIcons) {
                        Text("Activity tile transparency: $transparency%", style = MaterialTheme.typography.labelLarge)
                        Slider(value = transparency.toFloat(), onValueChange = { transparency = it.toInt() }, valueRange = 0f..100f)
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Compact tiles", Modifier.weight(1f))
                        Switch(compact, { compact = it })
                    }
                }
                if (kind.hasGrouping) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Section by group", Modifier.weight(1f))
                        Switch(grouped, { grouped = it })
                    }
                    if (groups.isNotEmpty()) {
                        Text(
                            "Groups to show", style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(groupIds.isEmpty(), { groupIds = emptySet() }, label = { Text("All") })
                            (groups.map { it.id to it.name } + (OTHER_GROUP to "Other")).forEach { (id, name) ->
                                FilterChip(
                                    id in groupIds,
                                    { groupIds = if (id in groupIds) groupIds - id else groupIds + id },
                                    label = { Text(name) },
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onCancel) { Text("Cancel") }
                    Button(onClick = { onSave(opacity, transparency, compact, grouped, colorIcons, groupIds) }) { Text("Save") }
                }
            }
        }
    }
}

/** Mock wallpaper with a widget surface at the chosen opacity on top, and tiles at the chosen transparency/style. */
@Composable
private fun Preview(opacity: Int, transparency: Int, compact: Boolean, colorIcons: Boolean) {
    val surface = MaterialTheme.colorScheme.surfaceContainer
    Box(
        Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(16.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF3F51B5), Color(0xFFE91E63), Color(0xFFFFC107)))),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(14.dp))
                .background(surface.copy(alpha = opacity / 100f)).padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Palette.take(if (compact) 6 else 4).forEach { c ->
                Box(
                    Modifier.weight(1f).height(if (compact) 32.dp else 44.dp).clip(RoundedCornerShape(10.dp))
                        .background(if (colorIcons) Color.Transparent else Color(c).copy(alpha = 0.5f * (1f - transparency / 100f))),
                    contentAlignment = Alignment.Center,
                ) {
                    // Stand-in for the activity icon, which stays visible at any transparency.
                    Icon(Lucide.Circle, null, Modifier.size(if (compact) 14.dp else 18.dp), tint = if (colorIcons) Color(c) else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}
