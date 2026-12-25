local ui = kiri.ui

local function refresh()
  kiri.spawn(function()
    local res = kiri.await("accessibility", "list_services", {}) or {}
    local s = kiri.state()
    s.loading = false
    s.keep_alive = res.keep_alive == true
    s.auto_boot = res.auto_boot == true
    s.running = res.running == true
    s.services = res.services or {}
    kiri.commit(s)
  end)
end

local function shown_services(state)
  local q = string.lower(string.match(state.query or "", "^%s*(.-)%s*$") or "")
  local out = {}
  for _, svc in ipairs(state.services or {}) do
    local matches = q == ""
      or string.find(string.lower(svc.label or ""), q, 1, true) ~= nil
      or string.find(string.lower(svc.app_label or ""), q, 1, true) ~= nil
      or string.find(string.lower(svc.id or ""), q, 1, true) ~= nil
    if matches then
      out[#out + 1] = svc
    end
  end
  return out
end

local function enabled_count(services)
  local n = 0
  for _, svc in ipairs(services or {}) do
    if svc.enabled then
      n = n + 1
    end
  end
  return n
end

return {
  is_active = function()
    return kiri.call("accessibility", "is_active", {}) == true
  end,

  init = function()
    refresh()
    return {
      loading = true,
      keep_alive = false,
      auto_boot = true,
      running = false,
      services = {},
      query = "",
      search_open = false,
    }
  end,

  update = function(state, event)
    if event.type == "resume" or (event.type == "click" and event.id == "refresh") then
      refresh()
      return state
    end

    if event.type == "change" then
      local id = event.id
      if id == "keep_alive" then
        local wanted = event.value == true
        state.keep_alive = wanted
        kiri.spawn(function()
          kiri.await("accessibility", "set_keep_alive", { enabled = wanted })
          refresh()
        end)
      elseif id == "auto_boot" then
        local wanted = event.value == true
        state.auto_boot = wanted
        kiri.spawn(function()
          kiri.await("accessibility", "set_auto_boot", { enabled = wanted })
        end)
      elseif id == "search" then
        state.query = tostring(event.value or "")
      elseif type(id) == "string" and string.sub(id, 1, 4) == "svc:" then
        local comp = string.sub(id, 5)
        local wanted = event.value == true
        for _, svc in ipairs(state.services) do
          if svc.id == comp then
            svc.enabled = wanted
          end
        end
        kiri.spawn(function()
          local ok = kiri.await("accessibility", "set_enabled", { id = comp, enabled = wanted })
          if not ok then
            kiri.toast(kiri.i18n("accessibility_write_failed"))
            refresh()
          end
        end)
      end
      return state
    end

    if event.type == "click" and event.id == "search_toggle" then
      state.search_open = not state.search_open
      if not state.search_open then
        state.query = ""
      end
    end
    return state
  end,

  view = function(state)
    local shown = shown_services(state)
    local count = enabled_count(state.services)
    local items = {}

    if not state.keep_alive then
      items[#items + 1] = ui.note({ text = kiri.i18n("accessibility_gate_off") })
    elseif count > 0 then
      items[#items + 1] = ui.note({ text = kiri.i18n("accessibility_count", count) })
    end

    items[#items + 1] = ui.segmented_card({
      child = ui.switch({
        id = "auto_boot",
        label = "Start on boot",
        supporting = kiri.i18n("accessibility_boot_summary"),
        checked = state.auto_boot,
      }),
    })

    if state.loading then
      items[#items + 1] = ui.loading({})
    elseif #(state.services or {}) == 0 then
      items[#items + 1] = ui.empty({ text = kiri.i18n("accessibility_empty") })
    elseif #shown == 0 then
      items[#items + 1] = ui.empty({ text = kiri.i18n("accessibility_no_match") })
    else
      for _, svc in ipairs(shown) do
        items[#items + 1] = ui.app_row({
          id = "row:" .. svc.id,
          package_name = svc.package_name,
          user_id = 0,
          label = svc.label,
          subtitle = svc.app_label,
          show_pin = false,
          switch_id = "svc:" .. svc.id,
          switch_checked = svc.enabled == true,
        })
      end
    end

    return ui.screen({
      top_bar = ui.top_bar({
        title = kiri.i18n("tab_accessibility"),
        back = true,
        refresh = true,
        switch_id = "keep_alive",
        switch_checked = state.keep_alive,
        search_id = "search",
        search_query = state.query,
        search_open = state.search_open,
        search_hint = "Search services",
      }),
      body = ui.list({ spacing_dp = 10, items = items }),
    })
  end,
}
