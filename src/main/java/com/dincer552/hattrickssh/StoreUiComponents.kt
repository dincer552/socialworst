package com.dincer552.hattrickssh

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class StoreFilter(val label: String) {
    ALL("Tümü"),
    UPDATES("Güncelleme"),
    UP_TO_DATE("Güncel"),
    NOT_INSTALLED("Kurulu Değil")
}

@Composable
fun StoreAppBadgeIcon(
    packageName: String,
    fallbackEmoji: String,
    containerSize: Dp = 52.dp,
    innerSize: Dp = 32.dp,
    fontSize: TextUnit = 24.sp,
    context: Context
) {
    val iconBitmap = remember(packageName) {
        try {
            val drawable = context.packageManager.getApplicationIcon(packageName)
            val width = drawable.intrinsicWidth.takeIf { it > 0 }?.coerceAtMost(192) ?: 96
            val height = drawable.intrinsicHeight.takeIf { it > 0 }?.coerceAtMost(192) ?: 96
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, width, height)
            drawable.draw(canvas)
            bitmap.asImageBitmap()
        } catch (_: Exception) {
            null
        }
    }

    Surface(
        modifier = Modifier.size(containerSize),
        shape = RoundedCornerShape(15.dp),
        color = StoreColors.SurfaceElevated,
        border = BorderStroke(1.dp, StoreColors.BorderStrong)
    ) {
        Box(contentAlignment = Alignment.Center) {
            when {
                iconBitmap != null -> Image(
                    bitmap = iconBitmap,
                    contentDescription = "$packageName uygulama simgesi",
                    modifier = Modifier
                        .size(if (innerSize < containerSize - 10.dp) innerSize + 6.dp else innerSize)
                        .clip(RoundedCornerShape(10.dp))
                )
                fallbackEmoji == "zeroclaw-mark" -> Image(
                    painter = painterResource(R.drawable.ic_zeroclaw_mark),
                    contentDescription = "$packageName uygulama simgesi",
                    modifier = Modifier.size(innerSize)
                )
                fallbackEmoji == "teamtophone-mark" -> Image(
                    painter = painterResource(R.drawable.ic_teamtophone_mark),
                    contentDescription = "$packageName uygulama simgesi",
                    modifier = Modifier.size(innerSize)
                )
                else -> Text(fallbackEmoji, fontSize = fontSize)
            }
        }
    }
}

@Composable
fun StoreHeaderBar(
    appCount: Int,
    updateCount: Int,
    loading: Boolean,
    refreshRotation: Float,
    onOpenLogs: () -> Unit,
    onSendVmLogs: () -> Unit,
    onOpenSettings: () -> Unit,
    onRefresh: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(Color(0xFF174E3E), Color(0xFF0D2620))
                        )
                    )
                    .border(1.dp, StoreColors.Emerald.copy(alpha = 0.42f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_store_mark),
                    contentDescription = "My App Store",
                    tint = StoreColors.Emerald,
                    modifier = Modifier.size(21.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "My App Store",
                    style = MaterialTheme.typography.titleLarge,
                    color = StoreColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = when {
                    loading && appCount == 0 -> "Katalog yükleniyor…"
                    updateCount > 0 -> "$appCount uygulama • $updateCount güncelleme"
                    appCount > 0 -> "$appCount uygulama • Tümü güncel"
                    else -> "Kişisel uygulama merkezi"
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (updateCount > 0) StoreColors.Sky else StoreColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            StoreHeaderIconButton(
                iconRes = R.drawable.ic_refresh,
                contentDescription = "Kataloğu yenile",
                enabled = !loading,
                tint = StoreColors.Emerald,
                highlighted = true,
                rotationDegrees = if (loading) refreshRotation else 0f,
                testTag = "refresh_catalog_button",
                onClick = onRefresh
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StoreQuickActionPill(
                iconRes = R.drawable.ic_terminal_log,
                label = "Loglar",
                testTag = "open_logs_button",
                modifier = Modifier.weight(1f),
                onClick = onOpenLogs
            )
            StoreQuickActionPill(
                iconRes = R.drawable.ic_cloud_upload,
                label = "VM",
                testTag = "send_vm_logs_button",
                modifier = Modifier.weight(1f),
                onClick = onSendVmLogs
            )
            StoreQuickActionPill(
                iconRes = R.drawable.ic_settings,
                label = "Ayarlar",
                testTag = "open_settings_button",
                modifier = Modifier.weight(1f),
                onClick = onOpenSettings
            )
        }
    }
}

@Composable
private fun StoreHeaderIconButton(
    iconRes: Int,
    contentDescription: String,
    enabled: Boolean = true,
    tint: Color = StoreColors.TextPrimary,
    highlighted: Boolean = false,
    rotationDegrees: Float = 0f,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .size(48.dp)
            .testTag(testTag),
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(13.dp),
        color = if (highlighted) StoreColors.EmeraldSoft else StoreColors.Surface,
        border = BorderStroke(
            1.dp,
            if (highlighted) StoreColors.Emerald.copy(alpha = 0.4f) else StoreColors.Border
        )
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = contentDescription,
                tint = if (enabled) tint else tint.copy(alpha = 0.45f),
                modifier = Modifier
                    .size(20.dp)
                    .graphicsLayer { rotationZ = rotationDegrees }
            )
        }
    }
}

