local ui = kiri.ui
local t = require("strings")

local SIZE_MIN, SIZE_MAX = 320, 5000
local DENSITY_MIN, DENSITY_MAX = 100, 1000
local REFRESH_MIN, REFRESH_MAX = 24, 240

local function number_text(number)
  return number and string.format("%g", number) or nil
end

local function refresh_readings()
  kiri.spawn(function()
    local read = kiri.value(kiri.display.status())
    local s = kiri.state()
    s.running = read ~= nil
    if read then
      s.size = read.size and (read.size.width .. "x" .. read.size.height) or nil
      s.density = number_text(read.density)
      s.min_hz = number_text(read.min_refresh_hz)
      s.max_hz = number_text(read.max_refresh_hz)
      s.modes = read.refresh_rates
      if s.size_field == "" then
        s.size_field = s.size or ""
      end
      if s.density_field == "" then
        s.density_field = s.density or ""
      end
      if s.min_field == "" then
        s.min_field = s.min_hz or ""
      end
      if s.max_field == "" then
        s.max_field = s.max_hz or ""
      end
    end
    kiri.commit(s)
  end)
end

local function send_display(label, set, args)
  local status = kiri.shizuku_status()
  if not status.running then
    kiri.toast(t("display_needs_shizuku"))
    return
  end
  kiri.spawn(function()
    kiri.toast(set(args).ok and t("display_applied", label) or t("display_failed", label))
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
        ui.text({ text = t("display_current", current or t("display_default")), monospace = true }),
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
            ui.button({ id = apply_id, label = t("apply"), enabled = enabled }),
            ui.button({ id = reset_id, label = t("reset"), quiet = true, enabled = enabled }),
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
    ui.text({ text = t("display_current", current or t("display_default")), monospace = true }),
  }
  local current_num = current ~= nil and math.floor((tonumber(current) or 0) + 0.5) or nil
  if #modes == 0 then
    children[#children + 1] = ui.note({
      text = t("display_no_modes"),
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
    buttons[#buttons + 1] = ui.button({ id = apply_id, label = t("apply"), enabled = enabled })
  end
  buttons[#buttons + 1] = ui.button({ id = reset_id, label = t("reset"), quiet = true, enabled = enabled })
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
          kiri.toast(t("display_invalid"))
        else
          send_display(t("display_resolution"), kiri.display.set_size, { width = w, height = h })
        end
      elseif id == "size_reset" then
        send_display(t("display_resolution"), kiri.display.reset, { override = "size" })
      elseif id == "density_apply" then
        local d = parse_number(state.density_field, DENSITY_MIN, DENSITY_MAX)
        if d == nil then
          kiri.toast(t("display_invalid"))
        else
          send_display(t("display_density"), kiri.display.set_density, { density = d })
        end
      elseif id == "density_reset" then
        send_display(t("display_density"), kiri.display.reset, { override = "density" })
      elseif id == "min_apply" then
        local hz = parse_number(state.min_field, REFRESH_MIN, REFRESH_MAX)
        if hz == nil then
          kiri.toast(t("display_invalid"))
        else
          send_display(t("display_min_refresh"), kiri.display.set_min_refresh, { hz = hz })
        end
      elseif id == "min_reset" then
        send_display(t("display_min_refresh"), kiri.display.reset, { override = "min_refresh" })
      elseif id == "max_apply" then
        local hz = parse_number(state.max_field, REFRESH_MIN, REFRESH_MAX)
        if hz == nil then
          kiri.toast(t("display_invalid"))
        else
          send_display(t("display_max_refresh"), kiri.display.set_max_refresh, { hz = hz })
        end
      elseif id == "max_reset" then
        send_display(t("display_max_refresh"), kiri.display.reset, { override = "max_refresh" })
      elseif type(id) == "string" and string.sub(id, 1, 4) == "min:" then
        local hz = parse_number(string.sub(id, 5), REFRESH_MIN, REFRESH_MAX)
        if hz ~= nil then
          send_display(t("display_min_refresh"), kiri.display.set_min_refresh, { hz = hz })
        end
      elseif type(id) == "string" and string.sub(id, 1, 4) == "max:" then
        local hz = parse_number(string.sub(id, 5), REFRESH_MIN, REFRESH_MAX)
        if hz ~= nil then
          send_display(t("display_max_refresh"), kiri.display.set_max_refresh, { hz = hz })
        end
      end
    end
    return state
  end,

  view = function(state)
    return ui.screen({
      top_bar = ui.top_bar({ title = t("display_title"), back = true }),
      body = ui.list({
        spacing_dp = 12,
        items = {
          ui.note({
            text = state.running and t("display_note") or t("display_needs_shizuku"),
            error = not state.running,
          }),
          text_card(
            t("display_resolution"),
            t("display_resolution_summary"),
            state.size,
            "size_field",
            state.size_field,
            "size_apply",
            "size_reset",
            false,
            state.running
          ),
          text_card(
            t("display_density"),
            t("display_density_summary"),
            state.density,
            "density_field",
            state.density_field,
            "density_apply",
            "density_reset",
            true,
            state.running
          ),
          refresh_card(
            t("display_min_refresh"),
            t("display_min_refresh_summary"),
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
            t("display_max_refresh"),
            t("display_max_refresh_summary"),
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
