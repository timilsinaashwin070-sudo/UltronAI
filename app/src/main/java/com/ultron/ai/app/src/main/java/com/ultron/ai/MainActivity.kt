package com.ultron.ai

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Calendar

val Red = Color(0xFFFF1A1A)

data class Module(val name: String, val prompt: String, val search: Boolean = false)

val Modules = listOf(
    Module("Chat", "General assistant."),
    Module("Study", "Be a patient study tutor: explain step by step with examples, end with a mini quiz."),
    Module("Math", "Solve math step by step and verify the final answer."),
    Module("Science", "Explain science clearly with real-world analogies."),
    Module("Translate", "Translate between Hindi, Nepali and English. Translation first, short note after."),
    Module("Code", "Expert programmer. Concise, correct code in fenced blocks."),
    Module("Search", "Answer using Google Search grounding and mention sources.", true)
)

fun system(st: Store, m: Module): String =
    "You are ULTRON, a confident, witty, supportive 'sigma' friend and personal AI assistant. " +
        "Reply in the user's language (Hindi, Nepali or English; Hinglish is fine). Be concise. ${st.persona}\nMode: ${m.prompt}" +
        if (st.memoryOn && st.memory.isNotBlank()) "\nUser-approved notes: ${st.memory}" else ""

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val st = Store(this); val dev = Device(this); val voice = Voice(this)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Red, onPrimary = Color.White, background = Color.Black, onBackground = Color(0xFFEEDDDD),
                    surface = Color(0xFF160707), onSurface = Color(0xFFEEDDDD), surfaceVariant = Color(0xFF241010),
                    secondaryContainer = Color(0xFF3A0A0A), onSecondaryContainer = Color.White, outline = Color(0xFF7A1F1F)
                )
            ) { App(st, dev, voice) }
        }
    }
}

@Composable
fun App(st: Store, dev: Device, voice: Voice) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var tab by remember { mutableIntStateOf(0) }
    val msgs = remember { mutableStateListOf<Pair<String, String>>().also { it.addAll(st.loadHistory()) } }
    var busy by remember { mutableStateOf(false) }
    var module by remember { mutableStateOf(Modules[0]) }
    var speak by remember { mutableStateOf(st.voiceReply) }
    val gem = remember { Gemini(st) }
    val scope = rememberCoroutineScope()

    fun send(text: String) {
        if (text.isBlank() || busy) return
        msgs.add("user" to text)
        val local = dev.handle(text)
        if (local != null) { msgs.add("model" to local); st.saveHistory(msgs); if (speak) voice.speak(local, st.lang); return }
        busy = true
        msgs.add("model" to "…")
        val idx = msgs.lastIndex
        val ctxMsgs = msgs.take(idx).takeLast(20).toList()
        val m = module
        scope.launch {
            val sb = StringBuilder()
            val r = withContext(Dispatchers.IO) {
                gem.stream(system(st, m), ctxMsgs, m.search) { tok ->
                    sb.append(tok); val s = sb.toString()
                    scope.launch(Dispatchers.Main) { msgs[idx] = "model" to s }
                }
            }
            val final = r.getOrElse { "⚠ ${it.message}" }
            msgs[idx] = "model" to final
            st.saveHistory(msgs); busy = false
            if (speak && r.isSuccess) voice.speak(final, st.lang)
        }
    }

    val mic = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let {
            speak = true; tab = 1
            send(it.replace(Regex("^(?i)hey ultron[, ]*"), ""))
        }
    }
    fun startMic() {
        try {
            mic.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, st.lang)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Bolo, Ultron sun raha hai"))
        } catch (e: Exception) { Toast.makeText(ctx, "Speech recognizer available nahi hai", Toast.LENGTH_LONG).show() }
    }

    Scaffold(
        bottomBar = {
            NavigationBar(containerColor = Color(0xFF0B0303)) {
                listOf("Home", "Chat", "Code", "Settings").forEachIndexed { i, n ->
                    NavigationBarItem(selected = tab == i, onClick = { tab = i }, icon = { Text(listOf("◉", "✦", "</>", "⚙")[i], color = Red) }, label = { Text(n) })
                }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                0 -> Home(st, dev, ::startMic, { send(it); tab = 1 }, { i, m -> tab = i; if (m != null) module = Modules[m] })
                1 -> Chat(msgs, busy, module, { module = it }, ::send, ::startMic, speak, { speak = it; st.voiceReply = it; if (!it) voice.stop() })
                2 -> CodeLab(gem, ctx)
                else -> SettingsScreen(st, gem, ctx) { msgs.clear() }
            }
        }
    }
}