@Composable
private fun StoreQuickActionPill(
    iconRes: Int,
    label: String,
    testTag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .height(48.dp)
            .testTag(testTag),
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = StoreColors.Surface,
        border = BorderStroke(1.dp, StoreColors.Border)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = StoreColors.TextSecondary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = StoreColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun StoreFilterStrip(
    selected: StoreFilter,
    counts: Map<StoreFilter, Int>,
    onSelect: (StoreFilter) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        StoreFilter.entries.forEach { filter ->
            val isSelected = filter == selected
            val count = counts[filter] ?: 0
            val bgColor by animateColorAsState(
                targetValue = if (isSelected) StoreColors.EmeraldSoft else StoreColors.Surface,
                animationSpec = tween(180),
                label = "filter-bg"
            )
            val borderColor by animateColorAsState(
                targetValue = if (isSelected) StoreColors.Emerald.copy(alpha = 0.6f) else StoreColors.Border,
                animationSpec = tween(180),
                label = "filter-border"
            )
            val textColor by animateColorAsState(
                targetValue = if (isSelected) StoreColors.Emerald else StoreColors.TextSecondary,
                animationSpec = tween(180),
                label = "filter-text"
            )

            Surface(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .height(48.dp)
                    .testTag("filter_${filter.name.lowercase()}"),
                onClick = { onSelect(filter) },
                shape = RoundedCornerShape(12.dp),
                color = bgColor,
                border = BorderStroke(1.dp, borderColor)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = filter.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = textColor,
                        maxLines = 1
                    )
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (isSelected) StoreColors.Emerald.copy(alpha = 0.2f)
                                else StoreColors.SurfaceMuted
                            )
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = count.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isSelected) StoreColors.Emerald else StoreColors.TextSecondary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun StoreNoticeBanner(
    message: String,
    isError: Boolean = true,
    onDismiss: (() -> Unit)? = null
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = if (isError) StoreColors.ErrorSoft else StoreColors.EmeraldSoft,
        border = BorderStroke(
            1.dp,
            (if (isError) StoreColors.Error else StoreColors.Emerald).copy(alpha = 0.35f)
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (isError) StoreColors.Error else StoreColors.Emerald)
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) StoreColors.Error else StoreColors.Emerald,
                modifier = Modifier.weight(1f)
            )
            if (onDismiss != null) {
                Surface(
                    onClick = onDismiss,
                    color = Color.Transparent,
                    shape = CircleShape,
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text(
                        text = "Kapat",
                        style = MaterialTheme.typography.labelSmall,
                        color = StoreColors.TextPrimary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun StoreStatusHeroCard(
    activeAppName: String?,
    downloadPercent: Int,
    queuedCount: Int,
    readyCount: Int,
    updateCount: Int
) {
    val (title, subtitle, accent, softBg, iconRes) = when {
        activeAppName != null -> HeroInfo(
            title = "$activeAppName indiriliyor",
            subtitle = if (queuedCount > 0) "İlerleme: %$downloadPercent • Sırada $queuedCount uygulama" else "İlerleme: %$downloadPercent • Otomatik doğrulanacak",
            accent = StoreColors.Sky,
            softBg = StoreColors.SkySoft,
            iconRes = R.drawable.ic_download
        )
        readyCount > 0 -> HeroInfo(
            title = "$readyCount güncelleme kurulmaya hazır",
            subtitle = "Doğrulanmış paketler sırayla kurulmayı bekliyor",
            accent = StoreColors.Emerald,
            softBg = StoreColors.EmeraldSoft,
            iconRes = R.drawable.ic_check_circle
        )
        updateCount > 0 -> HeroInfo(
            title = "$updateCount yeni sürüm mevcut",
            subtitle = "Aşağıdaki kartlardan tek dokunuşla güncelleme başlatabilirsin",
            accent = StoreColors.Amber,
            softBg = StoreColors.AmberSoft,
            iconRes = R.drawable.ic_download
        )
        else -> return
    }

    val animatedProgress by animateFloatAsState(
        targetValue = (downloadPercent.coerceIn(0, 100) / 100f),
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "hero-progress"
    )

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = softBg.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(18.dp)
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
            }
            if (activeAppName != null) {
                LinearProgressIndicator(
                    progress = { animatedProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(CircleShape),
                    color = accent,
                    trackColor = StoreColors.SurfaceMuted
                )
            }
        }
    }
}

private data class HeroInfo(
    val title: String,
    val subtitle: String,
    val accent: Color,
    val softBg: Color,
    val iconRes: Int
)

@Composable
fun StoreEmptyStateCard(
    title: String,
    description: String,
    onResetFilter: (() -> Unit)? = null
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = StoreColors.Surface,
        border = BorderStroke(1.dp, StoreColors.Border)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(15.dp))
                    .background(StoreColors.SurfaceElevated),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_store_mark),
                    contentDescription = null,
                    tint = StoreColors.TextTertiary,
                    modifier = Modifier.size(26.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = StoreColors.TextPrimary
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = StoreColors.TextSecondary
            )
            if (onResetFilter != null) {
                Spacer(Modifier.height(4.dp))
                Surface(
                    onClick = onResetFilter,
                    shape = RoundedCornerShape(11.dp),
                    color = StoreColors.EmeraldSoft,
                    border = BorderStroke(1.dp, StoreColors.Emerald.copy(alpha = 0.45f)),
                    modifier = Modifier.height(48.dp)
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 18.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "TÜMÜNÜ GÖSTER",
                            style = MaterialTheme.typography.labelMedium,
                            color = StoreColors.Emerald
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun StorePolishedAppCard(
    app: StoreAppListing,
    context: Context,
    packageState: StorePackageState,
    busy: Boolean,
    isUpdating: Boolean,
    isValidating: Boolean,
    isQueued: Boolean,
    queuePosition: Int,
    isReady: Boolean,
    isInstalling: Boolean,
    isFirstReady: Boolean,
    downloadPercent: Int,
    onOpenDetails: () -> Unit,
    onInstall: () -> Unit,
    installStatus: StoreAppInstallStatus? = null,
    errorMessage: String? = null
) {
    val release = app.release
    val effectiveStatus = installStatus ?: when {
        isInstalling -> StoreAppInstallStatus.AWAITING_CONFIRMATION
        isValidating -> StoreAppInstallStatus.VALIDATING
        isUpdating -> StoreAppInstallStatus.DOWNLOADING
        isQueued -> StoreAppInstallStatus.QUEUED
        isReady -> StoreAppInstallStatus.READY_TO_INSTALL
        else -> when (packageState) {
            StorePackageState.NOT_INSTALLED -> StoreAppInstallStatus.NOT_INSTALLED
            StorePackageState.INSTALLED -> StoreAppInstallStatus.INSTALLED
            StorePackageState.UPDATE_AVAILABLE -> StoreAppInstallStatus.UPDATE_AVAILABLE
            StorePackageState.UP_TO_DATE -> StoreAppInstallStatus.UP_TO_DATE
        }
    }

    val (statusLabel, badgeFg, badgeBg) = when (effectiveStatus) {
        StoreAppInstallStatus.UP_TO_DATE ->
            Triple(effectiveStatus.label, StoreColors.Emerald, StoreColors.EmeraldSoft)
        StoreAppInstallStatus.INSTALLED ->
            Triple(effectiveStatus.label, StoreColors.Emerald, StoreColors.EmeraldSoft)
        StoreAppInstallStatus.QUEUED ->
            Triple(
                if (queuePosition > 0) "${effectiveStatus.label} • #$queuePosition" else effectiveStatus.label,
                StoreColors.Amber,
                StoreColors.AmberSoft
            )
        StoreAppInstallStatus.DOWNLOADING ->
            Triple("${effectiveStatus.label} • %$downloadPercent", StoreColors.Sky, StoreColors.SkySoft)
        StoreAppInstallStatus.VALIDATING ->
            Triple("${effectiveStatus.label}…", StoreColors.Sky, StoreColors.SkySoft)
        StoreAppInstallStatus.READY_TO_INSTALL ->
            Triple(effectiveStatus.label, StoreColors.Emerald, StoreColors.EmeraldSoft)
        StoreAppInstallStatus.AWAITING_CONFIRMATION ->
            Triple(effectiveStatus.label, StoreColors.Orange, StoreColors.OrangeSoft)
        StoreAppInstallStatus.INSTALLING ->
            Triple("${effectiveStatus.label}…", StoreColors.Orange, StoreColors.OrangeSoft)
        StoreAppInstallStatus.USER_CANCELLED ->
            Triple(effectiveStatus.label, StoreColors.Amber, StoreColors.AmberSoft)
        StoreAppInstallStatus.DOWNLOAD_FAILED,
        StoreAppInstallStatus.INSTALL_FAILED ->
            Triple(effectiveStatus.label, StoreColors.Error, StoreColors.ErrorSoft)
        StoreAppInstallStatus.UPDATE_AVAILABLE ->
            Triple(effectiveStatus.label, StoreColors.Sky, StoreColors.SkySoft)
        StoreAppInstallStatus.NOT_INSTALLED ->
            if (release == null) Triple("Release bekleniyor", StoreColors.TextSecondary, StoreColors.SurfaceMuted)
            else Triple(effectiveStatus.label, StoreColors.TextSecondary, StoreColors.SurfaceMuted)
    }

    val isErrorState = effectiveStatus == StoreAppInstallStatus.DOWNLOAD_FAILED ||
        effectiveStatus == StoreAppInstallStatus.INSTALL_FAILED
    val isCancelledState = effectiveStatus == StoreAppInstallStatus.USER_CANCELLED
    val isInstallingPhase = effectiveStatus == StoreAppInstallStatus.INSTALLING ||
        effectiveStatus == StoreAppInstallStatus.AWAITING_CONFIRMATION
    val isDownloadingOrValidating = effectiveStatus == StoreAppInstallStatus.DOWNLOADING ||
        effectiveStatus == StoreAppInstallStatus.VALIDATING
    val isHighlighted = isReady || isDownloadingOrValidating || isInstallingPhase ||
        isErrorState || isCancelledState ||
        packageState == StorePackageState.UPDATE_AVAILABLE

    val borderColor = when {
        isErrorState -> StoreColors.Error.copy(alpha = 0.55f)
        isInstallingPhase -> StoreColors.Orange.copy(alpha = 0.55f)
        isReady -> StoreColors.Emerald.copy(alpha = 0.55f)
        isDownloadingOrValidating || packageState == StorePackageState.UPDATE_AVAILABLE ->
            StoreColors.Sky.copy(alpha = 0.48f)
        isCancelledState -> StoreColors.Amber.copy(alpha = 0.48f)
        else -> StoreColors.Border
    }

    val animatedDownloadProgress by animateFloatAsState(
        targetValue = (downloadPercent.coerceIn(0, 100) / 100f),
        animationSpec = tween(durationMillis = 180),
        label = "card-download-progress"
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("app_card_${app.id}"),
        shape = RoundedCornerShape(16.dp),
        color = StoreColors.Surface,
        border = BorderStroke(if (isHighlighted) 1.1.dp else 1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onOpenDetails)
            ) {
                StoreAppBadgeIcon(
                    packageName = app.packageName,
                    fallbackEmoji = app.icon,
                    containerSize = 46.dp,
                    innerSize = 28.dp,
                    fontSize = 21.sp,
                    context = context
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 11.dp, end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = app.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = StoreColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = app.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = StoreColors.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(StoreColors.SurfaceElevated),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_chevron_right),
                        contentDescription = "${app.name} detaylarını aç",
                        tint = StoreColors.TextTertiary,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(7.dp),
                    color = StoreColors.SurfaceElevated,
                    border = BorderStroke(1.dp, StoreColors.Border)
                ) {
                    Text(
                        text = release?.versionName?.let { if (it.startsWith("v")) it else "v$it" } ?: "Sürüm yok",
                        style = MaterialTheme.typography.labelSmall,
                        color = StoreColors.TextSecondary,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        maxLines = 1
                    )
                }
                Text(
                    text = app.packageName,
                    style = MaterialTheme.typography.labelSmall,
                    color = StoreColors.TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = badgeBg
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(badgeFg)
                        )
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = badgeFg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            when {
                effectiveStatus == StoreAppInstallStatus.DOWNLOADING ->
                    LinearProgressIndicator(
                        progress = { animatedDownloadProgress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(CircleShape),
                        color = StoreColors.Sky,
                        trackColor = StoreColors.SurfaceMuted
                    )
                effectiveStatus == StoreAppInstallStatus.VALIDATING ->
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(CircleShape),
                        color = StoreColors.Sky,
                        trackColor = StoreColors.SurfaceMuted
                    )
                isInstallingPhase ->
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(CircleShape),
                        color = StoreColors.Orange,
                        trackColor = StoreColors.SurfaceMuted
                    )
            }

            if (!errorMessage.isNullOrBlank() && (isErrorState || isCancelledState)) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isErrorState) StoreColors.Error else StoreColors.Amber,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (release != null) {
                val canRetryOrStart = isErrorState || isCancelledState ||
                    packageState == StorePackageState.NOT_INSTALLED ||
                    packageState == StorePackageState.UPDATE_AVAILABLE
                val inFlight = effectiveStatus == StoreAppInstallStatus.DOWNLOADING ||
                    effectiveStatus == StoreAppInstallStatus.VALIDATING ||
                    effectiveStatus == StoreAppInstallStatus.QUEUED ||
                    effectiveStatus == StoreAppInstallStatus.AWAITING_CONFIRMATION ||
                    effectiveStatus == StoreAppInstallStatus.INSTALLING
                val buttonEnabled = !busy && !inFlight &&
                    if (isReady && !isCancelledState && !isErrorState) isFirstReady else canRetryOrStart
                val isPrimaryAction = ((isReady && isFirstReady) || canRetryOrStart) && buttonEnabled
                val buttonLabel = when (effectiveStatus) {
                    StoreAppInstallStatus.AWAITING_CONFIRMATION -> "ONAY BEKLENİYOR…"
                    StoreAppInstallStatus.INSTALLING -> "KURULUYOR…"
                    StoreAppInstallStatus.VALIDATING -> "DOĞRULANIYOR…"
                    StoreAppInstallStatus.DOWNLOADING -> "İNDİRİLİYOR • %$downloadPercent"
                    StoreAppInstallStatus.QUEUED -> "SIRADA • #$queuePosition"
                    StoreAppInstallStatus.READY_TO_INSTALL -> "KUR • ${release.versionName}"
                    StoreAppInstallStatus.USER_CANCELLED ->
                        if (isReady) "TEKRAR KUR • ${release.versionName}" else "TEKRAR DENE"
                    StoreAppInstallStatus.INSTALL_FAILED ->
                        if (isReady) "TEKRAR KUR • ${release.versionName}" else "TEKRAR DENE"
                    StoreAppInstallStatus.DOWNLOAD_FAILED -> "TEKRAR İNDİR"
                    StoreAppInstallStatus.NOT_INSTALLED -> "YÜKLE"
                    StoreAppInstallStatus.INSTALLED -> "KURULU"
                    StoreAppInstallStatus.UPDATE_AVAILABLE -> "GÜNCELLE • ${release.versionName}"
                    StoreAppInstallStatus.UP_TO_DATE -> "GÜNCEL"
                }

                val isBlueAction = isPrimaryAction &&
                    packageState == StorePackageState.UPDATE_AVAILABLE && !isReady && !isErrorState && !isCancelledState

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            when {
                                isBlueAction -> StoreColors.Sky
                                isPrimaryAction && isErrorState -> StoreColors.Error
                                isPrimaryAction -> StoreColors.Emerald
                                effectiveStatus == StoreAppInstallStatus.DOWNLOADING -> StoreColors.SkySoft
                                effectiveStatus == StoreAppInstallStatus.VALIDATING -> StoreColors.SkySoft
                                isInstallingPhase -> StoreColors.OrangeSoft
                                else -> StoreColors.SurfaceElevated
                            }
                        )
                        .border(
                            width = 1.dp,
                            color = when {
                                isBlueAction -> StoreColors.Sky
                                isPrimaryAction && isErrorState -> StoreColors.Error
                                isPrimaryAction -> StoreColors.Emerald
                                effectiveStatus == StoreAppInstallStatus.DOWNLOADING ||
                                    effectiveStatus == StoreAppInstallStatus.VALIDATING -> StoreColors.Sky.copy(alpha = 0.45f)
                                isInstallingPhase -> StoreColors.Orange.copy(alpha = 0.48f)
                                else -> StoreColors.BorderStrong
                            },
                            shape = RoundedCornerShape(12.dp)
                        )
                        .clickable(enabled = buttonEnabled, onClick = onInstall)
                        .testTag("install_button_${app.id}"),
                    contentAlignment = Alignment.Center
                ) {
                    if (effectiveStatus == StoreAppInstallStatus.DOWNLOADING) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .fillMaxHeight()
                                .fillMaxWidth(animatedDownloadProgress)
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(StoreColors.Sky.copy(alpha = 0.35f), StoreColors.Sky.copy(alpha = 0.55f))
                                    )
                                )
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier.padding(PaddingValues(horizontal = 12.dp))
                    ) {
                        when {
                            (effectiveStatus == StoreAppInstallStatus.UP_TO_DATE ||
                                effectiveStatus == StoreAppInstallStatus.INSTALLED) && !inFlight ->
                                Icon(
                                    painter = painterResource(R.drawable.ic_check_circle),
                                    contentDescription = null,
                                    tint = StoreColors.Emerald,
                                    modifier = Modifier.size(16.dp)
                                )
                            isPrimaryAction ->
                                Icon(
                                    painter = painterResource(R.drawable.ic_download),
                                    contentDescription = null,
                                    tint = when {
                                        isBlueAction -> StoreColors.OnSky
                                        isErrorState -> Color.White
                                        else -> StoreColors.OnEmerald
                                    },
                                    modifier = Modifier.size(16.dp)
                                )
                        }
                        Text(
                            text = buttonLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = when {
                                isBlueAction -> StoreColors.OnSky
                                isPrimaryAction && isErrorState -> Color.White
                                isPrimaryAction -> StoreColors.OnEmerald
                                isInstallingPhase -> StoreColors.Orange
                                effectiveStatus == StoreAppInstallStatus.DOWNLOADING ||
                                    effectiveStatus == StoreAppInstallStatus.VALIDATING -> StoreColors.Sky
                                effectiveStatus == StoreAppInstallStatus.UP_TO_DATE ||
                                    effectiveStatus == StoreAppInstallStatus.INSTALLED -> StoreColors.Emerald
                                else -> StoreColors.TextPrimary
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
