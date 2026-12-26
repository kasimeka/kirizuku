local ui = kiri.ui

local POLL_MS = 2000

local MODE_ORDER = { "saver", "balanced", "performance", "fixed" }
local MODE_LABEL_KEY = {
  saver = "power_mode_saver",
  balanced = "power_mode_balanced",
  performance = "power_mode_performance",
  fixed = "power_mode_fixed",
}
local MODE_SUMMARY_KEY = {
  saver = "power_mode_saver_summary",
  balanced = "power_mode_balanced_summary",
  performance = "power_mode_performance_summary",
  fixed = "power_mode_fixed_summary",
}

local function apply_snapshot(res)
  local s = kiri.state()
  s.read_status = res.status or "failed"
  if res.telemetry ~= nil then
    s.telemetry = res.telemetry
    if s.sconfig_field == "" and res.telemetry.sconfig ~= nil then
      s.sconfig_field = tostring(res.telemetry.sconfig)
    end
  end
  kiri.commit(s)
end

local function start_polling()
  kiri.spawn(function()
    while true do
      local res = kiri.await("power.thermal", "read_telemetry", {})
      apply_snapshot(res or { status = "failed" })
      if not kiri.sleep_ms(POLL_MS) then
        return
      end
    end
  end)
end

local function format_temp(c)
  if c == nil then
    return "—"
  end
  return string.format("%.1f °C", c)
end

local function format_ghz(khz)
  if khz == nil then
    return "—"
  end
  return string.format("%.2f GHz", khz / 1000000.0)
end

local function format_cores(first, last)
  if first == nil then
    return "cpu"
  elseif last == nil or first == last then
    return "cpu" .. tostring(first)
  end
  return "cpu" .. tostring(first) .. "–" .. tostring(last)
end

local function cluster_title(c)
  local name = "CPU"
  if c.label_kind == "little" then
    name = kiri.i18n("power_cluster_little")
  elseif c.label_kind == "big" then
    name = kiri.i18n("power_cluster_big")
  elseif c.label_kind == "prime" then
    name = kiri.i18n("power_cluster_prime")
  elseif c.label_kind == "numbered" then
    name = kiri.i18n("power_cluster_numbered", c.label_index or 0)
  end
  local cores_text = format_cores(c.first_core, c.last_core)
  if c.governor ~= nil then
    return name .. " · " .. cores_text .. " · " .. c.governor
  end
  return name .. " · " .. cores_text
end

local function verdict_card(verdict)
  if verdict.kind == "none" then
    return ui.segmented_card({
      tone = "high",
      child = ui.list_item({
        headline = kiri.i18n("power_throttle_none"),
        supporting = kiri.i18n("power_throttle_none_detail"),
      }),
    })
  elseif verdict.kind == "mi_thermald" then
    return ui.segmented_card({
      tone = "error",
      child = ui.list_item({
        headline = kiri.i18n("power_throttle_mi_thermald"),
        supporting = kiri.i18n("power_throttle_mi_thermald_detail", verdict.worst_cap or 0),
      }),
    })
  else
    local detail = verdict.worst_cap ~= nil
        and kiri.i18n("power_throttle_hal_detail_cap", verdict.thermal_status or 0, verdict.worst_cap)
      or kiri.i18n("power_throttle_hal_detail", verdict.thermal_status or 0)
    return ui.segmented_card({
      tone = "error",
      child = ui.list_item({
        headline = kiri.i18n("power_throttle_hal"),
        supporting = detail,
      }),
    })
  end
end

