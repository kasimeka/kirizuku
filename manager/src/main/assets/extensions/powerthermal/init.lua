local ui = kiri.ui
local t = require("strings")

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

local CHARGE_PERCENT_MIN, CHARGE_PERCENT_MAX, CHARGE_PERCENT_STEP = 50, 95, 5
local CHARGE_PERCENT_DEFAULT = 80

local function apply_reading(result)
  local s = kiri.state()
  if result.ok then
    s.read_status = "ok"
    s.telemetry = result.value
    if s.profile_field == "" and result.value.profile ~= nil then
      s.profile_field = tostring(result.value.profile)
    end
  else
    s.read_status = result.error.code == "unavailable" and "no_shizuku" or "failed"
  end
  kiri.commit(s)
end

-- Ends with a reading that failed; the screen starts it again when it comes back.
local function follow_readings()
  kiri.latest("readings", function()
    for result in kiri.follow(kiri.thermal.telemetry) do
      apply_reading(result)
    end
  end)
end

-- What root can limit, which changes only from here.
local function read_limits()
  kiri.spawn(function()
    local charging = kiri.value(kiri.power.charging(), { supported = false })
    local cpu = kiri.value(kiri.power.cpu(), { supported = false, clusters = {} })
    local s = kiri.state()
    s.charging, s.cpu = charging, cpu
    kiri.commit(s)
  end)
end

-- Runs one change of a limit; the phone's own answer is what shows after it.
local function change_limit(state, run, args)
  if state.busy then return end
  state.busy = true
  kiri.spawn(function()
    local result = run(args)
    local s = kiri.state()
    s.busy = false
    s.notice = not result.ok and { text = result.error.message, error = true } or nil
    kiri.commit(s)
    read_limits()
  end)
end

local function format_temp(c)
  if c == nil then return "—" end
  return string.format("%.1f °C", c)
end

local function format_ghz(khz)
  if khz == nil then return "—" end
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
  if c.label.kind == "little" then
    name = t("power_cluster_little")
  elseif c.label.kind == "big" then
    name = t("power_cluster_big")
  elseif c.label.kind == "prime" then
    name = t("power_cluster_prime")
  elseif c.label.kind == "numbered" then
    name = t("power_cluster_numbered", c.label.index)
  end
  local cores_text = format_cores(c.first_core, c.last_core)
  if c.governor ~= nil then return name .. " · " .. cores_text .. " · " .. c.governor end
  return name .. " · " .. cores_text
end

-- What is in force may be none of ours: the phone's own charge limit, or a clock that heat holds down.
---@param options {value: string, label: string}[]
local function with_current(options, value, label)
  for _, option in ipairs(options) do
    if option.value == value then return options end
  end
  table.insert(options, 1, { value = value, label = label })
  return options
end

