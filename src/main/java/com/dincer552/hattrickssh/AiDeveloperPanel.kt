package com.dincer552.hattrickssh

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private val AiPanel = Color(0xFF18232E)
private val AiPanelMuted = Color(0xFF98A7B6)
private val AiAssistantBubble = Color(0xFF243341)
private val AiUserBubble = Color(0xFF164B39)

@Composable
fun AiDeveloperPanel(app: StoreAppListing) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val messages = remember(app.id) { mutableStateListOf<AiDeveloperMessage>() }
    var command by remember(app.id) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var connectionRevision by remember { mutableStateOf(0) }
    var connected by remember { mutableStateOf(false) }
    var connectionStatus by remember { mutableStateOf("AI bağlantısı kontrol ediliyor…") }
    var connectionProblem by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(connectionRevision) {
        if (!AiDeveloperSettings.isConfigured(context)) {
            connected = false
            connectionProblem = false
            connectionStatus =
                "Yapılandırılmamış • AI erişim token'ı gerekli. Gateway: ${AiDeveloperSettings.baseUrl(context)}"
        } else {
            connected = false
            connectionProblem = false
            connectionStatus = "AI servisine bağlanılıyor…"
            try {
                val health = AiDeveloperClient.health(context)
                connected = health.optBoolean("ok") && health.optBoolean("provider_configured")
                connectionStatus = if (connected) {
                    val model = health.optString("model", "NVIDIA NIM")
                    if (health.optBoolean("github_read_configured")) {
                        "Gateway bağlı • NVIDIA ayarı mevcut • GitHub salt-okunur bağlı • $model"
                    } else {
                        "Gateway bağlı • NVIDIA ayarı mevcut • GitHub salt-okunur erişimi yapılandırılmadı • $model"
                    }
                } else if (health.optBoolean("ok")) {
                    connectionProblem = true
                    "Gateway yanıt verdi, ancak NVIDIA model ayarı hazır değil."
                } else {
                    connectionProblem = true
                    "AI gateway sağlık kontrolünden geçemedi."
                }
            } catch (error: Exception) {
                connectionProblem = true
                connectionStatus = error.message ?: "AI servisine ulaşılamadı."
            }
        }
    }

    fun sendCommand() {
        val text = command.trim()
        if (text.isBlank() || busy) return
        if (!connected) {
            showSettings = true
            return
        }
        errorText = null
        messages.add(AiDeveloperMessage("user", text))
        command = ""
        busy = true
        scope.launch {
            try {
                val reply = AiDeveloperClient.send(context, app, messages.toList())
                messages.add(AiDeveloperMessage("assistant", reply))
            } catch (error: Exception) {
                errorText = error.message ?: "AI isteği tamamlanamadı."
                connected = false
                connectionProblem = true
                connectionStatus = errorText ?: "AI servisine ulaşılamadı."
            } finally {
                busy = false
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Spacer(Modifier.height(3.dp))
        Text("AI Geliştirici", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Text(
            "Bu uygulamanın GitHub deposuna bağlı yapay zekâ asistanı.",
            color = AiPanelMuted,
            fontSize = 11.sp
        )
        Card(
            colors = CardDefaults.cardColors(containerColor = AiPanel),
            shape = RoundedCornerShape(13.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("AI ASİSTANI", color = AiPanelMuted, fontSize = 10.sp, fontWeight = FontWeight.Medium)
                Text(
                    if (messages.isEmpty()) {
                        "Merhaba! ${app.name} uygulamasının geliştirme asistanıyım. Komutunu yaz; mevcut aşamada sohbet ve teknik yönlendirme sunuyorum."
                    } else {
                        "Sohbet • ${app.repository}"
                    },
                    color = Color.White,
                    fontSize = 13.sp
                )
            }
        }
        messages.takeLast(8).forEach { message ->
            val isUser = message.role == "user"
            Surface(
                color = if (isUser) AiUserBubble else AiAssistantBubble,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        if (isUser) "SEN" else "AI ASİSTANI",
                        color = AiPanelMuted,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(message.content, color = Color.White, fontSize = 12.sp)
                }
            }
        }
        OutlinedTextField(
            value = command,
            onValueChange = { command = it.take(4000) },
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy,
            label = { Text("KOMUTUNU YAZ", fontSize = 10.sp) },
            placeholder = {
                Text("Örnek: Build hatasını bul, düzeltme adımlarını açıkla.", fontSize = 12.sp)
            },
            minLines = 2,
            maxLines = 4,
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp),
            shape = RoundedCornerShape(13.dp)
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            QuickActionChip(
                text = "Log analizi",
                background = Color(0xFFDDF4E8),
                foreground = Color(0xFF187A4B),
                modifier = Modifier.weight(1f)
            ) {
                command = "Bu uygulamanın GitHub Actions build loglarını analiz et. Erişemediğin kaynakları açıkça belirt."
            }
            QuickActionChip(
                text = "Kod düzeltme",
                background = Color(0xFFDCEBFA),
                foreground = Color(0xFF225E91),
                modifier = Modifier.weight(1f)
            ) {
                command = "Bu uygulamadaki hatayı çözmek için gerekli kod değişikliğini ve test adımlarını belirle."
            }
            QuickActionChip(
                text = "Build ve test",
                background = Color(0xFFEDE3F8),
                foreground = Color(0xFF7041A1),
                modifier = Modifier.weight(1f)
            ) {
                command = "Build ve unit test sürecini incele; başarısız adımları ve çözüm planını açıkla."
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        errorText?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 10.sp) }
        Text(
            connectionStatus,
            color = when {
                connected -> Color(0xFF65D99A)
                connectionProblem -> Color(0xFFFF8A80)
                else -> AiPanelMuted
            },
            fontSize = 10.sp
        )
        Button(
            onClick = { sendCommand() },
            enabled = !busy && connected && command.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (busy) "YANIT BEKLENİYOR…" else "AI İLE ANALİZ ET", fontSize = 11.sp)
        }
        OutlinedButton(
            onClick = { showSettings = true },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("AI BAĞLANTI AYARLARI", fontSize = 10.sp)
        }
        Text(
            "Bağlantı yoksa analiz düğmesi devre dışıdır; gateway URL ve erişim token'ını ayarlardan test edin. Kod değiştirme, build başlatma ve yayınlama henüz etkin değildir.",
            color = AiPanelMuted,
            fontSize = 10.sp
        )
    }

    if (showSettings) {
        AiDeveloperSettingsDialog(
            onDismiss = { showSettings = false },
            onSaved = {
                showSettings = false
                connectionRevision++
            }
        )
    }
}

