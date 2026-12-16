package dev.pocketledger.app.ui.customer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.data.repo.CustomerRepository
import dev.pocketledger.app.data.repo.ShopRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import javax.inject.Inject

/** The soft-deleted-customer doorway: local, shop-scoped and deliberately outside active totals. */
@HiltViewModel
class DeletedCustomersViewModel
    @Inject
    constructor(
        shopRepository: ShopRepository,
        customerRepository: CustomerRepository,
    ) : ViewModel() {
        @OptIn(ExperimentalCoroutinesApi::class)
        val customers: kotlinx.coroutines.flow.Flow<PagingData<dev.pocketledger.app.data.local.dao.CustomerBalanceRow>> =
            shopRepository
                .observeActiveShop()
                .flatMapLatest { shop ->
                    if (shop == null) {
                        flowOf(PagingData.empty())
                    } else {
                        customerRepository.pageDeletedCustomers(shop.id)
                    }
                }.cachedIn(viewModelScope)
    }