return {
  init = function()
    start_polling()
    return {
      read_status = "loading",
      telemetry = nil,
      busy = false,
      notice = nil,
      sconfig_field = "",
    }
  end,

  update = function(state, event)
    if event.type == "change" and event.id == "sconfig_field" then
      local digits = string.gsub(tostring(event.value or ""), "%D", "")
      state.sconfig_field = digits
      return state
    end

    if event.type == "click" then
      local id = event.id
      if type(id) == "string" and string.sub(id, 1, 5) == "mode:" and not state.busy then
        local mode = string.sub(id, 6)
        state.busy = true
        kiri.spawn(function()
          local res = kiri.await("power.thermal", "apply_mode", { mode = mode }) or { outcome = "unreadable" }
          local s = kiri.state()
          s.busy = false
          if res.telemetry ~= nil then
            s.telemetry = res.telemetry
          end
          if res.outcome == "applied" then
            s.notice = { text = kiri.i18n("power_mode_applied"), error = false }
          elseif res.outcome == "not_confirmed" then
            local key = MODE_LABEL_KEY[res.active_mode or "balanced"] or "power_mode_balanced"
            s.notice = { text = kiri.i18n("power_mode_not_confirmed", kiri.i18n(key)), error = true }
          else
            s.notice = { text = kiri.i18n("power_mode_unreadable"), error = true }
          end
          kiri.commit(s)
        end)
      elseif id == "sconfig_apply" and not state.busy then
        local val = tonumber(state.sconfig_field)
        if val ~= nil then
          state.busy = true
          kiri.spawn(function()
            local res = kiri.await("power.thermal", "apply_sconfig", { value = math.floor(val) })
              or { outcome = "write_failed" }
            local s = kiri.state()
            s.busy = false
            if res.telemetry ~= nil then
              s.telemetry = res.telemetry
            end
            if res.outcome == "applied" then
              s.notice = { text = kiri.i18n("power_sconfig_applied"), error = false }
            elseif res.outcome == "not_confirmed" then
              s.notice = {
                text = kiri.i18n("power_sconfig_not_confirmed", res.read ~= nil and tostring(res.read) or "—"),
                error = true,
              }
            else
              s.notice = { text = kiri.i18n("power_sconfig_failed"), error = true }
            end
            kiri.commit(s)
          end)
        end
      end
    end
    return state
  end,

  view = function(state)
    local t = state.telemetry
    local items = {}

    if state.read_status == "no_shizuku" then
      items[#items + 1] = ui.note({ text = "Start Shizuku to view or change performance settings.", error = true })
    elseif state.read_status == "failed" then
      items[#items + 1] = ui.note({ text = kiri.i18n("power_read_failed"), error = true })
    else
      items[#items + 1] = ui.note({ text = kiri.i18n("power_thermal_description") })
    end

    items[#items + 1] = ui.section_title({ text = kiri.i18n("power_mode_title") })
    local mode_items = {}
    for _, mode in ipairs(MODE_ORDER) do
      mode_items[#mode_items + 1] = ui.choice_row({
        id = "mode:" .. mode,
        label = kiri.i18n(MODE_LABEL_KEY[mode]),
        supporting = kiri.i18n(MODE_SUMMARY_KEY[mode]),
        selected = t ~= nil and t.active_mode == mode,
        enabled = t ~= nil and not state.busy,
      })
    end
    items[#items + 1] = ui.segmented_column({ items = mode_items })

    if state.notice ~= nil then
      items[#items + 1] = ui.note({ text = state.notice.text, error = state.notice.error })
    end

    if t ~= nil then
      items[#items + 1] = verdict_card(t.throttle)

      local bat_parts = { format_temp(t.battery_temp_c) }
      if t.battery_level ~= nil then
        bat_parts[#bat_parts + 1] = tostring(t.battery_level) .. "%"
      end
      if t.charging then
        bat_parts[#bat_parts + 1] = "Charging"
      end
      local priv = "—"
      if t.uid == 0 then
        priv = kiri.i18n("power_privilege_root")
      elseif t.uid ~= nil then
        priv = kiri.i18n("power_privilege_shell", t.uid)
      end

      items[#items + 1] = ui.segmented_column({
        items = {
          ui.list_item({ headline = kiri.i18n("power_board_temp"), trailing_text = format_temp(t.board_temp_c) }),
          ui.list_item({ headline = "Battery", trailing_text = table.concat(bat_parts, ", ") }),
          ui.list_item({
            headline = kiri.i18n("power_thermal_status"),
            trailing_text = t.thermal_status ~= nil and tostring(t.thermal_status) or "—",
          }),
          ui.list_item({
            headline = kiri.i18n("power_sconfig"),
            trailing_text = t.sconfig ~= nil and tostring(t.sconfig) or "—",
          }),
          ui.list_item({ headline = kiri.i18n("power_privilege"), trailing_text = priv }),
        },
      })

      items[#items + 1] = ui.section_title({ text = kiri.i18n("power_clusters") })
      if not t.clusters or #t.clusters == 0 then
        items[#items + 1] = ui.note({ text = kiri.i18n("power_clusters_none") })
      else
        local cluster_items = {}
        for _, c in ipairs(t.clusters) do
          local cap_text = c.cap_percent ~= nil and tostring(c.cap_percent) or "—"
          cluster_items[#cluster_items + 1] = ui.column({
            spacing_dp = 6,
            children = {
              ui.section_title({ text = cluster_title(c) }),
              ui.text({
                text = kiri.i18n(
                  "power_cluster_freq",
                  format_ghz(c.max_khz),
                  format_ghz(c.hw_max_khz),
                  cap_text,
                  format_ghz(c.cur_khz)
                ),
              }),
              ui.progress({
                fraction = (c.cap_percent or 0) / 100.0,
                tone = c.capped and "error" or "primary",
                height_dp = 6,
              }),
            },
          })
        end
        items[#items + 1] = ui.segmented_column({ items = cluster_items })
      end

      items[#items + 1] = ui.section_title({ text = kiri.i18n("power_sconfig_title") })
      if not t.can_write_sysfs then
        items[#items + 1] = ui.note({ text = kiri.i18n("power_sconfig_read_only") })
      else
        local valid = tonumber(state.sconfig_field) ~= nil
        items[#items + 1] = ui.row({
          spacing_dp = 8,
          children = {
            ui.text_field({
              id = "sconfig_field",
              value = state.sconfig_field,
              label = kiri.i18n("power_sconfig"),
              single_line = true,
              numeric = true,
            }),
            ui.button({
              id = "sconfig_apply",
              label = "Apply",
              enabled = valid and not state.busy,
            }),
          },
        })
      end
    end

    return ui.screen({
      top_bar = ui.top_bar({ title = kiri.i18n("power_thermal_title"), back = true }),
      body = ui.list({ spacing_dp = 12, items = items }),
    })
  end,
}
