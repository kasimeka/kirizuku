package moe.shizuku.manager.ext.ui

/** Closed declarative AST of Material 3 Expressive UI nodes emitted by Lua extensions. */
data class UiScreenNode(
    val topBar: UiTopBar?,
    val selectionTopBar: UiSelectionTopBar?,
    val tabs: UiTabs?,
    val filterBar: UiFilterBar? = null,
    val body: UiNode?,
    val dialog: UiDialog?,
    val sheet: UiSheet?,
    val dimmed: Boolean = false,
)

data class UiAction(
    val id: String,
    val label: String,
    val icon: String? = null,
    val enabled: Boolean = true,
)

data class UiTopBar(
    val title: String,
    val subtitle: String? = null,
    val back: Boolean = true,
    val backId: String? = null,
    val refresh: Boolean = false,
    val refreshing: Boolean = false,
    val switchChecked: Boolean? = null,
    val switchEnabled: Boolean = true,
    val switchId: String? = null,
    val searchQuery: String? = null,
    val searchHint: String? = null,
    val searchOpen: Boolean = false,
    val searchId: String? = null,
    val searchMode: Boolean = false,
    val searchMatchText: String? = null,
    val searchPrevId: String? = null,
    val searchNextId: String? = null,
    val searchCloseId: String? = null,
    val filterButton: UiFilterButton? = null,
    val displayMenu: UiDisplayMenu? = null,
    val actions: List<UiAction> = emptyList(),
    val menu: List<UiAction> = emptyList(),
)

data class UiFilterButton(
    val id: String,
    val activeCount: Int = 0,
)

data class UiFilterPill(
    val id: String,
    val label: String,
    val operatorLabel: String? = null,
)

data class UiFilterBar(
    val pills: List<UiFilterPill> = emptyList(),
    val clearId: String? = null,
)

data class UiDisplayMenu(
    val id: String,
    val orders: List<UiChoiceOption>,
    val selectedOrder: String,
    val switches: List<UiDisplaySwitch> = emptyList(),
    val actions: List<UiAction> = emptyList(),
)

data class UiDisplaySwitch(
    val id: String,
    val label: String,
    val checked: Boolean,
)

data class UiSelectionTopBar(
    val count: Int,
    val total: Int,
    val closeId: String = "selection_close",
    val selectAllId: String = "selection_all",
    val actions: List<UiAction> = emptyList(),
)

data class UiTabItem(
    val id: String,
    val label: String,
    val content: UiNode,
)

data class UiTabs(
    val id: String,
    val selectedIndex: Int,
    val items: List<UiTabItem>,
    val swipeEnabled: Boolean = true,
)

enum class UiTone {
    PRIMARY,
    TERTIARY,
    ERROR;

    companion object {
        fun fromId(raw: String?): UiTone =
            when (raw) {
                "tertiary" -> TERTIARY
                "error" -> ERROR
                else -> PRIMARY
            }
    }
}

enum class CardTone {
    DEFAULT,
    HIGH,
    ERROR;

    companion object {
        fun fromId(raw: String?): CardTone =
            when (raw) {
                "high" -> HIGH
                "error" -> ERROR
                else -> DEFAULT
            }
    }
}

sealed interface UiNode {
    data class ListContainer(
        val id: String? = null,
        val items: List<UiNode>,
        val spacingDp: Int = 12,
        val refreshing: Boolean = false,
        val onRefreshId: String? = null,
        val fillHeight: Boolean = false,
    ) : UiNode

    data class Column(val children: List<UiNode>, val spacingDp: Int = 8) : UiNode

    data class Row(
        val children: List<UiNode>,
        val spacingDp: Int = 8,
        val scrollable: Boolean = false,
        val imePadding: Boolean = false,
    ) : UiNode

    data class FlowRow(val children: List<UiNode>, val spacingDp: Int = 8) : UiNode

    data class SegmentedCard(
        val child: UiNode,
        val selected: Boolean = false,
        val dimmed: Boolean = false,
        val tone: CardTone = CardTone.DEFAULT,
        val onClickId: String? = null,
        val onLongClickId: String? = null,
    ) : UiNode

    data class SegmentedColumn(val items: List<UiNode>) : UiNode

