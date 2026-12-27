local ui = kiri.ui
local t = require("strings")

local function load_tiles()
  kiri.spawn(function()
    local tiles = kiri.value(kiri.quick_tiles.list(), {})
    local s = kiri.state()
    s.tiles = tiles
    s.loading = false
    kiri.commit(s)
  end)
end

return {
  init = function()
    load_tiles()
    return {
      loading = true,
      tiles = {},
    }
  end,

  update = function(state, event)
    if event.type == "resume" then
      load_tiles()
      return state
    end

    if
      event.type == "change"
      and type(event.id) == "string"
      and string.sub(event.id, 1, 5) == "tile:"
    then
      local component = string.sub(event.id, 6)
      local enabled = event.value == true
      for _, tile in ipairs(state.tiles) do
        if tile.component == component then
          tile.enabled = enabled
          break
        end
      end
      kiri.spawn(function()
        kiri.quick_tiles.set_enabled {
          component = component,
          enabled = enabled,
        }
      end)
    end
    return state
  end,

  view = function(state)
    local body
    if state.loading then
      body = ui.loading {}
    else
      local items = {
        ui.note {
          text = t("quick_tiles_note"),
        },
      }
      for _, tile in ipairs(state.tiles) do
        items[#items + 1] = ui.segmented_card {
          child = ui.list_item {
            headline = tile.label,
            icon_drawable = tile.icon_drawable,
            switch_id = "tile:" .. tile.component,
            switch_checked = tile.enabled == true,
          },
        }
      end
      body = ui.list { items = items, spacing_dp = 12 }
    end

    return ui.screen {
      top_bar = ui.top_bar { title = t("quick_tiles"), back = true },
      body = body,
    }
  end,
}
