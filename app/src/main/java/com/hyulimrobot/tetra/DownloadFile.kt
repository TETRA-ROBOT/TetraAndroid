package com.hyulimrobot.tetra

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import java.io.OutputStream

/** 다운로드 폴더에 이어 쓰는 파일 하나. 수백 MB 녹화 영상도 메모리에 모으지 않는다 */
class DownloadFile(context: Context, name: String, mime: String) {
    private val resolver = context.contentResolver
    private val uri: Uri?
    private val file: File?
    private val output: OutputStream

    init {
        val safeName = safeName(name)
        val type = mime.substringBefore(';').trim().ifEmpty { "application/octet-stream" }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, type)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val inserted = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("MediaStore insert failed")
            uri = inserted
            file = null
            output = try {
                resolver.openOutputStream(inserted) ?: throw IOException("openOutputStream failed")
            } catch (e: Exception) {
                resolver.delete(inserted, null, null)
                throw e
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            dir.mkdirs()
            var target = File(dir, safeName)
            var index = 1
            while (target.exists()) {
                target = File(dir, "${safeName.substringBeforeLast('.')} ($index)" +
                    (if (safeName.contains('.')) ".${safeName.substringAfterLast('.')}" else ""))
                index++
            }
            uri = null
            file = target
            output = target.outputStream()
        }
    }

    fun write(bytes: ByteArray) = output.write(bytes)

    /** @return 실제로 저장된 이름 (같은 이름이 있으면 바뀐다) */
    fun finish(): String {
        output.close()
        if (uri == null) return file!!.name
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) return it.getString(0)
        }
        return uri.lastPathSegment.orEmpty()
    }

    fun cancel() {
        runCatching { output.close() }
        runCatching { if (uri != null) resolver.delete(uri, null, null) else file?.delete() }
    }

    companion object {
        private const val MAX_NAME = 120

        /** 경로로 해석될 글자를 없앤다. 확장자는 남긴다 */
        fun safeName(name: String): String {
            val clean = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trimStart('.')
            if (clean.isEmpty()) return "download"
            if (clean.length <= MAX_NAME) return clean
            val extension = clean.substringAfterLast('.', "").take(10)
            return if (extension.isEmpty()) clean.take(MAX_NAME) else clean.take(MAX_NAME - extension.length - 1) + "." + extension
        }
    }
}
