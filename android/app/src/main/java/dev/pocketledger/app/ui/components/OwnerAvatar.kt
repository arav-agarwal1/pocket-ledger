package dev.pocketledger.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.pocketledger.app.R
import dev.pocketledger.app.ui.theme.LedgerVisualTokens

/**
 * The merchant himself: his photograph where he has uploaded one, his initial where he has not.
 *
 * The two states are one control on purpose. P7's header circle and the profile screen's are the
 * same circle at the same size, and the merchant's own face is the thing that identifies both — an
 * initial is what stands in for it until §9's `owner` slot has something in it, not a separate
 * design. [AvatarCircle] already owns that fallback, including the drawn silhouette for a khata
 * whose owner has not typed his name either, so nothing about the empty case is decided twice.
 *
 * `ContentScale.Crop` inside a circular clip: the merchant picked the photo out of his gallery and
 * it will not be square. Cropping to the circle keeps his face at the size the circle is; fitting
 * would letterbox it into a smaller one.
 */
@Composable
fun OwnerAvatar(
    photo: ImageBitmap?,
    ownerName: String?,
    modifier: Modifier = Modifier,
    size: Int = OWNER_AVATAR_DP,
    onClick: (() -> Unit)? = null,
) {
    val description = stringResource(R.string.cd_owner_avatar)
    Box(
        modifier =
            modifier
                .size(size.dp)
                .clip(CircleShape)
                .let { if (onClick != null) it.clickable(onClick = onClick) else it }
                .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        if (photo != null) {
            Image(
                bitmap = photo,
                // The circle carries the description; a second one here would have TalkBack say it
                // twice for one control.
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clip(CircleShape),
            )
        } else {
            AvatarCircle(name = ownerName.orEmpty(), size = size)
        }
    }
}

/** [LedgerVisualTokens.MinTouchTarget]. The header circle is a control, so it is not smaller. */
const val OWNER_AVATAR_DP = 48
