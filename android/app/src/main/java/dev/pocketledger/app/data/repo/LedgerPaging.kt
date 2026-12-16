package dev.pocketledger.app.data.repo

import androidx.paging.PagingConfig

/**
 * One bounded policy for both merchant lists.
 *
 * Room supplies LIMIT/OFFSET pages from SQLite; Paging keeps at most three pages in memory. The
 * database remains the UI source of truth and invalidates the source after every local write.
 */
object LedgerPaging {
    const val PAGE_SIZE = 40
    const val MAX_ITEMS = 120

    val config =
        PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = PAGE_SIZE,
            prefetchDistance = 10,
            maxSize = MAX_ITEMS,
            enablePlaceholders = false,
        )
}
