package com.sultan.aiaagent.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.sultan.aiaagent.data.tr
import java.text.DateFormat
import java.util.Date

private val Light = lightColorScheme(
    primary = Color(0xFF0F766E), onPrimary = Color.White, primaryContainer = Color(0xFFC8F1EA), onPrimaryContainer = Color(0xFF00201D),
    secondary = Color(0xFF4A635F), secondaryContainer = Color(0xFFCDE8E2), onSecondaryContainer = Color(0xFF06201C),
    tertiary = Color(0xFF9A4B12), tertiaryContainer = Color(0xFFFFDBC7), onTertiaryContainer = Color(0xFF331200),
    background = Color(0xFFF6FAF8), surface = Color(0xFFF6FAF8), surfaceContainerLow = Color(0xFFEFF5F2), surfaceContainer = Color(0xFFE9F0ED),
    surfaceContainerHigh = Color(0xFFE4EBE8), surfaceContainerHighest = Color(0xFFDEE5E2),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF7FD6CA), onPrimary = Color(0xFF003731), primaryContainer = Color(0xFF00504A), onPrimaryContainer = Color(0xFFC8F1EA),
    secondary = Color(0xFFB1CCC6), secondaryContainer = Color(0xFF334B47), onSecondaryContainer = Color(0xFFCDE8E2),
    tertiary = Color(0xFFFFB688), tertiaryContainer = Color(0xFF753400), onTertiaryContainer = Color(0xFFFFDBC7),
    background = Color(0xFF0E1513), surface = Color(0xFF0E1513), surfaceContainerLow = Color(0xFF161D1B), surfaceContainer = Color(0xFF1A2220),
    surfaceContainerHigh = Color(0xFF242C2A), surfaceContainerHighest = Color(0xFF2F3735),
)

@Composable
fun isDark(theme: String) = when (theme) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }

@Composable
fun AgentTheme(dark: Boolean, content: @Composable () -> Unit) = MaterialTheme(if (dark) Dark else Light, content = content)

/** A titled page with a scrolling list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(title: String, back: (() -> Unit)?, content: LazyListScope.() -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1) },
                navigationIcon = { if (back != null) IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("Back", "পেছনে")) } },
            )
        },
        // The root layout already accounts for the navigation bar.
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0),
    ) { p ->
        LazyColumn(
            Modifier.padding(p).fillMaxSize().imePadding(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = content,
        )
    }
}

@Composable
fun Section(title: String? = null, subtitle: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            if (subtitle != null) Hint(subtitle)
            content()
        }
    }
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) = Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun ErrorText(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)

@Composable
fun SwitchRow(title: String, checked: Boolean, hint: String? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled, Role.Switch, onValueChange = onChange).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) { Text(title); if (hint != null) Hint(hint) }
        Switch(checked, null, enabled = enabled)
    }
}

@Composable
fun Field(label: String, value: String, modifier: Modifier = Modifier, singleLine: Boolean = true, supporting: String? = null, onChange: (String) -> Unit) =
    OutlinedTextField(value, onChange, modifier.fillMaxWidth(), label = { Text(label) }, singleLine = singleLine, supportingText = supporting?.let { { Text(it) } })

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> Choice(label: String, options: List<T>, selected: T, text: (T) -> String, modifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(open, { open = it }, modifier) {
        OutlinedTextField(
            text(selected), {}, Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable), readOnly = true, singleLine = true,
            label = { Text(label) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
        )
        ExposedDropdownMenu(open, { open = false }) {
            options.forEach { o -> DropdownMenuItem({ Text(text(o)) }, { open = false; onSelect(o) }) }
        }
    }
}

@Composable
fun Confirm(title: String, text: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(text) },
    confirmButton = { TextButton({ onDismiss(); onConfirm() }) { Text(action) } },
    dismissButton = { TextButton(onDismiss) { Text(tr("Cancel", "বাতিল")) } },
)

/** Headings, bold, code and bullets; enough for chat answers. */
fun markdown(text: String): AnnotatedString = buildAnnotatedString {
    var code = false
    val lines = text.trimEnd().lines()
    lines.forEachIndexed { i, raw ->
        if (raw.trimStart().startsWith("```")) { code = !code; return@forEachIndexed }
        if (code) withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(raw) }
        else {
            val heading = Regex("^#{1,6} +(.*)").find(raw)
            val line = heading?.groupValues?.get(1) ?: raw.replace(Regex("^(\\s*)[-*] +"), "$1• ")
            withStyle(if (heading != null) SpanStyle(fontWeight = FontWeight.Bold) else SpanStyle()) {
                var at = 0
                Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`").findAll(line).forEach { m ->
                    append(line.substring(at, m.range.first))
                    if (m.groupValues[1].isNotEmpty()) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(m.groupValues[1]) }
                    else withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(m.groupValues[2]) }
                    at = m.range.last + 1
                }
                append(line.substring(at))
            }
        }
        if (i < lines.lastIndex) append('\n')
    }
}

fun time(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))
fun gigabytes(bytes: Long): String = if (bytes >= 1L shl 30) "%.2f GB".format(bytes / (1L shl 30).toDouble()) else "${bytes shr 20} MB"

fun Context.toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

fun Context.open(intent: Intent, fallback: Intent? = null) {
    try { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    catch (e: Exception) {
        if (e !is ActivityNotFoundException && e !is SecurityException) throw e
        if (fallback != null) open(fallback) else toast(tr("This screen is not available on your phone.", "আপনার ফোনে এই পাতা নেই।"))
    }
}

val supportsRestrictedSettings get() = Build.VERSION.SDK_INT >= 33
