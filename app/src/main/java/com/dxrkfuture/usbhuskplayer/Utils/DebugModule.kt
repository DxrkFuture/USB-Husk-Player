package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import android.os.Build
import android.os.Environment
import android.util.Log
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.util.*
import java.util.concurrent.atomic.AtomicBoolean

class DebugModule private constructor() {
    companion object {
        @Volatile
        private var INSTANCE: DebugModule? = null

        fun getInstance(): DebugModule {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: DebugModule().also {
                    INSTANCE = it
                }
            }
        }

        @JvmStatic
        fun receiveNativeLog(level: Int, message: String) {
            val instance = INSTANCE ?: return

            // Если дебаг выключен, даже не тратим время
            if (!instance.isDebugEnabled()) return

            val prefix = "[NATIVE] "
            when (level) {
                3 -> instance.debug(prefix + message) // ANDROID_LOG_DEBUG
                4 -> instance.info(prefix + message)  // ANDROID_LOG_INFO
                5 -> instance.warn(prefix + message)  // ANDROID_LOG_WARN
                6 -> instance.error(prefix + message) // ANDROID_LOG_ERROR
                else -> instance.info(prefix + message)
            }
        }
    }

    private var appContext: Context? = null
    private var database: AppDatabase? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var settingsJob: Job? = null
    private var logWriterJob: Job? = null

    // StateFlow для отслеживания состояния отладки
    private val _isDebugEnabled = MutableStateFlow(false)
    val isDebugEnabledFlow: StateFlow<Boolean> = _isDebugEnabled.asStateFlow()

    // Флаг инициализации
    private var isInitialized = false


    // minSdk = 26 -> DateTimeFormatter полностью потокобезопасен
    private val dateFormatter = java.time.format.DateTimeFormatter
        .ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())
    private val logTag = "Husk Player"
    private val logQueue = java.util.concurrent.ArrayBlockingQueue<String>(2000)
    private val isWriting = AtomicBoolean(false)
    private val fileLock = Any()
    private var logFile: File? = null

    private fun nowFormatted(): String =
        java.time.LocalDateTime.now().format(dateFormatter)

    /**
     * Инициализация модуля отладки
     */
    fun initialize(context: Context) {
        if (isInitialized) {
            Log.d(logTag, "[DEBUG] DebugModule already initialized")
            return
        }

        try {
            this.appContext = context.applicationContext
            this.database = AppDatabase.getDatabase(context.applicationContext)

            isInitialized = true
            startBackgroundTasks()
            Log.d(logTag, "[DEBUG] DebugModule initialized successfully")

        } catch (e: Exception) {
            Log.e(logTag, "[ERROR] Failed to initialize DebugModule", e)
        }
    }



    private fun startBackgroundTasks() {
        // Останавливаем старые задачи если они есть
        settingsJob?.cancel()
        logWriterJob?.cancel()

        settingsJob = scope.launch {
            refreshDebugState()
            if (_isDebugEnabled.value) {
                clearOldLog()
                val path = getLogFile()?.absolutePath ?: "unknown"
                Log.d(logTag, "[DEBUG] Debug logging enabled - writing to $path")
            }
        }
        setupLogWriter()
    }

    /**
     * Получить состояние отладки из Flow (реактивное)
     */
    fun getDebugStateFlow(): StateFlow<Boolean> {
        return isDebugEnabledFlow
    }

    /**
     * Принудительно обновить состояние из базы
     */
    suspend fun refreshDebugState() {
        try {
            if (!isInitialized) return

            val settings = database?.appSettingsDao()?.getSettings()
            val debugEnabled = settings?.debug ?: false

            if (_isDebugEnabled.value != debugEnabled) {
                _isDebugEnabled.value = debugEnabled
                Log.d(logTag, "[DEBUG] Debug state refreshed: $debugEnabled")
            }
        } catch (e: Exception) {
            Log.e(logTag, "[ERROR] Failed to refresh debug state", e)
        }
    }

    /**
     * Проверить, включен ли режим отладки (синхронно из Flow)
     */
    fun isDebugEnabled(): Boolean {
        return _isDebugEnabled.value
    }

    private fun setupLogWriter() {
        logWriterJob = scope.launch {
            while (isActive) {
                try {
                    if (_isDebugEnabled.value && !logQueue.isEmpty()) {
                        flushLogQueue()
                    }
                    delay(1000)
                } catch (e: Exception) {
                    Log.e(logTag, "[ERROR] Log writer error", e)
                }
            }
        }
    }

    private fun flushLogQueue() {
        if (isWriting.compareAndSet(false, true)) {
            try {
                val logFile = getLogFile() ?: return

                FileOutputStream(logFile, true).bufferedWriter().use { writer ->
                    var count = 0
                    val batch = mutableListOf<String>()

                    while (count < 100) {
                        val entry = logQueue.poll() ?: break
                        batch.add(entry)
                        count++
                    }

                    if (batch.isNotEmpty()) {
                        writer.write(batch.joinToString("\n") + "\n")
                        writer.flush()
                    }
                }
            } catch (e: Exception) {
                Log.e(logTag, "[ERROR] Failed to write log to file", e)
            } finally {
                isWriting.set(false)
            }
        }
    }

    private fun getLogFile(): File? = synchronized(fileLock) {
        if (logFile == null || !logFile!!.exists()) {
            try {
                appContext?.let { context ->
                    val fileName = "HuskPlayer-debug.log"

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        // Для Android 10+ используем собственную директорию приложения
                        logFile = File(context.getExternalFilesDir(null), fileName)
                    } else {
                        // Для Android 9 и ниже используем общее хранилище
                        logFile = File(Environment.getExternalStorageDirectory(), fileName)
                    }

                    // Создаем директорию если нужно
                    logFile?.parentFile?.mkdirs()

                    // Создаем файл если не существует
                    if (!logFile!!.exists()) {
                        val created = logFile!!.createNewFile()
                        if (created) {
                            Log.d(logTag, "[DEBUG] Log file created at: ${logFile!!.absolutePath}")
                        }
                    }

                    return@synchronized logFile
                }
            } catch (e: Exception) {
                Log.e(logTag, "[ERROR] Failed to create log file", e)
                return@synchronized null
            }
        }
        logFile
    }

    /**
     * Получить полный путь к лог-файлу
     */
    fun getLogFilePath(): String? {
        return try {
            if (!isInitialized) {
                Log.e(logTag, "[ERROR] DebugModule not initialized")
                return null
            }

            // Получаем файл через существующий метод
            val logFile = getLogFile()
            logFile?.absolutePath
        } catch (e: Exception) {
            Log.e(logTag, "[ERROR] Failed to get log file path", e)
            null
        }
    }

    /**
     * Получить укороченный путь к лог-файлу для отображения
     */
    fun getDisplayLogFilePath(): String? {
        return try {
            val path = getLogFilePath()
            if (path.isNullOrEmpty()) {
                null
            } else {
                // Усекаем путь если он слишком длинный
                if (path.length > 60) {
                    "...${path.takeLast(57)}"
                } else {
                    path
                }
            }
        } catch (e: Exception) {
            Log.e(logTag, "[ERROR] Failed to get display log path", e)
            null
        }
    }

    private fun clearOldLog() {
        scope.launch {
            try {
                getLogFile()?.let { file ->
                    if (file.length() > 10 * 1024 * 1024) {
                        file.writeText("")
                        queueLogEntry("[SYSTEM] Old log cleared at ${nowFormatted()}")
                    } else {
                        queueLogEntry("\n" + "=".repeat(80))
                        queueLogEntry("[SYSTEM] Debug logging started at ${nowFormatted()}")
                        queueLogEntry("=".repeat(80))
                    }
                }
            } catch (e: Exception) {
                Log.e(logTag, "[ERROR] Failed to clear old log", e)
            }
        }
    }

    /**
     * Очищает файл лога (удаляет и создаёт новый пустой).
     */
    suspend fun clearLogFile() {
        withContext(Dispatchers.IO) {
            try {
                val file = getLogFile()
                file?.let {
                    if (it.exists()) {
                        it.delete()
                    }
                    it.createNewFile()
                    queueLogEntry("[SYSTEM] Log cleared at ${nowFormatted()}")
                }
            } catch (e: Exception) {
                Log.e(logTag, "[ERROR] Failed to clear log file", e)
            }
        }
    }

    private fun queueLogEntry(message: String) {
        logQueue.offer(message)
    }

    /**
     * Установить режим отладки с проверкой разрешений
     */
    suspend fun setDebugEnabled(enabled: Boolean, context: Context? = null): Boolean {
        return try {
            if (!isInitialized) {
                Log.e(logTag, "[ERROR] DebugModule not initialized. Call initialize() first.")
                return false
            }

            // Если выключаем отладку - просто сохраняем настройку
            if (!enabled) {
                val settings = database?.appSettingsDao()?.getSettings()
                val updatedSettings = settings?.copy(debug = enabled)

                if (updatedSettings != null) {
                    database?.appSettingsDao()?.saveSettings(updatedSettings)
                }
                _isDebugEnabled.value = enabled // Обновляем StateFlow
                Log.d(logTag, "[DEBUG] Debug mode set to: $enabled")
                return true
            }

            // Если включаем отладку - проверяем разрешения
            val targetContext = context ?: appContext
            if (targetContext != null && !PermissionUtils.checkLogWritePermissions(targetContext)) {
                Log.e(logTag, "[ERROR] Cannot enable debug mode: missing write permissions")
                return false
            }

            val settings = database?.appSettingsDao()?.getSettings()
            val updatedSettings = settings?.copy(debug = enabled)
                ?: AppSettings(
                    id = 0,
                    deviceId = "default",
                    musicFolder = "",
                    lastPlayedFile = "",
                    debug = enabled
                )

            database?.appSettingsDao()?.saveSettings(updatedSettings)
            _isDebugEnabled.value = enabled // Обновляем StateFlow

            if (enabled) {
                queueLogEntry("[DEBUG] Debug logging enabled programmatically at ${nowFormatted()}")
            }

            Log.d(logTag, "[DEBUG] Debug mode set to: $enabled")
            true

        } catch (e: Exception) {
            Log.e(logTag, "[ERROR] Failed to set debug mode", e)
            false
        }
    }

    /**
     * Проверить, включен ли режим отладки (синхронно)
     */
    suspend fun isDebugEnabledSync(): Boolean {
        return try {
            if (!isInitialized) {
                Log.e(logTag, "[ERROR] DebugModule not initialized. Call initialize() first.")
                return false
            }

            database?.appSettingsDao()?.getSettings()?.debug ?: false
        } catch (e: Exception) {
            Log.e(logTag, "[ERROR] Failed to get debug mode", e)
            false
        }
    }

    /**
     * Проверить, есть ли разрешения для записи логов
     */
    fun hasWritePermissions(context: Context? = null): Boolean {
        val targetContext = context ?: appContext
        return if (targetContext != null) {
            PermissionUtils.checkLogWritePermissions(targetContext)
        } else {
            false
        }
    }

    /**
     * Проверить, инициализирован ли модуль
     */
    fun isModuleInitialized(): Boolean = isInitialized

    // Основные методы логирования (используемые)

    fun info(message: String) {
        val timestamp = nowFormatted()
        val logMessage = "[$timestamp] [INFO] $message"

        Log.i(logTag, logMessage)

        if (_isDebugEnabled.value) {
            queueLogEntry(logMessage)
        }
    }

    fun error(message: String, exception: Throwable? = null) {
        val timestamp = nowFormatted()
        val logMessage = if (exception != null) {
            "[$timestamp] [ERROR] $message\n${exception.stackTraceToString()}"
        } else {
            "[$timestamp] [ERROR] $message"
        }

        if (exception != null) {
            Log.e(logTag, "[$timestamp] [ERROR] $message", exception)
        } else {
            Log.e(logTag, "[$timestamp] [ERROR] $message")
        }

        if (_isDebugEnabled.value) {
            queueLogEntry(logMessage)
        }
    }

    fun warn(message: String) {
        val timestamp = nowFormatted()
        val logMessage = "[$timestamp] [WARN] $message"

        Log.w(logTag, logMessage)

        if (_isDebugEnabled.value) {
            queueLogEntry(logMessage)
        }
    }

    fun debug(message: String) {
        if (_isDebugEnabled.value) {
            val timestamp = nowFormatted()
            val logMessage = "[$timestamp] [DEBUG] $message"

            Log.d(logTag, logMessage)
            queueLogEntry(logMessage)
        }
    }

    /**
     * Очистка ресурсов
     */
    fun cleanup() {
        settingsJob?.cancel()
        logWriterJob?.cancel()
        settingsJob = null
        logWriterJob = null
        appContext = null
        database = null
        logFile = null
        isInitialized = false
        INSTANCE = null
    }
}

// Composable для запроса разрешений
@Composable
fun rememberPermissionLauncher(
    onPermissionGranted: () -> Unit,
    onPermissionDenied: () -> Unit
): ManagedActivityResultLauncher<Array<String>, Map<String, Boolean>> {
    val context = LocalContext.current

    return rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val allGranted = permissions.all { it.value }
        if (allGranted) {
            onPermissionGranted()
        } else {
            onPermissionDenied()
        }
    }
}

// Используемые функции логирования
fun logInfo(message: String) = DebugModule.getInstance().info(message)
fun logError(message: String, exception: Throwable? = null) =
    DebugModule.getInstance().error(message, exception)
fun logWarn(message: String) = DebugModule.getInstance().warn(message)
fun logDebug(message: String) = DebugModule.getInstance().debug(message)