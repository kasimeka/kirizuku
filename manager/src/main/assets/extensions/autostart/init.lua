local ui = kiri.ui

local OP = "RUN_ANY_IN_BACKGROUND"

local function app_key(user_id, pkg)
  return tostring(user_id) .. ":" .. pkg
end

local function split_key(key)
  local uid, pkg = string.match(key, "^(%d+):(.+)$")
  return tonumber(uid) or 0, pkg or key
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

local function refresh_all()
  kiri.spawn(function()
    local status = kiri.shizuku_status()
    local apps = kiri.await("apps.read", "list_installed", {}) or {}
    local denied = {}
    if status.running then
      local list = kiri.await("appops", "read_denied", { op = OP }) or {}
      for _, entry in ipairs(list) do
        denied[app_key(entry.user_id, entry.package_name)] = true
      end
    end
    local pinned_list = kiri.await("pins", "list", {}) or {}
    local pinned = {}
    for _, key in ipairs(pinned_list) do
      pinned[key] = true
    end
    local gate_on = kiri.await("appops", "autostart_gate_is_on", {}) == true
    local s = kiri.state()
    s.loading = false
    s.running = status.running == true
    s.gate_on = gate_on
    s.apps = apps
    s.blocked = denied
    s.loaded_blocked = copy_set(denied)
    s.pinned = pinned
    kiri.commit(s)
  end)
end

local function sort_apps(list, state)
  table.sort(list, function(a, b)
    if not state.keep_in_place then
      local ab = state.loaded_blocked[app_key(a.user_id, a.package_name)] == true
      local bb = state.loaded_blocked[app_key(b.user_id, b.package_name)] == true
      if ab ~= bb then
        return ab
      end
    end
    if state.sort_order == "package" then
      return a.package_name < b.package_name
    end
    local al = string.lower(a.label or a.package_name)
    local bl = string.lower(b.label or b.package_name)
    if al ~= bl then
      return al < bl
    end
    return a.user_id < b.user_id
  end)
end

