package dev.pocketledger.app.ui.customer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import dev.pocketledger.app.R
import dev.pocketledger.app.data.local.entity.EntryEntity
import dev.pocketledger.app.domain.Money
import dev.pocketledger.app.domain.isSettled
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.EntryKind
import dev.pocketledger.app.domain.model.RecordStatus
import dev.pocketledger.app.ui.components.AmountSize
import dev.pocketledger.app.ui.components.AmountText
import dev.pocketledger.app.ui.components.AmountTone
import dev.pocketledger.app.ui.components.AvatarCircle
import dev.pocketledger.app.ui.components.BackButton
import dev.pocketledger.app.ui.components.BottomActionBar
import dev.pocketledger.app.ui.components.EmptyState
import dev.pocketledger.app.ui.components.HeaderAction
import dev.pocketledger.app.ui.components.PrimaryCta
import dev.pocketledger.app.ui.components.SecondaryCta
import dev.pocketledger.app.ui.components.ShareNotice
import dev.pocketledger.app.ui.format.dateText
import dev.pocketledger.app.ui.share.PreviewTarget
import dev.pocketledger.app.ui.share.ShareUiState
import dev.pocketledger.app.ui.theme.LedgerVisualTokens
import dev.pocketledger.app.ui.theme.Neutral200
import dev.pocketledger.app.ui.theme.StatusError
import dev.pocketledger.app.ui.theme.StatusInformation
import dev.pocketledger.app.ui.theme.SurfacePayable
import dev.pocketledger.app.ui.theme.SurfaceReceivable
import dev.pocketledger.app.ui.theme.SurfaceSettled
import dev.pocketledger.app.ui.theme.TextDisabled
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.TextPrimary
import dev.pocketledger.app.ui.theme.ValueIncome
import dev.pocketledger.app.ui.theme.ValueLoss
import java.time.LocalDate

/**
 * P8 — one customer's ledger. `docs/SPEC.md` §7.1's mutations from the merchant's side, §7.2's
 * balance and §7.3's repayment figure.
 *
 * P4 puts one prominent CTA on a screen, and on this one it is `customer_add_entry`: *"used twenty
 * times a day, not 'send statement', used weekly"*. `customer_send_statement` is the secondary
 * action and it is **disabled** — statements are phase 8. It renders rather than hiding so the
 * layout is the shipping one and `en-XA` inflates against the real row.
 *
 * P7: *"Deleted entries stay visible, struck through."* D3 is why — a khata that hides records is a
 * khata a merchant cannot argue from, and the strike-through is the dispute trail.
 */
@Composable
fun CustomerScreen(
    onAddEntry: (String) -> Unit,
    onEditEntry: (String) -> Unit,
    onViewEntryHistory: (String) -> Unit,
    onEditCustomer: (String) -> Unit,
    onBack: () -> Unit,
    onPreview: (PreviewTarget) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CustomerViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val entries = viewModel.entries.collectAsLazyPagingItems()
    val removedShown by viewModel.removedShown.collectAsStateWithLifecycle()
    val shareState by viewModel.shareState.collectAsStateWithLifecycle()

    // §8.1's statement is drawn, then read, then sent. Consumed as soon as it is handled, or
    // returning from the preview would reopen it.
    LaunchedEffect(shareState.preview) {
        shareState.preview?.let {
            onPreview(it)
            viewModel.previewOpened()
        }
    }

    CustomerContent(
        state = state,
        entries = entries,
        removedShown = removedShown,
        shareState = shareState,
        onBack = onBack,
        onAddEntry = onAddEntry,
        onEditEntry = onEditEntry,
        onViewEntryHistory = onViewEntryHistory,
        onEditCustomer = onEditCustomer,
        onDeleteCustomer = { viewModel.deleteCustomer(onBack) },
        onDeleteEntry = viewModel::deleteEntry,
        onReverseEntry = viewModel::reverseEntry,
        onToggleRemoved = viewModel::toggleRemoved,
        onUpdateContact = viewModel::updateContact,
        onSendStatement = viewModel::sendStatement,
        onDismissNotice = viewModel::dismissShareNotice,
        modifier = modifier,
    )
}

/**
 * The screen without its view model, so a probe can compose it with a fixed state — the same split
 * `KhataContent` and `SummaryContent` already use. Every callback below is the view model method the
 * screen above binds to it; the dialog and sheet state is local because none of it outlives the
 * screen.
 */
