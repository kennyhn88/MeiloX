package com.ljyh.mei.ui.component.player.component.applemusic

import android.graphics.Matrix
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.util.UnstableApi
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.kyant.capsule.ContinuousRoundedRectangle
import com.ljyh.mei.constants.OriginalCoverKey
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.playback.PlayerConnection
import com.ljyh.mei.source.api.TrackRef
import com.ljyh.mei.source.script.sourceTrackArtwork
import com.ljyh.mei.ui.component.player.PlayerArtworkTransition
import com.ljyh.mei.ui.component.player.LocalPlayerMotionArtwork
import com.ljyh.mei.ui.component.sheet.LocalPlayerSheet
import com.ljyh.mei.ui.component.sheet.playerArtwork
import com.ljyh.mei.utils.image.saveImageToGallery
import com.ljyh.mei.utils.rememberPreference
import com.ljyh.mei.utils.size1600
import com.ljyh.mei.utils.fullResolutionCover
import com.ljyh.mei.utils.smallImage
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import net.engawapg.lib.zoomable.rememberZoomState
import net.engawapg.lib.zoomable.zoomable

@OptIn(UnstableApi::class)
@Composable
fun Cover(
    playerConnection: PlayerConnection,
    mediaMetadata: MediaMetadata,
    isPlaying: Boolean,
    modifier: Modifier,
    pausedScale: Float = 0.75f,
    onClick: (() -> Unit)? = null,
    onDoubleClick: (Offset, Int) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    val sheet = LocalPlayerSheet.current
    val sheetExpanded by remember(sheet) {
        derivedStateOf { sheet == null || sheet.state.isExpanded }
    }
    val originalCover by rememberPreference(
        OriginalCoverKey,
        defaultValue = false
    )

    val coverShape = ContinuousRoundedRectangle(12.dp)
    val animatedCoverScale by rememberAppleMusicPlaybackScale(isPlaying, sheetExpanded, pausedScale)
    val coverScale = rememberUpdatedState(
        if (sheetExpanded) animatedCoverScale else if (isPlaying) 1f else pausedScale,
    )

    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnDoubleClick by rememberUpdatedState(onDoubleClick)
    var showFullImage by remember { mutableStateOf(false) }
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.graphicsLayer {
                scaleX = coverScale.value
                scaleY = coverScale.value
            }.playerArtwork(
                circle = false,
                shadowElevation = { 12.dp },
                backgroundColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                playbackScale = { coverScale.value },
            ).fillMaxSize()
                .aspectRatio(1f)
                .shadow(12.dp, coverShape)
                .pointerInput(onClick != null) {
                    detectTapGestures(
                        onTap = { currentOnClick?.invoke() },
                        onDoubleTap = if (currentOnClick == null) {
                            { offset -> currentOnDoubleClick(offset, size.width) }
                        } else null,
                        onLongPress = { showFullImage = true },
                    )
                },
            shape = coverShape,
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
        ) {
            PlayerArtworkTransition(
                coverUrl = mediaMetadata.coverUrl,
                modifier = Modifier.fillMaxSize(),
                transitionSpec = { fadeIn(tween(500)) togetherWith fadeOut(tween(500)) },
            ) { coverUrl ->
                val url = coverUrl.orEmpty()
                val trackRef = mediaMetadata.trackRef.takeIf { coverUrl == mediaMetadata.coverUrl }
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .placeholderMemoryCacheKey(url.smallImage())
                        .data(if (originalCover) url.fullResolutionCover() else url.size1600())
                        .sourceTrackArtwork(trackRef)
                        .crossfade(false)
                        .build(),
                    contentScale = ContentScale.Crop,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                )
                if (coverUrl == mediaMetadata.coverUrl) {
                    AppleMotionArtworkPreview(
                        LocalPlayerMotionArtwork.current,
                        Modifier.fillMaxSize(),
                        isVisible = sheetExpanded && isPlaying,
                    )
                }
            }
        }

        if (showFullImage) {
            FullScreenImageViewer(
                imageUrl = mediaMetadata.coverUrl,
                trackRef = mediaMetadata.trackRef,
                onDismiss = { showFullImage = false }
            )
        }
    }
}

