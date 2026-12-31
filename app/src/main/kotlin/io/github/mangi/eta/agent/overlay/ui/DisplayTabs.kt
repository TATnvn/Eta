package io.github.mangi.eta.agent.overlay.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.virtualdisplay.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal fun DisplayTask.caption(snapshot: VirtualDisplaySnapshot): String {
    val sourceName = when (source) {
        DisplaySource.LOCAL -> "Eta"
        DisplaySource.LAN -> "MCP"
        DisplaySource.REMOTE -> label
    }
    return listOf(snapshot.appName, sourceName).filter { it.isNotBlank() }.joinToString(" · ")
}

@Composable
internal fun DisplayAppIcon(pkg: String) {
    val context = LocalContext.current.applicationContext
    val icon by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, pkg) {
        value = null
        if (pkg.isNotBlank()) value = withContext(Dispatchers.IO) {
            runCatching { context.packageManager.getApplicationIcon(pkg).toBitmap(64, 64).asImageBitmap() }.getOrNull()
        }
    }
    icon?.let { Image(it, contentDescription = null, modifier = Modifier.size(20.dp)) }
}

@Composable
internal fun DisplayTabs(tasks: List<DisplayTask>, selected: DisplayTask?, accent: Color) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        tasks.forEach { task -> key(task) {
            val snapshot by task.canvas.snapshots.collectAsState()
            val active = task === selected
            Row(Modifier.clip(RoundedCornerShape(18.dp))
                .background(accent.copy(alpha = if (active) 0.16f else 0.04f))
                .clickable { DisplayPool.select(task) }.padding(horizontal = 9.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                DisplayAppIcon(snapshot.packageName)
                val manual = if (snapshot.userControlling) " · " + stringResource(R.string.pc_manual) else ""
                Text(task.caption(snapshot) + manual, modifier = Modifier.widthIn(max = 126.dp),
                    color = if (active) accent else MiuixTheme.colorScheme.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
            }
        } }
    }
}