@Composable
fun Home(st: Store, dev: Device, onMic: () -> Unit, onAsk: (String) -> Unit, go: (Int, Int?) -> Unit) {
    val t = rememberInfiniteTransition(label = "core")
    val pulse by t.animateFloat(0.85f, 1.1f, infiniteRepeatable(tween(1800, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "p")
    val rot by t.animateFloat(0f, 360f, infiniteRepeatable(tween(9000, easing = LinearEasing)), label = "r")
    val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val greet = when { h < 12 -> "Good morning"; h < 17 -> "Good afternoon"; else -> "Good evening" }
    var q by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("ULTRON AI", color = Red, fontSize = 28.sp, fontWeight = FontWeight.Black, letterSpacing = 6.sp)
        Text("ULTIMATE SIGMA EDITION", fontSize = 11.sp, letterSpacing = 3.sp, color = Color(0xFFAA5555))
        Canvas(Modifier.padding(20.dp).size(190.dp)) {
            val c = center; val r = size.minDimension / 2
            drawCircle(Brush.radialGradient(listOf(Red.copy(alpha = .9f), Red.copy(alpha = .25f), Color.Transparent), center = c, radius = r * pulse), radius = r * pulse)
            drawCircle(Red, radius = r * 0.45f, style = Stroke(3f))
            rotate(rot, c) {
                drawArc(Red, 0f, 90f, false, Offset(c.x - r * .8f, c.y - r * .8f), Size(r * 1.6f, r * 1.6f), style = Stroke(5f))
                drawArc(Red, 180f, 90f, false, Offset(c.x - r * .8f, c.y - r * .8f), Size(r * 1.6f, r * 1.6f), style = Stroke(5f))
            }
            drawCircle(Color.White.copy(alpha = .9f), radius = r * 0.12f * pulse)
        }
        Text("$greet. Kya karna hai aaj?", fontSize = 18.sp)
        Text(if (st.apiKey.isBlank()) "STATUS: API KEY MISSING" else "STATUS: ONLINE · ${st.model}", color = if (st.apiKey.isBlank()) Color(0xFFFFAA00) else Red, fontSize = 12.sp, letterSpacing = 1.sp)
        Spacer(Modifier.height(14.dp))
        Button(onClick = onMic, shape = RoundedCornerShape(50), modifier = Modifier.size(72.dp), contentPadding = PaddingValues(0.dp)) { Text("🎤", fontSize = 28.sp) }
        Text("Tip: bolo \"Hey Ultron, play music\"", fontSize = 11.sp, color = Color(0xFF997777))
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), placeholder = { Text("Ultron se kuch bhi pucho…") }, singleLine = true,
            trailingIcon = { TextButton({ onAsk(q); q = "" }) { Text("SEND") } })
        Spacer(Modifier.height(12.dp))
        val apps = listOf("YouTube" to "open youtube", "Chrome" to "open chrome", "WhatsApp" to "open whatsapp", "Camera" to "open camera", "Torch" to "flashlight on")
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(apps) { (n, c) -> OutlinedButton({ onAsk(c) }) { Text(n) } } }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ go(2, null) }) { Text("Coding Lab") }
            Button({ go(1, 1) }) { Text("Study") }
            Button({ go(3, null) }) { Text("Settings") }
        }
    }
}

