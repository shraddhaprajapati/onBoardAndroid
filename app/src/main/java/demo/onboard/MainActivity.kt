package demo.onboard

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

@Serializable data class Profile(val full_name: String)
@Serializable data class CaseRow(val id: String, val profile: Profile)
@Serializable data class Finding(val code: String, val severity: String, val message: String, val evidence: String)
@Serializable data class AgentResult(val agent: String, val status: String, val findings: List<Finding>, val attempts: Int, val error: String? = null)
@Serializable data class Recommendation(val decision: String, val confidence: Double, val basis: List<String>)
@Serializable data class Event(val type: String, val actor: String, val payload: JsonObject, val at: String)
@Serializable data class Action(val action: String, val actor: String, val reason: String)
@Serializable data class Run(val id: String, val status: String, val results: List<AgentResult>, val recommendation: Recommendation, val events: List<Event>, val action: Action? = null)
@Serializable data class Decision(val decision: String, val reviewer: String, val reason: String)

val json = Json { ignoreUnknownKeys = true }
const val BASE = "http://10.0.2.2:8000" // host machine as seen from the emulator

suspend fun http(path: String, body: String? = null): String = withContext(Dispatchers.IO) {
    val c = URL(BASE + path).openConnection() as HttpURLConnection
    try {
        c.readTimeout = 30_000
        if (body != null) {
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        if (c.responseCode >= 300) error("HTTP ${c.responseCode}: ${c.errorStream?.reader()?.readText()}")
        c.inputStream.reader().readText()
    } finally { c.disconnect() }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { App() } } }
    }
}

@Composable fun App() {
    val scope = rememberCoroutineScope()
    var cases by remember { mutableStateOf(listOf<CaseRow>()) }
    var run by remember { mutableStateOf<Run?>(null) }
    var exceptionOnly by remember { mutableStateOf(false) }
    var upload by remember { mutableStateOf("") }
    var reviewer by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun call(block: suspend () -> Unit) = scope.launch {
        busy = true; message = ""
        try { block() } catch (e: Exception) { message = e.message ?: "Request failed" }
        busy = false
    }
    suspend fun refresh() { cases = json.decodeFromString(http("/cases")) }
    LaunchedEffect(Unit) { call { refresh() } }

    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Onboarding cases", style = MaterialTheme.typography.headlineSmall)
        Text(if (exceptionOnly) "Human review on exception only" else "Human approval required")
        Switch(exceptionOnly, { exceptionOnly = it })
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
        cases.forEach { c ->
            OutlinedButton({ call {
                run = null
                val mode = if (exceptionOnly) "EXCEPTION_ONLY" else "APPROVAL_REQUIRED"
                run = json.decodeFromString<Run>(http("/cases/${c.id}/runs?mode=$mode", ""))
            } }, Modifier.fillMaxWidth(), enabled = !busy) { Text("Review ${c.id}: ${c.profile.full_name}") }
        }
        OutlinedTextField(upload, { upload = it }, Modifier.fillMaxWidth(), label = { Text("Paste case JSON") }, maxLines = 5)
        Button({ call { http("/cases", upload); upload = ""; refresh() } }, enabled = !busy && upload.isNotBlank()) { Text("Upload case") }

        run?.let { r ->
            HorizontalDivider()
            Text("${r.recommendation.decision} recommended", style = MaterialTheme.typography.headlineSmall)
            Text("Status: ${r.status}. Rule score: ${r.recommendation.confidence}")
            r.recommendation.basis.forEach { Text(it) }
            Text("Agent findings", style = MaterialTheme.typography.titleMedium)
            r.results.forEach { a ->
                Text("${a.agent}: ${a.status}, ${a.attempts} attempt(s), ${a.findings.size} finding(s)")
                a.findings.forEach { Text("  ${it.severity} ${it.message} (${it.evidence})") }
                a.error?.let { Text("  $it") }
            }
            r.action?.let { Text("Executed: ${it.action} by ${it.actor}. ${it.reason}") }
            if (r.status == "AWAITING_APPROVAL") {
                OutlinedTextField(reviewer, { reviewer = it }, label = { Text("Reviewer") })
                OutlinedTextField(reason, { reason = it }, label = { Text("Reason (3+ characters)") })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("APPROVE", "REJECT").forEach { d ->
                        Button({ call {
                            run = json.decodeFromString<Run>(http("/runs/${r.id}/decision",
                                json.encodeToString(Decision(d, reviewer, reason))))
                            reason = ""
                        } }, enabled = !busy && reviewer.isNotBlank() && reason.length >= 3) { Text(d.lowercase().replaceFirstChar { it.uppercase() }) }
                    }
                }
            }
            Text("Execution trace", style = MaterialTheme.typography.titleMedium)
            r.events.forEach { Text("${it.at.drop(11).take(12)} ${it.actor} ${it.type} ${if (it.type == "GATE" || it.type == "AGENT_ERROR") it.payload.toString() else ""}", style = MaterialTheme.typography.bodySmall) }
        }
    }
}
