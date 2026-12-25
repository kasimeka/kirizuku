local ui = kiri.ui

local function to_set(list)
  local out = {}
  for _, pkg in ipairs(list or {}) do
    out[pkg] = true
  end
  return out
end

local function copy_set(src)
  local out = {}
  for k, v in pairs(src or {}) do
    if v then
      out[k] = true
    end
  end
  return out
end

local function count_set(src)
  local n = 0
  for _, v in pairs(src or {}) do
    if v then
      n = n + 1
    end
  end
  return n
end

local function refresh_all()
  kiri.spawn(function()
    local apps = kiri.await("apps.read", "list_launchable", {}) or {}
    local status = kiri.await("forcedark", "status", {}) or { enabled = false, running = false, apps = {} }
    local forced = to_set(status.apps)
    local s = kiri.state()
    s.loading = false
    s.apps = apps
    s.forced = forced
    s.loaded_forced = copy_set(forced)
    s.gate_on = status.enabled == true
    s.running = status.running == true
    kiri.commit(s)
  end)
end

local function shown_apps(state)
  local q = string.lower(string.match(state.query or "", "^%s*(.-)%s*$") or "")
  local out = {}
  for _, app in ipairs(state.apps or {}) do
    local is_forced = state.forced[app.package_name] == true
    local match_filter = state.filter == "all"
      or (state.filter == "forced" and is_forced)
      or (state.filter == "not" and not is_forced)
    local match_query = q == ""
      or string.find(string.lower(app.label or ""), q, 1, true) ~= nil
      or string.find(string.lower(app.package_name), q, 1, true) ~= nil
    if match_filter and match_query then
      out[#out + 1] = app
    end
  end
  table.sort(out, function(a, b)
    -- Keep toggled rows anchored using the snapshot taken at load unless keep_in_place is off and refreshed.
    if not state.keep_in_place then
      local af = state.loaded_forced[a.package_name] == true
      local bf = state.loaded_forced[b.package_name] == true
      if af ~= bf then
        return af
      end
    end
    if state.sort_order == "package" then
      return a.package_name < b.package_name
    end
    local al = string.lower(a.label or a.package_name)
    local bl = string.lower(b.label or b.package_name)
    return al < bl
  end)
  return out
end

return {
  is_active = function()
    return kiri.call("forcedark", "is_active", {}) == true
  end,

  switch_is_on = function()
    local status = kiri.call("forcedark", "status", {}) or {}
    return status.enabled == true
  end,

  switch_apply = function(on)
    return kiri.call("forcedark", "set_enabled", { enabled = on == true }) == true
  end,

  init = function()
    refresh_all()
    return {
      loading = true,
      running = false,
      gate_on = false,
      apps = {},
      forced = {},
      loaded_forced = {},
      query = "",
      search_open = false,
      filter = "all",
      sort_order = "name",
      keep_in_place = true,
    }
  end,

  update = function(state, event)
    if event.type == "resume" or (event.type == "click" and event.id == "refresh") then
      refresh_all()
      return state
    end

    if event.type == "change" then
      local id = event.id
      if id == "gate" then
        local wanted = event.value == true
        state.gate_on = wanted
        kiri.spawn(function()
          kiri.await("forcedark", "set_enabled", { enabled = wanted })
          refresh_all()
        end)
      elseif id == "search" then
        state.query = tostring(event.value or "")
      elseif id == "sort" then
        state.sort_order = tostring(event.value or "name")
      elseif id == "keep_in_place" then
        state.keep_in_place = event.value == true
      elseif type(id) == "string" and string.sub(id, 1, 7) == "toggle:" then
        local pkg = string.sub(id, 8)
        local wanted = event.value == true
        state.forced[pkg] = wanted and true or nil
        local restart = state.running == true
        kiri.spawn(function()
          kiri.await("forcedark", "set_forced", {
            package_name = pkg,
            forced = wanted,
            restart = restart,
          })
          if restart then
            kiri.toast(kiri.i18n("force_dark_toggled"))
          end
        end)
      end
      return state
    end

    if event.type == "click" then
      local id = event.id
      if id == "search_toggle" then
        state.search_open = not state.search_open
        if not state.search_open then
          state.query = ""
        end
      elseif id == "filter:all" then
        state.filter = "all"
      elseif id == "filter:forced" then
        state.filter = "forced"
      elseif id == "filter:not" then
        state.filter = "not"
      elseif type(id) == "string" and string.sub(id, 1, 8) == "restart:" then
        local pkg = string.sub(id, 9)
        kiri.spawn(function()
          kiri.await("forcedark", "restart_app", { package_name = pkg })
          kiri.toast(kiri.i18n("force_dark_toggled"))
        end)
      end
    end
    return state
  end,

  view = function(state)
    local shown = shown_apps(state)
    local forced_count = count_set(state.forced)
    local items = {}

    if not state.gate_on then
      items[#items + 1] = ui.note({ text = kiri.i18n("force_dark_gate_disabled") })
    elseif forced_count > 0 then
      items[#items + 1] = ui.note({ text = kiri.i18n("force_dark_count", forced_count) })
    end

    items[#items + 1] = ui.flow_row({
      spacing_dp = 8,
      children = {
        ui.filter_chip({ id = "filter:all", label = "All", selected = state.filter == "all" }),
        ui.filter_chip({
          id = "filter:forced",
          label = kiri.i18n("force_dark_filter_forced"),
          selected = state.filter == "forced",
        }),
        ui.filter_chip({
          id = "filter:not",
          label = kiri.i18n("force_dark_filter_not"),
          selected = state.filter == "not",
        }),
      },
    })

    if state.loading then
      items[#items + 1] = ui.loading({})
    elseif #shown == 0 then
      items[#items + 1] = ui.empty({ text = kiri.i18n("force_dark_empty") })
    else
      for _, app in ipairs(shown) do
        local pkg = app.package_name
        local is_forced = state.forced[pkg] == true
        local also_in = nil
        if app.also_in and #app.also_in > 0 then
          also_in = "Also in user " .. table.concat(app.also_in, ", ")
        end
        items[#items + 1] = ui.app_row({
          id = "app:" .. pkg,
          package_name = pkg,
          user_id = 0,
          label = app.label,
          subtitle = pkg,
          also_in_text = also_in,
          show_pin = false,
          switch_id = "toggle:" .. pkg,
          switch_checked = is_forced,
          switch_enabled = state.gate_on,
          action_id = (is_forced and state.running) and ("restart:" .. pkg) or nil,
          action_icon = (is_forced and state.running) and "outlined.restart_alt" or nil,
          action_label = (is_forced and state.running) and "Restart" or nil,
        })
      end
    end

    return ui.screen({
      top_bar = ui.top_bar({
        title = kiri.i18n("tab_force_dark"),
        back = true,
        refresh = true,
        switch_id = "gate",
        switch_checked = state.gate_on,
        search_id = "search",
        search_query = state.query,
        search_open = state.search_open,
        search_hint = "Search apps",
        display_menu = ui.display_menu({
          id = "sort",
          selected_order = state.sort_order,
          orders = {
            { value = "name", label = "Name" },
            { value = "package", label = "Package" },
          },
          switches = {
            { id = "keep_in_place", label = "Keep rows in place", checked = state.keep_in_place },
          },
        }),
      }),
      dimmed = not state.gate_on,
      body = ui.list({ spacing_dp = 10, items = items }),
    })
  end,
}
