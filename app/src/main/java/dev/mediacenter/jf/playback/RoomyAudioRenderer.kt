package dev.mediacenter.jf.playback

import android.content.Context
import android.os.Handler
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * Media3's audio renderer, asking the TV's FLAC decoder for input buffers that fit the file's largest frame.
 * Android's own takes 32 KB unless told otherwise, and Media3 has no size to tell it for FLAC in MKV. A 24-bit 5.1
 * soundtrack goes well over that, and Media3 drops each frame that doesn't fit: the sound jumps, then playback fails.
 */
internal class RoomyAudioRenderer(
    context: Context,
    adapterFactory: MediaCodecAdapter.Factory,
    selector: MediaCodecSelector,
    decoderFallback: Boolean,
    handler: Handler,
    listener: AudioRendererEventListener,
    sink: AudioSink,
) : MediaCodecAudioRenderer(context, adapterFactory, selector, decoderFallback, handler, listener, sink) {
    override fun getCodecMaxInputSize(codecInfo: MediaCodecInfo, format: Format, streamFormats: Array<Format>): Int {
        val asked = super.getCodecMaxInputSize(codecInfo, format, streamFormats)
        if (format.sampleMimeType != MimeTypes.AUDIO_FLAC) return asked
        return maxOf(asked, format.initializationData.firstOrNull()?.let(::largestFlacFrame) ?: Format.NO_VALUE)
    }
}

/**
 * The most bytes one frame can take in a FLAC stream with this [header] ("fLaC", then the STREAMINFO block): its
 * samples uncompressed, with a bit more for each (a stereo pair's difference needs it) and the frame's own headers.
 * The header can also name the largest frame, but it's left at 0 or out of date often enough not to count on.
 * -1 if this isn't such a header.
 */
internal fun largestFlacFrame(header: ByteArray): Int {
    fun at(i: Int) = header[i].toInt() and 0xFF
    if (header.size < 8 + 34 || String(header, 0, 4, Charsets.US_ASCII) != "fLaC" || at(4) and 0x7F != 0) return -1
    val info = 8
    val blockSize = (at(info + 2) shl 8) or at(info + 3)
    val channels = ((at(info + 12) shr 1) and 7) + 1
    val bits = (((at(info + 12) and 1) shl 4) or (at(info + 13) shr 4)) + 1
    return blockSize * channels * (bits + 1) / 8 + 64 + channels * 8
}
