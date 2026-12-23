package io.github.truongfelix.idenanode

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/**
 * Social settings (the ⚙ of the identity's profile): the people and topics followed, the posts saved, the muted and blocked accounts,
 * the hidden words and posts, the blocked topics, the hidden conversations, "Pictures in posts", and the lists'
 * export and import.
 */
@Composable
fun SocialSettingsView(model: SocialModel, modifier: Modifier = Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsLinks(
            SettingsLink(Icons.Filled.Person, t(R.string.social_people_i_follow), followedPeople(model.people).size) { model.open(SocialPage.Following(topics = false)) },
            SettingsLink(AppIcons.Tag, t(R.string.social_topics_i_follow), model.followedTopics.size) { model.open(SocialPage.Following(topics = true)) },
            SettingsLink(AppIcons.Saved, t(R.string.social_saved_posts), model.savedPosts.size) { model.open(SocialPage.SavedPosts) },
        )
        SettingsLinks(
            SettingsLink(AppIcons.Muted, t(R.string.social_settings_muted), model.muted.size) { model.open(SocialPage.Muted) },
            SettingsLink(AppIcons.Blocked, t(R.string.social_settings_blocked), model.blocked.size) { model.open(SocialPage.Blocked) },
            SettingsLink(AppIcons.Words, t(R.string.social_settings_hidden_words), model.hidden.words.size) { model.open(SocialPage.HiddenWords) },
            SettingsLink(AppIcons.Hidden, t(R.string.social_settings_hidden_posts), model.hidden.posts.size) { model.open(SocialPage.HiddenPosts) },
            SettingsLink(AppIcons.Tag, t(R.string.social_settings_blocked_topics), model.hidden.topics.size) { model.open(SocialPage.BlockedTopics) },
            SettingsLink(Icons.Filled.Email, t(R.string.chat_hidden_title), model.hiddenConversations.size) { model.open(SocialPage.HiddenChats) },
        )
        PicturesSetting(model.picturesMode, model::changePicturesMode)
        HorizontalDivider()
        CommunityModerationSetting(
            model.moderation,
            isModerator = model.moderation.state.moderatorRole(model.moderation.epoch, model.myAddress, model.moderation.myStake) != null,
            openPage = { model.open(SocialPage.Moderation) },
        )
        HorizontalDivider()
        ListsBackup(model)
    }
}

/**
 * ⚙ on the account's own profile (B-79): Edit your public profile ([onEdit], the profiles contract), Name on this
 * phone ([onName]), the Identity page ([LocalOpenIdentity]), the posts saved and Social settings.
 */
@Composable
fun OwnProfileMenu(onEdit: (() -> Unit)?, onName: () -> Unit, onSettings: () -> Unit, onSaved: () -> Unit) {
    val openIdentity = LocalOpenIdentity.current
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.Settings, contentDescription = t(R.string.social_profile_and_settings), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            onEdit?.let {
                DropdownMenuItem(text = { Text(t(R.string.social_edit_public_profile)) }, onClick = { open = false; it() })
            }
            DropdownMenuItem(text = { Text(t(R.string.social_name_on_phone)) }, onClick = { open = false; onName() })
            openIdentity?.let { DropdownMenuItem(text = { Text(t(R.string.social_open_identity)) }, onClick = { open = false; it() }) }
            DropdownMenuItem(text = { Text(t(R.string.social_saved_posts)) }, onClick = { open = false; onSaved() })
            DropdownMenuItem(text = { Text(t(R.string.social_settings_title)) }, onClick = { open = false; onSettings() })
        }
    }
}

/** A row opening a list: its [icon] and [title], and how many the list holds. */
private class SettingsLink(val icon: ImageVector, val title: String, val count: Int, val onOpen: () -> Unit)

@Composable
private fun SettingsLinks(vararg links: SettingsLink) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    PageLinks(links.map { link -> { PageLink(link.icon, link.title, "${link.count}", detailColor = muted, onClick = link.onOpen) } })
}
