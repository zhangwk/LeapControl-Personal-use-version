package com.leapcontrol.app.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.FileOutputStream

object WidgetWallpaper {

    private const val DIR = "widget"
    private const val PREFIX = "wall_"

    /** 存盘宽度：比常见卡片（约 900px）宽，又不至于把设置页缩略图拖慢。 */
    private const val MAX_WIDTH = 1440

    private fun dir(context: Context): File =
        File(context.filesDir, DIR).apply { if (!exists()) mkdirs() }

    /** 当前版本对应的文件；没有就是 null。 */
    fun file(context: Context): File? {
        val f = File(dir(context), "$PREFIX${WidgetStyle.revision(context)}.jpg")
        return f.takeIf { it.isFile && it.length() > 0L }
    }

    fun hasFile(context: Context): Boolean = file(context) != null

    /** 渲染时是否要画用户那张图（选了自定义 + 文件还在）。 */
    fun exists(context: Context): Boolean =
        WidgetStyle.wallpaper(context) == WidgetStyle.WALLPAPER_CUSTOM && file(context) != null

    fun widgetBitmap(context: Context): Bitmap? {
        if (!exists(context)) return null
        val path = file(context)?.absolutePath ?: return null
        return runCatching {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, options)
            val longestEdge = maxOf(options.outWidth, options.outHeight)
            if (longestEdge <= 0) return null
            var sampleSize = 1
            while (longestEdge / sampleSize > 256) sampleSize *= 2
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sampleSize })
        }.getOrNull()
    }

    /**
     * 保存背景并切到「自定义」。
     *
     * 先写 .tmp 再改名：中途被杀不会留下半张坏图，也不会提前删掉旧图。
     */
    fun save(context: Context, bitmap: Bitmap): Boolean = runCatching {
        val scaled = if (bitmap.width > MAX_WIDTH) {
            val ratio = MAX_WIDTH.toFloat() / bitmap.width
            Bitmap.createScaledBitmap(
                bitmap,
                MAX_WIDTH,
                (bitmap.height * ratio).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            bitmap
        }
        val rev = WidgetStyle.revision(context) + 1
        val target = File(dir(context), "$PREFIX$rev.jpg")
        val temp = File(dir(context), "$PREFIX$rev.tmp")
        FileOutputStream(temp).use { out -> scaled.compress(Bitmap.CompressFormat.JPEG, 88, out) }
        if (!temp.renameTo(target)) return@runCatching false
        // 旧版本文件删掉：否则换十次图就会在私有目录里堆十张
        dir(context).listFiles()?.forEach { old ->
            if (old.name.startsWith(PREFIX) && old.name != target.name) runCatching { old.delete() }
        }
        WidgetStyle.bumpRevision(context)
        WidgetStyle.setWallpaper(context, WidgetStyle.WALLPAPER_CUSTOM)
        true
    }.getOrDefault(false)

    /** 解码成缩略图给设置页预览；按最长边 [maxSize] 采样，别把原图整个读进内存。 */
    fun preview(context: Context, maxSize: Int = 360): Bitmap? {
        val f = file(context) ?: return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / sample > maxSize * 2 || bounds.outHeight / sample > maxSize * 2) {
                sample *= 2
            }
            BitmapFactory.decodeFile(
                f.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample },
            )
        }.getOrNull()
    }

    /** 撤掉自定义图，回到默认渐变。 */
    fun clear(context: Context) {
        runCatching {
            dir(context).listFiles()?.forEach { if (it.name.startsWith(PREFIX)) it.delete() }
        }
        WidgetStyle.setWallpaper(context, WidgetStyle.WALLPAPER_DEFAULT)
        WidgetStyle.bumpRevision(context)
    }
}
