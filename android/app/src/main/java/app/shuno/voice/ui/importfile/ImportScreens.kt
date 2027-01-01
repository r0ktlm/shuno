package app.shuno.voice.ui.importfile

import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.shuno.voice.jobs.TranscriptionJobService
import app.shuno.voice.ui.components.MatraMode
import app.shuno.voice.ui.components.MatraWave
import app.shuno.voice.ui.components.ShunoAppBar
import app.shuno.voice.ui.components.ShunoDivider
import app.shuno.voice.ui.components.ShunoIcons
import app.shuno.voice.ui.components.ShunoPrimaryButton
import app.shuno.voice.ui.components.ShunoSegmentedControl
import app.shuno.voice.ui.components.ShunoTextButton
import app.shuno.voice.ui.theme.AnekBangla
import app.shuno.voice.ui.theme.LocalShunoColors
import app.shuno.voice.ui.theme.n
import app.shuno.voice.ui.theme.t
import java.util.Locale

/** I1: File chosen screen matching design/screens/I1.png. */
@Composable
fun ImportSetupScreen(
    uris: List<Uri>,
    defaultLanguageMode: String,
    onBack: () -> Unit,
    onStarted: () -> Unit,
) {
    val c = LocalShunoColors.current
    val context = LocalContext.current
    var langMode by remember { mutableStateOf(defaultLanguageMode) }

    val modes = listOf("bn", "smart", "en")
    val labels = listOf("বাংলা", t("স্মার্ট", "Smart"), "English")
    val selectedIdx = modes.indexOf(langMode).coerceAtLeast(0)

    val fileMeta = remember(uris) {
        uris.map { uri ->
            var name = uri.lastPathSegment ?: "audio"
            var sizeBytes = 0L
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val ni = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0) name = cursor.getString(ni) ?: name
                    if (si >= 0) sizeBytes = cursor.getLong(si)
                }
            }
            Triple(uri, name, sizeBytes)
        }
    }

    Column(modifier = Modifier.fillMaxSize().background(c.bg)) {
        ShunoAppBar(title = t("ফাইল থেকে লেখা", "Text from a file"), onBack = onBack)

        fileMeta.forEach { (_, name, sizeBytes) ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Icon(ShunoIcons.AudioEq, contentDescription = null, tint = c.green, modifier = Modifier.size(28.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(name, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (sizeBytes > 0L) {
                        val mb = String.format(Locale.US, "%.1f MB", sizeBytes / (1024.0 * 1024.0))
                        Text(n(mb), fontSize = 14.sp, color = c.soft)
                    }
                }
            }
            ShunoDivider()
        }

        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 22.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(t("ফাইলে কোন ভাষা আছে?", "Which language is in it?"), fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = c.ink)
            ShunoSegmentedControl(options = labels, selectedIndex = selectedIdx, onSelect = { langMode = modes[it] })
        }

        Spacer(Modifier.weight(1f))
        Text(
            text = t("কাজ চলার সময় অন্য অ্যাপ চালাতে পারো।", "You can use other apps while it works."),
            fontSize = 14.sp,
            color = c.soft,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 36.dp, vertical = 16.dp),
        )
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
            ShunoPrimaryButton(
                text = if (fileMeta.size > 1) {
                    t("${n("${fileMeta.size}")}টা ফাইল লেখা শুরু করো", "Start writing (${fileMeta.size} files)")
                } else {
                    t("লেখা শুরু করো", "Start writing")
                },
                onClick = {
                    fileMeta.forEach { (uri, name, _) ->
                        val title = name.substringBeforeLast('.').ifBlank { name }
                        TranscriptionJobService.enqueue(context, uri, title, langMode)
                    }
                    onStarted()
                },
            )
        }
    }
}

/** I2: File in progress screen matching design/screens/I2.png. */
@Composable
fun ImportProgressScreen(
    onBackToHome: () -> Unit,
    onDoneOpenTranscript: (Long) -> Unit,
) {
    val c = LocalShunoColors.current
    val context = LocalContext.current
    val state by TranscriptionJobService.state.collectAsState()

    LaunchedEffect(state.stage, state.transcriptId) {
        if (state.stage == "done" && state.transcriptId != null) {
            onDoneOpenTranscript(state.transcriptId!!)
        }
    }

    val pct = (state.progress * 100).toInt().coerceIn(0, 100)
    Column(modifier = Modifier.fillMaxSize().background(c.bg)) {
        ShunoAppBar(title = state.title.ifEmpty { t("ফাইল থেকে লেখা", "Transcribing") }, onBack = onBackToHome)

        Spacer(Modifier.weight(1f))
        Text(
            text = n("$pct%"),
            fontFamily = AnekBangla,
            fontWeight = FontWeight.SemiBold,
            fontSize = 60.sp,
            color = c.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        MatraWave(
            modifier = Modifier.fillMaxWidth().height(80.dp).padding(vertical = 10.dp),
            mode = MatraMode.PROGRESS,
            progress = state.progress,
            color = c.green,
            strokeWidth = 4.5.dp,
            amplitudeFraction = 0.35f,
        )
        Text(
            text = when (state.stage) {
                "preparing" -> t("অডিও তৈরি হচ্ছে", "Preparing audio")
                "error" -> state.error ?: t("সমস্যা হয়েছে", "Something went wrong")
                else -> t("শুনছি আর লিখছি", "Listening and writing")
            },
            fontWeight = FontWeight.SemiBold,
            fontSize = 16.sp,
            color = if (state.stage == "error") c.red else c.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.weight(1.3f))

        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ShunoPrimaryButton(text = t("পেছনে চলুক", "Keep going in background"), onClick = onBackToHome)
            ShunoTextButton(
                text = t("বাতিল করো", "Cancel"),
                onClick = {
                    TranscriptionJobService.cancel(context)
                    onBackToHome()
                },
            )
        }
    }
}
