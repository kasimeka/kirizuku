local ui = kiri.ui
local shared_ui = require("lib.ui")
local t = require("strings")
local text = require("text")

local facts_card = shared_ui.facts_card
local metric_headline = shared_ui.metric_headline
local metric_measure = shared_ui.metric_measure

-- Rows a card shows of drains, zones and processes.
local ROWS_MAX = 8

local function refresh_snapshot()
  kiri.spawn(function()
    local result = kiri.device.snapshot()
    local s = kiri.state()
    s.loading = false
    if result.ok then
      s.snapshot = result.value
    else
      kiri.toast(result.error.message)
    end
    kiri.commit(s)
  end)
end

return {
  init = function()
    refresh_snapshot()
    return {
      loading = true,
      snapshot = nil,
    }
  end,

  update = function(state, event)
    if event.type == "resume" or (event.type == "click" and event.id == "refresh") then
      state.loading = true
      refresh_snapshot()
      return state
    end
    return state
  end,

  view = function(state)
    local items = {}
    local snap = state.snapshot

    if state.loading or snap == nil then
      items[#items + 1] = ui.loading {}
    else
      local bat = snap.battery
      items[#items + 1] = ui.section_title { text = t("battery") }
      local subtitle = (bat.charging and bat.level == 100) and t("device_charged")
        or (bat.charging and t("battery_charging") or text.status(bat.status))
      items[#items + 1] = metric_headline(
        text.with_unit(bat.level, "%"),
        subtitle,
        bat.level ~= nil and (bat.level / 100.0) or nil,
        bat.charging and "tertiary" or "primary"
      )
      local bat_rows = {
        { t("device_status"), text.status(bat.status) .. " · " .. text.plug(bat.plug) },
        { t("temperature"), text.celsius(bat.temperature_c) },
        { t("device_voltage"), text.volts(bat.voltage_mv) },
        { t("device_current"), text.milliamps(bat.current_ua) },
        { t("device_current_average"), text.milliamps(bat.current_average_ua) },
        {
          t("device_charge_counter"),
          text.with_unit(bat.charge_uah and bat.charge_uah // 1000, " mAh"),
        },
        { t("device_technology"), bat.technology or text.MISSING },
        { t("health"), text.health(bat.health) },
      }
      if bat.charging_current_max_ma then
        bat_rows[#bat_rows + 1] =
          { t("device_max_charging_current"), bat.charging_current_max_ma .. " mA" }
      end
      if bat.charging_voltage_max_mv then
        bat_rows[#bat_rows + 1] =
          { t("device_max_charging_voltage"), bat.charging_voltage_max_mv .. " mV" }
      end
      items[#items + 1] = facts_card(bat_rows)

      local sam = snap.samsung
      if sam then
        items[#items + 1] = ui.section_title { text = t("health") }
        items[#items + 1] = facts_card {
          { t("device_bsoh"), text.with_unit(sam.bsoh_percent, "%") },
          { t("device_cycles"), text.number("%.0f", sam.cycles) },
          { t("device_asoc"), text.with_unit(sam.asoc_percent, "%") },
          { t("device_first_use"), sam.first_use or text.MISSING },
          { t("device_max_temp"), text.celsius(sam.temperature_max_c) },
          { t("device_max_current"), text.with_unit(sam.current_max_ma, " mA") },
        }
        items[#items + 1] = ui.note { text = t("device_health_source") }
      end

      local use = snap.usage
      if use then
        items[#items + 1] = ui.section_title { text = t("device_usage") }
        items[#items + 1] = facts_card {
          { t("device_screen_on"), use.screen_on or text.MISSING },
          { t("device_time_on_battery"), use.on_battery or text.MISSING },
          { t("device_screen_off"), use.screen_off or text.MISSING },
          { t("device_doze"), use.doze or text.MISSING },
        }
        items[#items + 1] = ui.note { text = t("device_usage_note") }
      end

      if #snap.drain > 0 then
        local rows = {}
        for _, entry in ipairs(text.first(snap.drain, ROWS_MAX)) do
          rows[#rows + 1] =
            { text.drain_label(entry.component), text.number("%.1f mAh", entry.mah) }
        end
        items[#items + 1] = ui.section_title { text = t("device_drain") }
        items[#items + 1] = facts_card(rows)
        items[#items + 1] = ui.note { text = t("device_drain_note") }
      end

      local cap = snap.capacity
      if cap then
        items[#items + 1] = ui.section_title { text = t("device_capacity") }
        items[#items + 1] = facts_card {
          { t("device_capacity_estimated"), text.with_unit(cap.estimated_mah, " mAh") },
          { t("device_capacity_learned"), text.with_unit(cap.learned_mah, " mAh") },
          { t("device_capacity_rated"), text.with_unit(cap.rated_mah, " mAh") },
          { t("device_capacity_typical"), text.with_unit(cap.typical_mah, " mAh") },
          {
            t("device_capacity_range"),
            text.capacity_range(cap.learned_min_mah, cap.learned_max_mah),
          },
        }
        items[#items + 1] = ui.note { text = t("device_capacity_note") }
      end

      local levels, temperatures = text.series(snap.history)
      if #levels > 1 then
        items[#items + 1] = ui.section_title { text = t("history") }
        items[#items + 1] = ui.sparkline {
          caption = t("device_history_level"),
          detail = levels[1] .. "% → " .. levels[#levels] .. "%",
          values = levels,
          tone = "primary",
        }
      end
      if #temperatures > 1 then
        items[#items + 1] = ui.sparkline {
          caption = t("temperature"),
          detail = string.format(
            "%.0f–%.0f °C",
            math.min(table.unpack(temperatures)),
            math.max(table.unpack(temperatures))
          ),
          values = temperatures,
          tone = "tertiary",
        }
      end

      local sys = snap.system
      local storage_used_mb = sys.storage_total_mb
        and sys.storage_free_mb
        and sys.storage_total_mb - sys.storage_free_mb
      items[#items + 1] = ui.section_title { text = t("system") }
      items[#items + 1] = facts_card {
        { t("device_model"), sys.model },
        { "Android", sys.android .. " (SDK " .. sys.sdk .. ")" },
        { t("device_kernel"), sys.kernel },
        { t("device_abi"), sys.abi },
        { t("device_cores"), tostring(sys.cpu_cores) },
        { t("device_uptime"), text.uptime(sys.uptime_ms) },
      }
      items[#items + 1] = metric_measure(
        t("device_memory"),
        text.gigabytes(sys.memory_used_mb) .. " / " .. text.gigabytes(sys.memory_total_mb),
        text.share(sys.memory_used_mb, sys.memory_total_mb),
        "primary"
      )
      items[#items + 1] = metric_measure(
        t("storage"),
        t(
          "device_storage_free",
          text.gigabytes(sys.storage_free_mb),
          text.gigabytes(sys.storage_total_mb)
        ),
        text.share(storage_used_mb, sys.storage_total_mb),
        "primary"
      )

      if #snap.thermal > 0 then
        local rows = {}
        for _, zone in ipairs(text.first(snap.thermal, ROWS_MAX)) do
          rows[#rows + 1] = { zone.name:upper(), text.celsius(zone.temperature_c) }
        end
        items[#items + 1] = ui.section_title { text = t("device_thermal") }
        items[#items + 1] = facts_card(rows)
        items[#items + 1] = ui.note { text = t("device_thermal_note", snap.thermal_total) }
      end

      local cpu = snap.cpu
      if #cpu.load > 0 or #cpu.processes > 0 then
        local rows = { { t("device_load_average"), text.load_average(cpu.load) } }
        for _, proc in ipairs(text.first(cpu.processes, ROWS_MAX)) do
          rows[#rows + 1] = { proc.name, text.number("%.1f%%", proc.percent) }
        end
        items[#items + 1] = ui.section_title { text = "CPU" }
        items[#items + 1] = facts_card(rows)
        items[#items + 1] = ui.note { text = t("device_cpu_note") }
      end

      local shk = snap.shizuku
      items[#items + 1] = ui.section_title { text = "Shizuku" }
      items[#items + 1] = facts_card {
        { t("device_server"), text.server(shk.running, shk.uid) },
        { t("device_start_method"), shk.start_method },
        { t("transport"), shk.transport },
        { t("watchdog"), shk.watchdog and t("on") or t("off") },
        { t("device_app_in_front"), shk.app_in_front or text.MISSING },
        {
          t("device_hiding_held"),
          #shk.hiding_held > 0 and table.concat(shk.hiding_held, ", ") or t("device_hiding_none"),
        },
      }
    end

    return ui.screen {
      top_bar = ui.top_bar {
        title = t("tab_device_info"),
        back = true,
        refresh = true,
        refreshing = state.loading,
      },
      body = ui.list { spacing_dp = 13, items = items },
    }
  end,
}
