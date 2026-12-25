local ui = kiri.ui

local SIZE_MIN, SIZE_MAX = 320, 5000
local DENSITY_MIN, DENSITY_MAX = 100, 1000
local REFRESH_MIN, REFRESH_MAX = 24, 240

local function refresh_readings()
  kiri.spawn(function()
    local read = kiri.await("display", "read", {})
    local s = kiri.state()
    s.running = read.running == true
    if s.running then
      s.size = read.size
      s.density = read.density
      s.min_hz = read.min_hz
      s.max_hz = read.max_hz
      s.modes = read.modes or {}
      if s.size_field == "" then
        s.size_field = read.size or ""
      end
      if s.density_field == "" then
        s.density_field = read.density or ""
      end
      if s.min_field == "" then
        s.min_field = read.min_hz or ""
      end
      if s.max_field == "" then
        s.max_field = read.max_hz or ""
      end
    end
    kiri.commit(s)
  end)
end

local function send_display(label, method, args)
  local status = kiri.shizuku_status()
  if not status.running then
    kiri.toast("Start Shizuku to view or change display settings.")
    return
  end
  kiri.spawn(function()
    local ok = kiri.await("display", method, args or {})
    kiri.toast(ok and (label .. " applied") or (label .. " failed"))
    refresh_readings()
  end)
end

local function parse_number(raw, lo, hi)
  local n = tonumber(raw)
  if n == nil then
    return nil
  end
  n = math.floor(n)
  if n < lo or n > hi then
    return nil
  end
  return n
end

local function text_card(title, summary, current, field_id, value, apply_id, reset_id, numeric, enabled)
  return ui.segmented_card({
    child = ui.column({
      spacing_dp = 8,
      children = {
        ui.section_title({ text = title }),
        ui.note({ text = summary }),
        ui.text({ text = "Current: " .. (current or "default"), monospace = true }),
        ui.text_field({
          id = field_id,
          value = value,
          single_line = true,
          monospace = true,
          numeric = numeric,
          enabled = enabled,
        }),
        ui.row({
          spacing_dp = 8,
          children = {
            ui.button({ id = apply_id, label = "Apply", enabled = enabled }),
            ui.button({ id = reset_id, label = "Reset", quiet = true, enabled = enabled }),
          },
        }),
      },
    }),
  })
end

