package com.realandriod.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.realandriod.app.hosting.HostedDisplayController
import com.realandriod.app.hosting.HostedDisplayState
import com.realandriod.app.ui.theme.Accent
import com.realandriod.app.ui.theme.Bad
import com.realandriod.app.ui.theme.Good
import com.realandriod.app.ui.theme.Hair
import com.realandriod.app.ui.theme.Ink1
import com.realandriod.app.ui.theme.Text1
import com.realandriod.app.ui.theme.Text2
import com.realandriod.app.ui.theme.Text3
import java.util.Locale

private val HOST_CANDIDATES = listOf(
    "com.spotify.music" to "Spotify",
    "com.android.chrome" to "Chrome",
    "com.google.android.youtube" to "YouTube",
    "com.instagram.android" to "Instagram",
    "com.google.android.apps.photos" to "Photos",
    "com.android.settings" to "Settings",
)

/**
 * S0.1 VirtualDisplay hosting card: launches a third-party app onto its own display and mirrors
 * it into the harness. Unlike single-app MediaProjection, the app keeps rendering while
 * RealAndriod is in front.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HostedDisplayCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val running by HostedDisplayState.running.collectAsStateWithLifecycle()
    val frame by HostedDisplayState.frame.collectAsStateWithLifecycle()
    val fps by HostedDisplayState.fps.collectAsStateWithLifecycle()
    val error by HostedDisplayState.error.collectAsStateWithLifecycle()
    val hostedPackage by HostedDisplayState.packageName.collectAsStateWithLifecycle()

    var selected by remember { mutableStateOf<String?>(null) }

    val installed = remember {
        HOST_CANDIDATES.filter { (pkg, _) ->
            context.packageManager.getLaunchIntentForPackage(pkg) != null
        }
    }

    val status = when {
        error != null -> "error"
        running -> "hosting"
        else -> "idle"
    }
    val statusColor = when (status) {
        "hosting" -> Good
        "error" -> Bad
        else -> Text3
    }

    Surface(
        color = Ink1,
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Hair),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("S0.1", style = MaterialTheme.typography.labelSmall, color = Text3)
                Spacer(Modifier.width(8.dp))
                Text(
                    "VirtualDisplay hosting",
                    style = MaterialTheme.typography.titleMedium,
                    color = Text1,
                )
                Spacer(Modifier.weight(1f))
                Surface(color = statusColor.copy(alpha = 0.12f), shape = CircleShape) {
                    Text(
                        text = status,
                        color = statusColor,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Launches the app on a separate virtual display and mirrors it here. The " +
                    "app keeps running while RealAndriod is in front, so frames do not freeze.",
                style = MaterialTheme.typography.bodySmall,
                color = Text2,
            )
            Spacer(Modifier.height(10.dp))

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((pkg, label) in installed) {
                    OutlinedButton(
                        onClick = {
                            selected = pkg
                            HostedDisplayController.host(context, pkg)
                        },
                    ) {
                        Text(label)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        HostedDisplayController.stop()
                        selected = null
                    },
                    enabled = running,
                ) {
                    Text("Stop host")
                }
            }

            if (error != null) {
                Spacer(Modifier.height(8.dp))
                Text(error!!, style = MaterialTheme.typography.bodySmall, color = Bad)
            }

            Spacer(Modifier.height(10.dp))
            InfoRowHost("Hosted app", (selected ?: hostedPackage)?.let { shortName(it) } ?: "—")
            InfoRowHost("Frame rate", String.format(Locale.US, "%.1f fps", fps))

            Spacer(Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.Black)
                    .border(1.dp, Hair, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (frame != null) {
                    Image(
                        bitmap = frame!!.bitmap.asImageBitmap(),
                        contentDescription = "Hosted app preview",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Text(
                        text = "Pick an app to host on the virtual display.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Text3,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
    }
}

private fun shortName(pkg: String): String =
    HOST_CANDIDATES.firstOrNull { it.first == pkg }?.second ?: pkg

@Composable
private fun InfoRowHost(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = Text2)
        Spacer(Modifier.weight(1f))
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall,
            color = Text1,
            fontFamily = FontFamily.Monospace,
        )
    }
}
