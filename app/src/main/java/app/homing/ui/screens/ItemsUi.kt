package app.homing.ui.screens

import androidx.compose.foundation.lazy.rememberLazyListState
import app.homing.ui.TickOnScroll
import app.homing.ui.buzzed
import app.homing.ui.tactile
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.homing.data.HomingDatabase
import app.homing.data.ItemEntity
import app.homing.items.ItemStore
import app.homing.items.Pictures
import app.homing.ui.GradientButton
import app.homing.ui.QuietButton
import app.homing.ui.theme.HomingColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** An item being added or edited. [newPicture] is a photo just picked; [removePicture] drops the old one. */
data class ItemDraft(
    val id: String?,
    val name: String = "",
    val emoji: String = ItemStore.suggestedEmoji.first(),
    val holder: String = ItemEntity.HOLDER_ME,
    val remind: Boolean = true,
    val hasPicture: Boolean = false,
    val newPicture: ByteArray? = null,
    val removePicture: Boolean = false,
) {
    companion object {
        fun of(item: ItemEntity) = ItemDraft(item.id, item.name, item.emoji, item.holder, item.remind, item.hasPicture)
    }
}

/** A round picture, or a letter or emoji on a soft background when there's no picture. */
@Composable
fun Avatar(picture: Bitmap?, fallback: String, size: Dp, background: Color = HomingColors.Blush, modifier: Modifier = Modifier) {
    Box(
        modifier.size(size).clip(CircleShape).background(background).border(2.dp, Color.White.copy(alpha = 0.9f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (picture != null) {
            Image(picture.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size))
        } else {
            Text(fallback, fontSize = (size.value * 0.45f).sp, color = HomingColors.Midnight, textAlign = TextAlign.Center)
        }
    }
}

/** Where an item is, in words: "With you", "With Liv", "At Home", "Left somewhere". */
fun holderText(item: ItemEntity, partnerName: String, placeName: (String?) -> String?) = when (item.holder) {
    ItemEntity.HOLDER_ME -> "With you"
    ItemEntity.HOLDER_PARTNER -> "With $partnerName"
    else -> placeName(item.leftPlaceId)?.let { "At $it" } ?: "Left somewhere"
}

/** A compact row of item chips for a person's card. */
@Composable
fun ItemChips(items: List<ItemEntity>, pictures: Map<String, Bitmap>, onClick: (ItemEntity) -> Unit) {
    val state = rememberLazyListState()
    TickOnScroll(state)
    LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(items, key = { it.id }) { item ->
            Row(
                Modifier.tactile { onClick(item) }.clip(RoundedCornerShape(50)).background(HomingColors.Surface).border(1.dp, HomingColors.Outline, RoundedCornerShape(50))
                    .padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(pictures[ItemStore.itemKey(item.id)], item.emoji, 26.dp, HomingColors.SurfaceRaised)
                Spacer(Modifier.width(8.dp))
                Text(item.name, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** Everything you carry and who has it. */
@Composable
fun ItemsSheet(
    items: List<ItemEntity>,
    pictures: Map<String, Bitmap>,
    partnerName: String,
    placeName: (String?) -> String?,
    onEdit: (ItemEntity) -> Unit,
    onAdd: () -> Unit,
    onClose: () -> Unit,
) {
    MapSheet("Items", onClose, normalFraction = 0.62f) {
        Text(
            "Keys, wallet, anything you swap between you. Both of you can see who has what; mark something as left and Homing asks \"Got it?\" when you leave without it.",
            style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
        )
        Spacer(Modifier.height(10.dp))
        QuietButton("Add an item", onAdd, color = HomingColors.Blush)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
            items(items, key = { it.id }) { item ->
                Row(
                    Modifier.tactile { onEdit(item) }.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(HomingColors.Surface)
                        .border(1.dp, HomingColors.Outline, RoundedCornerShape(20.dp)).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(pictures[ItemStore.itemKey(item.id)], item.emoji, 40.dp, HomingColors.SurfaceRaised)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(item.name, style = MaterialTheme.typography.titleMedium)
                        Text(holderText(item, partnerName, placeName), style = MaterialTheme.typography.bodySmall, color = HomingColors.TextMuted)
                    }
                }
            }
        }
    }
}

@Composable
fun ItemEditorSheet(
    draft: ItemDraft,
    existingPicture: Bitmap?,
    partnerName: String,
    herePlace: String?,
    onChange: (ItemDraft) -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val bytes = withContext(Dispatchers.IO) { Pictures.fromUri(context, uri) }
                if (bytes != null) onChange(draft.copy(newPicture = bytes, removePicture = false))
            }
        }
    }
    val shown = remember(draft.newPicture, draft.removePicture, existingPicture) {
        when {
            draft.newPicture != null -> Pictures.decode(draft.newPicture)
            draft.removePicture -> null
            else -> existingPicture
        }
    }
    MapSheet(if (draft.id == null) "New item" else "Edit item", onCancel, Modifier.imePadding()) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(shown, draft.emoji, 56.dp, HomingColors.SurfaceRaised)
                Spacer(Modifier.width(14.dp))
                Column {
                    QuietButton(if (shown != null) "Change photo" else "Use a photo", {
                        pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }, color = HomingColors.Blush)
                    if (shown != null) QuietButton("Use an icon instead", { onChange(draft.copy(newPicture = null, removePicture = true)) })
                }
            }
            if (shown == null) {
                Spacer(Modifier.height(8.dp))
                val emojiRow = rememberLazyListState()
                TickOnScroll(emojiRow)
                LazyRow(state = emojiRow, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(ItemStore.suggestedEmoji) { emoji ->
                        Box(
                            Modifier.tactile { onChange(draft.copy(emoji = emoji)) }.size(42.dp).clip(CircleShape)
                                .background(if (emoji == draft.emoji) Brush.linearGradient(listOf(HomingColors.Pink, HomingColors.Magenta)) else Brush.linearGradient(listOf(HomingColors.Surface, HomingColors.Surface)))
                                ,
                            contentAlignment = Alignment.Center,
                        ) { Text(emoji, fontSize = 20.sp) }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = draft.name,
                onValueChange = { onChange(draft.copy(name = it.take(30))) },
                label = { Text("Name") },
                placeholder = { Text("House keys, car key, wallet…") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                shape = MaterialTheme.shapes.large,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = HomingColors.Pink, unfocusedBorderColor = HomingColors.Outline,
                    focusedLabelColor = HomingColors.Blush, cursorColor = HomingColors.Pink,
                    focusedContainerColor = HomingColors.Surface, unfocusedContainerColor = HomingColors.Surface,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(14.dp))
            Text("Who has it?", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HolderChip("With me", draft.holder == ItemEntity.HOLDER_ME) { onChange(draft.copy(holder = ItemEntity.HOLDER_ME)) }
                HolderChip("With $partnerName", draft.holder == ItemEntity.HOLDER_PARTNER) { onChange(draft.copy(holder = ItemEntity.HOLDER_PARTNER)) }
                HolderChip(herePlace?.let { "Left at $it" } ?: "Left here", draft.holder == ItemEntity.HOLDER_NONE) {
                    onChange(draft.copy(holder = ItemEntity.HOLDER_NONE))
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Ask \"Got it?\" when leaving", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "If it's marked as left at a place and you leave that place, Homing asks, with buttons to answer from the notification.",
                        style = MaterialTheme.typography.bodySmall, color = HomingColors.TextMuted,
                    )
                }
                Switch(
                    checked = draft.remind, onCheckedChange = buzzed({ onChange(draft.copy(remind = it)) }),
                    colors = SwitchDefaults.colors(checkedTrackColor = HomingColors.Pink, checkedThumbColor = Color.White),
                )
            }
            Spacer(Modifier.height(16.dp))
            GradientButton("Save", onSave, Modifier.fillMaxWidth(), enabled = draft.name.isNotBlank())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                QuietButton("Cancel", onCancel)
                if (draft.id != null) QuietButton("Delete item", onDelete, color = HomingColors.Alert)
            }
        }
    }
}

