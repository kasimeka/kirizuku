package moe.shizuku.manager.ext.ui

import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asDoubleOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull

/** Parses declarative Lua UI tables into strongly typed [UiScreenNode] trees with depth/node bounds. */
object UiNodeParser {
    private const val MAX_NODES = 16_384
    private const val MAX_DEPTH = 24
    private const val MAX_SPARKLINE_POINTS = 512
    private const val MAX_PALETTE_CARDS = 32
    private const val MAX_STRIP_SWATCHES = 12
    private const val MAX_LOG_LINES = 3_000

    fun parseScreen(root: LuaValue): UiScreenNode {
        val map = root.asMapOrNull() ?: return UiScreenNode(null, null, null, null, UiNode.ErrorCard("screen must be a table"), null, null)
        val counter = Counter()
        return UiScreenNode(
            topBar = map["top_bar"]?.let { parseTopBar(it) },
            selectionTopBar = map["selection_top_bar"]?.let { parseSelectionTopBar(it) },
            tabs = map["tabs"]?.let { parseTabs(it, counter, 1) },
            filterBar = map["filter_bar"]?.let { parseFilterBar(it) },
            body = map["body"]?.let { parseNode(it, counter, 1) },
            dialog = map["dialog"]?.let { parseDialog(it, counter, 1) },
            sheet = map["sheet"]?.let { parseSheet(it, counter, 1) },
            dimmed = map["dimmed"].asBoolOrNull() == true,
        )
    }

    class Counter {
        var count: Int = 0

        fun take(): Boolean {
            count++
            return count <= MAX_NODES
        }
    }

    private fun parseActions(raw: LuaValue?): List<UiAction> =
        raw.asArrayOrNull().orEmpty().mapNotNull { item ->
            val m = item.asMapOrNull() ?: return@mapNotNull null
            val id = m["id"].asStrOrNull() ?: return@mapNotNull null
            val label = m["label"].asStrOrNull().orEmpty()
            UiAction(
                id = id,
                label = label,
                icon = m["icon"].asStrOrNull(),
                enabled = m["enabled"].asBoolOrNull() ?: true,
            )
        }

    private fun parseTopBar(raw: LuaValue): UiTopBar? {
        val m = raw.asMapOrNull() ?: return null
        val title = m["title"].asStrOrNull() ?: ""
        return UiTopBar(
            title = title,
            subtitle = m["subtitle"].asStrOrNull(),
            back = m["back"].asBoolOrNull() ?: true,
            backId = m["back_id"].asStrOrNull(),
            refresh = m["refresh"].asBoolOrNull() == true,
            refreshing = m["refreshing"].asBoolOrNull() == true,
            switchChecked = m["switch_checked"].asBoolOrNull(),
            switchEnabled = m["switch_enabled"].asBoolOrNull() ?: true,
            switchId = m["switch_id"].asStrOrNull(),
            searchQuery = m["search_query"].asStrOrNull(),
            searchHint = m["search_hint"].asStrOrNull(),
            searchOpen = m["search_open"].asBoolOrNull() == true,
            searchId = m["search_id"].asStrOrNull(),
            searchMode = m["search_mode"].asBoolOrNull() == true,
            searchMatchText = m["search_match_text"].asStrOrNull(),
            searchPrevId = m["search_prev_id"].asStrOrNull(),
            searchNextId = m["search_next_id"].asStrOrNull(),
            searchCloseId = m["search_close_id"].asStrOrNull(),
            filterButton = m["filter_button"]?.let { parseFilterButton(it) },
            displayMenu = m["display_menu"]?.let { parseDisplayMenu(it) },
            actions = parseActions(m["actions"]),
            menu = parseActions(m["menu"]),
        )
    }

    private fun parseFilterButton(raw: LuaValue): UiFilterButton? {
        val m = raw.asMapOrNull() ?: return null
        val id = m["id"].asStrOrNull() ?: return null
        return UiFilterButton(id = id, activeCount = m["active_count"].asIntOrNull() ?: 0)
    }

    private fun parseFilterBar(raw: LuaValue): UiFilterBar? {
        val m = raw.asMapOrNull() ?: return null
        val pills =
            m["pills"].asArrayOrNull().orEmpty().mapNotNull { entry ->
                val pm = entry.asMapOrNull() ?: return@mapNotNull null
                val id = pm["id"].asStrOrNull() ?: return@mapNotNull null
                val label = pm["label"].asStrOrNull() ?: return@mapNotNull null
                UiFilterPill(id = id, label = label, operatorLabel = pm["operator"].asStrOrNull())
            }
        return UiFilterBar(pills = pills, clearId = m["clear_id"].asStrOrNull())
    }