local function filtered_apps(state)
  local q = string.lower(string.match(state.query or "", "^%s*(.-)%s*$") or "")
  local out = {}
  for _, app in ipairs(state.apps or {}) do
    local key = app_key(app.user_id, app.package_name)
    local is_blocked = state.blocked[key] == true
    local matches_sys = state.show_system or not app.system or is_blocked
    local matches_filter = state.filter == "all"
      or (state.filter == "blocked" and is_blocked)
      or (state.filter == "allowed" and not is_blocked)
    local matches_query = q == ""
      or string.find(string.lower(app.label or ""), q, 1, true) ~= nil
      or string.find(string.lower(app.package_name), q, 1, true) ~= nil
    if matches_sys and matches_filter and matches_query then
      out[#out + 1] = app
    end
  end
  sort_apps(out, state)
  return out
end

local function selected_count(state)
  local n = 0
  for _, v in pairs(state.selected or {}) do
    if v then
      n = n + 1
    end
  end
  return n
end

local function apply_bulk(block)
  local s = kiri.state()
  local targets = {}
  for key, is_sel in pairs(s.selected or {}) do
    if is_sel and not s.pinned[key] then
      targets[#targets + 1] = key
    end
  end
  s.selected = {}
  if #targets == 0 then
    kiri.commit(s)
    return
  end
  kiri.commit(s)
  kiri.spawn(function()
    for _, key in ipairs(targets) do
      local uid, pkg = split_key(key)
      local ok = kiri.await("appops", "set_blocked", {
        op = OP,
        user_id = uid,
        package_name = pkg,
        block = block,
      })
      if ok then
        local st = kiri.state()
        st.blocked[key] = block and true or nil
        kiri.commit(st)
      end
    end
  end)
end

return {
  is_active = function()
    return kiri.call("appops", "autostart_is_active", {}) == true
  end,

  switch_is_on = function()
    return kiri.call("appops", "autostart_gate_is_on", {}) == true
  end,

  switch_apply = function(on)
    return kiri.call("appops", "autostart_gate_set", { on = on == true }) == true
  end,

  init = function()
    local status = kiri.shizuku_status()
    refresh_all()
    return {
      loading = true,
      running = status.running == true,
      gate_on = kiri.call("appops", "autostart_gate_is_on", {}) == true,
      apps = {},
      blocked = {},
      loaded_blocked = {},
      pinned = {},
      selected = {},
      query = "",
      search_open = false,
      filter = "all",
      show_system = false,
      sort_order = "name",
      keep_in_place = false,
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
          kiri.await("appops", "autostart_gate_set", { on = wanted })
          refresh_all()
        end)
      elseif id == "search" then
        state.query = tostring(event.value or "")
      elseif id == "sort" then
        state.sort_order = tostring(event.value or "name")
      elseif id == "show_system" then
        state.show_system = event.value == true
      elseif id == "keep_in_place" then
        state.keep_in_place = event.value == true
      elseif type(id) == "string" and string.sub(id, 1, 7) == "toggle:" then
        local key = string.sub(id, 8)
        local uid, pkg = split_key(key)
        local block = event.value == true
        state.blocked[key] = block and true or nil
        kiri.spawn(function()
          local ok = kiri.await("appops", "set_blocked", {
            op = OP,
            user_id = uid,
            package_name = pkg,
            block = block,
          })
          if not ok then
            local st = kiri.state()
            st.blocked[key] = (not block) and true or nil
            kiri.commit(st)
            kiri.toast("Failed to update autostart op.")
          end
        end)
      end
      return state
    end

    if event.type == "long_click" and type(event.id) == "string" and string.sub(event.id, 1, 4) == "app:" then
      local key = string.sub(event.id, 5)
      state.selected[key] = not state.selected[key] and true or nil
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
      elseif id == "filter:blocked" then
        state.filter = "blocked"
      elseif id == "filter:allowed" then
        state.filter = "allowed"
      elseif id == "selection_close" then
        state.selected = {}
      elseif id == "selection_all" then
        local shown = filtered_apps(state)
        for _, app in ipairs(shown) do
          state.selected[app_key(app.user_id, app.package_name)] = true
        end
      elseif id == "bulk_block" then
        apply_bulk(true)
      elseif id == "bulk_allow" then
        apply_bulk(false)
      elseif type(id) == "string" and string.sub(id, 1, 4) == "pin:" then
        local key = string.sub(id, 5)
        local uid, pkg = split_key(key)
        local next_pin = not state.pinned[key]
        state.pinned[key] = next_pin and true or nil
        kiri.spawn(function()
          kiri.await("pins", "set", { user_id = uid, package_name = pkg, pinned = next_pin })
        end)
      elseif type(id) == "string" and string.sub(id, 1, 4) == "app:" then
        local key = string.sub(id, 5)
        if selected_count(state) > 0 then
          state.selected[key] = not state.selected[key] and true or nil
        end
      end
    end
    return state
  end,

  view = function(state)
    local sel_count = selected_count(state)
    local shown = filtered_apps(state)
    local items = {}

    if not state.running then
      items[#items + 1] = ui.note({ text = "Start Shizuku to change autostart rules.", error = true })
    end
    if not state.gate_on then
      items[#items + 1] = ui.note({ text = "Autostart blocking is paused." })
    end

    items[#items + 1] = ui.flow_row({
      spacing_dp = 8,
      children = {
        ui.filter_chip({ id = "filter:all", label = "All", selected = state.filter == "all" }),
        ui.filter_chip({ id = "filter:blocked", label = "Blocked", selected = state.filter == "blocked" }),
        ui.filter_chip({ id = "filter:allowed", label = "Allowed", selected = state.filter == "allowed" }),
      },
    })

    if state.loading then
      items[#items + 1] = ui.loading({})
    elseif #shown == 0 then
      items[#items + 1] = ui.empty({ text = "No matching apps." })
    else
      for _, app in ipairs(shown) do
        local key = app_key(app.user_id, app.package_name)
        local is_blocked = state.blocked[key] == true
        local chips = {}
        if app.system then
          chips[#chips + 1] = { text = "System", emphasis = "system" }
        end
        if is_blocked then
          chips[#chips + 1] = { text = "Blocked", emphasis = "warn" }
        end
        items[#items + 1] = ui.app_row({
          id = "app:" .. key,
          package_name = app.package_name,
          user_id = app.user_id,
          label = app.label,
          subtitle = app.package_name,
          system = app.system == true,
          pinned = state.pinned[key] == true,
          pin_id = "pin:" .. key,
          selected = state.selected[key] == true,
          selecting = sel_count > 0,
          switch_id = "toggle:" .. key,
          switch_checked = is_blocked,
          switch_enabled = state.running and state.gate_on,
          chips = chips,
          on_long_click_id = "app:" .. key,
        })
      end
    end

    local top_bar = nil
    local sel_bar = nil
    if sel_count > 0 then
      sel_bar = ui.selection_top_bar({
        count = sel_count,
        total = #shown,
        actions = {
          { id = "bulk_block", label = "Block" },
          { id = "bulk_allow", label = "Allow" },
        },
      })
    else
      top_bar = ui.top_bar({
        title = kiri.i18n("tab_autostart"),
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
            { id = "show_system", label = "Show system apps", checked = state.show_system },
            { id = "keep_in_place", label = "Keep rows in place", checked = state.keep_in_place },
          },
        }),
      })
    end

    return ui.screen({
      top_bar = top_bar,
      selection_top_bar = sel_bar,
      dimmed = not state.gate_on,
      body = ui.list({ spacing_dp = 10, items = items }),
    })
  end,
}