@Composable
internal fun CustomerContent(
    state: CustomerState,
    entries: LazyPagingItems<EntryEntity>,
    removedShown: Boolean,
    shareState: ShareUiState,
    onBack: () -> Unit,
    onAddEntry: (String) -> Unit,
    onEditEntry: (String) -> Unit,
    onViewEntryHistory: (String) -> Unit,
    onEditCustomer: (String) -> Unit,
    onDeleteCustomer: () -> Unit,
    onDeleteEntry: (String) -> Unit,
    onReverseEntry: (String) -> Unit,
    onToggleRemoved: () -> Unit,
    onUpdateContact: (name: String, phoneE164: String?, source: String) -> Unit,
    onSendStatement: () -> Unit,
    onDismissNotice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmDeleteCustomer by remember { mutableStateOf(false) }
    var entryAction by remember { mutableStateOf<EntryEntity?>(null) }
    var addPhone by remember { mutableStateOf(false) }

    Column(modifier.fillMaxSize()) {
        CustomerHeader(
            state = state,
            shareState = shareState,
            onBack = onBack,
            onEdit = { onEditCustomer(state.customerId) },
            onDelete = { confirmDeleteCustomer = true },
            onAddPhone = { addPhone = true },
            onSendStatement = onSendStatement,
            onDismissNotice = onDismissNotice,
        )

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.loading || entries.loadState.refresh is LoadState.Loading -> Unit

                entries.itemCount == 0 ->
                    EmptyState(
                        title = stringResource(R.string.customer_no_entries_title),
                        body = stringResource(R.string.customer_no_entries_body),
                        modifier = Modifier.align(Alignment.Center),
                    )

                else ->
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(
                            count = entries.itemCount,
                            key = entries.itemKey { it.id },
                        ) { index ->
                            entries[index]?.let { entry ->
                                EntryRow(
                                    entry = entry,
                                    today = state.today,
                                    enabled =
                                        (!state.isDeleted && entry.status == RecordStatus.ACTIVE) ||
                                            entry.supersedesId != null,
                                    onClick = { entryAction = entry },
                                )
                            }
                        }
                        item {
                            // Deleted rows are visible by default. This control can reduce everyday
                            // noise, but deletion itself never makes the evidence disappear.
                            TextButton(
                                onClick = onToggleRemoved,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            ) {
                                Text(
                                    text = stringResource(if (removedShown) R.string.entry_hide_removed else R.string.entry_show_removed),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = TextMuted,
                                )
                            }
                        }
                    }
            }
        }

        if (!state.isDeleted) {
            BottomActionBar {
                PrimaryCta(
                    text = stringResource(R.string.customer_add_entry),
                    onClick = { onAddEntry(state.customerId) },
                )
            }
        }
    }

    if (confirmDeleteCustomer) {
        // `customer_delete_has_balance` names the amount when there is money outstanding, because
        // removing a customer who owes ₹4,000 is a different decision from removing a settled one.
        val settled = isSettled(state.balancePaise)
        AlertDialog(
            onDismissRequest = { confirmDeleteCustomer = false },
            title = { Text(stringResource(R.string.common_remove)) },
            text = {
                Text(
                    if (settled) {
                        stringResource(R.string.customer_delete_confirm, state.name)
                    } else {
                        stringResource(R.string.customer_delete_has_balance, state.name, Money.format(state.balancePaise))
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteCustomer = false
                    onDeleteCustomer()
                }) { Text(stringResource(R.string.common_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteCustomer = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }

    entryAction?.let { entry ->
        EntryActionSheet(
            entry = entry,
            readOnly = state.isDeleted,
            onDismiss = { entryAction = null },
            onEdit = {
                entryAction = null
                onEditEntry(entry.id)
            },
            onDelete = {
                entryAction = null
                onDeleteEntry(entry.id)
            },
            onReverse = {
                entryAction = null
                onReverseEntry(entry.id)
            },
            onHistory = {
                entryAction = null
                onViewEntryHistory(entry.id)
            },
        )
    }

    if (addPhone) {
        AddPhoneSheet(
            customerName = state.name,
            existingPhoneE164 = state.phoneE164,
            onDismiss = { addPhone = false },
            onSave = { name, phone, source ->
                onUpdateContact(name, phone, source)
                addPhone = false
            },
        )
    }
}

/**
 * P8's header: avatar, name, the add-number link, and the balance block under them.
 *
 * `customer_add_phone` is a link rather than a field, and §6.4 is why — the customer's number and
 * the merchant's own number are captured for two different reasons and must not be confused. This
 * one is a contact detail on a record, never verified, and it exists so a statement can go out on
 * WhatsApp.
 */
@Composable
private fun CustomerHeader(
    state: CustomerState,
    shareState: ShareUiState,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onAddPhone: () -> Unit,
    onSendStatement: () -> Unit,
    onDismissNotice: () -> Unit,
) {
    val moreDescription = stringResource(R.string.cd_more_options)

    Surface(
        color = MaterialTheme.colorScheme.background,
        shadowElevation = LedgerVisualTokens.HeaderElevation,
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                BackButton(onBack = onBack)
                Spacer(Modifier.weight(1f))
                if (!state.isDeleted) {
                    // Edit and remove were bare `Text` nodes with a `clickable` on them: a ~20 dp
                    // target on the control that deletes a customer, next to the one that leaves the
                    // screen. Both are pills now, on the same 48 dp floor as everything else.
                    HeaderAction(
                        text = stringResource(R.string.common_edit),
                        onClick = onEdit,
                        contentDescription = moreDescription,
                    )
                    HeaderAction(
                        text = stringResource(R.string.common_remove),
                        onClick = onDelete,
                        color = StatusError,
                    )
                }
            }

            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AvatarCircle(name = state.name, balancePaise = state.balancePaise, size = 56)
                Spacer(Modifier.size(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = state.name,
                        style = MaterialTheme.typography.headlineSmall,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (state.isDeleted) {
                        Text(
                            text = stringResource(R.string.customer_deleted_label),
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextMuted,
                        )
                    }
                    if (state.phoneE164 == null) {
                        Text(
                            text = stringResource(R.string.customer_add_phone),
                            style = MaterialTheme.typography.bodyMedium,
                            color = StatusInformation,
                            modifier = if (state.isDeleted) Modifier else Modifier.clickable(onClick = onAddPhone),
                        )
                    } else {
                        Text(
                            // The merchant's own data going back to him, not copy.
                            text = state.phoneE164,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextMuted,
                            modifier = if (state.isDeleted) Modifier else Modifier.clickable(onClick = onAddPhone),
                        )
                    }
                }
            }

            BalanceBlock(state.balancePaise, state.averageRepaymentDays)

            Spacer(Modifier.height(12.dp))
            ShareNotice(
                outcome = shareState.outcome,
                onDismiss = onDismissNotice,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            // P4 keeps this secondary: "+ Entry" is the twenty-times-a-day action and this is the
            // weekly one. §8.1's PDF is drawn here, on the device, with no network involved.
            SecondaryCta(
                text =
                    stringResource(
                        if (shareState.preparing) {
                            R.string.statement_preparing
                        } else {
                            R.string.customer_send_statement
                        },
                    ),
                onClick = onSendStatement,
                enabled = !shareState.preparing && state.entryCount > 0,
                modifier = Modifier.padding(horizontal = 20.dp),
                fillWidth = false,
            )
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

/** §7.2's three cases, and §7.3's figure when there is one to show. */
@Composable
private fun BalanceBlock(
    balancePaise: Long,
    averageRepaymentDays: Int?,
) {
    val settled = isSettled(balancePaise)
    val background =
        when {
            settled -> SurfaceSettled
            balancePaise > 0 -> SurfaceReceivable
            else -> SurfacePayable
        }
    Surface(
        shape = RoundedCornerShape(LedgerVisualTokens.HeroRadius),
        color = background,
        shadowElevation = LedgerVisualTokens.CardElevation,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
    ) {
        Row(
            Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text =
                        stringResource(
                            when {
                                settled -> R.string.customer_all_settled
                                balancePaise > 0 -> R.string.customer_you_get
                                else -> R.string.customer_you_give
                            },
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                    color =
                        if (settled) {
                            TextMuted
                        } else if (balancePaise > 0) {
                            ValueIncome
                        } else {
                            ValueLoss
                        },
                )
                if (!settled) {
                    Spacer(Modifier.height(2.dp))
                    AmountText(
                        paise = balancePaise,
                        tone = if (balancePaise > 0) AmountTone.RECEIVABLE else AmountTone.PAYABLE,
                        size = AmountSize.LARGE,
                    )
                }
            }

            // §7.3: below two settled cycles the row is absent, not zero. `null` is the mechanism.
            averageRepaymentDays?.let { days ->
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = stringResource(R.string.customer_avg_days),
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextMuted,
                    )
                    Text(
                        text = pluralStringResource(R.plurals.plural_days, days, days),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = TextPrimary,
                    )
                }
            }
        }
    }
}

/**
 * One entry.
 *
 * Three badges, marking three different things. `entry_opening_label` is the carried-over figure
 * from a paper book. `entry_edited_label` sits on a row that *replaced* another (`supersedes_id` is
 * set) — the superseded row itself is reached through edit history rather than mixed into the
 * ledger. `entry_deleted_label` sits on a row the merchant removed; it is visible by default and
 * struck through (P7, D3).
 */
@Composable
internal fun EntryRow(
    entry: EntryEntity,
    today: LocalDate,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val removed = entry.status == RecordStatus.DELETED
    val given = entry.direction == Direction.GIVEN
    Surface(
        shape = RoundedCornerShape(LedgerVisualTokens.CardRadius),
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, Neutral200),
        shadowElevation = LedgerVisualTokens.CardElevation,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .let { rowModifier -> if (enabled) rowModifier.clickable(onClick = onClick) else rowModifier }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(if (given) R.string.entry_gave else R.string.entry_got),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (removed) TextDisabled else TextPrimary,
                    textDecoration = if (removed) TextDecoration.LineThrough else null,
                )
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = dateText(entry.entryDate, today),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (removed) TextDisabled else TextMuted,
                    )
                    entry.note?.takeIf { it.isNotBlank() }?.let { note ->
                        // Two Text nodes with a spacer, never one concatenated string: Hindi word order
                        // differs and `docs/CONVENTIONS.md` forbids building a sentence by concatenation.
                        Spacer(Modifier.size(8.dp))
                        Text(
                            text = note,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (removed) TextDisabled else TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                EntryBadge(entry = entry, removed = removed)
            }
            AmountText(
                paise = entry.amountPaise,
                tone = AmountTone.ofEntry(given),
                dimmed = removed,
            )
        }
    }
}

