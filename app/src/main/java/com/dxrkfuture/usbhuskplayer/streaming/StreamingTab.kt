package com.dxrkfuture.usbhuskplayer.streaming

import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dxrkfuture.usbhuskplayer.LocalBottomContentPadding
import com.dxrkfuture.usbhuskplayer.R
import com.dxrkfuture.usbhuskplayer.Utils.AppLanguageManager
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.ImageUtils
import com.dxrkfuture.usbhuskplayer.Utils.PlayerController
import com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryEntity
import com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryManager
import com.dxrkfuture.usbhuskplayer.Utils.StreamSourceEntity
import com.dxrkfuture.usbhuskplayer.ui.components.HairlineDivider
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalDynamicAccent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.IOException

private sealed class StreamingSubRoute {
    data object Root : StreamingSubRoute()
    data object RadioCatalog : StreamingSubRoute()
    data object RadioHistory : StreamingSubRoute()
    data class RemoteBrowser(val source: StreamSourceEntity) : StreamingSubRoute()
}

private enum class AddSourceOption(
    @StringRes val titleRes: Int,
    @StringRes val subtitleRes: Int,
    val icon: ImageVector
) {
    RADIO_BROWSER(
        R.string.streaming_option_radio_browser_title,
        R.string.streaming_option_radio_browser_subtitle,
        Icons.Default.Public
    ),
    MANUAL_RADIO(
        R.string.streaming_option_manual_radio_title,
        R.string.streaming_option_manual_radio_subtitle,
        Icons.Default.Radio
    ),
    OPENSUBSONIC(
        R.string.streaming_option_opensubsonic_title,
        R.string.streaming_option_opensubsonic_subtitle,
        Icons.Default.Dns
    ),
    WEBDAV(
        R.string.streaming_option_webdav_title,
        R.string.streaming_option_webdav_subtitle,
        Icons.Default.CloudQueue
    ),
    FTP(
        R.string.streaming_option_ftp_title,
        R.string.streaming_option_ftp_subtitle,
        Icons.Default.Folder
    )
}

