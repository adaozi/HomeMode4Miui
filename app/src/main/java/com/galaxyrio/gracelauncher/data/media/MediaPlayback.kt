package com.galaxyrio.gracelauncher.data.media

import android.media.session.PlaybackState
import androidx.compose.ui.graphics.ImageBitmap

sealed interface MediaCommand {
    // 模块适配（P8）：bridge/BridgeContract.kt 以 `command.name` 与 `MediaCommand.entries`
    // 做跨进程序列化（该文件属禁改范围）。上游 v1.2.4 的 sealed interface 没有这两个成员，
    // 直接 take theirs 会让 BridgeContract 编译失败。此处补回等价成员，语义与原 enum 完全一致：
    //   name    —— 命令字面量（宿主 → 模块只传字面量，契约 §1.3）
    //   entries —— 可跨进程的无载荷命令全集；Seek 带载荷，桥协议（2 个字符串 arg）
    //              承载不了，故不进 entries，跨进程时解码为 null 并被 GraceCommandReceiver
    //              的 `?: return` 安全丢弃（零崩溃，符合契约 M7）。
    val name: String
        get() = when (this) {
            TogglePlayback -> "TogglePlayback"
            Previous -> "Previous"
            Next -> "Next"
            OpenPlayer -> "OpenPlayer"
            ToggleShuffle -> "ToggleShuffle"
            is Seek -> "Seek"
        }

    data object TogglePlayback : MediaCommand
    data object Previous : MediaCommand
    data object Next : MediaCommand
    data object OpenPlayer : MediaCommand
    data object ToggleShuffle : MediaCommand
    data class Seek(val positionMs: Long, val revision: Long) : MediaCommand

    companion object {
        val entries: List<MediaCommand> = listOf(TogglePlayback, Previous, Next, OpenPlayer, ToggleShuffle)
    }
}

const val IdleMediaSessionId = "launcher:idle"

data class NowPlaying(
    val sessionId: String,
    val playerName: String,
    val title: String?,
    val artist: String?,
    val artwork: ImageBitmap? = null,
    val playing: Boolean,
    val canToggle: Boolean,
    val canPrevious: Boolean,
    val canNext: Boolean,
    val revision: Long = 0,
    val album: String? = null,
    val durationMs: Long = 0,
    val positionMs: Long = 0,
    val positionUpdatedAtMs: Long = 0,
    val playbackSpeed: Float = 0f,
    val canSeek: Boolean = false,
    val canShuffle: Boolean = false,
    val shuffleEnabled: Boolean = false,
    val artworkSeedColor: Int? = null,
) {
    /** Advance the visible progress locally, without polling the player every frame. */
    fun positionAt(elapsedRealtimeMs: Long): Long {
        val elapsed = if (positionUpdatedAtMs > 0) (elapsedRealtimeMs - positionUpdatedAtMs).coerceAtLeast(0) else 0
        val speed = playbackSpeed.takeIf { it.isFinite() } ?: 0f
        return (positionMs + (elapsed * speed).toLong()).coerceIn(0, durationMs.coerceAtLeast(0))
    }
}

data class MediaSnapshot(val hasAccess: Boolean = false, val nowPlaying: NowPlaying? = null, val failed: Boolean = false)

/** Only ranks notified players. Notification presence, not playback state, controls visibility. */
internal fun playbackPriority(state: Int): Int = when (state) {
    PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING,
    PlaybackState.STATE_FAST_FORWARDING, PlaybackState.STATE_REWINDING,
    PlaybackState.STATE_SKIPPING_TO_NEXT, PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
    PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM -> 2
    PlaybackState.STATE_PAUSED -> 1
    else -> 0
}