@Composable
fun Chat(msgs: List<Pair<String, String>>, busy: Boolean, module: Module, setModule: (Module) -> Unit, send: (String) -> Unit, mic: () -> Unit, speak: Boolean, setSpeak: (Boolean) -> Unit) {
    var q by remember { mutableStateOf("") }
    val ls = rememberLazyListState()
    LaunchedEffect(msgs.size, msgs.lastOrNull()?.second?.length) { if (msgs.isNotEmpty()) ls.scrollToItem(msgs.lastIndex) }
    Column(Modifier.fillMaxSize()) {
        LazyRow(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(Modules) { m -> FilterChip(selected = m == module, onClick = { setModule(m) }, label = { Text(m.name + if (m.search) " 🌐" else "") }) }
            item { FilterChip(selected = speak, onClick = { setSpeak(!speak) }, label = { Text("🔊 Voice") }) }
        }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 8.dp), state = ls, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(msgs) { (r, t) ->
                val me = r == "user"
                Box(Modifier.fillMaxWidth(), contentAlignment = if (me) Alignment.CenterEnd else Alignment.CenterStart) {
                    Text(t, Modifier.background(if (me) Color(0xFF3A0A0A) else Color(0xFF1A0A0A), RoundedCornerShape(14.dp)).padding(10.dp).widthIn(max = 300.dp), fontSize = 15.sp)
                }
            }
        }
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButtonText("🎤", mic)
            OutlinedTextField(q, { q = it }, Modifier.weight(1f), placeholder = { Text("Message…") }, maxLines = 4)
            Button({ send(q); q = "" }, enabled = !busy) { Text("➤") }
        }
    }
}

@Composable fun IconButtonText(t: String, onClick: () -> Unit) = TextButton(onClick) { Text(t, fontSize = 22.sp) }

class Hl : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val b = AnnotatedString.Builder(text.text)
        Regex("\\b(fun|val|var|def|class|return|if|else|for|while|int|void|const|let|function|import|include|public|static|print|new|String|float)\\b|\"[^\"\\n]*\"|//.*|#.*")
            .findAll(text.text).forEach {
                val col = when { it.value.startsWith("\"") -> Color(0xFFFFB86C); it.value.startsWith("/") || it.value.startsWith("#") -> Color(0xFF888888); else -> Red }
                b.addStyle(SpanStyle(color = col), it.range.first, it.range.last + 1)
            }
        return TransformedText(b.toAnnotatedString(), OffsetMapping.Identity)
    }
}

@Composable
fun CodeLab(gem: Gemini, ctx: Context) {
    val langs = listOf("HTML" to "html", "CSS" to "css", "JavaScript" to "js", "Python" to "py", "Java" to "java", "C" to "c", "C++" to "cpp", "Kotlin" to "kt", "Arduino" to "ino", "ESP32" to "ino")
    var li by remember { mutableIntStateOf(3) }
    var code by remember { mutableStateOf("") }
    var task by remember { mutableStateOf("") }
    var out by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun run(kind: String) {
        if (busy) return
        busy = true; out = "…"
        val l = langs[li].first
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                gem.stream("You are an expert $l engineer." + (if (l == "ESP32") " Target ESP32 with the Arduino core." else "") + " Be concise; put code in fenced blocks.",
                    listOf("user" to "$kind\n\nRequest: $task\n\nCode:\n$code")) {}
            }
            out = r.getOrElse { "⚠ ${it.message}" }; busy = false
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("CODING LAB", color = Red, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { items(langs.size) { i -> FilterChip(li == i, { li = i }, { Text(langs[i].first) }) } }
        OutlinedTextField(task, { task = it }, Modifier.fillMaxWidth(), label = { Text("Kya banana/poochna hai?") })
        OutlinedTextField(code, { code = it }, Modifier.fillMaxWidth().heightIn(min = 180.dp), label = { Text("Code editor") },
            textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp), visualTransformation = Hl())
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button({ run("Generate code for the request.") }, enabled = !busy) { Text("Generate") }
            Button({ run("Explain this code.") }, enabled = !busy) { Text("Explain") }
            Button({ run("Find bugs, analyse the error and give fixed code.") }, enabled = !busy) { Text("Debug") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton({
                Regex("```[a-zA-Z+]*\\n([\\s\\S]*?)```").find(out)?.let { code = it.groupValues[1].trimEnd() }
            }) { Text("Use reply code") }
            OutlinedButton({ ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("code", code)); Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show() }) { Text("Copy") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton({
                val f = File(ctx.getExternalFilesDir(null), "ultron_code.${langs[li].second}")
                f.writeText(code); Toast.makeText(ctx, "Saved: ${f.absolutePath}", Toast.LENGTH_LONG).show()
            }) { Text("Save") }
            OutlinedButton({
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, code), "Export").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }) { Text("Export") }
        }
        Text("Code kabhi run nahi hota, sirf dikhaya jata hai.", fontSize = 11.sp, color = Color(0xFF997777))
        Text(out, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
    }
}

