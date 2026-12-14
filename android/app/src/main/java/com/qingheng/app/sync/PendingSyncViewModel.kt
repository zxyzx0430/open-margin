package com.qingheng.app.sync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.qingheng.app.data.local.dao.TagDao
import com.qingheng.app.data.local.dao.TransactionDao
import com.qingheng.app.data.local.entity.TransactionEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/** Local pending operations for per-record conflict review. */
@HiltViewModel
class PendingSyncViewModel @Inject constructor(
    dao: TransactionDao,
    private val tags: TagDao,
) : ViewModel() {
    fun tagNames(id: Long): Flow<List<String>> =
        tags.observeTagsFor(id).map { rows -> rows.map { it.name } }

    val pending: StateFlow<List<TransactionEntity>> =
        dao.observePendingMutations()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
}
