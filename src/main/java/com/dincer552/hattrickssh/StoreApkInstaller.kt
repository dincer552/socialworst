package com.dincer552.hattrickssh

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * Exact app-specific file used by DownloadManager's
 * setDestinationInExternalFilesDir(..., DIRECTORY_DOWNLOADS, filename).
 * Read this local file directly; never open DownloadProvider content:// URIs.
 */
@Throws(IOException::class)
fun storeDownloadFile(context: Context, appId: String, versionCode: Long): File {
    val directory = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        ?: throw IOException("Uygulama indirme klasörüne erişilemiyor.")
    val safeId = appId.replace(Regex("[^A-Za-z0-9._-]"), "_")
    val file = File(directory, "$safeId-$versionCode.apk")
    StoreUpdateTrace.record(context, "download_file", "path_resolved", "Resolved app-private download file",
        extra = mapOf("appId" to appId, "fileName" to file.name,
            "exists" to file.isFile, "sizeBytes" to file.length(),
            "parentExists" to (directory.exists()), "canRead" to file.canRead()))
    return file
}

/** Stages an already downloaded app-private file behind our FileProvider. */
@Throws(IOException::class)
fun createInstallableApkUri(context: Context, source: File): Uri {
    if (!source.isFile || source.length() <= 0L) {
        throw IOException("İndirilen APK dosyası bulunamadı veya boş: ${source.name}")
    }
    return stageInstallableApk(context) { FileInputStream(source) }
}

/**
 * Compatibility path for older saved entries that already point to a
 * readable URI (for example, our own FileProvider URI).
 * New downloads must use the File overload above.
 */
@Throws(IOException::class)
fun createInstallableApkUri(context: Context, source: Uri): Uri =
    stageInstallableApk(context) {
        context.contentResolver.openInputStream(source)
            ?: throw IOException("İndirilen APK okunamadı.")
    }

@Throws(IOException::class)
private fun stageInstallableApk(context: Context, openInput: () -> InputStream): Uri {
    val startedAt = System.currentTimeMillis()
    StoreUpdateTrace.record(context, "file_stage", "copy_started", "Copying APK to private FileProvider cache")
    val directory = File(context.cacheDir, "store-apks")
    if (!directory.exists() && !directory.mkdirs()) {
        val error = IOException("APK önbellek klasörü oluşturulamadı.")
        StoreUpdateTrace.exception(context, "file_stage_directory_error", error)
        throw error
    }
    val target = File.createTempFile("install-", ".apk", directory)
    try {
        openInput().use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        if (!target.isFile || target.length() <= 0L) {
            throw IOException("İndirilen APK boş veya geçersiz.")
        }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", target)
        StoreUpdateTrace.record(context, "file_stage", "copy_success", "APK copied to FileProvider cache",
            extra = mapOf("fileName" to target.name, "sizeBytes" to target.length(),
                "uriScheme" to uri.scheme, "uriAuthority" to uri.authority,
                "durationMs" to (System.currentTimeMillis() - startedAt)))
        return uri
    } catch (error: Exception) {
        target.delete()
        StoreUpdateTrace.exception(context, "file_stage_exception", error,
            mapOf("targetFileName" to target.name, "durationMs" to (System.currentTimeMillis() - startedAt)))
        if (error is IOException) throw error
        throw IOException("APK kurulum için hazırlanamadı: ${error.message ?: error.javaClass.simpleName}", error)
    }
}

fun createApkInstallIntent(uri: Uri): Intent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
    setDataAndType(uri, "application/vnd.android.package-archive")
    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    clipData = android.content.ClipData.newRawUri("APK", uri)
}

/**
 * Parses the APK archive from a real local file and verifies identity:
 * package name, exact catalog version, not older than installed, and
 * matching signing certificates when the package is already on device.
 */
fun validateApkIdentity(
    context: Context,
    source: Uri,
    expectedPackage: String,
    expectedVersionCode: Long
): String? {
    val directory = File(context.cacheDir, "store-apks")
    if (!directory.exists() && !directory.mkdirs()) return "APK doğrulama klasörü oluşturulamadı."
    val temporary = File.createTempFile("verify-", ".apk", directory)
    return try {
        val input = context.contentResolver.openInputStream(source)
            ?: return "İndirilen APK okunamadı."
        input.use { stream -> temporary.outputStream().use { stream.copyTo(it) } }
        validateApkIdentityFromFile(context, temporary, expectedPackage, expectedVersionCode)
    } catch (error: Exception) {
        "APK kimliği doğrulanamadı: ${error.message ?: error.javaClass.simpleName}"
    } finally {
        temporary.delete()
    }
}

