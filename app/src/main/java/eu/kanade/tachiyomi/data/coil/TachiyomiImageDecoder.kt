package eu.kanade.tachiyomi.data.coil

import android.graphics.Bitmap
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.DecodeUtils
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.request.bitmapConfig
import okio.BufferedSource
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.decoder.ImageDecoder

/**
 * A [Decoder] that uses built-in [ImageDecoder] to decode images that is not supported by the system.
 */
class TachiyomiImageDecoder(private val resources: ImageSource, private val options: Options) : Decoder {

    override suspend fun decode(): DecodeResult {
        val decoder = resources.sourceOrNull()?.use {
            ImageDecoder.newInstance(it.inputStream(), options.cropBorders, displayProfile)
        }

        check(decoder != null && decoder.width > 0 && decoder.height > 0) { "Failed to initialize decoder" }

        val srcWidth = decoder.width
        val srcHeight = decoder.height

        val dstWidth = options.size.widthPx(options.scale) { srcWidth }
        val dstHeight = options.size.heightPx(options.scale) { srcHeight }

        // ---------------------------------------------------------------
        // 已知成本（审计 R18 · C-01，**本轮未修复，仅记录**）
        //
        // 长条漫路径的请求尺寸来自 `ViewSizeResolver`，而 `WebtoonPageHolder` 把 frame 高度设成
        // `WRAP_CONTENT` → `Dimension.Undefined` → 经上面的 `toPx(Scale.FIT)` 折成
        // `Int.MAX_VALUE`。于是 `calculateInSampleSize` 的 heightSample = 0，
        // **采样率只由宽度决定**：800×12000 的页会被整张解码（ARGB_8888 ≈ 36MB/页），
        // 且 max 边超 `hardwareBitmapThreshold` 拿不到 HARDWARE 位图 → 落在 Java heap。
        //
        // 为什么**不**在这里加 `maxBitmapSize` 上限收敛：长条漫是按原始宽度**全高滚动**显示的，
        // 纵向降采样会直接损失笔画清晰度 —— 而"不牺牲图片/文字质量"是本轮的硬约束。
        // 正确的解法是分块（tiled）解码，即 `alwaysDecodeLongStripWithSSIV` 已具备的能力
        // （SSIV 只解码可见 tile），但那属于产品默认策略的变更，需单独决策后再做。
        // 影响面：仅「长条漫 + 高压缩比条图」且未开启 alwaysDecodeLongStripWithSSIV 时。
        // ---------------------------------------------------------------

        val sampleSize = DecodeUtils.calculateInSampleSize(
            srcWidth = srcWidth,
            srcHeight = srcHeight,
            dstWidth = dstWidth,
            dstHeight = dstHeight,
            scale = options.scale,
        )

        var bitmap = decoder.decode(sampleSize = sampleSize)
        decoder.recycle()

        check(bitmap != null) { "Failed to decode image" }

        if (options.bitmapConfig == Bitmap.Config.HARDWARE && ImageUtil.canUseHardwareBitmap(bitmap)) {
            val hwBitmap = bitmap.copy(Bitmap.Config.HARDWARE, false)
            if (hwBitmap != null) {
                bitmap.recycle()
                bitmap = hwBitmap
            }
        }

        return DecodeResult(
            image = bitmap.asImage(),
            isSampled = sampleSize > 1,
        )
    }

    class Factory : Decoder.Factory {

        override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? {
            return if (options.customDecoder || isApplicable(result.source.source())) {
                TachiyomiImageDecoder(result.source, options)
            } else {
                null
            }
        }

        private fun isApplicable(source: BufferedSource): Boolean {
            val type = source.peek().inputStream().use {
                ImageUtil.findImageType(it)
            }
            return when (type) {
                ImageUtil.ImageType.AVIF, ImageUtil.ImageType.JXL, ImageUtil.ImageType.HEIF -> true
                else -> false
            }
        }

        override fun equals(other: Any?) = other is Factory

        override fun hashCode() = javaClass.hashCode()
    }

    companion object {
        var displayProfile: ByteArray? = null
    }
}