@Composable
private fun HolderChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier.tactile(onClick = onClick).clip(shape)
            .background(if (selected) Brush.horizontalGradient(listOf(HomingColors.Pink, HomingColors.Magenta)) else Brush.linearGradient(listOf(HomingColors.Surface, HomingColors.Surface)))
            .border(1.dp, HomingColors.Outline, shape)
            
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) { Text(label, style = MaterialTheme.typography.labelLarge, color = HomingColors.Text, maxLines = 1) }
}

/** Saves an item draft: the record (keeping where it was left if it still is), then any picture change. */
suspend fun saveItemDraft(context: android.content.Context, draft: ItemDraft) {
    val app = context.applicationContext
    val existing = draft.id?.let { HomingDatabase.get(app).dao().item(it) }
    val hasPicture = when {
        draft.newPicture != null -> true
        draft.removePicture -> false
        else -> draft.hasPicture
    }
    var item = (existing ?: ItemEntity(id = "", name = "", emoji = "", holder = ItemEntity.HOLDER_ME, updatedAt = 0))
        .copy(name = draft.name, emoji = draft.emoji, remind = draft.remind, hasPicture = hasPicture)
    item = when {
        draft.holder != ItemEntity.HOLDER_NONE -> item.copy(holder = draft.holder, leftPlaceId = null, leftLatitude = null, leftLongitude = null)
        existing?.holder == ItemEntity.HOLDER_NONE -> item
        else -> ItemStore.leftHere(app, item)
    }
    val saved = ItemStore.save(app, item)
    when {
        draft.newPicture != null -> ItemStore.setPicture(app, ItemStore.itemKey(saved.id), draft.newPicture)
        draft.removePicture && draft.hasPicture -> ItemStore.setPicture(app, ItemStore.itemKey(saved.id), null)
    }
}
