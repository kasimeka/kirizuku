package moe.shizuku.manager.ext.ui

import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiNodeParserTest {

    @Test
    fun `parses screen with top_bar filter_bar display_menu app_row and dialog`() {
        val tree =
            LuaValue.map(
                "top_bar" to
                    LuaValue.map(
                        "title" to LuaValue.of("Firewall"),
                        "back" to LuaValue.Bool(true),
                        "switch_id" to LuaValue.of("gate"),
                        "switch_checked" to LuaValue.Bool(true),
                        "filter_button" to LuaValue.map("id" to LuaValue.of("open_filter"), "active_count" to LuaValue.of(2)),
                        "display_menu" to
                            LuaValue.map(
                                "id" to LuaValue.of("sort"),
                                "selected_order" to LuaValue.of("name"),
                                "orders" to LuaValue.array(LuaValue.map("value" to LuaValue.of("name"), "label" to LuaValue.of("Name"))),
                                "switches" to LuaValue.array(LuaValue.map("id" to LuaValue.of("keep"), "label" to LuaValue.of("Keep"), "checked" to LuaValue.Bool(true))),
                            ),
                    ),
                "filter_bar" to
                    LuaValue.map(
                        "clear_id" to LuaValue.of("clear_filters"),
                        "pills" to LuaValue.array(LuaValue.map("id" to LuaValue.of("p1"), "label" to LuaValue.of("Blocked"))),
                    ),
                "body" to
                    LuaValue.map(
                        "type" to LuaValue.of("list"),
                        "items" to
                            LuaValue.array(
                                LuaValue.map(
                                    "type" to LuaValue.of("app_row"),
                                    "id" to LuaValue.of("row:0:com.example"),
                                    "package_name" to LuaValue.of("com.example"),
                                    "user_id" to LuaValue.of(0),
                                    "chips" to LuaValue.array(LuaValue.map("text" to LuaValue.of("User"), "emphasis" to LuaValue.of("user"))),
                                )
                            ),
                    ),
                "dialog" to
                    LuaValue.map(
                        "type" to LuaValue.of("confirm_dialog"),
                        "id" to LuaValue.of("confirm_bulk"),
                        "title" to LuaValue.of("Apply?"),
                        "message" to LuaValue.of("Update 3 apps"),
                    ),
            )

        val screen = UiNodeParser.parseScreen(tree)
        assertEquals("Firewall", screen.topBar?.title)
        assertEquals(2, screen.topBar?.filterButton?.activeCount)
        assertEquals("name", screen.topBar?.displayMenu?.selectedOrder)
        assertEquals(1, screen.filterBar?.pills?.size)
        val body = screen.body as UiNode.ListContainer
        val row = body.items.single() as UiNode.AppRow
        assertEquals("com.example", row.packageName)
        assertEquals(ChipEmphasis.USER, row.chips.single().emphasis)
        assertNotNull(screen.dialog)
        assertTrue(screen.dialog is UiDialog.Confirm)
    }

    @Test
    fun `bounds excessive nesting depth`() {
        var node: LuaValue = LuaValue.map("type" to LuaValue.of("empty"), "text" to LuaValue.of("leaf"))
        repeat(30) {
            node = LuaValue.map("type" to LuaValue.of("column"), "children" to LuaValue.array(node))
        }
        val parsed = UiNodeParser.parseNode(node)
        assertTrue(parsed is UiNode.Column)
    }

    @Test
    fun `parses sparkline metric cards progress tone card tone and app_row extras`() {
        val spark =
            UiNodeParser.parseNode(
                LuaValue.map(
                    "type" to LuaValue.of("sparkline"),
                    "caption" to LuaValue.of("Level"),
                    "detail" to LuaValue.of("80% → 70%"),
                    "tone" to LuaValue.of("tertiary"),
                    "values" to LuaValue.array(LuaValue.of(80.0), LuaValue.of(Double.NaN), LuaValue.of(70.0)),
                )
            ) as UiNode.Sparkline
        assertEquals(UiTone.TERTIARY, spark.tone)
        assertEquals(listOf(80f, 70f), spark.values)

        val headline =
            UiNodeParser.parseNode(
                LuaValue.map(
                    "type" to LuaValue.of("metric_card"),
                    "value_text" to LuaValue.of("85%"),
                    "subtitle" to LuaValue.of("Charging"),
                    "fraction" to LuaValue.of(0.85),
                    "tone" to LuaValue.of("tertiary"),
                )
            ) as UiNode.MetricCard.Headline
        assertEquals("85%", headline.valueText)
        assertEquals(UiTone.TERTIARY, headline.tone)

        val measure =
            UiNodeParser.parseNode(
                LuaValue.map(
                    "type" to LuaValue.of("metric_card"),
                    "label" to LuaValue.of("Memory"),
                    "detail" to LuaValue.of("4.0 GB / 8.0 GB"),
                    "fraction" to LuaValue.of(0.5),
                )
            ) as UiNode.MetricCard.Measure
        assertEquals("Memory", measure.label)
        assertEquals(UiTone.PRIMARY, measure.tone)

        val progress =
            UiNodeParser.parseNode(
                LuaValue.map(
                    "type" to LuaValue.of("progress"),
                    "fraction" to LuaValue.of(0.7),
                    "tone" to LuaValue.of("error"),
                    "height_dp" to LuaValue.of(8),
                )
            ) as UiNode.Progress
        assertEquals(UiTone.ERROR, progress.tone)
        assertEquals(8, progress.heightDp)

        val card =
            UiNodeParser.parseNode(
                LuaValue.map(
                    "type" to LuaValue.of("segmented_card"),
                    "tone" to LuaValue.of("error"),
                    "child" to LuaValue.map("type" to LuaValue.of("note"), "text" to LuaValue.of("Hot")),
                )
            ) as UiNode.SegmentedCard
        assertEquals(CardTone.ERROR, card.tone)

        val row =
            UiNodeParser.parseNode(
                LuaValue.map(
                    "type" to LuaValue.of("app_row"),
                    "id" to LuaValue.of("app:com.example"),
                    "package_name" to LuaValue.of("com.example"),
                    "also_in_text" to LuaValue.of("Also in user 10"),
                    "trailing_text" to LuaValue.of("Auto"),
                    "trailing_icon" to LuaValue.of("outlined.screen_rotation"),
                    "trailing_chevron" to LuaValue.Bool(true),
                    "action_id" to LuaValue.of("restart:com.example"),
                    "action_icon" to LuaValue.of("outlined.restart_alt"),
                    "action_label" to LuaValue.of("Restart"),
                )
            ) as UiNode.AppRow
        assertEquals("Also in user 10", row.alsoInText)
        assertEquals("Auto", row.trailingText)
        assertEquals("outlined.screen_rotation", row.trailingIcon)
        assertTrue(row.trailingChevron)
        assertEquals("restart:com.example", row.actionId)
    }
}
