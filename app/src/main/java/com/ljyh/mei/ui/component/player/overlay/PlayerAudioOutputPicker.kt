package com.ljyh.mei.ui.component.player.overlay

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRoute2Info
import android.media.MediaRouter2
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DoNotInline
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.content.ContextCompat
import com.ljyh.mei.constants.AudioOutputMode
import com.ljyh.mei.playback.MusicService
import com.ljyh.mei.playback.UsbAudioStatus
import com.ljyh.mei.playback.dlna.DlnaRenderer
import com.ljyh.mei.playback.lan.LanPeer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.ljyh.mei.R
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow

@Composable
internal fun PlayerAudioOutputPicker(service: MusicService, onDismiss: () -> Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        ModernPlayerAudioOutputPicker(service, onDismiss)
    } else {
        LegacyPlayerAudioOutputPicker(service, onDismiss)
    }
}

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
@DoNotInline
@Composable
private fun ModernPlayerAudioOutputPicker(service: MusicService, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refreshTick by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    val router = remember(context) {
        runCatching { MediaRouter2.getInstance(context) }.getOrNull()
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { refreshTick++ }

    LaunchedEffect(router) {
        if (router != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            // Bluetooth route names are hidden on Android 12+ until this permission is granted.
            permissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }

    DisposableEffect(router) {
        val activeRouter = router ?: return@DisposableEffect onDispose {}
        val executor = ContextCompat.getMainExecutor(context)
        val routeCallback = object : MediaRouter2.RouteCallback() {
            override fun onRoutesUpdated(routes: MutableList<MediaRoute2Info>) {
                refreshTick++
            }
        }
        val transferCallback = object : MediaRouter2.TransferCallback() {
            override fun onTransfer(
                newController: MediaRouter2.RoutingController,
                oldController: MediaRouter2.RoutingController,
            ) {
                refreshTick++
            }

            override fun onTransferFailure(route: MediaRoute2Info) {
                error = context.getString(R.string.player_output_switch_failed)
                refreshTick++
            }
        }
        runCatching {
            activeRouter.registerRouteCallback(
                executor,
                routeCallback,
                android.media.RouteDiscoveryPreference.Builder(
                    listOf(MediaRoute2Info.FEATURE_LIVE_AUDIO),
                    false,
                ).build(),
            )
            activeRouter.registerTransferCallback(executor, transferCallback)
        }
        onDispose {
            runCatching { activeRouter.unregisterRouteCallback(routeCallback) }
            runCatching { activeRouter.unregisterTransferCallback(transferCallback) }
        }
    }

    val options = remember(router, refreshTick) {
        router?.audioOutputOptions(context).orEmpty()
    }
    val selectedName = options.firstOrNull { it.selected }?.name

    GlasmioAlertDialog(
        visible = true,
        onDismissRequest = onDismiss,
        title = stringResource(R.string.player_output_devices),
    ) {
        Text(
            stringResource(
                R.string.player_output_current,
                selectedName ?: stringResource(R.string.player_output_this_phone),
            ),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
            style = MaterialTheme.typography.bodySmall,
        )
        if (options.isEmpty()) {
            Text(
                stringResource(R.string.player_output_none),
                modifier = Modifier,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
            )
        } else {
            GlasmioGroupedList {
                options.forEachIndexed { index, option ->
                    GlasmioListRow(
                        title = option.name,
                        subtitle = option.description,
                        showTopSeparator = index > 0,
                        showDisclosure = false,
                        onClick = {
                            error = null
                            scope.launch {
                                service.prepareForSystemRoute()
                                val activeRouter = router
                                val route = option.route
                                if (activeRouter != null && route != null &&
                                    selectAudioOutput(activeRouter, route)
                                ) {
                                    onDismiss()
                                } else if (showSystemAudioOutputSwitcher(context)) {
                                    onDismiss()
                                } else {
                                    error = context.getString(R.string.player_output_switch_failed)
                                }
                            }
                        },
                        trailing = if (option.selected) {
                            {
                                SfIcon(
                                    "checkmark",
                                    contentDescription = null,
                                    size = 18.dp,
                                )
                            }
                        } else null,
                    )
                }
            }
        }
        GlasmioGroupedList {
            GlasmioListRow(
                title = stringResource(R.string.player_output_open_system),
                systemName = "hifispeaker",
                showTopSeparator = false,
                showDisclosure = false,
                onClick = {
                    scope.launch {
                        service.prepareForSystemRoute()
                        if (showSystemAudioOutputSwitcher(context)) onDismiss()
                        else error = context.getString(R.string.player_output_unavailable)
                    }
                },
            )
        }
        PlayerAudioOutputRoutes(service, onDismiss)
        error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun LegacyPlayerAudioOutputPicker(service: MusicService, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    GlasmioAlertDialog(
        visible = true,
        onDismissRequest = onDismiss,
        title = stringResource(R.string.player_output_devices),
    ) {
        Text(
            stringResource(R.string.player_output_legacy_description),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
            style = MaterialTheme.typography.bodyMedium,
        )
        GlasmioGroupedList {
            GlasmioListRow(
                title = stringResource(R.string.player_output_open_bluetooth),
                systemName = "antenna.radiowaves.left.and.right",
                showTopSeparator = false,
                showDisclosure = false,
                onClick = {
                    scope.launch {
                        service.prepareForSystemRoute()
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }.onSuccess {
                            onDismiss()
                        }.onFailure {
                            error = context.getString(R.string.player_output_unavailable)
                        }
                    }
                },
            )
        }
        PlayerAudioOutputRoutes(service, onDismiss)
        error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun PlayerAudioOutputRoutes(service: MusicService, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dlna by service.dlnaOutputSession.state.collectAsStateWithLifecycle()
    val lanPeers by service.lanPeerRuntime.peers.collectAsStateWithLifecycle()
    val lanConnection by service.lanPeerRuntime.connection.collectAsStateWithLifecycle()
    val lanRemote by service.lanPeerRuntime.remoteState.collectAsStateWithLifecycle()
    val lanError by service.lanPeerRuntime.error.collectAsStateWithLifecycle()
    val outputMode by service.audioOutputModeState.collectAsStateWithLifecycle()
    val usbStatus by service.audioOutputStatus.collectAsStateWithLifecycle()
    val miPlay = service.miPlaySession
    var renderers by remember { mutableStateOf<List<DlnaRenderer>>(emptyList()) }
    var rendererLastSeen by remember { mutableStateOf<Map<String, Pair<DlnaRenderer, Long>>>(emptyMap()) }
    var dlnaScanning by remember { mutableStateOf(false) }
    var lanScanning by remember { mutableStateOf(false) }
    var localNetworkGranted by remember {
        mutableStateOf(Build.VERSION.SDK_INT < 37 || ContextCompat.checkSelfPermission(
            context, "android.permission.ACCESS_LOCAL_NETWORK",
        ) == PackageManager.PERMISSION_GRANTED)
    }
    var scanRevision by remember { mutableIntStateOf(0) }
    var selectedPeer by remember { mutableStateOf<LanPeer?>(null) }
    var pin by remember { mutableStateOf("") }
    var actionError by remember { mutableStateOf<String?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        localNetworkGranted = granted
        if (!granted) actionError = context.getString(R.string.player_output_local_network_required)
    }

    DisposableEffect(service, context) {
        miPlay.setPanelVisible(context, true)
        onDispose { miPlay.setPanelVisible(context, false) }
    }

    LaunchedEffect(localNetworkGranted, scanRevision, service) {
        if (!localNetworkGranted) return@LaunchedEffect
        if (!service.lanPeerRuntime.start(service)) {
            actionError = lanError ?: context.getString(R.string.player_output_scan_failed)
        }
        coroutineScope {
            launch {
                while (true) {
                    dlnaScanning = true
                    try {
                        val now = SystemClock.elapsedRealtime()
                        val updated = rendererLastSeen.toMutableMap()
                        service.dlnaOutputSession.discover().forEach { renderer ->
                            updated[renderer.id] = renderer to now
                        }
                        rendererLastSeen = updated.filterValues { now - it.second <= 180_000L }
                        renderers = rendererLastSeen.values.map { it.first }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        actionError = context.getString(R.string.player_output_scan_failed)
                    } finally {
                        dlnaScanning = false
                    }
                    delay(2_000L)
                }
            }
            launch {
                while (true) {
                    lanScanning = true
                    try {
                        service.lanPeerRuntime.discover()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        actionError = context.getString(R.string.player_output_scan_failed)
                    } finally {
                        lanScanning = false
                    }
                    delay(500L)
                }
            }
        }
    }

    fun requestScan() {
        actionError = null
        if (Build.VERSION.SDK_INT >= 37 && !localNetworkGranted) {
            permissionLauncher.launch("android.permission.ACCESS_LOCAL_NETWORK")
        } else {
            scanRevision++
        }
    }

    val shownRenderers = (listOfNotNull(dlna.renderer) + renderers).distinctBy { it.id }
    val shownPeers = (listOfNotNull(lanConnection.peer) + lanPeers).distinctBy { it.deviceId }
    val usbStatusText = when (usbStatus) {
        UsbAudioStatus.Active -> stringResource(R.string.audio_output_usb_active)
        UsbAudioStatus.WaitingForDevice -> stringResource(R.string.audio_output_usb_waiting)
        UsbAudioStatus.UnsupportedDevice -> stringResource(R.string.audio_output_usb_unsupported_device)
        UsbAudioStatus.UnsupportedFormat -> stringResource(R.string.audio_output_usb_unsupported_format)
        UsbAudioStatus.Unavailable -> stringResource(R.string.audio_output_usb_unavailable)
        UsbAudioStatus.Inactive -> stringResource(R.string.audio_output_usb_inactive)
    }

    GlasmioGroupedList {
        GlasmioListRow(
            title = stringResource(R.string.player_output_dlna),
            subtitle = if (dlnaScanning) stringResource(R.string.player_output_scanning) else null,
            systemName = "hifispeaker",
            showTopSeparator = true,
            showDisclosure = false,
            onClick = ::requestScan,
        )
        shownRenderers.forEach { renderer ->
            val active = dlna.renderer?.id == renderer.id
            GlasmioListRow(
                title = renderer.name,
                subtitle = listOf(renderer.manufacturer, renderer.model).filter(String::isNotBlank).distinct().joinToString(" · "),
                showTopSeparator = false,
                showDisclosure = false,
                onClick = {
                    scope.launch {
                        actionError = null
                        if (active) {
                            service.dlnaOutputSession.disconnect(resumeLocal = true)
                        } else {
                            service.prepareForDlnaRoute()
                            if (service.dlnaOutputSession.connect(renderer)) onDismiss()
                            else actionError = service.dlnaOutputSession.state.value.error
                                ?: context.getString(R.string.player_output_connect_failed)
                        }
                    }
                },
                trailing = if (active) ({ SfIcon("checkmark", contentDescription = null, size = 18.dp) }) else null,
            )
        }
        if (dlna.connected) {
            GlasmioListRow(
                title = if (dlna.playing) stringResource(R.string.player_pause) else stringResource(R.string.player_play),
                subtitle = "${formatOutputTime(dlna.positionMs)} / ${formatOutputTime(dlna.durationMs)}",
                showTopSeparator = false,
                onClick = { scope.launch { runCatching { service.dlnaOutputSession.togglePlayback() } } },
            )
            GlasmioListRow(
                title = stringResource(R.string.player_output_disconnect),
                showTopSeparator = false,
                onClick = { scope.launch { service.dlnaOutputSession.disconnect(resumeLocal = true) } },
            )
            dlna.volume?.let { volume ->
                Slider(
                    value = volume,
                    onValueChange = { value -> scope.launch { runCatching { service.dlnaOutputSession.setVolume(value) } } },
                    modifier = androidx.compose.ui.Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                )
            }
        }

        GlasmioListRow(
            title = stringResource(R.string.player_output_lan),
            subtitle = buildString {
                if (lanScanning) append(context.getString(R.string.player_output_scanning)).append(" · ")
                append(context.getString(R.string.player_output_lan_pin, service.lanPeerRuntime.pairingPin))
            },
            systemName = "person.2",
            showTopSeparator = true,
            showDisclosure = false,
            onClick = ::requestScan,
        )
        shownPeers.forEach { peer ->
            val active = lanConnection.peer?.deviceId == peer.deviceId && lanConnection.status.name == "CONNECTED"
            GlasmioListRow(
                title = peer.name,
                subtitle = "${peer.address}:${peer.port}",
                showTopSeparator = false,
                showDisclosure = false,
                onClick = {
                    if (active) return@GlasmioListRow
                    selectedPeer = peer
                    pin = ""
                    actionError = null
                },
                trailing = if (active) ({ SfIcon("checkmark", contentDescription = null, size = 18.dp) }) else null,
            )
        }
        if (lanConnection.status.name == "CONNECTED") {
            GlasmioListRow(
                title = stringResource(R.string.player_output_remote_playback),
                subtitle = lanRemote?.let { "${it.title} · ${formatOutputTime(it.positionMs)}" },
                showTopSeparator = false,
            )
            lanRemote?.takeIf { it.durationMs > 0L }?.let { remote ->
                var seekPosition by remember(remote.source, remote.trackId) { mutableStateOf<Float?>(null) }
                val duration = remote.durationMs.toFloat().coerceAtLeast(1f)
                Slider(
                    value = (seekPosition ?: remote.positionMs.toFloat()).coerceIn(0f, duration),
                    onValueChange = { seekPosition = it },
                    onValueChangeFinished = {
                        val target = seekPosition?.toLong()
                        if (target != null) scope.launch { service.lanPeerRuntime.control("seek", target) }
                        seekPosition = null
                    },
                    valueRange = 0f..duration,
                    modifier = androidx.compose.ui.Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                )
            }
            listOf("play", "pause", "previous", "next").forEach { command ->
                GlasmioListRow(
                    title = stringResource(
                        when (command) {
                            "play" -> R.string.player_play
                            "pause" -> R.string.player_pause
                            "previous" -> R.string.pip_previous
                            else -> R.string.player_next
                        },
                    ),
                    showTopSeparator = false,
                    onClick = { scope.launch { service.lanPeerRuntime.control(command) } },
                )
            }
            if (service.canTransferCurrentQueueOverLan()) {
                GlasmioListRow(
                    title = stringResource(R.string.player_output_transfer),
                    showTopSeparator = false,
                    onClick = {
                        scope.launch {
                            if (service.lanPeerRuntime.transferCurrentQueue()) service.pauseAfterLanTransfer()
                            else actionError = lanError ?: context.getString(R.string.player_output_transfer_failed)
                        }
                    },
                )
            }
            GlasmioListRow(
                title = stringResource(R.string.player_output_disconnect),
                showTopSeparator = false,
                onClick = { scope.launch { service.lanPeerRuntime.disconnect() } },
            )
        }

        GlasmioListRow(
            title = stringResource(R.string.player_output_miplay),
            subtitle = if (miPlay.ready) stringResource(R.string.player_output_miplay_ready)
                else miPlay.error ?: stringResource(R.string.player_output_miplay_limited),
            systemName = "airplayaudio",
            showTopSeparator = true,
            showDisclosure = false,
        )
        (listOfNotNull(miPlay.device) + miPlay.devices).distinctBy { it.id }.forEach { device ->
            val active = miPlay.device?.id == device.id
            GlasmioListRow(
                title = device.name,
                subtitle = device.room.ifBlank { context.getString(R.string.player_output_miplay) },
                showTopSeparator = false,
                showDisclosure = false,
                onClick = {
                    scope.launch {
                        if (active) miPlay.disconnect()
                        else {
                            service.prepareForMiPlayRoute()
                            if (miPlay.cast(device)) onDismiss()
                            else actionError = miPlay.error ?: context.getString(R.string.player_output_connect_failed)
                        }
                    }
                },
                trailing = if (active) ({ SfIcon("checkmark", contentDescription = null, size = 18.dp) }) else null,
            )
        }
        if (miPlay.active) {
            GlasmioListRow(
                title = stringResource(R.string.player_output_disconnect),
                showTopSeparator = false,
                onClick = { miPlay.disconnect() },
            )
            miPlay.volume?.let { volume ->
                Slider(
                    value = volume,
                    onValueChange = miPlay::changeVolume,
                    modifier = androidx.compose.ui.Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                )
            }
        }

        GlasmioListRow(
            title = stringResource(R.string.player_output_usb_bitperfect),
            subtitle = usbStatusText,
            systemName = "cable.connector",
            showTopSeparator = true,
            showDisclosure = false,
            onClick = {
                scope.launch {
                    if (outputMode == AudioOutputMode.UsbBitPerfect) service.setAudioOutputMode(AudioOutputMode.AudioTrack)
                    else service.prepareForUsbRoute()
                }
            },
            trailing = if (outputMode == AudioOutputMode.UsbBitPerfect) ({ SfIcon("checkmark", contentDescription = null, size = 18.dp) }) else null,
        )
        if (!localNetworkGranted) {
            Text(
                stringResource(R.string.player_output_local_network_required),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = androidx.compose.ui.Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }
        if (actionError != null || lanError != null || dlna.error != null) {
            Text(
                actionError ?: lanError ?: dlna.error.orEmpty(),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = androidx.compose.ui.Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }
    }

    GlasmioAlertDialog(
        visible = selectedPeer != null,
        onDismissRequest = { selectedPeer = null; pin = "" },
        title = stringResource(R.string.player_output_enter_pin),
    ) {
        Text(
            stringResource(R.string.player_output_pin_prompt, selectedPeer?.name.orEmpty()),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(
            value = pin,
            onValueChange = { pin = it.filter(Char::isDigit).take(4) },
            label = { Text(stringResource(R.string.player_output_enter_pin)) },
            keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword),
            singleLine = true,
        )
        GlasmioGroupedList {
            GlasmioListRow(
                title = stringResource(R.string.cancel),
                showTopSeparator = false,
                onClick = { selectedPeer = null; pin = "" },
            )
            GlasmioListRow(
                title = stringResource(R.string.player_output_connect),
                showTopSeparator = true,
                onClick = {
                    val peer = selectedPeer ?: return@GlasmioListRow
                    if (pin.length != 4) return@GlasmioListRow
                    scope.launch {
                        service.prepareForLanRoute()
                        if (service.lanPeerRuntime.connect(peer, pin)) selectedPeer = null
                        else actionError = lanError ?: context.getString(R.string.player_output_connect_failed)
                    }
                },
            )
        }
        actionError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}

private fun formatOutputTime(positionMs: Long): String {
    val totalSeconds = (positionMs.coerceAtLeast(0L) / 1_000L).toInt()
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}

private data class PlayerAudioOutputOption(
    val id: String,
    val name: String,
    val description: String?,
    val type: Int,
    val selected: Boolean,
    val route: MediaRoute2Info?,
)

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private fun MediaRouter2.audioOutputOptions(context: Context): List<PlayerAudioOutputOption> {
    val controller = runCatching { systemController }.getOrNull() ?: return emptyList()
    val selectedIds = runCatching {
        controller.selectedRoutes.mapTo(mutableSetOf()) { it.id }
    }.getOrDefault(mutableSetOf())
    val routes = buildList {
        addAll(runCatching { controller.selectableRoutes }.getOrDefault(emptyList()))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            addAll(runCatching { controller.transferableRoutes }.getOrDefault(emptyList()))
        }
        addAll(runCatching { controller.selectedRoutes }.getOrDefault(emptyList()))
        addAll(runCatching { this@audioOutputOptions.routes.filter { it.isSystemRoute } }.getOrDefault(emptyList()))
    }.distinctBy { it.id }
        .filter { it.isSystemRoute || it.type in localOutputTypes() }
        .sortedWith(
            compareByDescending<MediaRoute2Info> { it.id in selectedIds }
                .thenBy { it.type == MediaRoute2Info.TYPE_BUILTIN_SPEAKER }
                .thenBy { it.name.toString() },
        )
    val options = routes.map { route ->
        val routeName = route.name.toString()
        PlayerAudioOutputOption(
            id = route.id,
            name = routeName.ifBlank { route.description?.toString().orEmpty() }
                .ifBlank { defaultOutputName(context, route.type) },
            description = route.description?.toString()
                ?.takeIf { it.isNotBlank() && it != routeName },
            type = route.type,
            selected = route.id in selectedIds,
            route = route,
        )
    }
    val builtinIndex = options.indexOfFirst { it.type == MediaRoute2Info.TYPE_BUILTIN_SPEAKER }
    if (builtinIndex >= 0) {
        val hasSelected = options.any { it.selected }
        return options.mapIndexed { index, option ->
            if (!hasSelected && index == builtinIndex) option.copy(selected = true) else option
        }
    }
    return listOf(
        PlayerAudioOutputOption(
            id = "__this_phone__",
            name = context.getString(R.string.player_output_this_phone),
            description = null,
            type = MediaRoute2Info.TYPE_BUILTIN_SPEAKER,
            selected = selectedIds.isEmpty(),
            route = null,
        ),
    ) + options
}

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private fun localOutputTypes(): Set<Int> = setOf(
    MediaRoute2Info.TYPE_BUILTIN_SPEAKER,
    MediaRoute2Info.TYPE_BLUETOOTH_A2DP,
    MediaRoute2Info.TYPE_BLE_HEADSET,
    MediaRoute2Info.TYPE_WIRED_HEADSET,
    MediaRoute2Info.TYPE_WIRED_HEADPHONES,
    MediaRoute2Info.TYPE_USB_HEADSET,
    MediaRoute2Info.TYPE_USB_DEVICE,
    MediaRoute2Info.TYPE_HEARING_AID,
    MediaRoute2Info.TYPE_DOCK,
    MediaRoute2Info.TYPE_HDMI,
)

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private fun selectAudioOutput(router: MediaRouter2, route: MediaRoute2Info): Boolean = runCatching {
    val controller = router.systemController
    when {
        runCatching { controller.selectableRoutes.any { it.id == route.id } }.getOrDefault(false) -> {
            controller.selectRoute(route)
            true
        }
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
            runCatching { controller.transferableRoutes.any { it.id == route.id } }.getOrDefault(false) -> {
            router.transferTo(route)
            true
        }
        else -> {
            router.transferTo(route)
            true
        }
    }
}.getOrDefault(false)

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private fun defaultOutputName(context: Context, type: Int): String = when (type) {
    MediaRoute2Info.TYPE_BUILTIN_SPEAKER -> context.getString(R.string.player_output_this_phone)
    MediaRoute2Info.TYPE_BLUETOOTH_A2DP,
    MediaRoute2Info.TYPE_BLE_HEADSET,
    MediaRoute2Info.TYPE_HEARING_AID -> context.getString(R.string.player_output_bluetooth)
    MediaRoute2Info.TYPE_WIRED_HEADSET,
    MediaRoute2Info.TYPE_WIRED_HEADPHONES -> context.getString(R.string.player_output_wired)
    MediaRoute2Info.TYPE_USB_HEADSET,
    MediaRoute2Info.TYPE_USB_DEVICE -> context.getString(R.string.player_output_usb)
    else -> context.getString(R.string.player_output_audio_device)
}

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private fun showSystemAudioOutputSwitcher(context: Context): Boolean {
    val shown = runCatching {
        MediaRouter2.getInstance(context).showSystemOutputSwitcher()
    }.getOrDefault(false)
    if (shown) return true
    return runCatching {
        context.startActivity(
            Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        true
    }.getOrDefault(false)
}
