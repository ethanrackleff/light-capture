package dev.rackleff.inbox

import android.Manifest
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.LightQrCodeScanner
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.audio.DefaultLightAudio
import com.thelightphone.sdk.rememberPermissionRequestLauncher
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.ui.*
import com.thelightphone.sdk.ui.LightBarButton.LightIcon as IconButton
import com.thelightphone.sdk.ui.LightBarButton.Text as Label
import com.thelightphone.sdk.ui.LightTextVariant.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val date = DateTimeFormatter.ofPattern("MMM d · h:mm a", Locale.US)
private fun Draft.whenCreated() = date.format(Instant.ofEpochMilli(id).atZone(ZoneId.systemDefault()))

@InitialScreen
class InboxScreen(private val host: SealedLightActivity) : LightScreen<Unit, InboxViewModel>(host) {
    override val viewModelClass = InboxViewModel::class.java
    override fun createViewModel() = InboxViewModel(
        lightContext.filesDir, DefaultLightAudio(host), Speech(lightContext.filesDir, lightContext::readAsset)
    )

    private fun edit(note: Draft? = null) {
        val title = if (note == null) "New note" else "Edit note"
        editText(title, note?.text ?: viewModel.state.unsavedText, submitLabel = "SAVE") { result ->
            if (result is LightTextEditResult.Submitted) {
                if (note == null) viewModel.write(result.text)
                else viewModel.edit(note.id, result.text)
            }
        }
    }

