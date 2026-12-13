package com.auramusic.tv.core.audio.service

import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.auramusic.tv.core.audio.engine.AuraPlaybackEngine
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import javax.inject.Inject

@UnstableApi
@AndroidEntryPoint
class AuraMediaSessionService : MediaSessionService() {

    @Inject
    lateinit var playbackEngine: AuraPlaybackEngine

    private val artworkScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = playbackEngine.exoPlayer
        val artworkLoader = SessionArtworkLoader(
            scope = artworkScope,
            resolveCover = { key ->
                player.currentMediaItem?.takeIf { it.mediaMetadata.artworkUri == key }
                    ?.localConfiguration?.tag as? String
            },
            loadArtwork = { loadSessionArtwork(applicationContext, it) }
        )
        mediaSession = MediaSession.Builder(this, player)
            .setBitmapLoader(artworkLoader)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onDestroy() {
        artworkScope.cancel()
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }
}
