local ui = kiri.ui

local function facts_card(rows)
  local items = {}
  for _, pair in ipairs(rows) do
    items[#items + 1] = ui.list_item({
      headline = pair[1],
      trailing_text = pair[2],
    })
  end
  return ui.segmented_column({ items = items })
end

local function refresh_snapshot()
  kiri.spawn(function()
    local snap = kiri.await("device.info", "snapshot", {})
    local s = kiri.state()
    s.loading = false
    s.snapshot = snap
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
      items[#items + 1] = ui.loading({})
    else
      local bat = snap.battery
      items[#items + 1] = ui.section_title({ text = "Battery" })
      local subtitle = (bat.charging and bat.level == 100) and kiri.i18n("device_charged")
        or (bat.charging and "Charging" or bat.status_text)
      items[#items + 1] = ui.metric_card({
        value_text = bat.level ~= nil and (tostring(bat.level) .. "%") or "—",
        subtitle = subtitle,
        fraction = bat.level ~= nil and (bat.level / 100.0) or nil,
        tone = bat.charging and "tertiary" or "primary",
      })
      local bat_rows = {
        { kiri.i18n("device_status"), bat.status_text .. " · " .. bat.plug_text },
        { kiri.i18n("temperature"), bat.temp_text },
        { kiri.i18n("device_voltage"), bat.voltage_text },
        { "Current", bat.current_text },
        { kiri.i18n("device_current_average"), bat.current_avg_text },
        { kiri.i18n("device_charge_counter"), bat.charge_counter_text },
        { kiri.i18n("device_technology"), bat.technology },
        { kiri.i18n("health"), bat.health_text },
      }
      if bat.max_charging_current_text ~= nil then
        bat_rows[#bat_rows + 1] = { kiri.i18n("device_max_charging_current"), bat.max_charging_current_text }
      end
      if bat.max_charging_voltage_text ~= nil then
        bat_rows[#bat_rows + 1] = { kiri.i18n("device_max_charging_voltage"), bat.max_charging_voltage_text }
      end
      items[#items + 1] = facts_card(bat_rows)

      local sam = snap.samsung
      if sam and sam.present then
        items[#items + 1] = ui.section_title({ text = kiri.i18n("health") })
        items[#items + 1] = facts_card({
          { kiri.i18n("device_bsoh"), sam.bsoh_text },
          { kiri.i18n("device_cycles"), sam.cycles_text },
          { kiri.i18n("device_asoc"), sam.asoc_text },
          { kiri.i18n("device_first_use"), sam.first_use },
          { kiri.i18n("device_max_temp"), sam.max_temp_text },
          { kiri.i18n("device_max_current"), sam.max_current_text },
        })
        items[#items + 1] = ui.note({ text = kiri.i18n("device_health_source") })
      end

      local use = snap.usage
      if use and use.present then
        items[#items + 1] = ui.section_title({ text = kiri.i18n("device_usage") })
        items[#items + 1] = facts_card({
          { kiri.i18n("device_screen_on"), use.screen_on },
          { kiri.i18n("device_time_on_battery"), use.on_battery },
          { kiri.i18n("device_screen_off"), use.screen_off },
          { kiri.i18n("device_doze"), use.doze },
        })
        items[#items + 1] = ui.note({ text = kiri.i18n("device_usage_note") })
      end

      if snap.drain and #snap.drain > 0 then
        local rows = {}
        for _, entry in ipairs(snap.drain) do
          rows[#rows + 1] = { entry.label, entry.value }
        end
        items[#items + 1] = ui.section_title({ text = kiri.i18n("device_drain") })
        items[#items + 1] = facts_card(rows)
        items[#items + 1] = ui.note({ text = kiri.i18n("device_drain_note") })
      end

      local cap = snap.capacity
      if cap and cap.present then
        items[#items + 1] = ui.section_title({ text = kiri.i18n("device_capacity") })
        items[#items + 1] = facts_card({
          { kiri.i18n("device_capacity_estimated"), cap.estimated_text },
          { kiri.i18n("device_capacity_learned"), cap.learned_text },
          { kiri.i18n("device_capacity_rated"), cap.rated_text },
          { kiri.i18n("device_capacity_typical"), cap.typical_text },
          { kiri.i18n("device_capacity_range"), cap.range_text },
        })
        items[#items + 1] = ui.note({ text = kiri.i18n("device_capacity_note") })
      end

      local hist = snap.history
      if hist then
        if hist.levels and #hist.levels > 1 then
          items[#items + 1] = ui.section_title({ text = "History" })
          items[#items + 1] = ui.sparkline({
            caption = kiri.i18n("device_history_level"),
            detail = hist.levels_detail,
            values = hist.levels,
            tone = "primary",
          })
        end
        if hist.temps and #hist.temps > 1 then
          items[#items + 1] = ui.sparkline({
            caption = kiri.i18n("temperature"),
            detail = hist.temps_detail,
            values = hist.temps,
            tone = "tertiary",
          })
        end
      end

      local sys = snap.system
      items[#items + 1] = ui.section_title({ text = "System" })
      items[#items + 1] = facts_card({
        { kiri.i18n("device_model"), sys.model },
        { "Android", sys.android },
        { kiri.i18n("device_kernel"), sys.kernel },
        { kiri.i18n("device_abi"), sys.abi },
        { kiri.i18n("device_cores"), sys.cores },
        { kiri.i18n("device_uptime"), sys.uptime },
      })
      items[#items + 1] = ui.metric_card({
        label = kiri.i18n("device_memory"),
        detail = sys.memory_detail,
        fraction = sys.memory_percent ~= nil and (sys.memory_percent / 100.0) or nil,
        tone = "primary",
      })
      items[#items + 1] = ui.metric_card({
        label = "Storage",
        detail = sys.storage_detail,
        fraction = sys.storage_percent ~= nil and (sys.storage_percent / 100.0) or nil,
        tone = "primary",
      })

      local therm = snap.thermal
      if therm and therm.present then
        local rows = {}
        for _, zone in ipairs(therm.zones or {}) do
          rows[#rows + 1] = { zone.label, zone.value }
        end
        items[#items + 1] = ui.section_title({ text = kiri.i18n("device_thermal") })
        items[#items + 1] = facts_card(rows)
        items[#items + 1] = ui.note({ text = kiri.i18n("device_thermal_note", therm.total) })
      end

      local cpu = snap.cpu
      if cpu and cpu.present then
        local rows = { { kiri.i18n("device_load_average"), cpu.load_text } }
        for _, proc in ipairs(cpu.processes or {}) do
          rows[#rows + 1] = { proc.name, proc.value }
        end
        items[#items + 1] = ui.section_title({ text = "CPU" })
        items[#items + 1] = facts_card(rows)
        items[#items + 1] = ui.note({ text = kiri.i18n("device_cpu_note") })
      end

      local shk = snap.shizuku
      items[#items + 1] = ui.section_title({ text = "Shizuku" })
      items[#items + 1] = facts_card({
        { kiri.i18n("device_server"), shk.server_text },
        { kiri.i18n("device_start_method"), shk.start_method },
        { "Transport", shk.transport },
        { "Watchdog", shk.watchdog },
        { kiri.i18n("device_app_in_front"), shk.app_in_front },
        { kiri.i18n("device_hiding_held"), shk.hiding_held },
      })
    end

    return ui.screen({
      top_bar = ui.top_bar({
        title = kiri.i18n("tab_device_info"),
        back = true,
        refresh = true,
        refreshing = state.loading,
      }),
      body = ui.list({ spacing_dp = 13, items = items }),
    })
  end,
}