    private fun parseDisplayMenu(raw: LuaValue): UiDisplayMenu? {
        val m = raw.asMapOrNull() ?: return null
        val id = m["id"].asStrOrNull() ?: "display"
        val orders =
            m["orders"].asArrayOrNull().orEmpty().mapNotNull { entry ->
                val om = entry.asMapOrNull() ?: return@mapNotNull null
                val value = om["value"].asStrOrNull() ?: return@mapNotNull null
                UiChoiceOption(value = value, label = om["label"].asStrOrNull() ?: value)
            }
        val switches =
            m["switches"].asArrayOrNull().orEmpty().mapNotNull { entry ->
                val sm = entry.asMapOrNull() ?: return@mapNotNull null
                val sid = sm["id"].asStrOrNull() ?: return@mapNotNull null
                UiDisplaySwitch(
                    id = sid,
                    label = sm["label"].asStrOrNull() ?: sid,
                    checked = sm["checked"].asBoolOrNull() == true,
                )
            }
        return UiDisplayMenu(
            id = id,
            orders = orders,
            selectedOrder = m["selected_order"].asStrOrNull().orEmpty(),
            switches = switches,
            actions = parseActions(m["actions"]),
        )
    }

    private fun parseSelectionTopBar(raw: LuaValue): UiSelectionTopBar? {
        val m = raw.asMapOrNull() ?: return null
        return UiSelectionTopBar(
            count = m["count"].asIntOrNull() ?: 0,
            total = m["total"].asIntOrNull() ?: 0,
            closeId = m["close_id"].asStrOrNull() ?: "selection_close",
            selectAllId = m["select_all_id"].asStrOrNull() ?: "selection_all",
            actions = parseActions(m["actions"]),
        )
    }

    private fun parseTabs(raw: LuaValue, counter: Counter, depth: Int): UiTabs? {
        val m = raw.asMapOrNull() ?: return null
        val id = m["id"].asStrOrNull() ?: "tabs"
        val items =
            m["items"].asArrayOrNull().orEmpty().mapNotNull { entry ->
                val tabMap = entry.asMapOrNull() ?: return@mapNotNull null
                val tabId = tabMap["id"].asStrOrNull() ?: return@mapNotNull null
                val label = tabMap["label"].asStrOrNull() ?: tabId
                val content = tabMap["content"]?.let { parseNode(it, counter, depth + 1) } ?: return@mapNotNull null
                UiTabItem(id = tabId, label = label, content = content)
            }
        return UiTabs(
            id = id,
            selectedIndex = (m["selected_index"].asIntOrNull() ?: 0).coerceIn(0, (items.size - 1).coerceAtLeast(0)),
            items = items,
            swipeEnabled = m["swipe_enabled"].asBoolOrNull() ?: true,
        )
    }

    private fun parseChip(raw: LuaValue): UiStatusChip? {
        val m = raw.asMapOrNull() ?: return null
        val text = m["text"].asStrOrNull() ?: return null
        return UiStatusChip(text = text, emphasis = ChipEmphasis.fromId(m["emphasis"].asStrOrNull()))
    }

    private fun parseChildren(raw: LuaValue?, counter: Counter, depth: Int): List<UiNode> =
        raw.asArrayOrNull().orEmpty().mapNotNull { parseNode(it, counter, depth + 1) }

