package mii

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.selectAll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job

/** The light moss greens of the logo, the same as in web/mii.css. */
object Moss {
    val page = Color(0xFFFAFCF7)
    val side = Color(0xFFF1F6EC)
    val on = Color(0xFFD6EAC9)
    val pill = Color(0xFFE6EBE1)
    val strong = Color(0xFF3D7A43)
    val ink = Color(0xFF263024)
    val quiet = Color(0xFF5A6656)
    val line = Color(0xFFE0E8DA)
    val faint = Color(0xFFECF1E7)
}

@Composable
fun Say(
    text: String, modifier: Modifier = Modifier, size: TextUnit = 16.sp, color: Color = Moss.ink, bold: Boolean = false,
    align: TextAlign = TextAlign.Start, lines: Int = Int.MAX_VALUE,
) = BasicText(
    text, modifier,
    TextStyle(color, size, if (bold) FontWeight.SemiBold else FontWeight.Normal, textAlign = align, lineHeight = size * 1.3f, fontFeatureSettings = "tnum"),
    maxLines = lines, overflow = TextOverflow.Ellipsis,
)

@Composable
fun Note(text: String, modifier: Modifier = Modifier) = Say(text, modifier, 13.sp, Moss.quiet)

/** The line of someone's name for a page or a part of it, which a screen reader can jump to. */
@Composable
fun Heading(text: String, modifier: Modifier = Modifier, size: TextUnit = 16.sp) = Say(text, modifier.semantics { heading() }, size, bold = true)

private val round = RoundedCornerShape(22.dp)

/** [on] is only given when it is one of several to choose from. */
@Composable
fun Pill(text: String, modifier: Modifier = Modifier, on: Boolean? = null, strong: Boolean = false, label: String? = null, more: String? = null, enabled: Boolean = true, action: () -> Unit) {
    val back = if (strong) Moss.strong else if (on == true) Moss.on else Moss.pill
    Row(
        modifier.alpha(if (enabled) 1f else .45f).clip(round).background(back)
            .then(if (on == null) Modifier.clickable(enabled, role = Role.Button, onClick = action) else Modifier.selectable(on, enabled, role = Role.Button, onClick = action))
            .then(if (label == null) Modifier else Modifier.semantics { contentDescription = label })
            .sizeIn(minWidth = 44.dp, minHeight = 44.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        Say(text, color = if (strong) Color.White else Moss.ink, bold = strong || on == true, lines = 1)
        if (more != null) Note(more)
    }
}

@Composable
fun Link(text: String, modifier: Modifier = Modifier, color: Color = Moss.strong, label: String? = null, action: () -> Unit) =
    Box(
        modifier.clip(round).clickable(role = Role.Button, onClick = action)
            .then(if (label == null) Modifier else Modifier.semantics { contentDescription = label })
            .heightIn(min = 44.dp).padding(horizontal = 8.dp),
        Alignment.Center,
    ) { Say(text, color = color, bold = true) }

/** The one thing a form is for. A second tap while the first is still at work does nothing. */
@Composable
fun Submit(text: String, app: App, action: suspend () -> Unit) {
    var running by remember { mutableStateOf<Job?>(null) }
    Pill(text, Modifier.fillMaxWidth(), strong = true) { if (running?.isActive != true) running = app.act(action) }
}

/** What was typed. */
val TextFieldState.value: String get() = text.toString()

@Composable
fun Field(
    label: String, value: TextFieldState, modifier: Modifier = Modifier, hint: String = "",
    keyboard: KeyboardType = KeyboardType.Text, last: Boolean = false, focus: Boolean = false,
    /** Typing replaces what is there. */
    replace: Boolean = false, enabled: Boolean = true, most: Int? = null,
) = Column(modifier, Arrangement.spacedBy(4.dp)) {
    Note(label, Modifier.clearAndSetSemantics {})
    Bare(label, value, Modifier.fillMaxWidth(), hint, keyboard, focus, last, replace, enabled, most)
}

/** A field whose [label] is only for a screen reader, because what it is for stands next to it. */
@Composable
internal fun Bare(
    label: String, value: TextFieldState, modifier: Modifier, hint: String = "", keyboard: KeyboardType = KeyboardType.Text, focus: Boolean = false,
    last: Boolean = false, replace: Boolean = false, enabled: Boolean = true, most: Int? = null,
) {
    val here = remember { FocusRequester() }
    val touch = remember { MutableInteractionSource() }
    val focused by touch.collectIsFocusedAsState()
    if (replace) LaunchedEffect(focused) { if (focused) { withFrameNanos {}; value.edit { selectAll() } } }
    BasicTextField(
        value, modifier.focusRequester(here).semantics { contentDescription = label },
        enabled = enabled, inputTransformation = most?.let { InputTransformation.maxLength(it) }, interactionSource = touch, textStyle = TextStyle(if (enabled) Moss.ink else Moss.quiet, 16.sp), lineLimits = TextFieldLineLimits.SingleLine, cursorBrush = SolidColor(Moss.strong),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = if (last) ImeAction.Done else ImeAction.Next),
        decorator = { input ->
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (enabled) Color.White else Moss.side).border(1.dp, Moss.line, RoundedCornerShape(12.dp))
                    .heightIn(min = 44.dp).padding(horizontal = 12.dp, vertical = 10.dp),
                Alignment.CenterStart,
            ) {
                if (value.text.isEmpty()) Say(hint, color = Moss.quiet.copy(alpha = .7f), lines = 1)
                input()
            }
        },
    )
    if (focus) LaunchedEffect(Unit) { here.requestFocus() }
}

