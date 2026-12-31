package dev.mediacenter.jf.playback

import android.net.Uri
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.avi.AviExtractor
import androidx.media3.extractor.text.SubtitleParser

/**
 * Tries the AVI reader before the others. Media3 tries MP3 first, and an MP3 is recognised by a few bytes that
 * compressed video can hold by chance: such an AVI was then read as a scrap of sound with no picture, over in a
 * moment. The AVI reader only takes a file that says it's one, so nothing else is affected.
 *
 * Every method is passed on by hand: Kotlin's "by" leaves out an interface's default methods.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.ExperimentalApi::class)
internal class AviFirst(private val base: ExtractorsFactory) : ExtractorsFactory {
    private fun sort(extractors: Array<Extractor>): Array<Extractor> =
        extractors.sortedBy { it.underlyingImplementation !is AviExtractor }.toTypedArray()

    override fun createExtractors(): Array<Extractor> = sort(base.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        sort(base.createExtractors(uri, responseHeaders))

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory =
        apply { base.setSubtitleParserFactory(subtitleParserFactory) }

    @Deprecated("Deprecated in Media3")
    @Suppress("DEPRECATION")
    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory =
        apply { base.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled) }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies: Int): ExtractorsFactory =
        apply { base.experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies) }

    override fun setParseHagcMetadata(parseHagcMetadata: Boolean): ExtractorsFactory =
        apply { base.setParseHagcMetadata(parseHagcMetadata) }
}