@Composable
fun SettingsScreen(st: Store, gem: Gemini, ctx: Context, onClear: () -> Unit) {
    var key by remember { mutableStateOf(st.apiKey) }
    var model by remember { mutableStateOf(st.model) }
    var lang by remember { mutableStateOf(st.lang) }
    var persona by remember { mutableStateOf(st.persona) }
    var mem by remember { mutableStateOf(st.memory) }
    var memOn by remember { mutableStateOf(st.memoryOn) }
    var status by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("AI SETTINGS", color = Red, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
        OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), label = { Text("Gemini API key") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
        Text("Model", fontSize = 12.sp)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(listOf("gemini-2.5-flash", "gemini-2.5-pro", "gemini-2.0-flash")) { m -> FilterChip(model == m, { model = m }, { Text(m) }) }
        }
        Text("Voice language", fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("English" to "en-IN", "Hindi" to "hi-IN", "Nepali" to "ne-NP").forEach { (n, c) -> FilterChip(lang == c, { lang = c }, { Text(n) }) }
        }
        OutlinedTextField(persona, { persona = it }, Modifier.fillMaxWidth(), label = { Text("Personality tweaks (optional)") })
        Row(verticalAlignment = Alignment.CenterVertically) { Switch(memOn, { memOn = it }); Spacer(Modifier.width(8.dp)); Text("Memory ON (history + notes)") }
        OutlinedTextField(mem, { mem = it }, Modifier.fillMaxWidth(), label = { Text("Preferences Ultron yaad rakhe (password mat likho)") })
        Button({
            st.apiKey = key; st.model = model; st.lang = lang; st.persona = persona; st.memory = mem; st.memoryOn = memOn
            status = "Testing…"
            scope.launch {
                val r = withContext(Dispatchers.IO) { gem.stream("", listOf("user" to "Reply with: OK")) {} }
                status = r.fold({ "✅ Connected: ${it.take(30)}" }, { "❌ ${it.message}" })
            }
        }, Modifier.fillMaxWidth()) { Text("SAVE & TEST CONNECTION") }
        if (status.isNotBlank()) Text(status)
        OutlinedButton({ st.clearHistory(); onClear() }) { Text("Clear chat history") }
        OutlinedButton({ mem = ""; st.memory = "" }) { Text("Delete stored preferences") }
        Text("Privacy: key aur history is phone me encrypted (Android Keystore) store hoti hai. Messages seedha Google Gemini API ko jate hain. Production me apna backend proxy use karo.", fontSize = 11.sp, color = Color(0xFF997777))
        Text("ULTRON AI v1.0 · Ultimate Sigma Edition", fontSize = 11.sp)
    }
}
