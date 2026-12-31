# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile
# ------------------------------------------------------------------------------
# 1. ОБЩИЕ НАСТРОЙКИ ОПТИМИЗАЦИИ
# ------------------------------------------------------------------------------

# Сохраняем атрибуты для работы Reflection (нужно для GSON и Room)
-keepattributes Signature, *Annotation*, EnclosingMethod, InnerClasses, SourceFile, LineNumberTable

# ------------------------------------------------------------------------------
# 2. JNI И НАТИВНЫЙ СЛОЙ (NativeAudioPlayer)
# ------------------------------------------------------------------------------

# Не переименовываем native-методы, чтобы C++ мог их найти
-keepclasseswithmembernames class * {
    native <methods>;
}

# Полностью сохраняем класс плеера, так как JNI завязан на его полный путь
-keep class com.dxrkfuture.usbhuskplayer.Utils.NativeAudioPlayer {
    *;
}
-keep class com.dxrkfuture.usbhuskplayer.streaming.NetworkStreamBridge {
    *;
}

# Сохраняем стандартные вызовы загрузки библиотек
-keepclassmembers class * {
    public static void loadLibrary(java.lang.String);
}

# ------------------------------------------------------------------------------
# 3. ROOM DATABASE (Entities и DAOs)
# ------------------------------------------------------------------------------

# Сохраняем саму базу данных
-keep class com.dxrkfuture.usbhuskplayer.Utils.AppDatabase { *; }

# Сохраняем все Entity-классы.
# Если R8 переименует поля, Room не сможет сопоставить их с колонками в SQLite.
-keep class com.dxrkfuture.usbhuskplayer.Utils.AudioMetadataEntity { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.LibraryStateEntity { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.MusicFolder { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.AppSettings { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.PlaybackStateEntity { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.SettingsEntity { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.ResampleSettingsEntity { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.SearchHistoryEntity { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.FavoriteTrackEntity { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.PlaylistEntity { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.PlaylistTrackEntity { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.EqProfileEntity { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.DspSettingsEntity { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.RouteDspChainEntity { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.DspChainPresetEntity { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.DspNodeDto { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.AutoEqEntryEntity { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.AutoEqCacheEntity { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.EqBandDto { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.FreqPointDto { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.HuskBackupPayload { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.BackupSummary { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.StreamSourceEntity { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.MonthlyListeningStatEntity { *; }
-keep class com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryEntity { *; }
# Сохраняем DAO интерфейсы (Room нужны их оригинальные имена для генерации кода)
-keep interface com.dxrkfuture.usbhuskplayer.Utils.*Dao {
    *;
}

# Сохраняем конвертеры типов (используются для Map в базе)
-keep class com.dxrkfuture.usbhuskplayer.Utils.Converters { *; }

# Специальное правило для Room, чтобы он не ругался на отсутствие некоторых классов в рантайме
-dontwarn androidx.room.paging.**

# ------------------------------------------------------------------------------
# 4. GSON (Сериализация данных)
# ------------------------------------------------------------------------------

# Базовые правила для библиотеки GSON
-keep class com.google.gson.** { *; }

# Сохраняем TypeToken, иначе GSON потеряет информацию о типах в Map<String, Int>
-keep class com.google.gson.reflect.TypeToken

# Если используешь аннотации @SerializedName, это позволит R8 сжимать имена полей,
# но сохранять логику JSON.
-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# ------------------------------------------------------------------------------
# 5. ДОПОЛНИТЕЛЬНО (Библиотеки и Android)
# ------------------------------------------------------------------------------

# Сохраняем View-классы и всё, что может вызываться из XML (на случай кастомных UI элементов)
-keepclassmembers class * extends android.view.View {
   public <init>(android.content.Context);
   public <init>(android.content.Context, android.util.AttributeSet);
   public <init>(android.content.Context, android.util.AttributeSet, int);
   public void set*(...);
}

# Сохраняем все поля в Entity-классах, чтобы Room и GSON их видели по именам
-keepclassmembers class com.dxrkfuture.usbhuskplayer.Utils.AudioMetadataEntity { *; }
-keepclassmembers class com.dxrkfuture.usbhuskplayer.Utils.LibraryStateEntity { *; }
-keepclassmembers class com.dxrkfuture.usbhuskplayer.Utils.AppSettings { *; }
-keepclassmembers class com.dxrkfuture.usbhuskplayer.Utils.SettingsEntity { *; }
-keepclassmembers class com.dxrkfuture.usbhuskplayer.Utils.ResampleSettingsEntity { *; }

# Чтобы GSON не ломался на TypeToken в конвертерах
-keep class com.dxrkfuture.usbhuskplayer.Utils.Converters { *; }
-keepattributes Signature, *Annotation*

# Не удаляем информацию для логов (поможет при отладке релизной версии)
-keepattributes SourceFile, LineNumberTable

# Не даем удалять и переименовывать DebugModule и его методы, нужные для JNI
-keep class com.dxrkfuture.usbhuskplayer.Utils.DebugModule {
    @androidx.annotation.Keep <methods>;
    void receiveNativeLog(int, java.lang.String);
}