@Composable
private fun QuickActionChip(
    text: String,
    background: Color,
    foreground: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier.clickable(onClick = onClick),
        color = background,
        shape = RoundedCornerShape(50)
    ) {
        Text(
            text,
            color = foreground,
            fontSize = 9.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 7.dp)
        )
    }
}

@Composable
private fun AiDeveloperSettingsDialog(
    onDismiss: () -> Unit,
    onSaved: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(AiDeveloperSettings.baseUrl(context)) }
    var token by remember { mutableStateOf(AiDeveloperSettings.accessToken(context)) }
    var error by remember { mutableStateOf<String?>(null) }
    var testStatus by remember { mutableStateOf<String?>(null) }
    var testPassed by remember { mutableStateOf<Boolean?>(null) }
    var testing by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("AI bağlantı ayarları", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Azure VM üzerindeki AI gateway HTTPS adresini ve erişim token'ını gir. NVIDIA API anahtarı telefona girilmez.",
                    fontSize = 11.sp,
                    color = AiPanelMuted
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = {
                        url = it
                        testStatus = null
                        testPassed = null
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("AI servis HTTPS adresi", fontSize = 11.sp) },
                    placeholder = { Text(AiDeveloperSettings.DEFAULT_BASE_URL, fontSize = 11.sp) },
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp)
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = {
                        token = it
                        testStatus = null
                        testPassed = null
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("AI erişim token'ı", fontSize = 11.sp) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp)
                )
                testStatus?.let {
                    Text(
                        it,
                        color = when (testPassed) {
                            true -> Color(0xFF65D99A)
                            false -> Color(0xFFFF8A80)
                            null -> AiPanelMuted
                        },
                        fontSize = 10.sp
                    )
                }
                error?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 10.sp) }
            }
        },
        confirmButton = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        if (testing) return@OutlinedButton
                        error = null
                        testing = true
                        testStatus = "Gateway bağlantısı test ediliyor…"
                        testPassed = null
                        scope.launch {
                            try {
                                val health = AiDeveloperClient.testConnection(url, token)
                                val providerReady = health.optBoolean("provider_configured")
                                testPassed = health.optBoolean("ok") && providerReady
                                testStatus = when {
                                    testPassed == true ->
                                        "Gateway yanıt verdi • NVIDIA ayarı mevcut${if (health.optBoolean("github_read_configured")) " • GitHub bağlı" else " • GitHub henüz bağlı değil"}."
                                    health.optBoolean("ok") ->
                                        "Gateway yanıt verdi; NVIDIA model ayarı hazır değil."
                                    else -> "Gateway health kontrolü başarısız."
                                }
                            } catch (failure: Exception) {
                                testPassed = false
                                testStatus = failure.message ?: "Gateway bağlantı testi başarısız."
                            } finally {
                                testing = false
                            }
                        }
                    },
                    enabled = !testing && url.isNotBlank() && token.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (testing) "TEST EDİLİYOR…" else "BAĞLANTIYI TEST ET", fontSize = 10.sp)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) { Text("KAPAT", fontSize = 10.sp) }
                    Button(onClick = {
                        try {
                            AiDeveloperSettings.save(context, url, token)
                            onSaved()
                        } catch (failure: Exception) {
                            error = failure.message ?: "AI ayarları kaydedilemedi."
                        }
                    }) {
                        Text("KAYDET", fontSize = 10.sp)
                    }
                }
            }
        },
        containerColor = AiPanel,
        titleContentColor = Color.White,
        textContentColor = Color.White,
        shape = RoundedCornerShape(18.dp)
    )
}
