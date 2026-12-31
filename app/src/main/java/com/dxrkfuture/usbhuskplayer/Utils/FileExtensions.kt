package com.dxrkfuture.usbhuskplayer.Utils

import java.io.File

// Расширения для File
fun File.nameWithoutExtension(): String {
    val name = this.name
    val lastDot = name.lastIndexOf('.')
    return if (lastDot > 0) name.substring(0, lastDot) else name
}

// Вспомогательная функция для создания корректных путей
fun sanitizeFilePath(path: String): String {
    return path.replace("//", "/")
}

internal fun shouldKeepTrackOnCleanup(
    path: String,
    validPaths: Set<String>,
    unmountedRoots: List<String>
): Boolean {
    if (path in validPaths) return true
    return unmountedRoots.any { root ->
        val prefix = root.trimEnd('/') + "/"
        path.startsWith(prefix) || path == root
    }
}