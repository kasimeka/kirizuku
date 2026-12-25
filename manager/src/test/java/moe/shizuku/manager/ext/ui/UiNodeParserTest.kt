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
}
