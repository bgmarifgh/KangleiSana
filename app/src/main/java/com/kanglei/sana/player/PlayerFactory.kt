package com.kanglei.sana.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.kanglei.sana.core.security.EncryptedChunkDataSource
import com.kanglei.sana.core.security.EncryptedPlaybackDescriptor
import com.kanglei.sana.core.security.KeystoreCryptoManager
import okhttp3.OkHttpClient

/**
 * Dispatches `ksvault://` URIs to the in-memory AES-256-GCM chunk decryptor
 * and HTTPS signed streaming URLs to OkHttp.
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
     * Creates a memory-disciplined ExoPlayer configured for smooth playback,
     * limited preloading, and seamless switching between encrypted offline files
     * and temporary HTTPS signed streams.
     */
    fun create(
        context: Context,
        okHttpClient: OkHttpClient,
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

        val routingFactory = RoutingDataSource.Factory(
            networkFactory = OkHttpDataSource.Factory(okHttpClient),
            encryptedFactory = EncryptedChunkDataSource.Factory(cryptoManager, descriptorProvider)
        )

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        return ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(routingFactory))
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
    }
}
