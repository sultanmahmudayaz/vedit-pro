package com.veditpro.editor

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.OverlaySettings
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbFilter
import androidx.media3.effect.TextOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File

sealed interface ExportState {
    data object Idle : ExportState
    data class Running(val progress: Float) : ExportState
    data class Done(val uri: Uri) : ExportState
    data class Failed(val message: String) : ExportState
}

/** Turns the non-destructive [Project] into a Media3 Composition and renders it to MP4 (H.264/AAC). */
class Exporter(private val context: Context, private val onState: (ExportState) -> Unit) {

    private var transformer: Transformer? = null
    private var outFile: File? = null
    val progressHolder = ProgressHolder()

    private fun filterEffects(f: FilterType): List<Effect> = when (f) {
        FilterType.NONE -> emptyList()
        FilterType.GRAY -> listOf(RgbFilter.createGrayscaleFilter())
        FilterType.BRIGHT -> listOf(Brightness(0.2f))
        FilterType.CONTRAST -> listOf(Contrast(0.4f))
        FilterType.DARK -> listOf(Brightness(-0.25f))
    }

    private fun build(p: Project): Composition {
        val items = p.clips.map { c ->
            val mediaItem = if (c.isImage) {
                MediaItem.fromUri(c.uri)
            } else {
                MediaItem.Builder()
                    .setUri(c.uri)
                    .setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(c.startMs)
                            .setEndPositionMs(c.endMs)
                            .build()
                    )
                    .build()
            }
            val b = EditedMediaItem.Builder(mediaItem)
                .setEffects(Effects(emptyList(), filterEffects(c.filter)))
            if (c.isImage) b.setDurationUs(c.lengthMs * 1000L).setFrameRate(30)
            b.build()
        }

        val sequences = mutableListOf(EditedMediaItemSequence.withAudioAndVideoFrom(items))

        p.musicUri?.let { uri ->
            val music = EditedMediaItem.Builder(MediaItem.fromUri(uri)).build()
            sequences.add(
                EditedMediaItemSequence.withAudioFrom(listOf(music)).buildUpon().setIsLooping(true).build()
            )
        }

        val videoEffects = mutableListOf<Effect>()
        videoEffects.add(
            Presentation.createForAspectRatio(Ratios[p.ratioIndex].second, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
        )
        if (p.text.isNotBlank()) {
            val span = SpannableString(p.text)
            span.setSpan(ForegroundColorSpan(0xFFFFFFFF.toInt()), 0, span.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            span.setSpan(RelativeSizeSpan(1.2f), 0, span.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val settings = OverlaySettings.Builder().setBackgroundFrameAnchor(0f, -0.75f).build()
            videoEffects.add(OverlayEffect(listOf(TextOverlay.createStaticTextOverlay(span, settings))))
        }

        return Composition.Builder(sequences)
            .setEffects(Effects(emptyList(), videoEffects))
            .build()
    }

    /** Must be called on the main thread. */
    fun start(p: Project) {
        if (p.clips.isEmpty()) {
            onState(ExportState.Failed(context.getString(R.string.no_clips)))
            return
        }
        val file = File(context.cacheDir, "export_${System.currentTimeMillis()}.mp4")
        outFile = file
        val t = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    try {
                        onState(ExportState.Done(saveToMovies(file)))
                    } catch (e: Exception) {
                        onState(ExportState.Failed(e.message ?: e.javaClass.simpleName))
                    } finally {
                        file.delete()
                    }
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    file.delete()
                    onState(ExportState.Failed(exportException.message ?: "code ${exportException.errorCode}"))
                }
            })
            .build()
        transformer = t
        onState(ExportState.Running(0f))
        try {
            t.start(build(p), file.absolutePath)
        } catch (e: Exception) {
            onState(ExportState.Failed(e.message ?: e.javaClass.simpleName))
        }
    }

    fun progress(): Float? {
        val t = transformer ?: return null
        val state = t.getProgress(progressHolder)
        return if (state == Transformer.PROGRESS_STATE_AVAILABLE) progressHolder.progress / 100f else null
    }

    fun cancel() {
        transformer?.cancel()
        outFile?.delete()
        onState(ExportState.Idle)
    }

    private fun saveToMovies(src: File): Uri {
        val name = "VEDIT_${System.currentTimeMillis()}.mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/VEDIT PRO")
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create file in Movies")
        resolver.openOutputStream(uri)!!.use { out -> src.inputStream().use { it.copyTo(out) } }
        return uri
    }
}
