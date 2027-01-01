package com.dincer552.hattrickssh

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

@Composable
fun StoreSettingsDialog(
    onOpenSigning: () -> Unit,
    onOpenLogs: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(StoreColors.SurfaceElevated),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_settings),
                        contentDescription = null,
                        tint = StoreColors.Emerald,
                        modifier = Modifier.size(19.dp)
                    )
                }
                Text("Ayarlar", style = MaterialTheme.typography.titleLarge)
            }
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                SettingsOptionRow(
                    iconRes = R.drawable.ic_key,
                    title = "İmzalama Sunucusu",
                    subtitle = "GitHub depolarını imzalama anahtarına bağla",
                    onClick = onOpenSigning
                )
                SettingsOptionRow(
                    iconRes = R.drawable.ic_terminal_log,
                    title = "Sistem Logları",
                    subtitle = "İndirme, kuyruk ve doğrulama tanılama kayıtları",
                    onClick = onOpenLogs
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("KAPAT", color = StoreColors.Emerald)
            }
        },
        shape = RoundedCornerShape(22.dp),
        containerColor = StoreColors.Surface,
        titleContentColor = StoreColors.TextPrimary,
        textContentColor = StoreColors.TextPrimary
    )
}

@Composable
private fun SettingsOptionRow(
    iconRes: Int,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = StoreColors.SurfaceElevated,
        border = BorderStroke(1.dp, StoreColors.Border)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(StoreColors.EmeraldSoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = StoreColors.Emerald,
                    modifier = Modifier.size(19.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = StoreColors.TextPrimary
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = StoreColors.TextSecondary
                )
            }
            Icon(
                painter = painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                tint = StoreColors.TextTertiary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
fun StoreAppDetailsDialogPolished(app: StoreAppListing, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var buildStatus by remember(app.repository) { mutableStateOf<GithubBuildStatus?>(null) }
    var buildLoading by remember(app.repository) { mutableStateOf(true) }
    var buildError by remember(app.repository) { mutableStateOf<String?>(null) }
    var releaseHistory by remember(app.repository) { mutableStateOf<List<StoreReleaseHistory>>(emptyList()) }
    var releaseHistoryLoading by remember(app.repository) { mutableStateOf(true) }
    var refreshStatus by remember(app.repository) { mutableIntStateOf(0) }

    LaunchedEffect(app.repository, refreshStatus) {
        buildLoading = true
        buildError = null
        try {
            do {
                buildStatus = GithubBuildStatusClient.fetchLatest(app.repository)
                if (buildStatus?.isActive == true) delay(12_000)
            } while (buildStatus?.isActive == true)
        } catch (error: Exception) {
            buildError = error.message ?: "GitHub Actions build bilgisi alınamadı."
        } finally {
            buildLoading = false
        }
    }

    LaunchedEffect(app.repository, refreshStatus) {
        releaseHistoryLoading = true
        try {
            releaseHistory = StoreCatalogManager.loadReleaseHistory(app.repository)
        } catch (_: Exception) {
            releaseHistory = emptyList()
        } finally {
            releaseHistoryLoading = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                StoreAppBadgeIcon(
                    packageName = app.packageName,
                    fallbackEmoji = app.icon,
                    containerSize = 48.dp,
                    innerSize = 29.dp,
                    fontSize = 23.sp,
                    context = context
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = app.name,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = app.release?.versionName?.let { if (it.startsWith("v")) it else "v$it" }
                            ?: "Sürüm bekleniyor",
                        style = MaterialTheme.typography.labelSmall,
                        color = StoreColors.Emerald
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = app.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = StoreColors.TextSecondary
                )

                DialogSectionCard(title = "UYGULAMA BİLGİLERİ") {
                    InfoRow("Paket adı", app.packageName, mono = true)
                    InfoRow("GitHub deposu", app.repository, mono = true)
                    InfoRow("Katalog sürümü", app.release?.versionName?.let { "v$it" } ?: "Bilinmiyor", mono = true)
                }

                DialogSectionCard(
                    title = "GITHUB ACTIONS • MAIN",
                    trailingActionLabel = "YENİLE",
                    trailingEnabled = !buildLoading && !releaseHistoryLoading,
                    onTrailingAction = { refreshStatus++ }
                ) {
                    if (buildLoading && buildStatus == null) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(CircleShape),
                            color = StoreColors.Emerald,
                            trackColor = StoreColors.SurfaceMuted
                        )
                        Text(
                            "Aktif build durumu kontrol ediliyor…",
                            style = MaterialTheme.typography.bodySmall,
                            color = StoreColors.TextSecondary
                        )
                    }
                    buildError?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = StoreColors.Error)
                        ExternalLinkPill(
                            label = "GitHub Actions sayfasını aç",
                            onClick = {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/${app.repository}/actions"))
                                )
                            }
                        )
                    }
                    buildStatus?.let { build ->
                        val statusColor = when {
                            build.isActive -> StoreColors.Amber
                            build.conclusion == "success" -> StoreColors.Emerald
                            build.conclusion == "failure" || build.conclusion == "cancelled" -> StoreColors.Error
                            else -> StoreColors.TextSecondary
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(statusColor)
                            )
                            Text(
                                text = build.statusLabel,
                                style = MaterialTheme.typography.titleSmall,
                                color = statusColor
                            )
                        }
                        Text(
                            text = build.workflowName,
                            style = MaterialTheme.typography.bodyMedium,
                            color = StoreColors.TextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Build #${build.id} • ${build.branch} • ${build.event}",
                            style = MaterialTheme.typography.labelSmall,
                            color = StoreColors.TextSecondary
                        )
                        if (build.displayTitle.isNotBlank()) {
                            Text(
                                text = build.displayTitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = StoreColors.TextSecondary
                            )
                        }
                        Text(
                            text = "Başlangıç: ${build.createdAt.replace("T", " ").removeSuffix("Z")} UTC",
                            style = MaterialTheme.typography.labelSmall,
                            color = StoreColors.TextTertiary
                        )
                        if (build.updatedAt != build.createdAt) {
                            Text(
                                text = "Güncelleme: ${build.updatedAt.replace("T", " ").removeSuffix("Z")} UTC",
                                style = MaterialTheme.typography.labelSmall,
                                color = StoreColors.TextTertiary
                            )
                        }
                        build.jobs.filter { it.failedSteps.isNotEmpty() }.forEach { job ->
                            Text(
                                text = "Hatalı görev: ${job.name}",
                                style = MaterialTheme.typography.bodySmall,
                                color = StoreColors.Error,
                                fontWeight = FontWeight.SemiBold
                            )
                            job.failedSteps.forEach { step ->
                                Text(
                                    text = "• $step",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StoreColors.Error
                                )
                            }
                        }
                        if (build.htmlUrl.startsWith("https://github.com/")) {
                            ExternalLinkPill(
                                label = "Build ayrıntılarını GitHub'da aç",
                                onClick = {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(build.htmlUrl)))
                                }
                            )
                        }
                        if (build.isActive) {
                            Text(
                                text = "Build devam ederken durum otomatik yenilenir.",
                                style = MaterialTheme.typography.bodySmall,
                                color = StoreColors.Amber
                            )
                        }
                    }
                    if (!buildLoading && buildStatus == null && buildError == null) {
                        Text(
                            text = "main dalında henüz GitHub Actions build kaydı yok.",
                            style = MaterialTheme.typography.bodySmall,
                            color = StoreColors.TextSecondary
                        )
                    }
                }

                DialogSectionCard(title = "GITHUB RELEASE") {
                    if (app.release != null) {
                        val releaseVersion = app.release.versionName.let { if (it.startsWith("v")) it else "v$it" }
                        InfoRow("Yayınlanan sürüm", releaseVersion, mono = true)
                        InfoRow("Sürüm kodu", app.release.versionCode.toString(), mono = true)
                        ExternalLinkPill(
                            label = "Son release'i GitHub'da aç",
                            onClick = {
                                context.startActivity(
                                    Intent(
                                        Intent.ACTION_VIEW,
                                        Uri.parse("https://github.com/${app.repository}/releases/tag/$releaseVersion")
                                    )
                                )
                            }
                        )
                    } else {
                        Text(
                            "Katalogda yayınlanmış APK release bilgisi bulunamadı.",
                            style = MaterialTheme.typography.bodySmall,
                            color = StoreColors.TextSecondary
                        )
                    }

                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Son sürümler",
                        style = MaterialTheme.typography.titleSmall,
                        color = StoreColors.TextPrimary
                    )
                    if (releaseHistoryLoading) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(CircleShape),
                            color = StoreColors.Emerald,
                            trackColor = StoreColors.SurfaceMuted
                        )
                    } else if (releaseHistory.isEmpty()) {
                        Text(
                            StoreCatalogManager.lastReleaseHistoryError
                                ?: "Bu depoda henüz yayınlanmış sürüm bulunmuyor.",
                            style = MaterialTheme.typography.bodySmall,
                            color = StoreColors.TextSecondary
                        )
                    } else {
                        releaseHistory.take(5).forEach { release ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(StoreColors.Background.copy(alpha = 0.5f))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(
                                    text = "v${release.versionName} • ${release.publishedAt.ifBlank { "Tarih yok" }}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StoreColors.TextPrimary,
                                    fontWeight = FontWeight.Medium
                                )
                                if (release.notes.isNotBlank()) {
                                    Text(
                                        text = release.notes.take(220),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = StoreColors.TextSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("KAPAT", color = StoreColors.Emerald)
            }
        },
        shape = RoundedCornerShape(22.dp),
        containerColor = StoreColors.Surface,
        titleContentColor = StoreColors.TextPrimary,
        textContentColor = StoreColors.TextPrimary
    )
}

