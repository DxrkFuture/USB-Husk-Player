package com.dxrkfuture.usbhuskplayer.SettingsPages

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dxrkfuture.usbhuskplayer.LocalBottomContentPadding
import com.dxrkfuture.usbhuskplayer.MainActivity
import com.dxrkfuture.usbhuskplayer.R
import com.dxrkfuture.usbhuskplayer.Utils.AppLanguageManager
import com.dxrkfuture.usbhuskplayer.Utils.BackupManager
import com.dxrkfuture.usbhuskplayer.Utils.BackupSummary
import com.dxrkfuture.usbhuskplayer.Utils.PermissionUtils
import com.dxrkfuture.usbhuskplayer.ui.components.HairlineDivider
import com.dxrkfuture.usbhuskplayer.ui.components.HuskSectionLabel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bottomPadding = LocalBottomContentPadding.current

    var localInfo by remember { mutableStateOf<BackupSummary?>(null) }
    var isLoadingInfo by remember { mutableStateOf(true) }
    var isBusy by remember { mutableStateOf(false) }
    var busyMessage by remember { mutableStateOf("") }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var showResetDialog by remember { mutableStateOf(false) }

    suspend fun refreshLocalInfo() {
        isLoadingInfo = true
        localInfo = BackupManager.getLocalBackupInfo(context)
        isLoadingInfo = false
    }

    LaunchedEffect(Unit) {
        refreshLocalInfo()
    }

    val exportZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                isBusy = true
                busyMessage = AppLanguageManager.getString(context, R.string.backup_exporting_zip)
                val result = BackupManager.exportToZipUri(context, uri)
                isBusy = false
                busyMessage = ""
                result.onSuccess { summary ->
                    refreshLocalInfo()
                    Toast.makeText(
                        context,
                        AppLanguageManager.getString(
                            context,
                            R.string.backup_exported_toast,
                            summary.tracksCount,
                            summary.playlistsCount,
                            summary.coversCount
                        ),
                        Toast.LENGTH_LONG
                    ).show()
                }.onFailure { e ->
                    Toast.makeText(
                        context,
                        AppLanguageManager.getString(
                            context,
                            R.string.backup_export_error_toast,
                            e.message ?: ""
                        ),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    val importZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingImportUri = uri
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Text(
                        stringResource(R.string.settings_backup),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !isBusy) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            stringResource(R.string.common_back)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
        ) {
            if (isBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        text = busyMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Spacer(Modifier.height(4.dp))
            HuskSectionLabel(stringResource(R.string.backup_local_section))

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            Icons.Default.Folder,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.backup_folder_title),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                stringResource(R.string.backup_folder_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    HairlineDivider()

                    when {
                        isLoadingInfo -> {
                            Text(
                                stringResource(R.string.backup_checking_folder),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        localInfo != null -> {
                            val info = localInfo!!
                            val dateStr = remember(info.createdAt) {
                                SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault())
                                    .format(Date(info.createdAt))
                            }
                            Text(
                                stringResource(
                                    R.string.backup_updated_at,
                                    dateStr,
                                    formatSize(context, info.totalBytes)
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                stringResource(
                                    R.string.backup_summary_line1,
                                    info.tracksCount,
                                    info.foldersCount,
                                    info.playlistsCount
                                ) + "\n" + stringResource(
                                    R.string.backup_summary_line2,
                                    info.favoritesCount,
                                    info.eqProfilesCount,
                                    info.coversCount
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        !PermissionUtils.checkExternalBackupWritePermissions(context) -> {
                            Text(
                                stringResource(R.string.backup_no_permission),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        else -> {
                            Text(
                                stringResource(R.string.backup_not_created),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    isBusy = true
                                    busyMessage = AppLanguageManager.getString(
                                        context,
                                        R.string.backup_syncing_folder
                                    )
                                    val ok = BackupManager.syncFolderBackup(context)
                                    isBusy = false
                                    busyMessage = ""
                                    refreshLocalInfo()
                                    Toast.makeText(
                                        context,
                                        AppLanguageManager.getString(
                                            context,
                                            if (ok) R.string.backup_sync_success_toast
                                            else R.string.backup_sync_error_toast
                                        ),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            enabled = !isBusy
                        ) {
                            Icon(Icons.Default.Sync, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.backup_sync_now))
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            HuskSectionLabel(stringResource(R.string.backup_zip_section))

            BackupActionRow(
                icon = Icons.Default.UploadFile,
                title = stringResource(R.string.backup_export_zip),
                subtitle = stringResource(R.string.backup_export_zip_subtitle),
                enabled = !isBusy,
                onClick = {
                    val timestamp = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.getDefault())
                        .format(Date())
                    exportZipLauncher.launch("HuskPlayer_backup_$timestamp.zip")
                }
            )
            HairlineDivider(startIndent = 56.dp, endIndent = 20.dp)
            BackupActionRow(
                icon = Icons.Default.Restore,
                title = stringResource(R.string.backup_import_zip),
                subtitle = stringResource(R.string.backup_import_zip_subtitle),
                enabled = !isBusy,
                onClick = {
                    importZipLauncher.launch(
                        arrayOf(
                            "application/zip",
                            "application/x-zip-compressed",
                            "application/x-zip",
                            "application/octet-stream",
                            "*/*"
                        )
                    )
                }
            )

            Spacer(Modifier.height(18.dp))
            HuskSectionLabel(stringResource(R.string.backup_reset_section))

            BackupActionRow(
                icon = Icons.Default.DeleteForever,
                title = stringResource(R.string.backup_reset_settings),
                subtitle = stringResource(R.string.backup_reset_settings_subtitle),
                iconTint = MaterialTheme.colorScheme.error,
                titleColor = MaterialTheme.colorScheme.error,
                enabled = !isBusy,
                onClick = { showResetDialog = true }
            )

            Spacer(Modifier.height(bottomPadding + 24.dp))
        }
    }

    pendingImportUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { if (!isBusy) pendingImportUri = null },
            icon = {
                Icon(
                    Icons.Default.Restore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = { Text(stringResource(R.string.backup_confirm_import_title)) },
            text = { Text(stringResource(R.string.backup_confirm_import_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingImportUri = null
                        scope.launch {
                            isBusy = true
                            busyMessage = AppLanguageManager.getString(context, R.string.backup_importing)
                            val result = BackupManager.importFromZipUri(context, uri)
                            isBusy = false
                            busyMessage = ""
                            result.onSuccess { summary ->
                                refreshLocalInfo()
                                Toast.makeText(
                                    context,
                                    AppLanguageManager.getString(
                                        context,
                                        R.string.backup_import_success_toast,
                                        summary.tracksCount,
                                        summary.playlistsCount
                                    ),
                                    Toast.LENGTH_LONG
                                ).show()
                            }.onFailure { e ->
                                Toast.makeText(
                                    context,
                                    AppLanguageManager.getString(
                                        context,
                                        R.string.backup_import_error_toast,
                                        e.message ?: ""
                                    ),
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                ) {
                    Text(stringResource(R.string.common_restore))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingImportUri = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { if (!isBusy) showResetDialog = false },
            icon = {
                Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text(stringResource(R.string.backup_confirm_reset_title)) },
            text = { Text(stringResource(R.string.backup_confirm_reset_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showResetDialog = false
                        scope.launch {
                            isBusy = true
                            busyMessage = AppLanguageManager.getString(context, R.string.backup_clearing_data)
                            val res = BackupManager.resetAllData(context)
                            isBusy = false
                            busyMessage = ""
                            res.onSuccess {
                                Toast.makeText(
                                    context,
                                    AppLanguageManager.getString(context, R.string.backup_reset_done_toast),
                                    Toast.LENGTH_SHORT
                                ).show()
                                val restartIntent = Intent(context, MainActivity::class.java).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                                }
                                context.startActivity(restartIntent)
                                (context as? Activity)?.finish()
                            }.onFailure { e ->
                                Toast.makeText(
                                    context,
                                    AppLanguageManager.getString(
                                        context,
                                        R.string.backup_reset_error_toast,
                                        e.message ?: ""
                                    ),
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Text(stringResource(R.string.common_reset))
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

@Composable
private fun BackupActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    iconTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon,
            contentDescription = null,
            modifier = Modifier.size(22.dp),
            tint = if (enabled) iconTint else iconTint.copy(alpha = 0.4f)
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = if (enabled) titleColor else titleColor.copy(alpha = 0.4f)
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 0.72f else 0.4f),
                modifier = Modifier.padding(top = 1.dp)
            )
        }
    }
}

private fun formatSize(context: Context, bytes: Long): String = when {
    bytes < 1024L -> context.getString(R.string.common_size_bytes, bytes)
    bytes < 1024L * 1024L -> context.getString(R.string.common_size_kb_decimal, bytes / 1024f)
    else -> context.getString(R.string.common_size_mb_decimal2, bytes / (1024f * 1024f))
}
