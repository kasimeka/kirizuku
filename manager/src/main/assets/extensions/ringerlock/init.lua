local ui = kiri.ui
local t = require("strings")

local function read_status()
  return kiri.value(kiri.ringer.status(), {
    supported = false,
    enabled = false,
    locked = false,
    has_work = false,
    shizuku_running = false,
  })
end

local function refresh()
  kiri.latest("status", function()
    kiri.commit(read_status())
  end)
end

return {
  is_supported = function()
    return read_status().supported
  end,

  is_active = function()
    return read_status().has_work
  end,

  init = function()
    refresh()
    return { supported = false }
  end,

  update = function(state, event)
    if event.type == "resume" or (event.type == "click" and event.id == "refresh") then
      refresh()
    end
    return state
  end,

  view = function(state)
    local summary = state.supported and t("ringer_lock_on_summary") or t("ringer_lock_off_summary")
    return ui.screen {
      top_bar = ui.top_bar { title = t("sound_lock"), back = true },
      body = ui.list {
        spacing_dp = 13,
        items = {
          ui.note { text = t("ringer_lock_summary") },
          ui.segmented_card {
            child = ui.list_item {
              headline = t("ringer_lock_switch"),
              supporting = summary,
            },
          },
          ui.note { text = t("ringer_lock_requirements") },
        },
      },
    }
  end,
}
