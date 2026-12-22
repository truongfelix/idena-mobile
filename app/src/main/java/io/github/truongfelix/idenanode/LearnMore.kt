package io.github.truongfelix.idenanode

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/**
 * A note in one plain sentence ([text]) with a "Learn more" link after it: a tap anywhere on the note opens a dialog with
 * the sentence and the rest ([more]), under [title] when the note has one. What costs, what is public or permanent and
 * what can be lost stays in [text], never only in [more].
 */
@Composable
fun LearnMore(
    text: String,
    more: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    style: TextStyle = MaterialTheme.typography.bodySmall,
    color: Color = Color.Unspecified,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val link = SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline)
    Text(
        buildAnnotatedString {
            append(text)
            append(" ")
            // Never cut at a line's end: "En" alone would look like a link of its own.
            withStyle(link) { append(t(R.string.common_learn_more).replace(' ', '\u00A0')) }
        },
        modifier.clickable(role = Role.Button) { open = true }.heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically),
        color = color,
        style = style,
    )
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = title?.let { { Text(it) } },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(text)
                    Text(more)
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text(t(R.string.common_close)) } },
        )
    }
}