    data class ListItem(
        val id: String? = null,
        val headline: String,
        val supporting: String? = null,
        val icon: String? = null,
        val iconDrawable: String? = null,
        val trailingChevron: Boolean = false,
        val trailingText: String? = null,
        val switchChecked: Boolean? = null,
        val switchEnabled: Boolean = true,
        val switchId: String? = null,
        val checkboxChecked: Boolean? = null,
        val enabled: Boolean = true,
        val dimmed: Boolean = false,
        val onLongClickId: String? = null,
        val chip: UiStatusChip? = null,
        val actionId: String? = null,
        val actionIcon: String? = null,
        val actionLabel: String? = null,
        val action2Id: String? = null,
        val action2Icon: String? = null,
        val action2Label: String? = null,
    ) : UiNode

    data class AppRow(
        val id: String,
        val packageName: String,
        val userId: Int,
        val label: String? = null,
        val subtitle: String? = null,
        val alsoInText: String? = null,
        val system: Boolean = false,
        val pinned: Boolean = false,
        val showPin: Boolean = true,
        val pinId: String? = null,
        val selected: Boolean = false,
        val selecting: Boolean = false,
        val switchChecked: Boolean? = null,
        val switchEnabled: Boolean = true,
        val switchId: String? = null,
        val trailingText: String? = null,
        val trailingIcon: String? = null,
        val trailingChevron: Boolean = false,
        val actionId: String? = null,
        val actionLabel: String? = null,
        val actionIcon: String? = null,
        val chips: List<UiStatusChip> = emptyList(),
        val footer: UiNode? = null,
        val onLongClickId: String? = null,
    ) : UiNode

    data class ExpressiveCard(
        val id: String? = null,
        val icon: String,
        val title: String,
        val body: String? = null,
        val enabled: Boolean = true,
    ) : UiNode

    data class SectionHeader(val text: String) : UiNode

    data class SectionTitle(val text: String) : UiNode

    data class Note(val text: String, val error: Boolean = false) : UiNode

    data class TextBlock(
        val text: String,
        val monospace: Boolean = false,
        val scrollable: Boolean = false,
    ) : UiNode

    data class IconAction(
        val id: String,
        val icon: String,
        val label: String,
        val enabled: Boolean = true,
    ) : UiNode

    data class Button(
        val id: String,
        val label: String,
        val quiet: Boolean = false,
        val enabled: Boolean = true,
    ) : UiNode

    data class SwitchRow(
        val id: String,
        val label: String,
        val supporting: String? = null,
        val checked: Boolean,
        val enabled: Boolean = true,
    ) : UiNode

    data class ChoiceRow(
        val id: String,
        val label: String,
        val supporting: String? = null,
        val selected: Boolean,
        val enabled: Boolean = true,
    ) : UiNode

    data class SegmentedChoice(
        val id: String,
        val options: List<UiChoiceOption>,
        val selected: String,
    ) : UiNode

    data class FilterChip(
        val id: String,
        val label: String,
        val selected: Boolean,
        val enabled: Boolean = true,
    ) : UiNode

    data class AssistChip(
        val id: String,
        val label: String,
        val enabled: Boolean = true,
    ) : UiNode

    data class StatusChip(val chip: UiStatusChip) : UiNode

    data class TextField(
        val id: String,
        val value: String,
        val label: String? = null,
        val placeholder: String? = null,
        val error: String? = null,
        val monospace: Boolean = false,
        val singleLine: Boolean = true,
        val numeric: Boolean = false,
        val enabled: Boolean = true,
        val submitId: String? = null,
        val pill: Boolean = false,
    ) : UiNode

    data class SearchField(
        val id: String,
        val query: String,
        val hint: String,
        val watchOpen: Boolean = false,
    ) : UiNode

    data class Slider(
        val id: String,
        val value: Float,
        val min: Float,
        val max: Float,
        val label: String? = null,
    ) : UiNode

    data class Progress(
        val fraction: Float? = null,
        val caption: String? = null,
        val tone: UiTone = UiTone.PRIMARY,
        val heightDp: Int? = null,
    ) : UiNode

    data class Sparkline(
        val caption: String,
        val detail: String,
        val values: List<Float>,
        val tone: UiTone = UiTone.PRIMARY,
    ) : UiNode