@Composable
private fun DialogSectionCard(
    title: String,
    trailingActionLabel: String? = null,
    trailingEnabled: Boolean = true,
    onTrailingAction: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(15.dp),
        color = StoreColors.SurfaceElevated,
        border = BorderStroke(1.dp, StoreColors.Border)
    ) {
        Column(
            modifier = Modifier.padding(13.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = StoreColors.Emerald
                )
                if (trailingActionLabel != null && onTrailingAction != null) {
                    TextButton(
                        onClick = onTrailingAction,
                        enabled = trailingEnabled
                    ) {
                        Text(
                            text = trailingActionLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (trailingEnabled) StoreColors.Sky else StoreColors.TextTertiary
                        )
                    }
                }
            }
            content()
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String, mono: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = StoreColors.TextTertiary
        )
        Text(
            text = value,
            style = if (mono) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodySmall,
            color = StoreColors.TextPrimary,
            fontSize = if (mono) 11.sp else 12.sp
        )
    }
}

@Composable
private fun ExternalLinkPill(label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(11.dp),
        color = StoreColors.EmeraldSoft,
        border = BorderStroke(1.dp, StoreColors.Emerald.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = StoreColors.Emerald
            )
            Spacer(Modifier.width(6.dp))
            Icon(
                painter = painterResource(R.drawable.ic_open_external),
                contentDescription = null,
                tint = StoreColors.Emerald,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

@Composable
fun UpdateTraceDialogPolished(
    json: String,
    onDismiss: () -> Unit,
    onShare: () -> Unit,
    onCopy: () -> Unit,
    onClear: () -> Unit
) {
    val eventCount = StoreUpdateTrace.timelineCount(LocalContext.current)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(StoreColors.EmeraldSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_terminal_log),
                        contentDescription = null,
                        tint = StoreColors.Emerald,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column {
                    Text("Sistem Logları", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "$eventCount tanılama olayı kaydedildi",
                        style = MaterialTheme.typography.labelSmall,
                        color = StoreColors.TextSecondary
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "PAYLAŞ tüm JSON tanılama dosyasını gönderir. Kuyruk, indirme, doğrulama, izin, FileProvider ve yaşam döngüsü olaylarını içerir.",
                    style = MaterialTheme.typography.bodySmall,
                    color = StoreColors.TextSecondary
                )
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFF05090E),
                    border = BorderStroke(1.dp, StoreColors.Border)
                ) {
                    Text(
                        text = json.takeLast(16000),
                        style = MaterialTheme.typography.labelSmall,
                        color = StoreColors.TextPrimary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onCopy) {
                Text("KOPYALA", color = StoreColors.Emerald)
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onShare) {
                    Text("PAYLAŞ", color = StoreColors.Sky)
                }
                TextButton(onClick = onClear) {
                    Text("TEMİZLE", color = StoreColors.Error)
                }
                TextButton(onClick = onDismiss) {
                    Text("KAPAT", color = StoreColors.TextSecondary)
                }
            }
        },
        shape = RoundedCornerShape(22.dp),
        containerColor = StoreColors.Surface,
        titleContentColor = StoreColors.TextPrimary,
        textContentColor = StoreColors.TextPrimary
    )
}
