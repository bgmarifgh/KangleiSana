package com.kanglei.sana.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import com.kanglei.sana.core.security.EncryptedChunkDataSource
import com.kanglei.sana.core.security.EncryptedPlaybackDescriptor
import com.kanglei.sana.core.security.KeystoreCryptoManager
import okhttp3.OkHttpClient

/**
 * Dispatches `ksvault://` URIs to the in-memory AES-256-GCM chunk decryptor
 * and HTTPS signed streaming URLs to the clean media OkHttpClient (no Bearer header).
 */
@OptIn(UnstableApi::class)
private class RoutingDataSource(
    private val networkFactory: DataSource.Factory,
    private val encryptedFactory: DataSource.Factory
) : DataSource {
    private var active: DataSource? = null
    private val listeners = mutableListOf<TransferListener>()

    override fun addTransferListener(transferListener: TransferListener) {
        listeners.add(transferListener)
        active?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val delegate = if (dataSpec.uri.scheme == EncryptedChunkDataSource.SCHEME) {
            encryptedFactory.createDataSource()
        } else {
            networkFactory.createDataSource()
        }
        listeners.forEach { delegate.addTransferListener(it) }
        active = delegate
        return delegate.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        return active?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT
    }

    override fun getUri() = active?.uri

    override fun close() {
        try {
            active?.close()
        } finally {
            active = null
        }
    }

    class Factory(
        private val networkFactory: DataSource.Factory,
        private val encryptedFactory: DataSource.Factory
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            RoutingDataSource(networkFactory, encryptedFactory)
    }
}

@OptIn(UnstableApi::class)
object PlayerFactory {

    /**
     * Builds a MediaItem with a validated MIME hint only when known to be a real video container.
     * Extensionless or octet-stream archive files intentionally omit mimeType so ExoPlayer sniffs bytes.
     */
    fun buildMediaItem(
        uriString: String,
        objectKey: String? = null,
        contentType: String? = null
    ): MediaItem {
        val hint = PlaybackDiagnostics.detectMimeTypeHint(objectKey, contentType)
        val builder = MediaItem.Builder().setUri(Uri.parse(uriString))
        if (!hint.isNullOrBlank()) {
            builder.setMimeType(hint)
        }
        return builder.build()
    }

    /**
     * Creates a memory-disciplined ExoPlayer configured for smooth playback,
     * limited preloading, Range-capable OkHttp streaming, and byte sniffing for extensionless objects.
     */
    fun create(
        context: Context,
        mediaOkHttpClient: OkHttpClient,
        cryptoManager: KeystoreCryptoManager,
        descriptorProvider: (String) -> EncryptedPlaybackDescriptor?
    ): ExoPlayer {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 2_500,
                /* maxBufferMs = */ 12_000,
                /* bufferForPlaybackMs = */ 1_000,
                /* bufferForPlaybackAfterRebufferMs = */ 2_000
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val httpFactory = OkHttpDataSource.Factory(mediaOkHttpClient)
            .setUserAgent("KangleiSana-Android/1.0")

        val routingFactory = RoutingDataSource.Factory(
            networkFactory = httpFactory,
            encryptedFactory = EncryptedChunkDataSource.Factory(cryptoManager, descriptorProvider)
        )

        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        return ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(routingFactory, extractorsFactory))
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                playbackParameters = PlaybackParameters(
                    PlaybackSpeedPolicy.DEFAULT_SPEED,
                    PlaybackSpeedPolicy.DEFAULT_PITCH
                )
            }
    }
}
