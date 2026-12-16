package dev.pocketledger.app.ui.photos

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketledger.app.R
import dev.pocketledger.app.data.local.entity.PhotoEntity
import dev.pocketledger.app.domain.PhotoSlot
import dev.pocketledger.app.platform.pickers.PickOrCaptureImage
import dev.pocketledger.app.platform.pickers.PickedImage
import dev.pocketledger.app.ui.components.ScreenHeader
import dev.pocketledger.app.ui.components.SecondaryCta
import dev.pocketledger.app.ui.theme.Neutral100
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.TextPrimary

/**
 * `docs/SPEC.md` §9's slots — P15's `settings_shop_photos` and `settings_owner_photo`.
 *
 * **No runtime permission is asked for and none is declared** (invariant 6, P1). Adding a photo
 * opens one system chooser carrying both of §9's sources — see [PickOrCaptureImage], which is also
 * where the reasoning for it being one sheet rather than the app's own dialog lives. Neither half
 * needs `READ_MEDIA_IMAGES` and neither needs `CAMERA`: the app never opens the camera, the camera
 * app does.
 *
 * A photo is never blocking. §9: *"never blocks the entry or screen it belongs to"*, and *"a photo
 * that fails to fetch shows a placeholder and retries"* — so a tile with no bytes yet is a tile, not
 * a spinner over the screen.
 */
@Composable
fun PhotosScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PhotosViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val notice by viewModel.photoNotice.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()

    val context = LocalContext.current
    var pickingFor by remember { mutableStateOf<PhotoSlot?>(null) }
    var confirmRemove by remember { mutableStateOf<String?>(null) }
    var cameraTarget by remember { mutableStateOf<Uri?>(null) }

    // One launcher for both of §9's sources: the merchant taps "Add photo" and the handset's own
    // sheet opens with his gallery and his camera side by side.
    val addImage =
        rememberLauncherForActivityResult(PickOrCaptureImage()) { picked ->
            val slot = pickingFor
            val target = cameraTarget
            pickingFor = null
            cameraTarget = null
            if (slot == null) return@rememberLauncherForActivityResult
            when (picked) {
                is PickedImage.FromGallery -> viewModel.addPhoto(slot, picked.uri)
                // The camera wrote into the target this screen supplied; there is no URI on the
                // result to read. A null `target` means the staging file could not be created, in
                // which case the camera was never offered and this branch is unreachable.
                PickedImage.FromCamera -> target?.let { viewModel.addPhoto(slot, it) }
                null -> Unit
            }
        }

    Column(modifier.fillMaxSize()) {
        ScreenHeader(
            title =
                stringResource(
                    // The screen is named by what it holds: the owner screen carries one slot and
                    // the shop screen three.
                    if (state.slots.singleOrNull()?.slot == PhotoSlot.OWNER) {
                        R.string.settings_owner_photo
                    } else {
                        R.string.settings_shop_photos
                    },
                ),
            onBack = onBack,
        )

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            for (slot in state.slots) {
                SlotSection(
                    slot = slot,
                    busy = busy,
                    onAdd = {
                        pickingFor = slot.slot
                        // Made before the sheet opens, because the camera intents inside it have
                        // to name somewhere to write. A null target simply leaves the camera out.
                        cameraTarget = CameraCapture.newTarget(context)
                        addImage.launch(cameraTarget)
                    },
                    onRemove = { confirmRemove = it },
                    bytesFor = viewModel::bytesFor,
                )
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    notice?.let { PhotoNoticeDialog(notice = it, onDismiss = viewModel::dismissNotice) }

    confirmRemove?.let { photoId ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            text = { Text(stringResource(R.string.photo_remove_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.removePhoto(photoId)
                    confirmRemove = null
                }) { Text(stringResource(R.string.common_remove)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = null }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
}

@Composable
private fun SlotSection(
    slot: SlotState,
    busy: Boolean,
    onAdd: () -> Unit,
    onRemove: (String) -> Unit,
    bytesFor: suspend (String) -> ByteArray?,
) {
    Spacer(Modifier.height(24.dp))
    Text(
        text = stringResource(slot.slot.labelRes()),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = TextPrimary,
    )
    Spacer(Modifier.height(8.dp))

    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        for (photo in slot.photos) {
            PhotoTile(
                photo = photo,
                bytesFor = bytesFor,
                onClick = { onRemove(photo.id) },
                modifier = Modifier.weight(1f),
            )
        }
        // Keeps the tiles at a constant width whether the slot holds one photo or its limit, so
        // adding one does not resize the one already there.
        repeat(slot.slot.limit - slot.photos.size) { Spacer(Modifier.weight(1f)) }
    }

    Spacer(Modifier.height(8.dp))
    SecondaryCta(
        text = stringResource(if (busy) R.string.photo_uploading else R.string.photo_add),
        onClick = onAdd,
        enabled = !busy && !slot.isFull,
        fillWidth = false,
    )
}

/**
 * One photo.
 *
 * The bytes are loaded per tile rather than up front: §9 fetches lazily on first display, and on a
 * restored handset that is the difference between a screen that draws immediately with placeholders
 * and one that waits on seven downloads.
 */
@Composable
private fun PhotoTile(
    photo: PhotoEntity,
    bytesFor: suspend (String) -> ByteArray?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var bytes by remember(photo.id) { mutableStateOf<ByteArray?>(null) }
    LaunchedEffect(photo.id) { bytes = bytesFor(photo.id) }

    Box(
        modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(12.dp))
            .background(Neutral100)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val image = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        if (image != null) {
            Image(
                bitmap = image.asImageBitmap(),
                // The tile is the merchant's own photograph and the label above it already says
                // which slot it is; a description here would make TalkBack read the slot twice.
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            // §9's placeholder. Not an error and not a spinner — the bytes arrive when they arrive,
            // and the screen is usable either way.
            Text(
                text = stringResource(R.string.common_loading),
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
            )
        }
    }
}

@Composable
private fun PhotoNoticeDialog(
    notice: PhotoNotice,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = {
            Text(
                when (notice) {
                    PhotoNotice.TooLarge -> stringResource(R.string.photo_too_large)
                    // §9's per-slot limit, through the string's one placeholder.
                    is PhotoNotice.LimitReached ->
                        pluralStringResource(
                            R.plurals.photo_limit_reached,
                            notice.limit,
                            notice.limit,
                        )
                },
            )
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } },
    )
}

/** §9's four slots, each with the shipped string that names it. */
internal fun PhotoSlot.labelRes(): Int =
    when (this) {
        PhotoSlot.OWNER -> R.string.photo_owner
        PhotoSlot.NAMEBOARD -> R.string.photo_nameboard
        PhotoSlot.INSIDE -> R.string.photo_inside
        PhotoSlot.INVENTORY -> R.string.photo_inventory
    }
