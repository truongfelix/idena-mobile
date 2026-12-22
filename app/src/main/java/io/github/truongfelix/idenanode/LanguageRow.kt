package io.github.truongfelix.idenanode

import android.app.Activity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/**
 * The app's language in the menu: the phone's, or one of [Lang.choices], each named in its own language. A
 * choice shows the screen again in it ([Lang.choose]).
 */
@Composable
fun LanguageRow() {
    val activity = LocalContext.current as? Activity ?: return
    val chosen = remember { Lang.chosen(activity) }
    var menu by remember { mutableStateOf(false) }
    val choices = listOf(Lang.PHONE to t(R.string.lang_phone)) + Lang.choices
    Box {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { menu = true }.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.Language, contentDescription = null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(t(R.string.lang_title), style = MaterialTheme.typography.bodyLarge)
                Text(choices.first { it.first == chosen }.second, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            choices.forEach { (tag, name) ->
                DropdownMenuItem(
                    leadingIcon = { RadioButton(selected = tag == chosen, onClick = null) },
                    text = { Text(name) },
                    onClick = {
                        menu = false
                        if (tag != chosen) Lang.choose(activity, tag)
                    },
                )
            }
        }
    }
}