/** A muted, lifecycle-aware HLS overlay remains hidden until its first frame is rendered. */
@OptIn(UnstableApi::class)
@Composable
internal fun AppleMotionArtworkPreview(
    url: String?,
    modifier: Modifier = Modifier,
    isVisible: Boolean = true,
    startDelayMs: Long = 250L,
) {
    if (url.isNullOrBlank()) return
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            resumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var firstFrame by remember(url) { mutableStateOf(false) }
    var failed by remember(url) { mutableStateOf(false) }
    var videoSize by remember(url) { mutableStateOf(VideoSize.UNKNOWN) }
    val player = remember(context.applicationContext, url) {
        val trackSelector = DefaultTrackSelector(context).apply {
            setParameters(
                buildUponParameters()
                    .setMaxVideoSize(480, 480)
                    .setMaxVideoBitrate(1_500_000)
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true),
            )
        }
        ExoPlayer.Builder(context.applicationContext)
            .setTrackSelector(trackSelector)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ALL
                volume = 0f
                playWhenReady = false
            }
    }
    DisposableEffect(player, url) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() { if (!failed) firstFrame = true }
            override fun onVideoSizeChanged(size: VideoSize) {
                videoSize = size
            }
            override fun onPlayerError(error: PlaybackException) {
                failed = true
                firstFrame = false
                player.playWhenReady = false
            }
        }
        player.addListener(listener)
        player.setMediaItem(MediaItem.fromUri(url))
        player.prepare()
        onDispose {
            player.removeListener(listener)
            runCatching { player.setVideoTextureView(null) }
            player.release()
        }
    }
    LaunchedEffect(player, isVisible, resumed, failed, startDelayMs) {
        if (isVisible && resumed && !failed) {
            if (startDelayMs > 0L) delay(startDelayMs)
            player.playWhenReady = true
        } else {
            player.playWhenReady = false
        }
    }
    Box(modifier = modifier.clipToBounds()) {
        androidx.compose.runtime.key(url) {
            AndroidView(
                factory = { viewContext ->
                    TextureView(viewContext).apply {
                        isOpaque = true
                        alpha = 0f
                        addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                            val currentSize = view.tag as? VideoSize
                            if (currentSize != null) applyMotionVideoCenterCrop(view as TextureView, currentSize)
                        }
                        player.setVideoTextureView(this)
                    }
                },
                update = { view ->
                    view.tag = videoSize
                    applyMotionVideoCenterCrop(view, videoSize)
                    view.alpha = if (firstFrame && !failed) 1f else 0f
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private fun applyMotionVideoCenterCrop(view: TextureView, videoSize: VideoSize) {
    if (view.width <= 0 || view.height <= 0 || videoSize.width <= 0 || videoSize.height <= 0) return
    val videoRatio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
    val viewRatio = view.width.toFloat() / view.height
    val scaleX = if (videoRatio > viewRatio) videoRatio / viewRatio else 1f
    val scaleY = if (videoRatio < viewRatio) viewRatio / videoRatio else 1f
    view.setTransform(Matrix().apply { setScale(scaleX, scaleY, view.width / 2f, view.height / 2f) })
}

/**
 * 全屏图片查看器组件
 * 支持：双指缩放、拖拽、保存图片
 */
@Composable
fun FullScreenImageViewer(
    imageUrl: String,
    trackRef: TrackRef? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { onDismiss() })
                }
        ) {
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(imageUrl)
                    .sourceTrackArtwork(trackRef)
                    .crossfade(true)
                    .build(),
                contentDescription = "Full Screen Image",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .zoomable(rememberZoomState())
                    .pointerInput(Unit) {
                        detectTapGestures(onTap = { onDismiss() })
                    }
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .align(Alignment.TopCenter)
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.TopStart)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = Color.White
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .align(Alignment.BottomCenter)
            ) {
                IconButton(
                    onClick = {
                        scope.launch {
                            saveImageToGallery(context, imageUrl)
                        }
                    },
                    modifier = Modifier.align(Alignment.BottomEnd)
                ) {
                    Icon(
                        imageVector = Icons.Default.SaveAlt,
                        contentDescription = "Save",
                        tint = Color.White
                    )
                }
            }
        }
    }
}