local function charging_section(state)
  local charging = state.charging
  local limit = charging.limit_percent
  local rows = {
    ui.switch {
      id = "charge_limit",
      label = t("charge_limit"),
      supporting = t("charge_limit_summary"),
      checked = limit ~= nil,
      enabled = not state.busy,
    },
  }
  if limit ~= nil then
    local options = {}
    for percent = CHARGE_PERCENT_MIN, CHARGE_PERCENT_MAX, CHARGE_PERCENT_STEP do
      options[#options + 1] = { value = tostring(percent), label = percent .. "%" }
    end
    rows[#rows + 1] = ui.dropdown {
      id = "charge_percent",
      label = t("charge_stops_at"),
      selected = tostring(limit),
      options = with_current(options, tostring(limit), limit .. "%"),
      enabled = not state.busy,
    }
  end
  return { ui.segmented_column { items = rows } }
end

local function cpu_section(state)
  local rows = {}
  for _, cluster in ipairs(state.cpu.clusters) do
    local cores = format_cores(cluster.first_core, cluster.last_core)
    local speeds = {}
    for i = #cluster.frequencies_khz, 1, -1 do
      local khz = cluster.frequencies_khz[i]
      speeds[#speeds + 1] = { value = tostring(khz), label = format_ghz(khz) }
    end
    rows[#rows + 1] = ui.dropdown {
      id = "cpu_max:" .. cluster.policy,
      label = t("cpu_max", cores),
      selected = tostring(cluster.max_khz),
      options = with_current(speeds, tostring(cluster.max_khz), format_ghz(cluster.max_khz)),
      enabled = not state.busy,
    }
    if #cluster.governors > 1 then
      local governors = {}
      for i, name in ipairs(cluster.governors) do
        governors[i] = { value = name, label = name }
      end
      rows[#rows + 1] = ui.dropdown {
        id = "cpu_governor:" .. cluster.policy,
        label = t("cpu_governor", cores),
        selected = cluster.governor,
        options = governors,
        enabled = not state.busy,
      }
    end
  end
  return {
    ui.note { text = t("cpu_note") },
    ui.segmented_column { items = rows },
    ui.button { id = "cpu_reset", label = t("cpu_reset"), quiet = true, enabled = not state.busy },
  }
end

local function add_all(items, more)
  table.move(more, 1, #more, #items + 1, items)
end

local function verdict_card(verdict)
  if verdict.kind == "none" then
    return ui.segmented_card {
      tone = "high",
      child = ui.list_item {
        headline = t("power_throttle_none"),
        supporting = t("power_throttle_none_detail"),
      },
    }
  elseif verdict.kind == "mi_thermald" then
    return ui.segmented_card {
      tone = "error",
      child = ui.list_item {
        headline = t("power_throttle_mi_thermald"),
        supporting = t("power_throttle_mi_thermald_detail", verdict.worst_cap_percent),
      },
    }
  else
    local detail = verdict.worst_cap_percent ~= nil
        and t("power_throttle_hal_detail_cap", verdict.thermal_status, verdict.worst_cap_percent)
      or t("power_throttle_hal_detail", verdict.thermal_status)
    return ui.segmented_card {
      tone = "error",
      child = ui.list_item {
        headline = t("power_throttle_hal"),
        supporting = detail,
      },
    }
  end
end

return {
  init = function()
    follow_readings()
    read_limits()
    return {
      read_status = "loading",
      telemetry = nil,
      busy = false,
      notice = nil,
      profile_field = "",
      charging = { supported = false },
      cpu = { supported = false, clusters = {} },
    }
  end,

  update = function(state, event)
    if event.type == "resume" then
      follow_readings()
      read_limits()
      return state
    end

    if event.type == "change" and event.id == "profile_field" then
      local digits = string.gsub(tostring(event.value or ""), "%D", "")
      state.profile_field = digits
      return state
    end

    if event.type == "change" then
      local policy = tonumber(event.id:match("^cpu_%a+:(%d+)$"))
      if event.id == "charge_limit" then
        local percent = event.value and CHARGE_PERCENT_DEFAULT or nil
        change_limit(state, kiri.power.set_charge_limit, { percent = percent })
      elseif event.id == "charge_percent" then
        change_limit(state, kiri.power.set_charge_limit, { percent = tonumber(event.value) })
      elseif policy and event.id:find("^cpu_max") then
        change_limit(
          state,
          kiri.power.set_cpu,
          { policy = policy, max_khz = tonumber(event.value) }
        )
      elseif policy then
        change_limit(state, kiri.power.set_cpu, { policy = policy, governor = event.value })
      end
      return state
    end

    if event.type == "click" and event.id == "cpu_reset" then
      change_limit(state, kiri.power.reset_cpu)
      return state
    end

    if event.type == "click" then
      local id = event.id
      if type(id) == "string" and string.sub(id, 1, 5) == "mode:" and not state.busy then
        local mode = string.sub(id, 6)
        state.busy = true
        kiri.spawn(function()
          local result = kiri.thermal.set_mode { mode = mode }
          local s = kiri.state()
          s.busy = false
          if not result.ok then
            s.notice = { text = t("power_mode_unreadable"), error = true }
          else
            s.telemetry = result.value.telemetry or s.telemetry
            if result.value.confirmed then
              s.notice = { text = t("power_mode_applied"), error = false }
            else
              local active = result.value.telemetry and result.value.telemetry.mode or "balanced"
              s.notice =
                { text = t("power_mode_not_confirmed", t(MODE_LABEL_KEY[active])), error = true }
            end
          end
          kiri.commit(s)
        end)
      elseif id == "profile_apply" and not state.busy then
        local val = tonumber(state.profile_field)
        if val ~= nil then
          state.busy = true
          kiri.spawn(function()
            local result = kiri.thermal.set_profile { profile = math.floor(val) }
            local s = kiri.state()
            s.busy = false
            if not result.ok then
              s.notice = { text = t("power_sconfig_failed"), error = true }
            else
              local telemetry = result.value.telemetry
              s.telemetry = telemetry or s.telemetry
              if result.value.confirmed then
                s.notice = { text = t("power_sconfig_applied"), error = false }
              else
                local read = telemetry and telemetry.profile and tostring(telemetry.profile)
                  or "—"
                s.notice = { text = t("power_sconfig_not_confirmed", read), error = true }
              end
            end
            kiri.commit(s)
          end)
        end
      end
    end
    return state
  end,

  view = function(state)
    local telemetry = state.telemetry
    local items = {}

    if state.read_status == "no_shizuku" then
      items[#items + 1] = ui.note { text = t("power_needs_shizuku"), error = true }
    elseif state.read_status == "failed" then
      items[#items + 1] = ui.note { text = t("power_read_failed"), error = true }
    else
      items[#items + 1] = ui.note { text = t("power_thermal_description") }
    end

    items[#items + 1] = ui.section_title { text = t("power_mode_title") }
    local mode_items = {}
    for _, mode in ipairs(MODE_ORDER) do
      mode_items[#mode_items + 1] = ui.choice_row {
        id = "mode:" .. mode,
        label = t(MODE_LABEL_KEY[mode]),
        supporting = t(MODE_SUMMARY_KEY[mode]),
        selected = telemetry ~= nil and telemetry.mode == mode,
        enabled = telemetry ~= nil and not state.busy,
      }
    end
    items[#items + 1] = ui.segmented_column { items = mode_items }

    if state.notice ~= nil then
      items[#items + 1] = ui.note { text = state.notice.text, error = state.notice.error }
    end

    if telemetry ~= nil then
      items[#items + 1] = verdict_card(telemetry.throttle)

      local bat_parts = { format_temp(telemetry.battery_temperature_c) }
      if telemetry.battery_level ~= nil then
        bat_parts[#bat_parts + 1] = tostring(telemetry.battery_level) .. "%"
      end
      if telemetry.charging then bat_parts[#bat_parts + 1] = t("battery_charging") end
      local priv = "—"
      if telemetry.uid == 0 then
        priv = t("power_privilege_root")
      elseif telemetry.uid ~= nil then
        priv = t("power_privilege_shell", telemetry.uid)
      end

      items[#items + 1] = ui.segmented_column {
        items = {
          ui.list_item {
            headline = t("power_board_temp"),
            trailing_text = format_temp(telemetry.board_temperature_c),
          },
          ui.list_item { headline = t("battery"), trailing_text = table.concat(bat_parts, ", ") },
          ui.list_item {
            headline = t("power_thermal_status"),
            trailing_text = telemetry.thermal_status ~= nil and tostring(telemetry.thermal_status)
              or "—",
          },
          ui.list_item {
            headline = t("power_sconfig"),
            trailing_text = telemetry.profile ~= nil and tostring(telemetry.profile) or "—",
          },
          ui.list_item { headline = t("power_privilege"), trailing_text = priv },
        },
      }

      items[#items + 1] = ui.section_title { text = t("power_clusters") }
      if #telemetry.clusters == 0 then
        items[#items + 1] = ui.note { text = t("power_clusters_none") }
      else
        local cluster_items = {}
        for _, c in ipairs(telemetry.clusters) do
          local cap_text = c.cap_percent ~= nil and tostring(c.cap_percent) or "—"
          cluster_items[#cluster_items + 1] = ui.column {
            spacing_dp = 6,
            children = {
              ui.section_title { text = cluster_title(c) },
              ui.text {
                text = t(
                  "power_cluster_freq",
                  format_ghz(c.max_khz),
                  format_ghz(c.hardware_max_khz),
                  cap_text,
                  format_ghz(c.now_khz)
                ),
              },
              ui.progress {
                fraction = (c.cap_percent or 0) / 100.0,
                tone = c.capped and "error" or "primary",
                height_dp = 6,
              },
            },
          }
        end
        items[#items + 1] = ui.segmented_column { items = cluster_items }
      end

      if telemetry.uid == 0 then
        if state.charging.supported then
          items[#items + 1] = ui.section_title { text = t("charge_title") }
          add_all(items, charging_section(state))
        end
        if state.cpu.supported then
          items[#items + 1] = ui.section_title { text = t("cpu_title") }
          add_all(items, cpu_section(state))
        end
      end

      items[#items + 1] = ui.section_title { text = t("power_sconfig_title") }
      if not telemetry.can_set_profile then
        items[#items + 1] = ui.note { text = t("power_sconfig_read_only") }
      else
        local valid = tonumber(state.profile_field) ~= nil
        items[#items + 1] = ui.row {
          spacing_dp = 8,
          children = {
            ui.text_field {
              id = "profile_field",
              value = state.profile_field,
              label = t("power_sconfig"),
              single_line = true,
              numeric = true,
            },
            ui.button {
              id = "profile_apply",
              label = t("apply"),
              enabled = valid and not state.busy,
            },
          },
        }
      end
    end

    return ui.screen {
      top_bar = ui.top_bar { title = t("power_thermal_title"), back = true },
      body = ui.list { spacing_dp = 12, items = items },
    }
  end,
}