@Composable
fun StreamingTabContent(
    deviceId: String,
    onPlayFromQueue: (AudioFile, List<AudioFile>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bottomPadding = LocalBottomContentPadding.current
    val sources by StreamRepository.sources.collectAsState()
    val currentTrack by PlayerController.currentTrack.collectAsState()

    var subRoute by remember { mutableStateOf<StreamingSubRoute>(StreamingSubRoute.Root) }
    var showTypeChooser by remember { mutableStateOf(false) }
    var editingFormType by remember { mutableStateOf<StreamSourceType?>(null) }
    var editingEntity by remember { mutableStateOf<StreamSourceEntity?>(null) }

    LaunchedEffect(Unit) {
        StreamRepository.refresh(context)
    }

    // If an opened source was deleted, return to Root; if edited, update the opened source reference
    LaunchedEffect(sources) {
        val currentRoute = subRoute
        if (currentRoute is StreamingSubRoute.RemoteBrowser) {
            val fresh = sources.find { it.id == currentRoute.source.id }
            subRoute = if (fresh == null) StreamingSubRoute.Root
            else StreamingSubRoute.RemoteBrowser(fresh)
        }
    }

    when (val route = subRoute) {
        is StreamingSubRoute.RadioCatalog -> {
            RadioBrowserScreen(
                onBack = { subRoute = StreamingSubRoute.Root },
                onPlayFromQueue = onPlayFromQueue
            )
        }

        is StreamingSubRoute.RemoteBrowser -> {
            RemoteSourceBrowserScreen(
                source = route.source,
                deviceId = deviceId,
                onBackToRoot = { subRoute = StreamingSubRoute.Root },
                onPlayFromQueue = onPlayFromQueue
            )
        }

        is StreamingSubRoute.RadioHistory -> {
            RadioHistorySubScreen(
                bottomPadding = bottomPadding,
                onBack = { subRoute = StreamingSubRoute.Root }
            )
        }

        is StreamingSubRoute.Root -> {
            val radioHistory by RadioHistoryManager.history.collectAsState()
            val savedRadioCount = remember(radioHistory) { radioHistory.count { it.isSaved } }
            LazyColumn(
                contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding),
                modifier = Modifier.fillMaxSize()
            ) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showTypeChooser = true }
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.Add,
                                null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                        Text(
                            stringResource(R.string.streaming_add_source),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { subRoute = StreamingSubRoute.RadioHistory }
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.History,
                                null,
                                tint = LocalDynamicAccent.current,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.radio_history_title),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                stringResource(
                                    R.string.radio_history_subtitle,
                                    radioHistory.size,
                                    savedRadioCount
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(
                            Icons.Default.ChevronRight,
                            null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                if (sources.isEmpty()) {
                    item {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 48.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    Icons.Default.Radio,
                                    null,
                                    Modifier.size(44.dp),
                                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    stringResource(R.string.streaming_empty_title),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    stringResource(R.string.streaming_empty_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }
                        }
                    }
                } else {
                    itemsIndexed(sources, key = { _, s -> s.id }) { _, source ->
                        val type = StreamSourceType.fromDb(source.type)
                        val isRadio = type == StreamSourceType.RADIO
                        val isActive = isRadio && currentTrack?.path == source.url

                        SavedStreamSourceRow(
                            source = source,
                            type = type,
                            isActive = isActive,
                            onClick = {
                                if (isRadio) {
                                    val audio = source.toRadioAudioFile(context)
                                    onPlayFromQueue(audio, listOf(audio))
                                } else {
                                    subRoute = StreamingSubRoute.RemoteBrowser(source)
                                }
                            },
                            onEdit = {
                                editingEntity = source
                                editingFormType = type
                            },
                            onDelete = {
                                scope.launch {
                                    StreamRepository.delete(context, source.id)
                                    Toast.makeText(
                                        context,
                                        AppLanguageManager.getString(context, R.string.streaming_source_deleted_toast),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    if (showTypeChooser) {
        SourceTypeChooserSheet(
            onDismiss = { showTypeChooser = false },
            onSelect = { option ->
                showTypeChooser = false
                when (option) {
                    AddSourceOption.RADIO_BROWSER -> subRoute = StreamingSubRoute.RadioCatalog
                    AddSourceOption.MANUAL_RADIO -> {
                        editingEntity = null
                        editingFormType = StreamSourceType.RADIO
                    }
                    AddSourceOption.OPENSUBSONIC -> {
                        editingEntity = null
                        editingFormType = StreamSourceType.OPENSUBSONIC
                    }
                    AddSourceOption.WEBDAV -> {
                        editingEntity = null
                        editingFormType = StreamSourceType.WEBDAV
                    }
                    AddSourceOption.FTP -> {
                        editingEntity = null
                        editingFormType = StreamSourceType.FTP
                    }
                }
            }
        )
    }

    editingFormType?.let { formType ->
        StreamSourceFormDialog(
            type = formType,
            initial = editingEntity,
            onDismiss = {
                editingFormType = null
                editingEntity = null
            },
            onSave = { entity ->
                editingFormType = null
                editingEntity = null
                scope.launch {
                    try {
                        StreamRepository.addOrUpdate(context, entity)
                        Toast.makeText(
                            context,
                            AppLanguageManager.getString(context, R.string.streaming_source_saved_toast),
                            Toast.LENGTH_SHORT
                        ).show()
                    } catch (e: Exception) {
                        Toast.makeText(
                            context,
                            AppLanguageManager.getString(
                                context,
                                R.string.common_error_with_reason,
                                e.message.orEmpty()
                            ),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        )
    }
}

@Composable
private fun SavedStreamSourceRow(
    source: StreamSourceEntity,
    type: StreamSourceType,
    isActive: Boolean,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    val activeAccent = LocalDynamicAccent.current
    var menuExpanded by remember { mutableStateOf(false) }
    var faviconBmp by remember(source.faviconUrl) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(source.faviconUrl) {
        val fav = source.faviconUrl
        if (!fav.isNullOrBlank()) {
            faviconBmp = withContext(Dispatchers.IO) {
                ImageUtils.getCoverThumbnail(context, source.url, fav)
            }
        } else {
            faviconBmp = null
        }
    }

    val leadingIcon = when (type) {
        StreamSourceType.RADIO -> Icons.Default.Radio
        StreamSourceType.OPENSUBSONIC -> Icons.Default.Dns
        StreamSourceType.WEBDAV -> Icons.Default.CloudQueue
        StreamSourceType.FTP -> Icons.Default.Folder
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            if (faviconBmp != null) {
                Image(
                    bitmap = faviconBmp!!.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Icon(
                    leadingIcon,
                    null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    modifier = Modifier.size(22.dp)
                )
            }
            if (isActive) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.50f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.GraphicEq,
                        null,
                        tint = activeAccent,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }

        Spacer(Modifier.width(14.dp))

        Column(Modifier.weight(1f)) {
            Text(
                text = source.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                color = if (isActive) activeAccent else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = source.toSubtitle(context),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Box {
            IconButton(
                onClick = { menuExpanded = true },
                modifier = Modifier
                    .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                    .size(44.dp)
            ) {
                Icon(
                    Icons.Default.MoreVert,
                    stringResource(R.string.streaming_source_menu),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.size(18.dp)
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.common_edit)) },
                    leadingIcon = { Icon(Icons.Default.Edit, null) },
                    onClick = {
                        menuExpanded = false
                        onEdit()
                    }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error) },
                    leadingIcon = {
                        Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error)
                    },
                    onClick = {
                        menuExpanded = false
                        onDelete()
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourceTypeChooserSheet(
    onDismiss: () -> Unit,
    onSelect: (AddSourceOption) -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        scrimColor = Color.Black.copy(alpha = 0.28f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp)
        ) {
            Text(
                stringResource(R.string.streaming_add_source),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
            )
            HairlineDivider()
            AddSourceOption.entries.forEachIndexed { idx, option ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(option) }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            option.icon,
                            null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(option.titleRes),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            stringResource(option.subtitleRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        Icons.Default.ChevronRight,
                        null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier.size(20.dp)
                    )
                }
                if (idx < AddSourceOption.entries.lastIndex) {
                    HairlineDivider(startIndent = 76.dp, endIndent = 20.dp)
                }
            }
        }
    }
}

@Composable
private fun StreamSourceFormDialog(
    type: StreamSourceType,
    initial: StreamSourceEntity?,
    onDismiss: () -> Unit,
    onSave: (StreamSourceEntity) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var urlOrHost by remember(initial) { mutableStateOf(initial?.url.orEmpty()) }
    var portStr by remember(initial) { mutableStateOf((initial?.port?.takeIf { it > 0 } ?: 21).toString()) }
    var path by remember(initial) { mutableStateOf(initial?.path?.ifBlank { "/" } ?: "/") }
    var username by remember(initial) { mutableStateOf(initial?.username.orEmpty()) }
    var password by remember(initial) { mutableStateOf(initial?.password.orEmpty()) }
    var showPassword by remember { mutableStateOf(false) }

    var isTesting by remember { mutableStateOf(false) }
    var testSuccess by remember { mutableStateOf<String?>(null) }
    var testError by remember { mutableStateOf<String?>(null) }

    val typeLabel = stringResource(type.labelRes)

    fun buildEntity(): StreamSourceEntity {
        val raw = urlOrHost.trim()
        val (cleanUrl, hostPort) = when (type) {
            StreamSourceType.FTP -> normalizeFtpHostAndPort(raw)
            else -> {
                val httpUrl = if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) {
                    raw
                } else if (raw.isNotEmpty()) {
                    "http://$raw"
                } else {
                    raw
                }
                httpUrl to null
            }
        }
        val explicitPort = portStr.toIntOrNull()?.coerceIn(1, 65535)
        val parsedPort = when {
            hostPort != null && (explicitPort == null || explicitPort == 21) -> hostPort
            else -> explicitPort ?: 21
        }
        val cleanPath = path.trim().ifBlank { "/" }.let {
            if (it.startsWith("/")) it else "/$it"
        }
        return StreamSourceEntity(
            id = initial?.id ?: 0L,
            type = type.dbKey,
            name = name.trim().ifBlank { extractSafeHost(cleanUrl).ifBlank { typeLabel } },
            url = cleanUrl,
            port = if (type == StreamSourceType.FTP) parsedPort else 21,
            path = if (type == StreamSourceType.FTP || type == StreamSourceType.WEBDAV) cleanPath else "/",
            username = username.trim(),
            password = password,
            faviconUrl = initial?.faviconUrl,
            codec = initial?.codec.orEmpty(),
            bitrate = initial?.bitrate ?: 0,
            country = initial?.country.orEmpty(),
            stationUuid = initial?.stationUuid,
            createdAt = initial?.createdAt ?: System.currentTimeMillis()
        )
    }

    val isValid = urlOrHost.isNotBlank() && (type != StreamSourceType.OPENSUBSONIC || username.isNotBlank())

    val dialogTitle = when {
        initial != null -> stringResource(R.string.streaming_form_edit_title, typeLabel)
        type == StreamSourceType.RADIO -> stringResource(R.string.streaming_form_add_radio_title)
        else -> stringResource(R.string.streaming_form_add_title, typeLabel)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(dialogTitle) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.streaming_form_name)) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = urlOrHost,
                    onValueChange = {
                        urlOrHost = it
                        testSuccess = null
                        testError = null
                    },
                    label = {
                        Text(
                            stringResource(
                                when (type) {
                                    StreamSourceType.RADIO -> R.string.streaming_form_url_radio
                                    StreamSourceType.OPENSUBSONIC -> R.string.streaming_form_url_server
                                    StreamSourceType.WEBDAV -> R.string.streaming_form_url_webdav
                                    StreamSourceType.FTP -> R.string.streaming_form_host
                                }
                            )
                        )
                    },
                    placeholder = {
                        Text(
                            when (type) {
                                StreamSourceType.RADIO -> "https://stream.example.com/radio.flac"
                                StreamSourceType.OPENSUBSONIC -> "https://music.example.com"
                                StreamSourceType.WEBDAV -> "https://nas.local/webdav/music"
                                StreamSourceType.FTP -> "192.168.1.10"
                            }
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                if (type == StreamSourceType.FTP) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = portStr,
                            onValueChange = { portStr = it.filter { ch -> ch.isDigit() } },
                            label = { Text(stringResource(R.string.streaming_form_port)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.width(100.dp)
                        )
                        OutlinedTextField(
                            value = path,
                            onValueChange = { path = it },
                            label = { Text(stringResource(R.string.streaming_form_path)) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                if (type != StreamSourceType.RADIO) {
                    OutlinedTextField(
                        value = username,
                        onValueChange = {
                            username = it
                            testSuccess = null
                            testError = null
                        },
                        label = {
                            Text(
                                stringResource(
                                    if (type == StreamSourceType.OPENSUBSONIC) {
                                        R.string.streaming_form_username
                                    } else {
                                        R.string.streaming_form_username_optional
                                    }
                                )
                            )
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            password = it
                            testSuccess = null
                            testError = null
                        },
                        label = {
                            Text(
                                stringResource(
                                    if (type == StreamSourceType.OPENSUBSONIC) {
                                        R.string.streaming_form_password
                                    } else {
                                        R.string.streaming_form_password_optional
                                    }
                                )
                            )
                        },
                        singleLine = true,
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showPassword = !showPassword }) {
                                Icon(
                                    if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    stringResource(R.string.streaming_form_show_password),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                OutlinedButton(
                    onClick = {
                        val candidate = buildEntity()
                        isTesting = true
                        testSuccess = null
                        testError = null
                        scope.launch {
                            val res = testSourceConnection(context, type, candidate)
                            isTesting = false
                            res.onSuccess {
                                testSuccess = AppLanguageManager.getString(
                                    context,
                                    R.string.streaming_form_connection_ok
                                )
                            }.onFailure { err ->
                                testError = StreamHttpClients.formatNetworkError(context, err)
                            }
                        }
                    },
                    enabled = isValid && !isTesting,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.streaming_form_testing))
                    } else {
                        Text(stringResource(R.string.streaming_form_test_connection))
                    }
                }

                if (testSuccess != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            Icons.Default.CheckCircle,
                            null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            testSuccess!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                if (testError != null) {
                    Text(
                        testError!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(buildEntity()) },
                enabled = isValid && !isTesting
            ) {
                Text(stringResource(R.string.common_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        }
    )
}

private suspend fun testSourceConnection(
    context: Context,
    type: StreamSourceType,
    entity: StreamSourceEntity
): Result<Unit> = when (type) {
    StreamSourceType.RADIO -> withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(entity.url)
                .header("User-Agent", "HuskPlayer/1.0")
                .header("Range", "bytes=0-1023")
                .get()
                .build()
            StreamHttpClients.apiClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) {
                    throw IOException("HTTP ${resp.code}")
                }
            }
            Unit
        }
    }
    StreamSourceType.OPENSUBSONIC -> OpenSubsonicClient.ping(context, entity)
    StreamSourceType.WEBDAV -> WebDavClient.testConnection(context, entity)
    StreamSourceType.FTP -> FtpClientManager.testConnection(context, entity)
}

@Composable
private fun RadioHistorySubScreen(
    bottomPadding: Dp,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val activeAccent = LocalDynamicAccent.current
    val history by RadioHistoryManager.history.collectAsState()
    var showSavedOnly by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        RadioHistoryManager.refresh(context)
    }
    BackHandler { onBack() }

    val filtered = remember(history, showSavedOnly) {
        if (showSavedOnly) history.filter { it.isSaved } else history
    }
    val hasUnsaved = remember(history) { history.any { !it.isSaved } }
    val locale = remember(context) { AppLanguageManager.effectiveLocale(context) }
    val timeFormatter = remember(locale) {
        java.text.SimpleDateFormat("dd MMM, HH:mm", locale)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
            }
            Text(
                text = stringResource(R.string.radio_history_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = {
                    RadioHistoryManager.clearUnsaved(context)
                    Toast.makeText(
                        context,
                        AppLanguageManager.getString(context, R.string.radio_history_cleared_toast),
                        Toast.LENGTH_SHORT
                    ).show()
                },
                enabled = hasUnsaved
            ) {
                Text(stringResource(R.string.radio_history_clear_unsaved))
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(22.dp)
        ) {
            RadioHistoryFilterTab(
                label = stringResource(R.string.radio_history_tab_all),
                selected = !showSavedOnly,
                accent = activeAccent,
                onClick = { showSavedOnly = false }
            )
            RadioHistoryFilterTab(
                label = stringResource(R.string.radio_history_tab_saved),
                selected = showSavedOnly,
                accent = activeAccent,
                onClick = { showSavedOnly = true }
            )
        }

        HairlineDivider()

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = bottomPadding, start = 32.dp, end = 32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Default.Radio,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f),
                        modifier = Modifier.size(44.dp)
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = stringResource(
                            if (showSavedOnly) R.string.radio_history_empty_saved
                            else R.string.radio_history_empty_all
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding),
                modifier = Modifier.fillMaxSize()
            ) {
                itemsIndexed(filtered, key = { _, item -> item.id }) { idx, entry ->
                    val displayLine = RadioHistoryManager.formatRadioCopyText(entry.artist, entry.title)
                    val metaText = buildList {
                        if (entry.stationName.isNotBlank()) add(entry.stationName)
                        add(timeFormatter.format(java.util.Date(entry.heardAt)))
                    }.joinToString(" • ")

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                RadioHistoryManager.copyTrackToClipboard(context, entry.artist, entry.title)
                            }
                            .padding(start = 20.dp, end = 8.dp, top = 11.dp, bottom = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = displayLine,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = metaText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(
                            onClick = {
                                RadioHistoryManager.copyTrackToClipboard(context, entry.artist, entry.title)
                            }
                        ) {
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = stringResource(R.string.radio_history_copy_action),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                val becomingSaved = !entry.isSaved
                                RadioHistoryManager.toggleSaved(context, entry)
                                Toast.makeText(
                                    context,
                                    AppLanguageManager.getString(
                                        context,
                                        if (becomingSaved) R.string.radio_history_saved_toast
                                        else R.string.radio_history_unsaved_toast
                                    ),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        ) {
                            Icon(
                                if (entry.isSaved) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = null,
                                tint = if (entry.isSaved) Color(0xFFE06C75)
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                    }
                    if (idx < filtered.lastIndex) {
                        HairlineDivider(Modifier.padding(start = 20.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun RadioHistoryFilterTab(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .width(if (selected) 20.dp else 0.dp)
                .height(2.dp)
                .clip(RoundedCornerShape(1.dp))
                .background(if (selected) accent else Color.Transparent)
        )
    }
}