@Composable
private fun EntryBadge(
    entry: EntryEntity,
    removed: Boolean,
) {
    val badge =
        when {
            entry.kind == EntryKind.OPENING_BALANCE -> R.string.entry_opening_label
            removed -> R.string.entry_deleted_label
            entry.supersedesId != null -> R.string.entry_edited_label
            else -> null
        } ?: return
    Spacer(Modifier.height(4.dp))
    Surface(shape = RoundedCornerShape(6.dp), color = SurfaceSettled) {
        Text(
            text = stringResource(badge),
            style = MaterialTheme.typography.bodySmall,
            color = TextMuted,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

/** §7.1's three mutations, offered on the row they apply to. A removed row offers none of them. */
@Composable
private fun EntryActionSheet(
    entry: EntryEntity,
    readOnly: Boolean,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onReverse: () -> Unit,
    onHistory: () -> Unit,
) {
    var confirmReverse by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    when {
        confirmReverse ->
            ConfirmDialog(
                messageRes = R.string.entry_reverse_confirm,
                confirmRes = R.string.entry_reverse,
                onConfirm = onReverse,
                onDismiss = onDismiss,
            )

        confirmDelete ->
            ConfirmDialog(
                messageRes = R.string.entry_delete_confirm,
                confirmRes = R.string.common_delete,
                onConfirm = onDelete,
                onDismiss = onDismiss,
            )

        else ->
            AlertDialog(
                onDismissRequest = onDismiss,
                title = {
                    Text(
                        stringResource(
                            if (readOnly) {
                                R.string.entry_history_title
                            } else {
                                R.string.entry_edit_title
                            },
                        ),
                    )
                },
                text = {
                    Column {
                        if (!readOnly && entry.status == RecordStatus.ACTIVE) {
                            TextButton(onClick = onEdit, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.common_edit))
                            }
                            TextButton(onClick = { confirmReverse = true }, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.entry_reverse))
                            }
                            TextButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.common_delete))
                            }
                        }
                        if (entry.supersedesId != null) {
                            TextButton(onClick = onHistory, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.entry_view_history))
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
                },
            )
    }
}

@Composable
private fun ConfirmDialog(
    messageRes: Int,
    confirmRes: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(stringResource(messageRes)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(confirmRes)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
