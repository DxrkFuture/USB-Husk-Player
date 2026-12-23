package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

object CoverFileManager {

    private const val COVERS_DIR = "covers"

    // Максимальные размеры для обложек
    private const val MAX_COVER_WIDTH = 800 // пикселей
    private const val MAX_COVER_HEIGHT = 800 // пикселей
    private const val MAX_FILE_SIZE = 200 * 1024 // 200KB
    private const val COMPRESS_QUALITY = 80 // качество сжатия (0-100)

    // Функция для сжатия Bitmap
    private fun compressBitmap(bitmap: android.graphics.Bitmap, format: android.graphics.Bitmap.CompressFormat): ByteArray {
        return try {
            val outputStream = java.io.ByteArrayOutputStream()

            // Определяем формат сжатия
            val compressFormat = when (format) {
                android.graphics.Bitmap.CompressFormat.JPEG -> android.graphics.Bitmap.CompressFormat.JPEG
                android.graphics.Bitmap.CompressFormat.PNG -> android.graphics.Bitmap.CompressFormat.PNG
                android.graphics.Bitmap.CompressFormat.WEBP -> android.graphics.Bitmap.CompressFormat.WEBP
                else -> android.graphics.Bitmap.CompressFormat.JPEG
            }

            // Пытаемся сжать до приемлемого размера
            var quality = COMPRESS_QUALITY
            bitmap.compress(compressFormat, quality, outputStream)

            // Если все еще слишком большой, уменьшаем качество
            while (outputStream.size() > MAX_FILE_SIZE && quality > 20) {
                outputStream.reset()
                quality -= 10
                bitmap.compress(compressFormat, quality, outputStream)
            }

            outputStream.toByteArray()
        } catch (e: Exception) {
            logError("Error compressing bitmap", e)
            // Возвращаем несжатые данные как fallback
            val fallback = java.io.ByteArrayOutputStream()
            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, fallback)
            fallback.toByteArray()
        }
    }

    // Функция для масштабирования Bitmap
    private fun scaleBitmap(bitmap: android.graphics.Bitmap): android.graphics.Bitmap {
        return try {
            val width = bitmap.width
            val height = bitmap.height

            // Если изображение уже меньше максимальных размеров, возвращаем как есть
            if (width <= MAX_COVER_WIDTH && height <= MAX_COVER_HEIGHT) {
                return bitmap
            }

            // Вычисляем новые размеры с сохранением пропорций
            val ratio = width.toFloat() / height.toFloat()

            var newWidth: Int
            var newHeight: Int

            if (width > height) {
                // Альбомная ориентация
                newWidth = MAX_COVER_WIDTH
                newHeight = (MAX_COVER_WIDTH / ratio).toInt()
                if (newHeight > MAX_COVER_HEIGHT) {
                    // Если все еще слишком высокая
                    newHeight = MAX_COVER_HEIGHT
                    newWidth = (MAX_COVER_HEIGHT * ratio).toInt()
                }
            } else {
                // Портретная ориентация или квадрат
                newHeight = MAX_COVER_HEIGHT
                newWidth = (MAX_COVER_HEIGHT * ratio).toInt()
                if (newWidth > MAX_COVER_WIDTH) {
                    // Если все еще слишком широкая
                    newWidth = MAX_COVER_WIDTH
                    newHeight = (MAX_COVER_WIDTH / ratio).toInt()
                }
            }

            // Масштабируем
            android.graphics.Bitmap.createScaledBitmap(bitmap, newWidth, newHeight, true)
        } catch (e: Exception) {
            logError("Error scaling bitmap", e)
            bitmap // Возвращаем оригинал в случае ошибки
        }
    }

    private fun sha256Prefix(audioPath: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(audioPath.toByteArray(Charsets.UTF_8))
        return buildString(32) {
            for (i in 0 until 16) {
                append("%02x".format(digest[i]))
            }
        }
    }

    // Генерация уникального имени файла на основе SHA-256 пути аудиофайла
    private fun generateCoverFileName(audioPath: String, mimeType: String? = null): String {
        val hash = sha256Prefix(audioPath)
        val extension = when {
            mimeType?.contains("jpeg") == true || mimeType?.contains("jpg") == true -> ".jpg"
            mimeType?.contains("png") == true -> ".png"
            mimeType?.contains("gif") == true -> ".gif"
            mimeType?.contains("bmp") == true -> ".bmp"
            mimeType?.contains("webp") == true -> ".webp"
            else -> ".jpg" // По умолчанию JPEG
        }
        return "$hash$extension"
    }

    // Получение директории для обложек
    // filesDir, а не cacheDir: cache может быть очищен системой в любой момент,
    // после чего обложки пропадают из библиотеки до повторного сканирования.
    fun getCoversDir(context: Context): File {
        val coversDir = File(context.filesDir, COVERS_DIR)
        if (!coversDir.exists()) {
            coversDir.mkdirs()
        }
        return coversDir
    }

    suspend fun clearAllCovers(context: Context) = withContext(Dispatchers.IO) {
        try {
            val coversDir = getCoversDir(context)
            coversDir.listFiles()?.forEach { it.delete() }
        } catch (e: Exception) {
            logError("Error clearing all covers", e)
        }
    }


    // Сохранение обложки из байтового массива
    suspend fun saveCoverFromBytes(
        context: Context,
        audioPath: String,
        imageBytes: ByteArray,
        mimeType: String?
    ): String? = withContext(Dispatchers.IO) {
        return@withContext try {
            // Проверяем, что данные валидны
            if (imageBytes.isEmpty()) {
                return@withContext null
            }

            // 1. Сначала читаем только размеры без выделения памяти под пиксели
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, boundsOpts)
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
                return@withContext null
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(boundsOpts, MAX_COVER_WIDTH, MAX_COVER_HEIGHT)
                inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
            }

            val bitmap = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, decodeOpts)
                ?: return@withContext null

            val scaledBitmap = scaleBitmap(bitmap)
            val compressedBytes = try {
                // Определяем формат для сохранения
                val format = when {
                    mimeType?.contains("png") == true -> android.graphics.Bitmap.CompressFormat.PNG
                    mimeType?.contains("webp") == true -> android.graphics.Bitmap.CompressFormat.WEBP
                    else -> android.graphics.Bitmap.CompressFormat.JPEG
                }
                compressBitmap(scaledBitmap, format)
            } finally {
                if (scaledBitmap !== bitmap && !scaledBitmap.isRecycled) {
                    scaledBitmap.recycle()
                }
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }

            // Генерируем имя файла и пишем атомарно через временный файл
            val fileName = generateCoverFileName(audioPath, mimeType)
            val coversDir = getCoversDir(context)
            val coverFile = File(coversDir, fileName)
            val tmpFile = File(coversDir, "$fileName.${Thread.currentThread().id}.tmp")

            try {
                FileOutputStream(tmpFile).use { fos ->
                    fos.write(compressedBytes)
                }
                if (coverFile.exists()) coverFile.delete()
                if (!tmpFile.renameTo(coverFile)) {
                    tmpFile.copyTo(coverFile, overwrite = true)
                    tmpFile.delete()
                }
            } catch (e: Exception) {
                tmpFile.delete()
                throw e
            }

            logDebug("Saved compressed cover: ${coverFile.absolutePath}, size: ${compressedBytes.size} bytes, original: ${imageBytes.size} bytes")

            coverFile.absolutePath
        } catch (e: Exception) {
            logError("Error saving compressed cover for $audioPath", e)
            null
        }
    }

    // Получение пути к файлу обложки (без создания)
    fun getCoverPath(context: Context, audioPath: String): String? {
        return try {
            val coversDir = getCoversDir(context)
            val sha = sha256Prefix(audioPath)
            val legacyHash = audioPath.hashCode().toString(16)
            val exts = arrayOf(".jpg", ".png", ".webp", ".gif", ".bmp")
            for (prefix in arrayOf(sha, legacyHash)) {
                for (ext in exts) {
                    val f = File(coversDir, "$prefix$ext")
                    if (f.exists()) return f.absolutePath
                }
            }
            null
        } catch (e: Exception) {
            logError("Error getting cover path for $audioPath", e)
            null
        }
    }

    // Загрузка Bitmap из файла обложки
    suspend fun loadCoverBitmap(
        context: Context,
        audioPath: String,
        requiredWidth: Int = MAX_COVER_WIDTH,
        requiredHeight: Int = MAX_COVER_HEIGHT
    ): android.graphics.Bitmap? = withContext(Dispatchers.IO) {
        return@withContext try {
            val coverPath = getCoverPath(context, audioPath)
            if (coverPath != null) {
                // Загружаем с уменьшением размера сразу
                val options = android.graphics.BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }
                android.graphics.BitmapFactory.decodeFile(coverPath, options)

                // Вычисляем коэффициент масштабирования
                options.inSampleSize = calculateInSampleSize(options, requiredWidth, requiredHeight)

                // Загружаем с уменьшенным размером
                options.inJustDecodeBounds = false
                android.graphics.BitmapFactory.decodeFile(coverPath, options)
            } else {
                null
            }
        } catch (e: Exception) {
            logError("Error loading cover bitmap for $audioPath", e)
            null
        }
    }

    private fun calculateInSampleSize(
        options: android.graphics.BitmapFactory.Options,
        reqWidth: Int,
        reqHeight: Int
    ): Int {
        val height = options.outHeight
        val width = options.outWidth
        var inSampleSize = 1

        if (height > reqHeight || width > reqWidth) {
            val halfHeight = height / 2
            val halfWidth = width / 2

            // Вычисляем наибольший inSampleSize, который будет кратен степени 2
            while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) {
                inSampleSize *= 2
            }
        }

        return inSampleSize
    }

    // Удаление обложки
    suspend fun deleteCover(context: Context, audioPath: String): Boolean = withContext(Dispatchers.IO) {
        return@withContext try {
            val coverPath = getCoverPath(context, audioPath)
            if (coverPath != null) {
                File(coverPath).delete()
            } else {
                true // Если файла нет, считаем что успешно удалили
            }
        } catch (e: Exception) {
            logError("Error deleting cover for $audioPath", e)
            false
        }
    }

    // Очистка старых обложек (например, при удалении треков из библиотеки)
    suspend fun cleanupOrphanedCovers(context: Context, validAudioPaths: List<String>): Int = withContext(Dispatchers.IO) {
        return@withContext try {
            val coversDir = getCoversDir(context)
            val files = coversDir.listFiles() ?: return@withContext 0

            // Создаем Set SHA-256 и legacy-хэшей валидных аудиофайлов
            val validHashes = buildSet(validAudioPaths.size * 2) {
                for (path in validAudioPaths) {
                    add(sha256Prefix(path))
                    add(path.hashCode().toString(16))
                }
            }

            var deletedCount = 0
            for (file in files) {
                val fileName = file.nameWithoutExtension
                if (fileName !in validHashes) {
                    if (file.delete()) {
                        deletedCount++
                    }
                }
            }

            deletedCount
        } catch (e: Exception) {
            logError("Error cleaning up orphaned covers", e)
            0
        }
    }

    // Проверка наличия обложки
    fun hasCover(context: Context, audioPath: String): Boolean {
        return getCoverPath(context, audioPath) != null
    }

    // Получение информации об обложке (размер, MIME тип)
    suspend fun getCoverInfo(context: Context, audioPath: String): CoverInfo? = withContext(Dispatchers.IO) {
        return@withContext try {
            val coverPath = getCoverPath(context, audioPath)
            if (coverPath != null) {
                val file = File(coverPath)
                if (file.exists()) {
                    val options = BitmapFactory.Options().apply {
                        inJustDecodeBounds = true
                    }
                    BitmapFactory.decodeFile(coverPath, options)

                    CoverInfo(
                        path = coverPath,
                        width = options.outWidth,
                        height = options.outHeight,
                        mimeType = when (options.outMimeType) {
                            "image/jpeg" -> "image/jpeg"
                            "image/png" -> "image/png"
                            "image/gif" -> "image/gif"
                            "image/bmp" -> "image/bmp"
                            "image/webp" -> "image/webp"
                            else -> null
                        },
                        fileSize = file.length()
                    )
                } else {
                    null
                }
            } else {
                null
            }
        } catch (e: Exception) {
            logError("Error getting cover info for $audioPath", e)
            null
        }
    }

    data class CoverInfo(
        val path: String,
        val width: Int,
        val height: Int,
        val mimeType: String?,
        val fileSize: Long
    )
}