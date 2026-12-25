local ui = kiri.ui

local function read_status()
  return kiri.call("ringer", "status", {})
    or {
      supported = false,
      enabled = false,
      locked = false,
      current_mode = "UNKNOWN",
      held_mode = "NONE",
      shizuku_running = false,
    }
end

return {
  is_supported = function()
    return kiri.call("ringer", "is_supported", {}) == true
  end,

  is_active = function()
    return kiri.call("ringer", "is_active", {}) == true
  end,

  init = function()
    return read_status()
  end,

  update = function(state, event)
    if event.type == "resume" or (event.type == "click" and event.id == "refresh") then
      return read_status()
    end
    return state
  end,

  view = function(state)
    local summary = state.supported and kiri.i18n("ringer_lock_on_summary") or kiri.i18n("ringer_lock_off_summary")
    return ui.screen({
      top_bar = ui.top_bar({ title = kiri.i18n("sound_lock"), back = true }),
      body = ui.list({
        spacing_dp = 13,
        items = {
          ui.note({ text = kiri.i18n("ringer_lock_summary") }),
          ui.segmented_card({
            child = ui.list_item({
              headline = kiri.i18n("ringer_lock_switch"),
              supporting = summary,
            }),
          }),
          ui.note({ text = kiri.i18n("ringer_lock_requirements") }),
        },
      }),
    })
  end,
}