/** Something that most people do not need, behind its [label] until someone taps it. */
@Composable
internal fun Fold(label: String, open: Boolean, change: (Boolean) -> Unit, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button) { change(!open) }.semantics { stateDescription = if (open) "Open" else "Closed" }.heightIn(min = 44.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Say(label, Modifier.weight(1f), color = Moss.strong, bold = true)
        Say(if (open) "−" else "+", Modifier.clearAndSetSemantics {}, 20.sp, Moss.strong)
    }
    if (open) content()
}

@Composable
internal fun Fold(label: String, first: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    var open by remember { mutableStateOf(first) }
    Fold(label, open, { open = it }, content)
}

@Composable
internal fun Tabs(names: List<String>, now: String, choose: (String) -> Unit) = Column {
    Row(horizontalArrangement = Arrangement.spacedBy(if (names.size > 4) 13.dp else 20.dp)) {
        for (name in names) Box(
            Modifier.selectable(name == now, role = Role.Tab) { choose(name) }.heightIn(min = 44.dp)
                .drawBehind { if (name == now) drawLine(Moss.strong, Offset(0f, size.height), Offset(size.width, size.height), 2.dp.toPx()) },
            Alignment.Center,
        ) { Say(name, size = 15.sp, color = if (name == now) Moss.ink else Moss.quiet, bold = name == now, lines = 1) }
    }
    Line()
}

@Composable
fun Line(color: Color = Moss.line) = Box(Modifier.fillMaxWidth().height(1.dp).background(color))

/**
 * Round keys for a PIN of 4 digits. An input field would make phones offer to save the PIN as a password, and a till is
 * shared.
 */
@Composable
fun Keypad(label: String, pin: String, small: Boolean = false, change: (String) -> Unit) {
    val focus = LocalFocusManager.current
    Column(
        Modifier.fillMaxWidth().semantics { contentDescription = label; stateDescription = "${pin.length} of 4" },
        Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally,
    ) {
        Row(Modifier.padding(8.dp), Arrangement.spacedBy(14.dp)) {
            repeat(4) { Box(Modifier.size(14.dp).clip(CircleShape).background(if (it < pin.length) Moss.strong else Color.Transparent).border(1.5.dp, Moss.strong, CircleShape)) }
        }
        for (row in listOf("123", "456", "789", " 0<")) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (key in row) {
                val size = Modifier.size(72.dp, if (small) 52.dp else 72.dp)
                if (key == ' ') Spacer(size) else Box(
                    size.clip(RoundedCornerShape(36.dp)).background(Moss.pill).clickable(role = Role.Button) {
                        focus.clearFocus() // the phone's keyboard would take the room of these keys
                        if (key == '<') change(pin.dropLast(1)) else if (pin.length < 4) change(pin + key)
                    }.then(if (key == '<') Modifier.semantics { contentDescription = "Delete" } else Modifier),
                    Alignment.Center,
                ) { if (key == '<') DeleteSign() else Say("$key", size = 24.sp) }
            }
        }
    }
}

/** Drawn, because not every phone has this sign in its letters. */
@Composable
private fun DeleteSign() = Canvas(Modifier.size(28.dp, 20.dp)) {
    val line = androidx.compose.ui.graphics.drawscope.Stroke(1.8.dp.toPx(), join = androidx.compose.ui.graphics.StrokeJoin.Round)
    val tip = size.height / 2
    val shape = androidx.compose.ui.graphics.Path().apply {
        moveTo(1f, tip); lineTo(tip * .9f, 1f); lineTo(size.width - 1f, 1f); lineTo(size.width - 1f, size.height - 1f); lineTo(tip * .9f, size.height - 1f); close()
    }
    drawPath(shape, Moss.ink, style = line)
    val x = size.width * .62f
    val r = size.height * .19f
    for (way in listOf(-1, 1)) drawLine(
        Moss.ink, androidx.compose.ui.geometry.Offset(x - r, tip - r * way), androidx.compose.ui.geometry.Offset(x + r, tip + r * way), line.width,
    )
}
