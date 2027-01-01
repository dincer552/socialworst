package com.dincer552.hattrickssh

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
fun SignerSetupDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var serviceUrl by remember { mutableStateOf(SignerSettings.baseUrl(context)) }
    var adminToken by remember { mutableStateOf(SignerSettings.adminToken(context)) }
    var showServerSettings by remember { mutableStateOf(adminToken.isBlank()) }
    var repositoryUrl by remember { mutableStateOf("") }
    var keyId by remember { mutableStateOf("my-app-store") }
    var packageName by remember { mutableStateOf("") }
    var keyAlias by remember { mutableStateOf("hattrickssh") }
    var keyPassword by remember { mutableStateOf("") }
    var keystoreUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var status by remember { mutableStateOf("GitHub repo linkini yapıştır. Kayıtlı anahtar varsa tek tuşla bağlanır.") }
    var busy by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        keystoreUri = it
        if (it != null) status = "JKS seçildi. İlk kayıt ve repo bağlantısı tek işlemde yapılacak."
    }

    fun applyRepositoryDefaults(value: String) {
        val cleaned = value.trim().trimEnd('/').removeSuffix(".git")
        val lower = cleaned.lowercase()
        when (lower) {
            "https://github.com/dincer552/socialworst", "dincer552/socialworst" -> {
                keyId = "my-app-store"
                packageName = "com.dincer552.hattrickssh"
                keyAlias = "hattrickssh"
            }
            "https://github.com/dincer552/dyssh", "dincer552/dyssh" -> {
                keyId = "dyssh"
                packageName = "com.dincer552.dyssh"
                keyAlias = "hattrickssh"
            }
            "https://github.com/dincer552/instaviewer", "dincer552/instaviewer" -> {
                keyId = "instaviewer"
                packageName = "com.dincer552.instaviewer"
                keyAlias = "hattrickssh"
            }
            "https://github.com/dincer552/klasor", "dincer552/klasor" -> {
                keyId = "klasor"
                packageName = "com.aistudio.klasorum.vzrkqm"
                keyAlias = "upload"
            }
            else -> {
                val parts = cleaned.removePrefix("https://github.com/").removePrefix("http://github.com/")
                    .split("/").filter { it.isNotBlank() }
                if (parts.size == 2) {
                    keyId = parts[1].lowercase()
                        .replace(Regex("[^a-z0-9._-]"), "-")
                        .take(64).let { if (it.length < 2) "${it}-app" else it }
                    packageName = ""
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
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
                        painter = painterResource(R.drawable.ic_key),
                        contentDescription = null,
                        tint = StoreColors.Emerald,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Text("İmzalamaya Bağla", style = MaterialTheme.typography.titleLarge)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "GitHub repo linkini yapıştır. Anahtar VM'de kayıtlıysa JKS istemeden bağlanır.",
                    style = MaterialTheme.typography.bodySmall,
                    color = StoreColors.TextSecondary
                )
                OutlinedTextField(
                    value = repositoryUrl,
                    onValueChange = { repositoryUrl = it; applyRepositoryDefaults(it) },
                    label = { Text("GitHub repo bağlantısı") },
                    placeholder = { Text("https://github.com/kullanici/proje") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    textStyle = MaterialTheme.typography.bodySmall
                )
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = StoreColors.SurfaceElevated,
                    border = BorderStroke(1.dp, StoreColors.Border)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Anahtar profili",
                            style = MaterialTheme.typography.bodySmall,
                            color = StoreColors.TextSecondary
                        )
                        Text(
                            keyId,
                            style = MaterialTheme.typography.labelSmall,
                            color = StoreColors.Emerald
                        )
                    }
                }
                OutlinedButton(
                    onClick = { filePicker.launch(arrayOf("*/*")) },
                    enabled = !busy,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(
                        1.dp,
                        if (keystoreUri != null) StoreColors.Emerald.copy(alpha = 0.6f) else StoreColors.BorderStrong
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (keystoreUri == null) "İLK KAYIT İÇİN JKS SEÇ (GEREKİRSE)"
                        else "JKS SEÇİLDİ • DEĞİŞTİR",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (keystoreUri != null) StoreColors.Emerald else StoreColors.TextPrimary
                    )
                }
                if (keystoreUri != null) {
                    OutlinedTextField(
                        value = packageName,
                        onValueChange = { packageName = it },
                        label = { Text("Android paket adı") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        textStyle = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = keyAlias,
                        onValueChange = { keyAlias = it },
                        label = { Text("JKS alias") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        textStyle = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = keyPassword,
                        onValueChange = { keyPassword = it },
                        label = { Text("JKS / anahtar parolası") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        textStyle = MaterialTheme.typography.bodySmall
                    )
                }
                TextButton(
                    onClick = { showServerSettings = !showServerSettings },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (showServerSettings) "SUNUCU AYARLARINI GİZLE" else "SUNUCU AYARLARI",
                        style = MaterialTheme.typography.labelMedium,
                        color = StoreColors.Sky
                    )
                }
                if (showServerSettings) {
                    OutlinedTextField(
                        value = serviceUrl,
                        onValueChange = { serviceUrl = it },
                        label = { Text("İmza sunucusu") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        textStyle = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = adminToken,
                        onValueChange = { adminToken = it },
                        label = { Text("Yönetici token (bir kez girilir)") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        textStyle = MaterialTheme.typography.bodySmall
                    )
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(11.dp),
                    color = StoreColors.Background.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, StoreColors.Border)
                ) {
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodySmall,
                        color = StoreColors.TextSecondary,
                        modifier = Modifier.padding(11.dp)
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && serviceUrl.startsWith("https://") &&
                    adminToken.isNotBlank() && repositoryUrl.isNotBlank() &&
                    keyId.matches(Regex("[a-z0-9][a-z0-9._-]{1,63}")) &&
                    (keystoreUri == null || (packageName.isNotBlank() && keyAlias.isNotBlank() && keyPassword.isNotBlank())),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = StoreColors.Emerald,
                    contentColor = StoreColors.OnEmerald
                ),
                onClick = {
                    busy = true
                    status = "Repo imzalama sunucusuna bağlanıyor…"
                    scope.launch {
                        try {
                            val result = if (keystoreUri != null) {
                                SignerKeyUploader.upload(
                                    context, serviceUrl, adminToken, keyId, packageName,
                                    repositoryUrl, keyAlias, keyPassword, keystoreUri!!
                                )
                            } else {
                                SignerKeyUploader.registerRepository(
                                    serviceUrl, adminToken, keyId, repositoryUrl
                                )
                            }
                            SignerSettings.save(context, serviceUrl, adminToken)
                            status = "Repo imzalama sistemine bağlandı: $result"
                            keyPassword = ""
                        } catch (error: Exception) {
                            status = error.message ?: "Repo bağlanamadı. İlk kayıt için JKS seç."
                        } finally {
                            busy = false
                        }
                    }
                }
            ) {
                Text(
                    when {
                        busy -> "BAĞLANIYOR…"
                        keystoreUri != null -> "KAYDET VE BAĞLA"
                        else -> "REPOYU BAĞLA"
                    },
                    style = MaterialTheme.typography.labelLarge
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text("KAPAT", color = StoreColors.TextSecondary)
            }
        },
        shape = RoundedCornerShape(22.dp),
        containerColor = StoreColors.Surface,
        titleContentColor = StoreColors.TextPrimary,
        textContentColor = StoreColors.TextPrimary
    )
}