local function refresh_card(title, summary, current, modes, field_id, value, chip_prefix, apply_id, reset_id, enabled)
  local children = {
    ui.section_title({ text = title }),
    ui.note({ text = summary }),
    ui.text({ text = "Current: " .. (current or "default"), monospace = true }),
  }
  local current_num = current ~= nil and math.floor((tonumber(current) or 0) + 0.5) or nil
  if #modes == 0 then
    children[#children + 1] = ui.note({
      text = "Could not detect refresh modes; enter Hz manually.",
      error = true,
    })
    children[#children + 1] = ui.text_field({
      id = field_id,
      value = value,
      single_line = true,
      monospace = true,
      numeric = true,
      enabled = enabled,
    })
  else
    local chips = {}
    for _, hz in ipairs(modes) do
      chips[#chips + 1] = ui.filter_chip({
        id = chip_prefix .. tostring(hz),
        label = tostring(hz) .. " Hz",
        selected = current_num == hz,
        enabled = enabled,
      })
    end
    children[#children + 1] = ui.flow_row({ spacing_dp = 8, children = chips })
  end

  local buttons = {}
  if #modes == 0 then
    buttons[#buttons + 1] = ui.button({ id = apply_id, label = "Apply", enabled = enabled })
  end
  buttons[#buttons + 1] = ui.button({ id = reset_id, label = "Reset", quiet = true, enabled = enabled })
  children[#children + 1] = ui.row({ spacing_dp = 8, children = buttons })

  return ui.segmented_card({
    child = ui.column({ spacing_dp = 8, children = children }),
  })
end

return {
  init = function()
    local status = kiri.shizuku_status()
    refresh_readings()
    return {
      running = status.running,
      size = nil,
      density = nil,
      min_hz = nil,
      max_hz = nil,
      modes = {},
      size_field = "",
      density_field = "",
      min_field = "",
      max_field = "",
    }
  end,

  update = function(state, event)
    if event.type == "resume" then
      refresh_readings()
      return state
    end

    if event.type == "change" then
      if event.id == "size_field" then
        state.size_field = tostring(event.value or "")
      elseif event.id == "density_field" then
        state.density_field = tostring(event.value or "")
      elseif event.id == "min_field" then
        state.min_field = tostring(event.value or "")
      elseif event.id == "max_field" then
        state.max_field = tostring(event.value or "")
      end
      return state
    end

    if event.type == "click" then
      local id = event.id
      if id == "size_apply" then
        local w_str, h_str = string.match(state.size_field, "^%s*(%d+)x(%d+)%s*$")
        local w = parse_number(w_str, SIZE_MIN, SIZE_MAX)
        local h = parse_number(h_str, SIZE_MIN, SIZE_MAX)
        if w == nil or h == nil then
          kiri.toast("Enter a valid value.")
        else
          send_display("Resolution", "set_size", { width = w, height = h })
        end
      elseif id == "size_reset" then
        send_display("Resolution", "reset_size", {})
      elseif id == "density_apply" then
        local d = parse_number(state.density_field, DENSITY_MIN, DENSITY_MAX)
        if d == nil then
          kiri.toast("Enter a valid value.")
        else
          send_display("Density", "set_density", { density = d })
        end
      elseif id == "density_reset" then
        send_display("Density", "reset_density", {})
      elseif id == "min_apply" then
        local hz = parse_number(state.min_field, REFRESH_MIN, REFRESH_MAX)
        if hz == nil then
          kiri.toast("Enter a valid value.")
        else
          send_display("Minimum refresh rate", "set_min_refresh", { hz = hz })
        end
      elseif id == "min_reset" then
        send_display("Minimum refresh rate", "reset_min_refresh", {})
      elseif id == "max_apply" then
        local hz = parse_number(state.max_field, REFRESH_MIN, REFRESH_MAX)
        if hz == nil then
          kiri.toast("Enter a valid value.")
        else
          send_display("Maximum refresh rate", "set_max_refresh", { hz = hz })
        end
      elseif id == "max_reset" then
        send_display("Maximum refresh rate", "reset_max_refresh", {})
      elseif type(id) == "string" and string.sub(id, 1, 4) == "min:" then
        local hz = parse_number(string.sub(id, 5), REFRESH_MIN, REFRESH_MAX)
        if hz ~= nil then
          send_display("Minimum refresh rate", "set_min_refresh", { hz = hz })
        end
      elseif type(id) == "string" and string.sub(id, 1, 4) == "max:" then
        local hz = parse_number(string.sub(id, 5), REFRESH_MIN, REFRESH_MAX)
        if hz ~= nil then
          send_display("Maximum refresh rate", "set_max_refresh", { hz = hz })
        end
      end
    end
    return state
  end,

  view = function(state)
    return ui.screen({
      top_bar = ui.top_bar({ title = "Display", back = true }),
      body = ui.list({
        spacing_dp = 12,
        items = {
          ui.note({
            text = state.running and "Overrides are read back after applying. Use Reset to restore defaults."
              or "Start Shizuku to view or change display settings.",
            error = not state.running,
          }),
          text_card(
            "Resolution",
            "Width x height in pixels (320–5000).",
            state.size,
            "size_field",
            state.size_field,
            "size_apply",
            "size_reset",
            false,
            state.running
          ),
          text_card(
            "Density",
            "Display DPI (100–1000).",
            state.density,
            "density_field",
            state.density_field,
            "density_apply",
            "density_reset",
            true,
            state.running
          ),
          refresh_card(
            "Minimum refresh rate",
            "Lower refresh rate bound in Hz.",
            state.min_hz,
            state.modes,
            "min_field",
            state.min_field,
            "min:",
            "min_apply",
            "min_reset",
            state.running
          ),
          refresh_card(
            "Maximum refresh rate",
            "Peak refresh rate bound in Hz.",
            state.max_hz,
            state.modes,
            "max_field",
            state.max_field,
            "max:",
            "max_apply",
            "max_reset",
            state.running
          ),
        },
      }),
    })
  end,
}
