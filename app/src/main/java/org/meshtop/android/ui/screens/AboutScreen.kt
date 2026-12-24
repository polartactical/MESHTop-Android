package org.meshtop.android.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.meshtop.android.BuildConfig
import org.meshtop.android.R

private const val PROJECT_URL = "https://github.com/polartactical/MESHTop-Android"
private const val UPSTREAM_URL = "https://github.com/HamRadioDude/MESHTop"

private data class AboutNotice(val title: String, val asset: String)
private val privacyNotice = AboutNotice("Privacy and local data", "notices/PRIVACY.md")
private val aboutNotices = listOf(
    AboutNotice("Upstream MIT license", "notices/MESHTop-MIT.txt"),
    AboutNotice("Upstream notices", "notices/UPSTREAM-NOTICES.md"),
    AboutNotice("Original upstream credits", "notices/CREDITS-UPSTREAM.md"),
    AboutNotice("Android dependency notices", "notices/ANDROID-DEPENDENCIES.md"),
    AboutNotice("Apache 2.0 license", "notices/APACHE-2.0.txt"),
    AboutNotice("MapLibre Native license", "notices/MAPLIBRE-LICENSE.txt")
)

@Composable
internal fun AboutScreen(onBack: () -> Unit) {
    var noticeAsset by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedNotice = (aboutNotices + privacyNotice).firstOrNull { it.asset == noticeAsset }
    BackHandler(enabled = selectedNotice != null) { noticeAsset = null }
    if (selectedNotice != null) {
        AboutNoticeScreen(selectedNotice, onBack = { noticeAsset = null })
        return
    }
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    fun openLink(url: String) {
        // No web requests occur just by opening About; links are explicit taps.
        runCatching { uriHandler.openUri(url) }.onFailure {
            Toast.makeText(context, "No app available to open the link.", Toast.LENGTH_SHORT).show()
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 12.dp)
    ) {
        item(key = "about-title") { AboutHeading("About MeshHalla", onBack) }
        item(key = "about-identity") {
            AboutCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Image(painterResource(R.drawable.ic_meshhalla_badge), contentDescription = null,
                        modifier = Modifier.size(76.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold)
                        Text("Android companion for MeshCore", style = MaterialTheme.typography.bodyMedium)
                        Text("Version ${BuildConfig.VERSION_NAME}", color = MaterialTheme.colorScheme.primary)
                    }
                }
                Text("Monitor your mesh, explore the map, exchange messages and manage a compatible companion radio.")
                HorizontalDivider()
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Version code: ${BuildConfig.VERSION_CODE}")
                        Text("Build: ${BuildConfig.BUILD_TYPE}")
                        Text("Git commit: ${BuildConfig.GIT_COMMIT}")
                        Text("Application ID (upgrade compatibility): ${BuildConfig.APPLICATION_ID}")
                    }
                }
                Text("Independent community project, not an official or endorsed MeshCore application.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { openLink(PROJECT_URL) }, modifier = Modifier.fillMaxWidth()) {
                    Text("MeshHalla source and issues")
                }
            }
        }
        item(key = "about-credits") {
            AboutCard {
                Text("Credits", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Text("MeshHalla is based on the portable MESHTop companion implementation by HamRadioDude / DudeTested, distributed under the MIT license.")
                TextButton(onClick = { openLink(UPSTREAM_URL) }) { Text("Original upstream project") }
                Text("MeshCore contributors and the open companion protocol; meshcore-open for reference behavior and presets.")
                TextButton(onClick = { openLink("https://github.com/meshcore-dev/MeshCore") }) { Text("MeshCore") }
                TextButton(onClick = { openLink("https://github.com/zjs81/meshcore-open") }) { Text("meshcore-open") }
                Text("Mapping: MapLibre Native, OpenFreeMap and OpenStreetMap contributors. Imported offline packs retain their own attribution.")
                TextButton(onClick = { openLink("https://maplibre.org/") }) { Text("MapLibre") }
                TextButton(onClick = { openLink("https://openfreemap.org/") }) { Text("OpenFreeMap") }
                TextButton(onClick = { openLink("https://www.openstreetmap.org/copyright") }) { Text("OpenStreetMap attribution") }
            }
        }
        item(key = "about-notices") {
            AboutCard {
                Text("Licenses and notices", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Text("Original upstream credits and Android dependency notices are available offline. Some original credits refer to desktop or firmware builds that are not part of MeshHalla.")
                aboutNotices.forEach { notice ->
                    OutlinedButton(onClick = { noticeAsset = notice.asset }, modifier = Modifier.fillMaxWidth()) {
                        Text(notice.title)
                    }
                }
            }
        }
        item(key = "about-data") {
            AboutCard {
                Text("Local data and connectivity", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Text("Radio exchanges use Bluetooth. History, saved nodes, favorites and traffic records are stored on this device. The online basemap uses an internet service; offline and radio-only modes are available.")
                Text("Diagnostic exports may contain radio identifiers and reported coordinates. Review before sharing.")
                OutlinedButton(onClick = { noticeAsset = privacyNotice.asset }, modifier = Modifier.fillMaxWidth()) {
                    Text(privacyNotice.title)
                }
            }
        }
    }
}

@Composable
private fun AboutHeading(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, contentDescription = "Back") }
        Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun AboutCard(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content()
        }
    }
}

@Composable
private fun AboutNoticeScreen(notice: AboutNotice, onBack: () -> Unit) {
    val context = LocalContext.current
    val document by produceState<String?>(null, notice.asset, context) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.assets.open(notice.asset).bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.getOrElse { "This notice is unavailable in the installed build. See the project repository." }
        }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(bottom = 12.dp)
    ) {
        item(key = "notice-heading") { AboutHeading(notice.title, onBack) }
        item(key = "notice-text") {
            AboutCard {
                SelectionContainer {
                    Text(document ?: "Loading notice…", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