/** Validates an already materialized local APK file without creating an extra copy. */
fun validateApkIdentityFromFile(
    context: Context,
    apkFile: File,
    expectedPackage: String,
    expectedVersionCode: Long
): String? {
    if (!apkFile.isFile || apkFile.length() <= 0L) {
        return "İndirilen APK dosyası bulunamadı veya boş."
    }
    return try {
        val archiveFlags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        @Suppress("DEPRECATION")
        val info = if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getPackageArchiveInfo(
                apkFile.absolutePath,
                PackageManager.PackageInfoFlags.of(archiveFlags.toLong())
            )
        } else {
            context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, archiveFlags)
        } ?: return "İndirilen dosya geçerli bir Android APK paketi değil."

        if (info.packageName != expectedPackage) {
            return "Paket adı uyuşmuyor. Beklenen: $expectedPackage, bulunan: ${info.packageName}. Kurulum iptal edildi."
        }

        val actualVersion = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        if (actualVersion != expectedVersionCode) {
            return "APK sürümü uyuşmuyor. Beklenen: $expectedVersionCode, bulunan: $actualVersion. Kurulum iptal edildi."
        }

        val apkSigs = archiveSigningDigests(info)
        if (apkSigs.isEmpty()) {
            StoreUpdateTrace.record(
                context, "apk_validation", "unsigned_apk_rejected",
                "APK has no readable signing certificate",
                extra = mapOf("packageName" to expectedPackage, "versionCode" to actualVersion)
            )
            return "İmza doğrulaması başarısız: APK imzasız veya imza bloğu okunamadı."
        }

        val installedVersion = readInstalledVersionCode(context, expectedPackage)
        if (installedVersion != null && actualVersion < installedVersion) {
            return "Daha eski sürüm yüklenemez. Kurulu: $installedVersion, APK: $actualVersion."
        }

        if (installedVersion != null) {
            val installedSigs = installedSigningDigests(context, expectedPackage)
            if (installedSigs.isNotEmpty()) {
                val match = apkSigs.any { it in installedSigs }
                StoreUpdateTrace.record(
                    context, "apk_validation", if (match) "signature_matched" else "signature_mismatch",
                    if (match) "APK signing certificate matches installed package" else "APK signing certificate mismatch",
                    extra = mapOf(
                        "packageName" to expectedPackage,
                        "installedCertCount" to installedSigs.size,
                        "apkCertCount" to apkSigs.size,
                        "apkCertPrefix" to apkSigs.firstOrNull()?.take(16),
                        "installedCertPrefix" to installedSigs.firstOrNull()?.take(16)
                    )
                )
                if (!match) {
                    return "İmza uyuşmazlığı. Yüklü uygulamanın imzası ile APK imzası farklı. Kurulum iptal edildi."
                }
            }
        }

        null
    } catch (error: Exception) {
        "APK kimliği doğrulanamadı: ${error.message ?: error.javaClass.simpleName}"
    }
}

@Suppress("DEPRECATION")
private fun installedSigningDigests(context: Context, packageName: String): Set<String> = try {
    val flags = if (Build.VERSION.SDK_INT >= 28) {
        PackageManager.GET_SIGNING_CERTIFICATES
    } else {
        PackageManager.GET_SIGNATURES
    }
    val info = if (Build.VERSION.SDK_INT >= 33) {
        context.packageManager.getPackageInfo(
            packageName,
            PackageManager.PackageInfoFlags.of(flags.toLong())
        )
    } else {
        context.packageManager.getPackageInfo(packageName, flags)
    }
    signaturesFromPackageInfo(info).map { sha256Hex(it.toByteArray()) }.toSet()
} catch (_: Exception) {
    emptySet()
}

@Suppress("DEPRECATION")
private fun archiveSigningDigests(info: android.content.pm.PackageInfo): Set<String> =
    signaturesFromPackageInfo(info).map { sha256Hex(it.toByteArray()) }.toSet()

@Suppress("DEPRECATION")
private fun signaturesFromPackageInfo(info: android.content.pm.PackageInfo): List<Signature> {
    if (Build.VERSION.SDK_INT >= 28) {
        val signingInfo = info.signingInfo ?: return emptyList()
        val signers = if (signingInfo.hasMultipleSigners()) {
            signingInfo.apkContentsSigners
        } else {
            signingInfo.signingCertificateHistory
        }
        return signers?.toList().orEmpty()
    }
    return info.signatures?.toList().orEmpty()
}

private fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    return digest.joinToString("") { "%02x".format(it) }
}