    @Composable override fun Content() {
        val colors by LightThemeController.colors.collectAsState()
        val model = viewModel
        val state = model.state
        val back = { goBack() }
        // Retain the list position across the confirmation and deletion screens.
        val draftScroll = rememberScrollState()
        val permission = rememberPermissionRequestLauncher(Manifest.permission.RECORD_AUDIO)
        LightTheme(colors = colors) {
            Column(Modifier.fillMaxSize().background(LightThemeTokens.colors.background)) {
                when {
                    state.busy != null -> Centered { LightText(state.busy, Copy) }
                    state.message != null -> LightFullscreenModal(state.message, model::dismiss)
                    state.view == View.SCAN -> LightQrCodeScanner(
                        onScanned = model::pair, onBack = back, title = "Scan setup code"
                    )
                    else -> {
                        val title = when (state.view) {
                            View.HOME -> "Capture"
                            View.RECORD -> "Recording"
                            View.SAVED -> "Drafts"
                            View.REVIEW -> "Note"
                            View.SETTINGS -> "Notion"
                            View.REMOVE -> "Delete draft"
                            View.RESEND -> "Confirm send"
                            View.FORGET -> "Disconnect"
                            else -> "Capture"
                        }
                        LightTopBar(
                            leftButton = when (state.view) {
                                View.RECORD, View.HOME, View.SENT -> null
                                else -> IconButton(LightIcons.BACK, back)
                            },
                            center = LightTopBarCenter.Text(title),
                            rightButton = if (state.view == View.HOME)
                                IconButton(LightIcons.SETTINGS, model::settings, "Notion settings") else null
                        )
                        key(state.view) {
                            when (state.view) {
                                View.HOME -> {
                                    Row(Modifier.weight(1f).fillMaxWidth()) {
                                        CaptureAction(LightIcons.MICROPHONE, "Record a voice note") {
                                            model.record { permission?.launch() }
                                        }
                                        CaptureAction(LightIcons.COMPOSE_MESSAGE, "Write a note") {
                                            edit()
                                        }
                                    }
                                    val action = if (state.drafts.isEmpty() && !state.connected) {
                                        Label("CONNECT NOTION", onClick = model::settings)
                                    } else {
                                        Label("DRAFTS  " + state.drafts.size, onClick = model::saved)
                                    }
                                    LightBottomBar(listOf(action))
                                }
                                View.RECORD -> {
                                    Centered(Modifier.keepScreenOn().lightClickable { model.stop() }) {
                                        LightText("%d:%02d".format(Locale.US, state.seconds / 60, state.seconds % 60),
                                            Title, monospace = true)
                                        Spacer(Modifier.height(1f.gridUnitsAsDp()))
                                        LightIcon(LightIcons.STOP, size = 3f)
                                        LightText("Tap to stop", Copy)
                                        LightText("English  ·  3 min", Detail, lighten = true)
                                    }
                                }
                                View.REVIEW -> state.selected?.let { note ->
                                    ScrollBody {
                                        LightText(note.whenCreated(), Detail, lighten = true)
                                        if (note.uncertain) LightText("Check Notion before resending", Detail, underline = true)
                                        LightText(note.text, Copy,
                                            Modifier.fillMaxWidth().lightClickable(onClickLabel = "Edit note") { edit(note) }
                                                .padding(vertical = 0.7f.gridUnitsAsDp()))
                                    }
                                    val main = when {
                                        !state.connected -> Label("CONNECT", onClick = model::settings)
                                        else -> Label("SEND", onClick = model::send)
                                    }
                                    LightBottomBar(listOf(
                                        IconButton(LightIcons.TRASH, { model.askRemove(note) }, "Delete draft"),
                                        main,
                                        null
                                    ))
                                }
                                View.SAVED -> {
                                    val rows = state.draftRows
                                    LightScrollView(
                                        Modifier.weight(1f).fillMaxWidth().padding(start = 1f.gridUnitsAsDp(), top = 1f.gridUnitsAsDp()),
                                        scrollState = draftScroll
                                    ) {
                                        if (rows.isEmpty()) LightText("No drafts", Copy)
                                        for (note in rows) {
                                            key(note.id) {
                                                DraftRow(note, state,
                                                    onOpen = { model.review(note) },
                                                    onRemove = { model.askRemove(note) },
                                                    onSend = { model.quickSend(note) })
                                            }
                                        }
                                    }
                                    if (rows.isNotEmpty()) {
                                        val action = when {
                                            state.sending -> Label("Sending…", onClick = null)
                                            state.editingDrafts -> Label("Done", onClick = model::toggleDraftEdit)
                                            else -> Label("Edit", onClick = model::toggleDraftEdit)
                                        }
                                        LightBottomBar(listOf(action))
                                    }
                                }
                                View.SETTINGS -> {
                                    ScrollBody {
                                        LightText(if (state.connected) "Page connected" else "Connect a page", Heading)
                                        Spacer(Modifier.height(0.9f.gridUnitsAsDp()))
                                        LightText("Send shares your note and its time with Notion. Audio stays on this phone.", Copy)
                                        Spacer(Modifier.height(0.8f.gridUnitsAsDp()))
                                        LightText(if (state.connected) "Page and key saved on this phone" else
                                            "Open Capture Setup on your computer, then scan the code.", Detail, lighten = true)
                                        if (state.connected) {
                                            LightText("Disconnect", Copy, Modifier.fillMaxWidth().lightClickable { model.askForget() }
                                                .padding(vertical = 1f.gridUnitsAsDp()))
                                        }
                                    }
                                    LightBottomBar(listOf(Label(if (state.connected) "REPLACE" else "SCAN CODE",
                                        onClick = model::scan)))
                                }
                                View.REMOVE -> state.selected?.let { note ->
                                    Centered {
                                        LightText(note.text, Copy, align = TextAlign.Center,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        LightText(note.whenCreated(), Detail, lighten = true)
                                        Spacer(Modifier.height(1f.gridUnitsAsDp()))
                                        LightText("Delete this draft from your phone?", Copy, align = TextAlign.Center)
                                    }
                                    LightBottomBar(listOf(Label("CANCEL", onClick = back), Label("DELETE", onClick = model::remove)))
                                }
                                View.FORGET -> Confirm("Disconnect this page? Your drafts will stay here.",
                                    "REMOVE", back, model::forget)
                                View.RESEND -> Confirm("Did you check Notion? Sending again may create a duplicate.",
                                    "RESEND", back, model::send)
                                View.SENT -> {
                                    Centered {
                                        LightIcon(LightIcons.ACCEPT, size = 3.5f)
                                        LightText("Sent to Notion", Heading)
                                    }
                                    LightBottomBar(listOf(Label("DONE", onClick = back)))
                                }
                                View.SCAN -> Unit
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun RowScope.CaptureAction(
    icon: LightIconConfiguration, action: String, onClick: () -> Unit
) {
    Box(
        Modifier.weight(1f).fillMaxHeight().lightClickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        LightIcon(icon, size = 3.5f, contentDescription = action)
    }
}

@Composable private fun DraftRow(
    note: Draft, state: State, onOpen: () -> Unit, onRemove: () -> Unit, onSend: () -> Unit
) {
    val editing = state.editingDrafts
    val pending = note in state.pendingSends
    val sent = note in state.sentInEdit
    val time = note.whenCreated()
    val target = Modifier.size(4f.gridUnitsAsDp())
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (editing) {
            if (pending || sent) Spacer(target) else {
                Box(target.lightClickable(enabled = !state.sending, role = Role.Button, onClick = onRemove),
                    contentAlignment = Alignment.Center) {
                    LightIcon(LightIcons.DELETE, Modifier.alpha(if (state.sending) 0.4f else 1f),
                        contentDescription = "Delete draft from $time")
                }
            }
        }
        val open = if (editing) Modifier else Modifier.lightClickable(onClick = onOpen)
        Column(Modifier.weight(1f).then(open).padding(vertical = 0.65f.gridUnitsAsDp())) {
            LightText(note.text, Copy, lighten = sent, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val detail = if (note.uncertain && !sent && !pending) "Check Notion · $time" else time
            LightText(detail, Detail, lighten = true, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (editing) {
            val enabled = !pending && !sent && !(note.uncertain && state.sending)
            val button = if (enabled) target.lightClickable(role = Role.Button, onClick = onSend) else target
            Box(button, contentAlignment = Alignment.Center) {
                when {
                    sent -> LightText("Sent", Detail)
                    pending -> LightIcon(LightIcons.ELLIPSES, contentDescription = "Sending draft from $time")
                    // The SDK's ARROW_RIGHT is a chevron. Rotate its full arrow to point right.
                    else -> LightIcon(LightIcons.ARROW_DOWN, Modifier.rotate(-90f).alpha(if (enabled) 1f else 0.4f),
                        size = 3.5f, contentDescription = "Send draft from $time to Notion")
                }
            }
        }
    }
}

@Composable private fun ColumnScope.Centered(
    modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit
) {
    Column(Modifier.weight(1f).fillMaxWidth().then(modifier).padding(horizontal = 1f.gridUnitsAsDp()),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
        content = content)
}

@Composable private fun ColumnScope.ScrollBody(content: @Composable ColumnScope.() -> Unit) {
    LightScrollView(Modifier.weight(1f).fillMaxWidth().padding(start = 1f.gridUnitsAsDp(), top = 1f.gridUnitsAsDp()),
        content = content)
}

@Composable private fun ColumnScope.Confirm(prompt: String, action: String, back: () -> Unit, confirm: () -> Unit) {
    Centered { LightText(prompt, Copy, align = TextAlign.Center) }
    LightBottomBar(listOf(Label("CANCEL", onClick = back), Label(action, onClick = confirm)))
}
