package dev.pocketledger.app.ui.photos

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.data.local.entity.PhotoEntity
import dev.pocketledger.app.data.repo.PhotoRepository
import dev.pocketledger.app.data.repo.ShopRepository
import dev.pocketledger.app.domain.PhotoScope
import dev.pocketledger.app.domain.PhotoSlot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * `docs/SPEC.md` §9's slots, behind P15's `settings_shop_photos` and `settings_owner_photo`.
 *
 * One view model for both rows, chosen by the route: the two differ only in which slots they show
 * and whether those slots hang off a shop or the account (§2, §9), and splitting them would put the
 * same compress-stage-queue path in two files.
 */
@HiltViewModel
class PhotosViewModel
    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        private val photoRepository: PhotoRepository,
        shopRepository: ShopRepository,
    ) : ViewModel() {
        private val scope: PhotoScope =
            PhotoScope.valueOf(savedStateHandle[ARG_SCOPE] ?: PhotoScope.SHOP.name)

        private val slots: List<PhotoSlot> =
            if (scope == PhotoScope.ACCOUNT) listOf(PhotoSlot.OWNER) else PhotoSlot.SHOP_SLOTS

        /** Null for the account-scoped `owner` slot, which §2 stores with `shop_id IS NULL`. */
        private val shopId: StateFlow<String?> =
            (if (scope == PhotoScope.ACCOUNT) flowOf(null) else shopRepository.observeActiveShopId())
                .stateIn(viewModelScope, SharingStarted.Eagerly, null)

        private val notice = MutableStateFlow<PhotoNotice?>(null)
        val photoNotice: StateFlow<PhotoNotice?> = notice.asStateFlow()

        private val working = MutableStateFlow(false)
        val busy: StateFlow<Boolean> = working.asStateFlow()

        @OptIn(ExperimentalCoroutinesApi::class)
        val state: StateFlow<PhotosState> =
            shopId
                .flatMapLatest { shop ->
                    if (scope == PhotoScope.SHOP && shop == null) {
                        flowOf(PhotosState(loading = false, slots = emptyList()))
                    } else {
                        combine(slots.map { slot -> photoRepository.observeSlot(slot, shop) }) { lists ->
                            PhotosState(
                                loading = false,
                                slots =
                                    slots.mapIndexed { index, slot ->
                                        SlotState(slot = slot, photos = lists[index].toList())
                                    },
                            )
                        }
                    }
                }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MILLIS), PhotosState())

        /**
         * §9's add.
         *
         * The slot limit is checked here as well as on the server, so a merchant who has filled a
         * slot is told by `photo_limit_reached` rather than by an upload that fails silently in the
         * queue an hour later.
         */
        fun addPhoto(
            slot: PhotoSlot,
            uri: Uri,
        ) {
            val used =
                state.value.slots
                    .firstOrNull { it.slot == slot }
                    ?.photos
                    ?.size ?: 0
            if (used >= slot.limit) {
                notice.value = PhotoNotice.LimitReached(slot.limit)
                return
            }

            viewModelScope.launch {
                working.value = true
                val added =
                    try {
                        photoRepository.addPhoto(uri = uri, slot = slot, shopId = shopId.value)
                    } finally {
                        working.value = false
                    }
                // §9 compresses on the device, so a null here is an image that will not fit under
                // 200 KB at any quality — or one that could not be decoded at all.
                if (added == null) notice.value = PhotoNotice.TooLarge
            }
        }

        fun removePhoto(photoId: String) {
            viewModelScope.launch { photoRepository.removePhoto(photoId) }
        }

        /** §9: fetched lazily on first display, cached, and never blocking the screen. */
        suspend fun bytesFor(photoId: String): ByteArray? = photoRepository.bytesFor(photoId)

        fun dismissNotice() {
            notice.value = null
        }

        companion object {
            const val ARG_SCOPE = "photoScope"
            private const val SUBSCRIPTION_TIMEOUT_MILLIS = 5_000L
        }
    }

data class PhotosState(
    val loading: Boolean = true,
    val slots: List<SlotState> = emptyList(),
)

data class SlotState(
    val slot: PhotoSlot,
    val photos: List<PhotoEntity>,
) {
    val isFull: Boolean get() = photos.size >= slot.limit
}

/** The two things §9 has copy for when an add does not happen. */
sealed interface PhotoNotice {
    /** `photo_too_large`. */
    data object TooLarge : PhotoNotice

    /** `photo_limit_reached`, which takes the slot's limit as its one placeholder. */
    data class LimitReached(
        val limit: Int,
    ) : PhotoNotice
}
