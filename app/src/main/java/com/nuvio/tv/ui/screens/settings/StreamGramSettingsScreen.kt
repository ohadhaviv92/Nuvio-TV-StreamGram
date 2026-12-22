@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.streamgram.StreamGramOption
import com.nuvio.tv.streamgram.StreamGramHost
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.*

@Composable
internal fun StreamGramSettingsContent(initialFocusRequester: FocusRequester) {
    val state by StreamGramHost.state.collectAsStateWithLifecycle()
    var enabled by remember { mutableStateOf(StreamGramHost.enabled) }
    val phase = state.optString("phase")
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SettingsDetailHeader("StreamGram", stringResource(R.string.sg_subtitle))
        SettingsGroupCard(Modifier.fillMaxWidth().weight(1f)) {
            SettingsToggleRow(
                title = stringResource(R.string.sg_enable),
                subtitle = stringResource(if (enabled) R.string.sg_scan else R.string.sg_off),
                checked = enabled,
                onToggle = {
                    enabled = !enabled
                    StreamGramHost.setEnabled(enabled)
                },
                modifier = Modifier.padding(top = NuvioTheme.spacing.xxs).focusRequester(initialFocusRequester)
            )
            if (enabled) {
                val running = phase == "running"
                if (running) {
                    val stopped = state.optBoolean("paused")
                    val ready = state.optBoolean("configured")
                    val connected = state.optBoolean("connected")
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        StatusLine(stringResource(R.string.sg_server), when {
                            stopped -> R.string.sg_stopped
                            !ready -> R.string.sg_waiting
                            else -> R.string.sg_running
                        }, !stopped && ready)
                        StatusLine(stringResource(R.string.sg_config), if (ready) R.string.sg_ready else R.string.sg_missing, ready)
                        StatusLine("Telegram", when {
                            connected -> R.string.sg_connected
                            state.optBoolean("selectionRequired") -> R.string.sg_select
                            else -> R.string.sg_disconnected
                        }, connected)
                    }
                }
                Row(Modifier.fillMaxWidth().weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1.6f).verticalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
                        OptionRow(StreamGramOption.WaitForConnection, R.string.sg_wait_startup, R.string.sg_wait_detail)
                        OptionRow(StreamGramOption.RememberCatalogOrder, R.string.sg_catalog_order)
                        OptionRow(StreamGramOption.RememberAddonPosition, R.string.sg_addon_position)
                    }
                    if (running) {
                        SetupCode(state.optString("nonce"), Modifier.weight(1f))
                    } else {
                        Text(
                            stringResource(if (phase == "failed") R.string.sg_failed else R.string.sg_starting),
                            modifier = Modifier.weight(1f).padding(12.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = NuvioTheme.colors.TextSecondary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OptionRow(option: StreamGramOption, title: Int, subtitle: Int? = null) {
    val checked by option.enabled.collectAsStateWithLifecycle()
    SettingsToggleRow(
        title = stringResource(title),
        subtitle = subtitle?.let { stringResource(it) },
        checked = checked,
        onToggle = option::toggle
    )
}

@Composable
private fun StatusLine(label: String, value: Int, positive: Boolean) {
    Column {
        Text(label, style = MaterialTheme.typography.bodySmall, color = NuvioTheme.colors.TextSecondary)
        Text(stringResource(value), style = MaterialTheme.typography.bodyLarge,
            color = if (positive) NuvioTheme.colors.Success else NuvioTheme.colors.TextPrimary)
    }
}

@Composable
private fun SetupCode(nonce: String, modifier: Modifier) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var bitmap by remember(nonce) { mutableStateOf<Bitmap?>(null) }
    var seconds by remember(nonce) { mutableIntStateOf(0) }
    var failed by remember(nonce) { mutableStateOf(false) }
    LaunchedEffect(lifecycle, nonce) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                while (isActive) {
                    try {
                        val setup = StreamGramHost.openSetup()
                        val expires = setup.getLong("expires")
                        val qr = withContext(Dispatchers.Default) { QrCodeGenerator.generate(setup.getString("url")) }
                        failed = false
                        while (isActive) {
                            val remaining = expires - System.currentTimeMillis()
                            if (remaining <= 0) break
                            seconds = ((remaining + 999) / 1000).toInt()
                            bitmap = qr
                            delay(minOf(1000L, remaining))
                        }
                        bitmap = null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failed = true
                        delay(5000)
                    }
                }
            } finally {
                bitmap = null
                StreamGramHost.closeSetup()
            }
        }
    }
    Column(modifier.fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        val image = bitmap
        if (image != null) {
            Image(image.asImageBitmap(), stringResource(R.string.cd_qr_code),
                Modifier.weight(1f, fill = false).size(208.dp))
            Spacer(Modifier.height(6.dp))
        }
        Text(when {
            image != null -> stringResource(R.string.sg_expires, seconds / 60, seconds % 60)
            failed -> stringResource(R.string.sg_network)
            else -> stringResource(R.string.auth_qr_generating)
        }, style = MaterialTheme.typography.bodySmall, color = NuvioTheme.colors.TextSecondary, textAlign = TextAlign.Center)
    }
}
