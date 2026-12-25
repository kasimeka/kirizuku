local ui = kiri.ui

local ACTIONS = {
  {
    id = "reboot",
    title = "Reboot",
    summary = "Restart the device normally.",
    method = "reboot",
    args = { mode = "normal" },
    confirm = "Restart the device now?",
  },
  {
    id = "recovery",
    title = "Recovery",
    summary = "Reboot into recovery mode.",
    method = "reboot",
    args = { mode = "recovery" },
    confirm = "Reboot into recovery mode now?",
  },
  {
    id = "bootloader",
    title = "Bootloader",
    summary = "Reboot into bootloader / fastboot mode.",
    method = "reboot",
    args = { mode = "bootloader" },
    confirm = "Reboot into bootloader now?",
  },
  {
    id = "power_off",
    title = "Power off",
    summary = "Shut the device down completely.",
    method = "shutdown",
    args = {},
    confirm = "Shut down the device now?",
  },
  {
    id = "screen_off",
    title = "Screen off",
    summary = "Turn off the display immediately.",
    method = "screen_off",
    args = {},
    confirm = nil,
  },
}

local function find_action(id)
  for _, action in ipairs(ACTIONS) do
    if action.id == id then
      return action
    end
  end
  return nil
end

local function send_action(action)
  local status = kiri.shizuku_status()
  if not status.running then
    kiri.toast("Start Shizuku to use power actions.")
    return
  end
  kiri.spawn(function()
    kiri.await("power.actions", action.method, action.args)
  end)
end

return {
  init = function()
    local status = kiri.shizuku_status()
    return {
      running = status.running,
      confirm_id = nil,
    }
  end,

  update = function(state, event)
    if event.type == "resume" then
      state.running = kiri.shizuku_status().running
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
        if action ~= nil then
          send_action(action)
        end
        return state
      end
      local action = find_action(event.id)
      if action ~= nil then
        if action.confirm ~= nil then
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
      rows[#rows + 1] = ui.list_item({
        id = action.id,
        headline = action.title,
        supporting = action.summary,
        enabled = state.running,
      })
    end

    local dialog = nil
    local pending = find_action(state.confirm_id)
    if pending ~= nil then
      dialog = ui.confirm_dialog({
        id = "confirm",
        title = "Are you sure?",
        message = pending.confirm,
        confirm_label = "Continue",
      })
    end

    return ui.screen({
      top_bar = ui.top_bar({ title = "Power", back = true }),
      body = ui.list({
        spacing_dp = 12,
        items = {
          ui.note({
            text = state.running and "Power actions run immediately through the Shizuku shell."
              or "Start Shizuku to use power actions.",
            error = not state.running,
          }),
          ui.segmented_column({ items = rows }),
        },
      }),
      dialog = dialog,
    })
  end,
}