    sealed interface MetricCard : UiNode {
        val tone: UiTone

        data class Headline(
            val valueText: String,
            val subtitle: String,
            val fraction: Float?,
            override val tone: UiTone = UiTone.PRIMARY,
        ) : MetricCard

        data class Measure(
            val label: String,
            val detail: String,
            val fraction: Float?,
            override val tone: UiTone = UiTone.PRIMARY,
        ) : MetricCard
    }

    data class Empty(val text: String) : UiNode

    data class Loading(val text: String? = null) : UiNode

    data class ErrorCard(val message: String, val actionId: String? = null, val actionLabel: String? = null) : UiNode

    data class PaletteGrid(
        val id: String,
        val columns: Int,
        val items: List<UiPaletteCard>,
    ) : UiNode

    data class ColorBar(
        val label: String,
        val hex: String,
        val argb: Int,
    ) : UiNode

    data class CodeLog(
        val id: String? = null,
        val lines: List<UiLogLine>,
        val emptyText: String? = null,
        val highlightQuery: String? = null,
        val activeMatchIndex: Int = -1,
        val scrollToIndex: Int? = null,
        val scrollToToken: Int = 0,
        val autoFollow: Boolean = false,
        val selectable: Boolean = false,
        val showJumpToBottom: Boolean = false,
        val jumpToBottomLabel: String? = null,
    ) : UiNode
}

enum class LogLineTone {
    DEFAULT,
    PRIMARY,
    TERTIARY,
    ERROR,
    MUTED,
    CRASH;

    companion object {
        fun fromId(raw: String?): LogLineTone =
            when (raw) {
                "primary" -> PRIMARY
                "tertiary" -> TERTIARY
                "error" -> ERROR
                "muted" -> MUTED
                "crash" -> CRASH
                else -> DEFAULT
            }
    }
}

data class UiLogLine(
    val id: String,
    val prefix: String? = null,
    val boldTag: String? = null,
    val text: String,
    val tone: LogLineTone = LogLineTone.DEFAULT,
    val clickableId: String? = null,
)

data class UiPaletteCard(
    val value: String,
    val label: String,
    val selected: Boolean,
    val surfaceArgb: Int,
    val onSurfaceArgb: Int,
    val primaryArgb: Int,
    val onPrimaryArgb: Int,
    val primaryContainerArgb: Int,
    val onPrimaryContainerArgb: Int,
    val stripArgbs: List<Int>,
)

data class UiChoiceOption(val value: String, val label: String)

enum class ChipEmphasis {
    NONE,
    SOFT,
    WARN,
    SYSTEM,
    USER,
    HIDDEN;

    companion object {
        fun fromId(raw: String?): ChipEmphasis =
            when (raw) {
                "soft" -> SOFT
                "warn" -> WARN
                "system" -> SYSTEM
                "user" -> USER
                "hidden" -> HIDDEN
                else -> NONE
            }
    }
}

data class UiStatusChip(val text: String, val emphasis: ChipEmphasis = ChipEmphasis.NONE)

sealed interface UiDialog {
    data class Confirm(
        val id: String,
        val title: String,
        val message: String,
        val confirmLabel: String,
        val dismissLabel: String? = null,
        val content: UiNode? = null,
    ) : UiDialog

    data class Alert(
        val id: String,
        val title: String,
        val message: String? = null,
        val confirmLabel: String,
        val actions: List<UiAction> = emptyList(),
        val content: UiNode? = null,
    ) : UiDialog

    data class Name(
        val id: String,
        val title: String,
        val label: String,
        val initial: String,
    ) : UiDialog

    data class Progress(
        val id: String,
        val title: String,
        val fraction: Float? = null,
        val caption: String? = null,
        val cancellable: Boolean = false,
        val content: UiNode? = null,
    ) : UiDialog

    data class Done(
        val id: String,
        val title: String,
        val message: String,
        val content: UiNode? = null,
    ) : UiDialog

    data class Cancel(
        val id: String,
        val title: String,
        val content: UiNode,
    ) : UiDialog
}

data class UiSheet(
    val id: String,
    val title: String,
    val content: UiNode,
)