    fun parseNode(raw: LuaValue, counter: Counter = Counter(), depth: Int = 0): UiNode {
        if (depth > MAX_DEPTH || !counter.take()) return UiNode.Note("UI tree limit exceeded", error = true)
        val m = raw.asMapOrNull() ?: return UiNode.Note("UI node must be a table", error = true)
        return when (val type = m["type"].asStrOrNull()) {
            "list" ->
                UiNode.ListContainer(
                    id = m["id"].asStrOrNull(),
                    items = parseChildren(m["items"], counter, depth),
                    spacingDp = m["spacing_dp"].asIntOrNull() ?: 12,
                    refreshing = m["refreshing"].asBoolOrNull() == true,
                    onRefreshId = m["on_refresh_id"].asStrOrNull(),
                    fillHeight = m["fill_height"].asBoolOrNull() == true,
                )
            "column" -> UiNode.Column(parseChildren(m["children"], counter, depth), m["spacing_dp"].asIntOrNull() ?: 8)
            "row" ->
                UiNode.Row(
                    children = parseChildren(m["children"], counter, depth),
                    spacingDp = m["spacing_dp"].asIntOrNull() ?: 8,
                    scrollable = m["scrollable"].asBoolOrNull() == true,
                    imePadding = m["ime_padding"].asBoolOrNull() == true,
                )
            "flow_row" -> UiNode.FlowRow(parseChildren(m["children"], counter, depth), m["spacing_dp"].asIntOrNull() ?: 8)
            "segmented_card" ->
                UiNode.SegmentedCard(
                    child = m["child"]?.let { parseNode(it, counter, depth + 1) } ?: UiNode.Empty(""),
                    selected = m["selected"].asBoolOrNull() == true,
                    dimmed = m["dimmed"].asBoolOrNull() == true,
                    tone = CardTone.fromId(m["tone"].asStrOrNull()),
                    onClickId = m["on_click_id"].asStrOrNull(),
                    onLongClickId = m["on_long_click_id"].asStrOrNull(),
                )
            "segmented_column" -> UiNode.SegmentedColumn(parseChildren(m["items"], counter, depth))
            "list_item" ->
                UiNode.ListItem(
                    id = m["id"].asStrOrNull(),
                    headline = m["headline"].asStrOrNull().orEmpty(),
                    supporting = m["supporting"].asStrOrNull(),
                    icon = m["icon"].asStrOrNull(),
                    iconDrawable = m["icon_drawable"].asStrOrNull(),
                    trailingChevron = m["trailing_chevron"].asBoolOrNull() == true,
                    trailingText = m["trailing_text"].asStrOrNull(),
                    switchChecked = m["switch_checked"].asBoolOrNull(),
                    switchEnabled = m["switch_enabled"].asBoolOrNull() ?: true,
                    switchId = m["switch_id"].asStrOrNull(),
                    checkboxChecked = m["checkbox_checked"].asBoolOrNull(),
                    enabled = m["enabled"].asBoolOrNull() ?: true,
                    dimmed = m["dimmed"].asBoolOrNull() == true,
                    onLongClickId = m["on_long_click_id"].asStrOrNull(),
                    chip = m["chip"]?.let(::parseChip),
                    actionId = m["action_id"].asStrOrNull(),
                    actionIcon = m["action_icon"].asStrOrNull(),
                    actionLabel = m["action_label"].asStrOrNull(),
                    action2Id = m["action2_id"].asStrOrNull(),
                    action2Icon = m["action2_icon"].asStrOrNull(),
                    action2Label = m["action2_label"].asStrOrNull(),
                )
            "app_row" ->
                UiNode.AppRow(
                    id = m["id"].asStrOrNull().orEmpty(),
                    packageName = m["package_name"].asStrOrNull().orEmpty(),
                    userId = m["user_id"].asIntOrNull() ?: 0,
                    label = m["label"].asStrOrNull(),
                    subtitle = m["subtitle"].asStrOrNull(),
                    alsoInText = m["also_in_text"].asStrOrNull(),
                    system = m["system"].asBoolOrNull() == true,
                    pinned = m["pinned"].asBoolOrNull() == true,
                    showPin = m["show_pin"].asBoolOrNull() ?: true,
                    pinId = m["pin_id"].asStrOrNull(),
                    selected = m["selected"].asBoolOrNull() == true,
                    selecting = m["selecting"].asBoolOrNull() == true,
                    switchChecked = m["switch_checked"].asBoolOrNull(),
                    switchEnabled = m["switch_enabled"].asBoolOrNull() ?: true,
                    switchId = m["switch_id"].asStrOrNull(),
                    trailingText = m["trailing_text"].asStrOrNull(),
                    trailingIcon = m["trailing_icon"].asStrOrNull(),
                    trailingChevron = m["trailing_chevron"].asBoolOrNull() == true,
                    actionId = m["action_id"].asStrOrNull(),
                    actionLabel = m["action_label"].asStrOrNull(),
                    actionIcon = m["action_icon"].asStrOrNull(),
                    chips = m["chips"].asArrayOrNull().orEmpty().mapNotNull(::parseChip),
                    footer = m["footer"]?.let { parseNode(it, counter, depth + 1) },
                    onLongClickId = m["on_long_click_id"].asStrOrNull(),
                )
            "expressive_card" ->
                UiNode.ExpressiveCard(
                    id = m["id"].asStrOrNull(),
                    icon = m["icon"].asStrOrNull() ?: "outlined.extension",
                    title = m["title"].asStrOrNull().orEmpty(),
                    body = m["body"].asStrOrNull(),
                    enabled = m["enabled"].asBoolOrNull() ?: true,
                )
            "section_header" -> UiNode.SectionHeader(m["text"].asStrOrNull().orEmpty())
            "section_title" -> UiNode.SectionTitle(m["text"].asStrOrNull().orEmpty())
            "note" -> UiNode.Note(m["text"].asStrOrNull().orEmpty(), error = m["error"].asBoolOrNull() == true)
            "text" ->
                UiNode.TextBlock(
                    text = m["text"].asStrOrNull().orEmpty(),
                    monospace = m["monospace"].asBoolOrNull() == true,
                    scrollable = m["scrollable"].asBoolOrNull() == true,
                )
            "icon_action" ->
                UiNode.IconAction(
                    id = m["id"].asStrOrNull().orEmpty(),
                    icon = m["icon"].asStrOrNull() ?: "outlined.widgets",
                    label = m["label"].asStrOrNull().orEmpty(),
                    enabled = m["enabled"].asBoolOrNull() ?: true,
                )
            "button" ->
                UiNode.Button(
                    id = m["id"].asStrOrNull().orEmpty(),
                    label = m["label"].asStrOrNull().orEmpty(),
                    quiet = m["quiet"].asBoolOrNull() == true,
                    enabled = m["enabled"].asBoolOrNull() ?: true,
                )
            "switch" ->
                UiNode.SwitchRow(
                    id = m["id"].asStrOrNull().orEmpty(),
                    label = m["label"].asStrOrNull().orEmpty(),
                    supporting = m["supporting"].asStrOrNull(),
                    checked = m["checked"].asBoolOrNull() == true,
                    enabled = m["enabled"].asBoolOrNull() ?: true,
                )
            "choice_row" ->
                UiNode.ChoiceRow(
                    id = m["id"].asStrOrNull().orEmpty(),
                    label = m["label"].asStrOrNull().orEmpty(),
                    supporting = m["supporting"].asStrOrNull(),
                    selected = m["selected"].asBoolOrNull() == true,
                    enabled = m["enabled"].asBoolOrNull() ?: true,
                )
            "segmented_choice" ->
                UiNode.SegmentedChoice(
                    id = m["id"].asStrOrNull().orEmpty(),
                    options =
                        m["options"].asArrayOrNull().orEmpty().mapNotNull { entry ->
                            val om = entry.asMapOrNull() ?: return@mapNotNull null
                            val value = om["value"].asStrOrNull() ?: return@mapNotNull null
                            UiChoiceOption(value, om["label"].asStrOrNull() ?: value)
                        },
                    selected = m["selected"].asStrOrNull().orEmpty(),
                )
            "filter_chip" ->
                UiNode.FilterChip(
                    id = m["id"].asStrOrNull().orEmpty(),
                    label = m["label"].asStrOrNull().orEmpty(),
                    selected = m["selected"].asBoolOrNull() == true,
                    enabled = m["enabled"].asBoolOrNull() ?: true,
                )
            "assist_chip" ->
                UiNode.AssistChip(
                    id = m["id"].asStrOrNull().orEmpty(),
                    label = m["label"].asStrOrNull().orEmpty(),
                    enabled = m["enabled"].asBoolOrNull() ?: true,
                )
            "status_chip" ->
                UiNode.StatusChip(
                    UiStatusChip(
                        text = m["text"].asStrOrNull().orEmpty(),
                        emphasis = ChipEmphasis.fromId(m["emphasis"].asStrOrNull()),
                    )
                )
            "text_field" ->
                UiNode.TextField(
                    id = m["id"].asStrOrNull().orEmpty(),
                    value = m["value"].asStrOrNull().orEmpty(),
                    label = m["label"].asStrOrNull(),
                    placeholder = m["placeholder"].asStrOrNull(),
                    error = m["error"].asStrOrNull(),
                    monospace = m["monospace"].asBoolOrNull() == true,
                    singleLine = m["single_line"].asBoolOrNull() ?: true,
                    numeric = m["numeric"].asBoolOrNull() == true,
                    enabled = m["enabled"].asBoolOrNull() ?: true,
                    submitId = m["submit_id"].asStrOrNull(),
                    pill = m["pill"].asBoolOrNull() == true,
                )
            "search_field" ->
                UiNode.SearchField(
                    id = m["id"].asStrOrNull().orEmpty(),
                    query = m["query"].asStrOrNull().orEmpty(),
                    hint = m["hint"].asStrOrNull().orEmpty(),
                    watchOpen = m["watch_open"].asBoolOrNull() == true,
                )
            "slider" ->
                UiNode.Slider(
                    id = m["id"].asStrOrNull().orEmpty(),
                    value = (m["value"].asDoubleOrNull() ?: 0.0).toFloat(),
                    min = (m["min"].asDoubleOrNull() ?: 0.0).toFloat(),
                    max = (m["max"].asDoubleOrNull() ?: 1.0).toFloat(),
                    label = m["label"].asStrOrNull(),
                )
            "progress" ->
                UiNode.Progress(
                    fraction = m["fraction"].asDoubleOrNull()?.toFloat(),
                    caption = m["caption"].asStrOrNull(),
                    tone = UiTone.fromId(m["tone"].asStrOrNull()),
                    heightDp = m["height_dp"].asIntOrNull()?.coerceIn(2, 24),
                )
            "sparkline" ->
                UiNode.Sparkline(
                    caption = m["caption"].asStrOrNull().orEmpty(),
                    detail = m["detail"].asStrOrNull().orEmpty(),
                    values =
                        m["values"].asArrayOrNull().orEmpty()
                            .take(MAX_SPARKLINE_POINTS)
                            .mapNotNull { it.asDoubleOrNull()?.toFloat() }
                            .filter { it.isFinite() },
                    tone = UiTone.fromId(m["tone"].asStrOrNull()),
                )
            "metric_card" -> {
                val fraction = m["fraction"].asDoubleOrNull()?.toFloat()?.coerceIn(0f, 1f)
                val tone = UiTone.fromId(m["tone"].asStrOrNull())
                val valueText = m["value_text"].asStrOrNull()
                if (valueText != null) {
                    UiNode.MetricCard.Headline(
                        valueText = valueText,
                        subtitle = m["subtitle"].asStrOrNull().orEmpty(),
                        fraction = fraction,
                        tone = tone,
                    )
                } else {
                    UiNode.MetricCard.Measure(
                        label = m["label"].asStrOrNull().orEmpty(),
                        detail = m["detail"].asStrOrNull().orEmpty(),
                        fraction = fraction,
                        tone = tone,
                    )
                }
            }
            "palette_grid" -> {
                val id = m["id"].asStrOrNull().orEmpty()
                val columns = (m["columns"].asIntOrNull() ?: 3).coerceIn(1, 4)
                val cards =
                    m["items"].asArrayOrNull().orEmpty().take(MAX_PALETTE_CARDS).mapNotNull { entry ->
                        val cm = entry.asMapOrNull() ?: return@mapNotNull null
                        val value = cm["value"].asStrOrNull() ?: return@mapNotNull null
                        val strip =
                            cm["strip_argbs"].asArrayOrNull().orEmpty()
                                .take(MAX_STRIP_SWATCHES)
                                .mapNotNull { it.asIntOrNull() }
                        UiPaletteCard(
                            value = value,
                            label = cm["label"].asStrOrNull() ?: value,
                            selected = cm["selected"].asBoolOrNull() == true,
                            surfaceArgb = cm["surface_argb"].asIntOrNull() ?: 0,
                            onSurfaceArgb = cm["on_surface_argb"].asIntOrNull() ?: 0,
                            primaryArgb = cm["primary_argb"].asIntOrNull() ?: 0,
                            onPrimaryArgb = cm["on_primary_argb"].asIntOrNull() ?: 0,
                            primaryContainerArgb = cm["primary_container_argb"].asIntOrNull() ?: 0,
                            onPrimaryContainerArgb = cm["on_primary_container_argb"].asIntOrNull() ?: 0,
                            stripArgbs = strip,
                        )
                    }
                UiNode.PaletteGrid(id = id, columns = columns, items = cards)
            }
            "color_bar" ->
                UiNode.ColorBar(
                    label = m["label"].asStrOrNull().orEmpty(),
                    hex = m["hex"].asStrOrNull().orEmpty(),
                    argb = m["argb"].asIntOrNull() ?: 0,
                )
            "code_log" -> {
                val lines =
                    m["lines"].asArrayOrNull().orEmpty().take(MAX_LOG_LINES).mapIndexedNotNull { idx, entry ->
                        val lm = entry.asMapOrNull() ?: return@mapIndexedNotNull null
                        UiLogLine(
                            id = lm["id"].asStrOrNull() ?: idx.toString(),
                            prefix = lm["prefix"].asStrOrNull(),
                            boldTag = lm["bold_tag"].asStrOrNull(),
                            text = lm["text"].asStrOrNull().orEmpty(),
                            tone = LogLineTone.fromId(lm["tone"].asStrOrNull()),
                            clickableId = lm["clickable_id"].asStrOrNull(),
                        )
                    }
                UiNode.CodeLog(
                    id = m["id"].asStrOrNull(),
                    lines = lines,
                    emptyText = m["empty_text"].asStrOrNull(),
                    highlightQuery = m["highlight_query"].asStrOrNull(),
                    activeMatchIndex = m["active_match_index"].asIntOrNull() ?: -1,
                    scrollToIndex = m["scroll_to_index"].asIntOrNull(),
                    scrollToToken = m["scroll_to_token"].asIntOrNull() ?: 0,
                    autoFollow = m["auto_follow"].asBoolOrNull() == true,
                    selectable = m["selectable"].asBoolOrNull() == true,
                    showJumpToBottom = m["show_jump_to_bottom"].asBoolOrNull() == true,
                    jumpToBottomLabel = m["jump_to_bottom_label"].asStrOrNull(),
                )
            }
            "empty" -> UiNode.Empty(m["text"].asStrOrNull().orEmpty())
            "loading" -> UiNode.Loading(m["text"].asStrOrNull())
            "error_card" ->
                UiNode.ErrorCard(
                    message = m["message"].asStrOrNull().orEmpty(),
                    actionId = m["action_id"].asStrOrNull(),
                    actionLabel = m["action_label"].asStrOrNull(),
                )
            else -> UiNode.Note("Unsupported UI node: $type", error = true)
        }
    }

