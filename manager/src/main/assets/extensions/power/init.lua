local ui = kiri.ui
local t = require("strings")

local ACTIONS = {
  {
    id = "reboot",
    title_key = "power_reboot",
    summary_key = "power_reboot_summary",
    run = function()
      return kiri.power.reboot { mode = "normal" }
    end,
    confirm_key = "power_reboot_confirm",
  },
  {
    id = "recovery",
    title_key = "power_recovery",
    summary_key = "power_recovery_summary",
    run = function()
      return kiri.power.reboot { mode = "recovery" }
    end,
    confirm_key = "power_recovery_confirm",
  },
  {
    id = "bootloader",
    title_key = "power_bootloader",
    summary_key = "power_bootloader_summary",
    run = function()
      return kiri.power.reboot { mode = "bootloader" }
    end,
    confirm_key = "power_bootloader_confirm",
  },
  {
    id = "soft_reboot",
    needs_root = true,
    title_key = "power_soft_reboot",
    summary_key = "power_soft_reboot_summary",
    run = function()
      return kiri.power.reboot { mode = "soft" }
    end,
    confirm_key = "power_soft_reboot_confirm",
  },
  {
    id = "restart_system_ui",
    needs_root = true,
    title_key = "power_restart_system_ui",
    summary_key = "power_restart_system_ui_summary",
    run = function()
      return kiri.power.restart_system_ui()
    end,
    confirm_key = nil,
  },
  {
    id = "power_off",
    title_key = "power_power_off",
    summary_key = "power_power_off_summary",
    run = kiri.power.shutdown,
    confirm_key = "power_power_off_confirm",
  },
  {
    id = "screen_off",
    title_key = "power_screen_off",
    summary_key = "power_screen_off_summary",
    run = kiri.power.screen_off,
    confirm_key = nil,
  },
}

local function find_action(id)
  for _, action in ipairs(ACTIONS) do
    if action.id == id then return action end
  end
  return nil
end

local function send_action(action)
  local status = kiri.shizuku_status()
  if not status.running then
    kiri.toast(t("power_needs_shizuku"))
    return
  end
  kiri.spawn(function()
    local result = action.run()
    if not result.ok then kiri.toast(result.error.message) end
  end)
end

return {
  init = function()
    local status = kiri.shizuku_status()
    return {
      running = status.running,
      is_root = status.uid == 0,
      confirm_id = nil,
    }
  end,

  update = function(state, event)
    if event.type == "resume" then
      local status = kiri.shizuku_status()
      state.running = status.running
      state.is_root = status.uid == 0
      return state
    end

    if event.type == "click" then
      if event.id == "confirm:dismiss" then
        state.confirm_id = nil
        return state
      end
      if event.id == "confirm:confirm" then
        local action = find_action(state.confirm_id)
        state.confirm_id = nil
        if action ~= nil then send_action(action) end
        return state
      end
      local action = find_action(event.id)
      if action ~= nil then
        if action.confirm_key ~= nil then
          state.confirm_id = action.id
        else
          send_action(action)
        end
      end
    end
    return state
  end,

  view = function(state)
    local rows = {}
    for _, action in ipairs(ACTIONS) do
      if state.is_root or not action.needs_root then
        rows[#rows + 1] = ui.list_item {
          id = action.id,
          headline = t(action.title_key),
          supporting = t(action.summary_key),
          enabled = state.running,
        }
      end
    end

    local dialog = nil
    local pending = find_action(state.confirm_id)
    if pending ~= nil then
      dialog = ui.confirm_dialog {
        id = "confirm",
        title = t("are_you_sure"),
        message = t(pending.confirm_key),
        confirm_label = t("continue_label"),
      }
    end

    return ui.screen {
      top_bar = ui.top_bar { title = t("power_title"), back = true },
      body = ui.list {
        spacing_dp = 12,
        items = {
          ui.note {
            text = state.running and t("power_note") or t("power_needs_shizuku"),
            error = not state.running,
          },
          ui.segmented_column { items = rows },
        },
      },
      dialog = dialog,
    }
  end,
}
