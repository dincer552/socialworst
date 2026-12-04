package com.dincer552.hattrickssh

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.widget.Toast
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

private val AiPanel = Color(0xFF18232E)
private val AiPanelMuted = Color(0xFF98A7B6)
private val AiAssistantBubble = Color(0xFF243341)
private val AiUserBubble = Color(0xFF164B39)

@Composable
fun AiDeveloperPanel(app: StoreAppListing) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val messages = remember(app.id) {
        mutableStateListOf<AiDeveloperMessage>().apply {
            addAll(AiDeveloperConversationStore.load(context, app.id))
        }
    }
    val operationHistory = remember(app.id) {
        mutableStateListOf<String>().apply {
            addAll(AiDeveloperConversationStore.loadOperations(context, app.id))
        }
    }
    var command by remember(app.id) { mutableStateOf("") }
    var busy by remember(app.id) { mutableStateOf(false) }
    var operationBusy by remember(app.id) { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showDiffReview by remember(app.id) { mutableStateOf(false) }
    var showWorkflowPicker by remember(app.id) { mutableStateOf(false) }
    var showBuildConfirmation by remember(app.id) { mutableStateOf(false) }
    var showClearChatConfirmation by remember(app.id) { mutableStateOf(false) }
    var connectionRevision by remember { mutableStateOf(0) }
    var taskHistoryRevision by remember { mutableStateOf(0) }
    var taskHistoryLoading by remember(app.id) { mutableStateOf(false) }
    var connected by remember { mutableStateOf(false) }
    var connectionStatus by remember { mutableStateOf("AI bağlantısı kontrol ediliyor…") }
    var connectionProblem by remember { mutableStateOf(false) }
    var errorText by remember(app.id) { mutableStateOf<String?>(null) }
    var operationError by remember(app.id) { mutableStateOf<String?>(null) }
    var buildStatusMessage by remember(app.id) { mutableStateOf<String?>(null) }
    var proposal by remember(app.id) { mutableStateOf<AiDeveloperProposal?>(null) }
    var proposalHistory by remember(app.id) { mutableStateOf<List<AiDeveloperProposal>>(emptyList()) }
    var workflows by remember(app.id) { mutableStateOf<List<AiDeveloperWorkflow>>(emptyList()) }
    var selectedWorkflow by remember(app.id) { mutableStateOf<AiDeveloperWorkflow?>(null) }
    var build by remember(app.id) { mutableStateOf<AiDeveloperBuild?>(null) }
    var buildHistory by remember(app.id) { mutableStateOf<List<AiDeveloperBuild>>(emptyList()) }
    var lastBuildStatus by remember(app.id) { mutableStateOf<GithubBuildStatus?>(null) }

    fun recordOperation(summary: String) {
        operationHistory.add(0, summary)
        while (operationHistory.size > 20) operationHistory.removeAt(operationHistory.lastIndex)
        AiDeveloperConversationStore.saveOperations(context, app.id, operationHistory)
    }

    if (showClearChatConfirmation) {
        AlertDialog(
            onDismissRequest = { showClearChatConfirmation = false },
            title = { Text("Sohbet geçmişi temizlensin mi?") },
            text = {
                Text(
                    "Yalnızca ${app.name} uygulamasına ait cihazdaki şifreli mesaj geçmişi silinir. " +
                        "Diff ve build görev kayıtları korunur."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        AiDeveloperConversationStore.clear(context, app.id)
                        messages.clear()
                        command = ""
                        errorText = null
                        showClearChatConfirmation = false
                        Toast.makeText(context, "Sohbet geçmişi temizlendi", Toast.LENGTH_SHORT).show()
                    },
                    enabled = !busy
                ) {
                    Text("TEMİZLE")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearChatConfirmation = false }) {
                    Text("İPTAL")
                }
            }
        )
    }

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
                        "Gateway bağlı • NVIDIA ayarı mevcut • GitHub erişim ayarı mevcut • $model"
                    } else {
                        "Gateway bağlı • NVIDIA ayarı mevcut • GitHub erişimi yapılandırılmadı • $model"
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

    LaunchedEffect(app.id, messages.size) {
        if (messages.isEmpty()) {
            AiDeveloperConversationStore.clear(context, app.id)
        } else {
            AiDeveloperConversationStore.save(context, app.id, messages)
        }
    }

    LaunchedEffect(app.id, connectionRevision, connected, taskHistoryRevision) {
        if (connected) {
            taskHistoryLoading = true
            try {
                lastBuildStatus = AiDeveloperClient.fetchBuildStatus(context, app)
            } catch (failure: Exception) {
                buildStatusMessage = failure.message ?: "Son Actions build durumu okunamadı."
            }
            try {
                val listedProposals = AiDeveloperClient.listProposals(context, app)
                    .filter { it.appId == app.id && it.repository == app.repository }
                proposalHistory = listedProposals
                val latestProposal = listedProposals.firstOrNull {
                    it.status == "pending" || it.status == "committed"
                }
                if (latestProposal != null) {
                    val detailed = AiDeveloperClient.fetchProposal(context, app, latestProposal)
                    proposal = detailed
                    proposalHistory = listOf(detailed) + proposalHistory.filterNot {
                        it.proposalId == detailed.proposalId
                    }
                }
            } catch (failure: Exception) {
                operationError = failure.message ?: "Önceki proposal geçmişi okunamadı."
            }
            try {
                val listedBuilds = AiDeveloperClient.listBuilds(context, app)
                    .filter { it.repository == app.repository }
                buildHistory = listedBuilds
                val latestBuild = listedBuilds.firstOrNull()
                if (latestBuild != null) {
                    val detailed = AiDeveloperClient.fetchBuild(context, app, latestBuild)
                    build = detailed
                    buildHistory = listOf(detailed) + buildHistory.filterNot {
                        it.taskId == detailed.taskId
                    }
                }
            } catch (failure: Exception) {
                buildStatusMessage = failure.message ?: "Önceki build durumu okunamadı."
            } finally {
                taskHistoryLoading = false
            }
        }
    }

    LaunchedEffect(build?.taskId) {
        var current = build
        while (current != null && current.status !in setOf("completed", "error")) {
            delay(8_000)
            try {
                val updated = AiDeveloperClient.fetchBuild(context, app, current)
                current = updated
                build = updated
                buildHistory = listOf(updated) + buildHistory.filterNot {
                    it.taskId == updated.taskId
                }
                buildStatusMessage = updated.message ?: updated.error
            } catch (failure: Exception) {
                buildStatusMessage = failure.message ?: "Build durumu yenilenemedi."
                break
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

    fun prepareChanges() {
        if (busy || operationBusy || messages.none { it.role == "user" }) return
        operationError = null
        operationBusy = true
        scope.launch {
            try {
                val prepared = AiDeveloperClient.createProposal(context, app, messages.toList())
                if (prepared.appId != app.id || prepared.repository != app.repository) {
                    throw IllegalStateException("Proposal repository seçili uygulamayla eşleşmiyor; işlem durduruldu.")
                }
                proposal = prepared
                proposalHistory = listOf(prepared) + proposalHistory.filterNot {
                    it.proposalId == prepared.proposalId
                }
                showDiffReview = true
                recordOperation("Diff hazırlandı • ${prepared.files.size} dosya • ${prepared.targetBranch}")
            } catch (failure: Exception) {
                operationError = failure.message ?: "Kod değişikliği hazırlanamadı."
            } finally {
                operationBusy = false
            }
        }
    }

    fun approveChanges() {
        val pending = proposal ?: return
        operationError = null
        operationBusy = true
        scope.launch {
            try {
                val committed = AiDeveloperClient.approveProposal(context, app, pending)
                proposal = committed.copy(diff = pending.diff)
                proposalHistory = listOf(committed.copy(diff = pending.diff)) +
                    proposalHistory.filterNot { it.proposalId == committed.proposalId }
                showDiffReview = false
                recordOperation("Onaylandı ve ${committed.targetBranch} branch'ine gönderildi.")
            } catch (failure: Exception) {
                operationError = failure.message ?: "Onaylı değişiklikler GitHub'a gönderilemedi."
            } finally {
                operationBusy = false
            }
        }
    }

    fun rejectChanges() {
        val pending = proposal ?: return
        operationBusy = true
        operationError = null
        scope.launch {
            try {
                AiDeveloperClient.rejectProposal(context, app, pending)
                recordOperation("Diff reddedildi • ${pending.targetBranch}")
                proposalHistory = AiDeveloperClient.listProposals(context, app)
                    .filter { it.appId == app.id && it.repository == app.repository }
                proposal = null
                showDiffReview = false
            } catch (failure: Exception) {
                operationError = failure.message ?: "Diff reddedilemedi."
            } finally {
                operationBusy = false
            }
        }
    }

    fun loadWorkflows() {
        val committed = proposal
        if (committed == null || committed.status != "committed" || operationBusy) return
        operationBusy = true
        operationError = null
        scope.launch {
            try {
                workflows = AiDeveloperClient.listSafeWorkflows(context, app)
                if (workflows.isEmpty()) {
                    operationError = "Bu repository için güvenli ve manuel başlatılabilir workflow bulunamadı."
                } else {
                    showWorkflowPicker = true
                }
            } catch (failure: Exception) {
                operationError = failure.message ?: "Güvenli workflow listesi okunamadı."
            } finally {
                operationBusy = false
            }
        }
    }

    fun dispatchApprovedBuild() {
        val committed = proposal ?: return
        val workflow = selectedWorkflow ?: return
        operationBusy = true
        operationError = null
        scope.launch {
            try {
                val dispatched = AiDeveloperClient.dispatchBuild(
                    context,
                    app,
                    committed,
                    workflow,
                    UUID.randomUUID().toString().replace("-", "")
                )
                if (dispatched.repository != app.repository || dispatched.branch != committed.targetBranch) {
                    throw IllegalStateException("Build repository/branch eşleşmesi doğrulanamadı.")
                }
                build = dispatched
                buildHistory = listOf(dispatched) + buildHistory.filterNot {
                    it.taskId == dispatched.taskId
                }
                showBuildConfirmation = false
                recordOperation("Build başlatıldı • ${workflow.name} • ${committed.targetBranch}")
            } catch (failure: Exception) {
                operationError = failure.message ?: "Onaylı build başlatılamadı."
            } finally {
                operationBusy = false
            }
        }
    }

    fun openBuildTask(task: AiDeveloperBuild) {
        if (task.repository != app.repository) return
        scope.launch {
            taskHistoryLoading = true
            try {
                val detailed = AiDeveloperClient.fetchBuild(context, app, task)
                if (detailed.repository != app.repository) {
                    throw IllegalStateException("Build repository seçili uygulamayla eşleşmiyor.")
                }
                build = detailed
                buildHistory = listOf(detailed) + buildHistory.filterNot {
                    it.taskId == detailed.taskId
                }
            } catch (failure: Exception) {
                buildStatusMessage = failure.message ?: "Build ayrıntısı okunamadı."
            } finally {
                taskHistoryLoading = false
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
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    "REPOSITORY • ${app.repository}",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "Package • ${app.packageName} • Branch • " +
                        (build?.branch ?: proposal?.baseBranch ?: lastBuildStatus?.branch ?: "varsayılan branch"),
                    color = AiPanelMuted,
                    fontSize = 10.sp
                )
                Text(
                    "Son Actions build • " +
                        (build?.let { "${it.workflowName} • ${it.status} ${it.conclusion.orEmpty()}" }
                            ?: lastBuildStatus?.let { "${it.workflowName} • ${it.status} ${it.conclusion.orEmpty()}" }
                            ?: "Henüz build kaydı yok"),
                    color = AiPanelMuted,
                    fontSize = 10.sp
                )
            }
        }
        Card(
            colors = CardDefaults.cardColors(containerColor = AiPanel),
            shape = RoundedCornerShape(13.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                ) {
                    Text("AI ASİSTANI", color = AiPanelMuted, fontSize = 10.sp, fontWeight = FontWeight.Medium)
                    if (messages.isNotEmpty()) {
                        TextButton(
                            onClick = { showClearChatConfirmation = true },
                            enabled = !busy
                        ) {
                            Text("SOHBETİ TEMİZLE", fontSize = 9.sp)
                        }
                    }
                }
                Text(
                    if (messages.isEmpty()) {
                        "Merhaba! ${app.name} için ${app.repository} deposunu inceliyorum. Kod değişiklikleri önce diff olarak hazırlanır; GitHub'a gönderim ve build için ayrı onay gerekir."
                    } else {
                        "Sohbet • ${app.repository} • ${messages.size} ileti"
                    },
                    color = Color.White,
                    fontSize = 13.sp
                )
            }
        }
        messages.takeLast(20).forEach { message ->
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
                    if (!isUser) {
                        TextButton(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                    as? ClipboardManager
                                clipboard?.setPrimaryClip(
                                    ClipData.newPlainText("AI yanıtı", message.content)
                                )
                                Toast.makeText(context, "Yanıt kopyalandı", Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Text("Yanıtı kopyala", fontSize = 10.sp)
                        }
                    }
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
        when {
            proposal?.status == "pending" -> OutlinedButton(
                onClick = { showDiffReview = true },
                enabled = !operationBusy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("HAZIR DIFF'İ İNCELE", fontSize = 11.sp)
            }
            proposal?.status == "committed" -> OutlinedButton(
                onClick = { loadWorkflows() },
                enabled = !operationBusy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("ONAYLI BRANCH İÇİN BUILD SEÇ", fontSize = 11.sp)
            }
            else -> OutlinedButton(
                onClick = { prepareChanges() },
                enabled = connected && !busy && !operationBusy && messages.any { it.role == "user" },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (operationBusy) "DIFF HAZIRLANIYOR…" else "KOD DEĞİŞİKLİĞİ HAZIRLA",
                    fontSize = 11.sp
                )
            }
        }
        if (operationBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
        operationError?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 10.sp) }
        buildStatusMessage?.let { Text(it, color = AiPanelMuted, fontSize = 10.sp) }
        build?.let { currentBuild ->
            Card(
                colors = CardDefaults.cardColors(containerColor = AiPanel),
                shape = RoundedCornerShape(13.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        "BUILD • ${currentBuild.workflowName}",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "${currentBuild.repository} • ${currentBuild.branch} • " +
                            "${currentBuild.status} ${currentBuild.conclusion.orEmpty()}",
                        color = AiPanelMuted,
                        fontSize = 10.sp
                    )
                    currentBuild.message?.let { Text(it, color = AiPanelMuted, fontSize = 10.sp) }
                    currentBuild.error?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 10.sp) }
                    currentBuild.htmlUrl?.let { Text(it, color = Color(0xFF8FC7FF), fontSize = 10.sp) }
                    currentBuild.jobs.forEach { job ->
                        Text(
                            "${job.name} • ${job.status} ${job.conclusion.orEmpty()}",
                            color = if (job.conclusion == "failure") Color(0xFFFF8A80) else Color.White,
                            fontSize = 10.sp
                        )
                        job.failedSteps.forEach { step ->
                            Text("Başarısız adım: $step", color = Color(0xFFFF8A80), fontSize = 10.sp)
                        }
                        job.logError?.let { Text("Log okunamadı: $it", color = Color(0xFFFF8A80), fontSize = 10.sp) }
                        job.logExcerpt?.let { excerpt ->
                            Text(
                                excerpt.takeLast(8_000),
                                color = AiPanelMuted,
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier
                                    .heightIn(max = 220.dp)
                                    .verticalScroll(rememberScrollState())
                            )
                        }
                        if (!job.logsComplete && (job.logExcerpt != null || job.logError != null)) {
                            Text(
                                job.logsNote ?: "Build loglarının tamamı alınamadı.",
                                color = Color(0xFFFFCC80),
                                fontSize = 9.sp
                            )
                        }
                    }
                }
            }
        }
        if (connected || taskHistoryLoading || proposalHistory.isNotEmpty() || buildHistory.isNotEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = AiPanel),
                shape = RoundedCornerShape(13.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        Text(
                            "GÖREV GEÇMİŞİ • ${app.repository}",
                            color = AiPanelMuted,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        )
                        TextButton(
                            onClick = { taskHistoryRevision++ },
                            enabled = !taskHistoryLoading && connected
                        ) {
                            Text("YENİLE", fontSize = 9.sp)
                        }
                    }
                    if (taskHistoryLoading) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    if (proposalHistory.isEmpty() && buildHistory.isEmpty() && !taskHistoryLoading) {
                        Text("Henüz kayıtlı diff veya build görevi yok.", color = AiPanelMuted, fontSize = 10.sp)
                    }
                    proposalHistory
                        .filter { it.appId == app.id && it.repository == app.repository }
                        .take(5)
                        .forEach { item ->
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    "DIFF • ${proposalStatusLabel(item.status)}",
                                    color = if (item.status == "pending") Color(0xFFFFCC80) else Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(item.summary, color = AiPanelMuted, fontSize = 10.sp)
                                Text(
                                    "${item.repository} • ${item.targetBranch}",
                                    color = AiPanelMuted,
                                    fontSize = 9.sp
                                )
                                TextButton(
                                    onClick = {
                                        proposal = item
                                        showDiffReview = true
                                    }
                                ) {
                                    Text("DIFF AYRINTILARI", fontSize = 9.sp)
                                }
                            }
                        }
                    buildHistory
                        .filter { it.repository == app.repository }
                        .take(5)
                        .forEach { item ->
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    "BUILD • ${item.workflowName} • ${buildStatusLabel(item)}",
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "${item.repository} • ${item.branch}",
                                    color = AiPanelMuted,
                                    fontSize = 9.sp
                                )
                                TextButton(onClick = { openBuildTask(item) }) {
                                    Text("BUILD AYRINTILARI", fontSize = 9.sp)
                                }
                            }
                        }
                }
            }
        }
        if (operationHistory.isNotEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = AiPanel),
                shape = RoundedCornerShape(13.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("İŞLEM GEÇMİŞİ • ${app.repository}", color = AiPanelMuted, fontSize = 9.sp)
                    operationHistory.take(5).forEach {
                        Text(it, color = Color.White, fontSize = 10.sp)
                    }
                }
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
            "Repository scope: ${app.repository}. Commit ve build için ayrı kullanıcı onayı gerekir; release/yayın bu panelden başlatılmaz.",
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

    val pendingProposal = proposal
    if (showDiffReview && pendingProposal != null) {
        AlertDialog(
            onDismissRequest = { if (!operationBusy) showDiffReview = false },
            title = { Text("Değişiklik diff'i", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 520.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Text(pendingProposal.summary, color = Color.White, fontSize = 12.sp)
                    Text(
                        "${pendingProposal.repository} • ${pendingProposal.baseBranch} → ${pendingProposal.targetBranch}",
                        color = AiPanelMuted,
                        fontSize = 10.sp
                    )
                    pendingProposal.files.forEach { Text(it, color = Color(0xFF8FC7FF), fontSize = 10.sp) }
                    Text(
                        pendingProposal.diff,
                        color = Color.White,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            },
            confirmButton = {
                if (pendingProposal.status == "pending") {
                    Button(onClick = { approveChanges() }, enabled = !operationBusy) {
                        Text("ONAYLA VE BRANCH'E GÖNDER")
                    }
                } else {
                    TextButton(onClick = { showDiffReview = false }) { Text("KAPAT") }
                }
            },
            dismissButton = {
                Row {
                    if (pendingProposal.status == "pending") {
                        TextButton(onClick = { rejectChanges() }, enabled = !operationBusy) {
                            Text("REDDET")
                        }
                    }
                    TextButton(
                        onClick = { showDiffReview = false },
                        enabled = !operationBusy
                    ) { Text("İPTAL") }
                }
            }
        )
    }

    if (showWorkflowPicker) {
        AlertDialog(
            onDismissRequest = { showWorkflowPicker = false },
            title = { Text("Güvenli Actions workflow'u", fontSize = 17.sp) },
            text = {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 400.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        "${app.repository} • ${proposal?.targetBranch}",
                        color = AiPanelMuted,
                        fontSize = 10.sp
                    )
                    workflows.forEach { workflow ->
                        OutlinedButton(
                            onClick = {
                                selectedWorkflow = workflow
                                showWorkflowPicker = false
                                showBuildConfirmation = true
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("${workflow.name}\n${workflow.path}", fontSize = 10.sp)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showWorkflowPicker = false }) { Text("KAPAT") } }
        )
    }

    if (showBuildConfirmation) {
        val selected = selectedWorkflow
        AlertDialog(
            onDismissRequest = { if (!operationBusy) showBuildConfirmation = false },
            title = { Text("Build'i başlat?", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "GitHub Actions workflow'u çalıştırılacak.\n\n" +
                        "Repository: ${app.repository}\n" +
                        "Branch: ${proposal?.targetBranch}\n" +
                        "Workflow: ${selected?.name}\n\n" +
                        "Bu işlem kodu çalıştırabilir; yalnızca bu build'i açıkça onaylıyorsan devam et.",
                    color = Color.White,
                    fontSize = 12.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = { dispatchApprovedBuild() },
                    enabled = !operationBusy && selected != null
                ) { Text("BUILD'İ ONAYLA") }
            },
            dismissButton = {
                TextButton(
                    onClick = { showBuildConfirmation = false },
                    enabled = !operationBusy
                ) { Text("İPTAL") }
            }
        )
    }
}

private fun proposalStatusLabel(status: String): String = when (status) {
    "pending" -> "Onay bekliyor"
    "committed" -> "Branch'e gönderildi"
    "rejected" -> "Reddedildi"
    "expired" -> "Süresi doldu"
    else -> status
}

private fun buildStatusLabel(build: AiDeveloperBuild): String = when {
    build.status == "completed" && build.conclusion == "success" -> "Başarılı"
    build.status == "completed" -> "Tamamlandı • ${build.conclusion ?: "sonuç yok"}"
    build.status == "error" -> "Hata"
    build.status == "queued" -> "Bekliyor"
    build.status == "in_progress" -> "Çalışıyor"
    else -> build.status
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