    private fun parseDialog(raw: LuaValue, counter: Counter, depth: Int): UiDialog? {
        val m = raw.asMapOrNull() ?: return null
        val id = m["id"].asStrOrNull() ?: "dialog"
        val title = m["title"].asStrOrNull().orEmpty()
        return when (m["type"].asStrOrNull()) {
            "confirm_dialog" ->
                UiDialog.Confirm(
                    id = id,
                    title = title,
                    message = m["message"].asStrOrNull().orEmpty(),
                    confirmLabel = m["confirm_label"].asStrOrNull() ?: "OK",
                    dismissLabel = m["dismiss_label"].asStrOrNull(),
                    content = m["content"]?.let { parseNode(it, counter, depth + 1) },
                )
            "alert_dialog" ->
                UiDialog.Alert(
                    id = id,
                    title = title,
                    message = m["message"].asStrOrNull(),
                    confirmLabel = m["confirm_label"].asStrOrNull() ?: "OK",
                    actions = parseActions(m["actions"]),
                    content = m["content"]?.let { parseNode(it, counter, depth + 1) },
                )
            "name_dialog" ->
                UiDialog.Name(
                    id = id,
                    title = title,
                    label = m["label"].asStrOrNull().orEmpty(),
                    initial = m["initial"].asStrOrNull().orEmpty(),
                )
            "progress_dialog" ->
                UiDialog.Progress(
                    id = id,
                    title = title,
                    fraction = m["fraction"].asDoubleOrNull()?.toFloat(),
                    caption = m["caption"].asStrOrNull(),
                    cancellable = m["cancellable"].asBoolOrNull() == true,
                    content = m["content"]?.let { parseNode(it, counter, depth + 1) },
                )
            "done_dialog" ->
                UiDialog.Done(
                    id = id,
                    title = title,
                    message = m["message"].asStrOrNull().orEmpty(),
                    content = m["content"]?.let { parseNode(it, counter, depth + 1) },
                )
            "cancel_dialog" ->
                UiDialog.Cancel(
                    id = id,
                    title = title,
                    content = m["content"]?.let { parseNode(it, counter, depth + 1) } ?: UiNode.Empty(""),
                )
            else -> null
        }
    }

    private fun parseSheet(raw: LuaValue, counter: Counter, depth: Int): UiSheet? {
        val m = raw.asMapOrNull() ?: return null
        val id = m["id"].asStrOrNull() ?: "sheet"
        val title = m["title"].asStrOrNull().orEmpty()
        val content = m["content"]?.let { parseNode(it, counter, depth + 1) } ?: return null
        return UiSheet(id = id, title = title, content = content)
    }
}
