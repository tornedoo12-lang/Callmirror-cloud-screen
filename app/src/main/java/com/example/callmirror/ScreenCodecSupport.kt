package com.example.callmirror

import android.media.MediaCodecList
import android.media.MediaFormat

/** Checks device hardware/software H.264 MediaCodec support for low-latency local screen streaming. */
object ScreenCodecSupport {

    fun isH264EncoderAvailable(): Boolean = hasCodec(MediaFormat.MIMETYPE_VIDEO_AVC, isEncoder = true)

    fun isH264DecoderAvailable(): Boolean = hasCodec(MediaFormat.MIMETYPE_VIDEO_AVC, isEncoder = false)

    fun summaryLabel(): String {
        val enc = if (isH264EncoderAvailable()) "ENC:OK" else "ENC:NO"
        val dec = if (isH264DecoderAvailable()) "DEC:OK" else "DEC:NO"
        return "H.264 MediaCodec ($enc, $dec) • Cloud: Adaptive JPEG"
    }

    private fun hasCodec(mime: String, isEncoder: Boolean): Boolean {
        return try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            list.codecInfos.any { info ->
                info.isEncoder == isEncoder &&
                    info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
            }
        } catch (_: Exception) {
            false
        }
    }
}
