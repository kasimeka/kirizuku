local ui = kiri.ui

local function app_key(user_id, pkg)
  return tostring(user_id) .. ":" .. pkg
end

local function split_key(key)
  local sep = string.find(key, ":", 1, true)
  if sep == nil then
    return 0, key
  end
  return tonumber(string.sub(key, 1, sep - 1)) or 0, string.sub(key, sep + 1)
end

local function key_set(list)
  local set = {}
  for _, entry in ipairs(list or {}) do
    set[app_key(entry.user_id, entry.package_name)] = true
  end
  return set
end

local function load_all()
  kiri.spawn(function()
    local apps = kiri.await("apps.read", "list_installed", {})
    local fw = kiri.await("firewall", "read_state", {})
    local pins = kiri.await("pins", "all", {})
    local s = kiri.state()
    s.apps = apps or {}
    s.blocked = key_set(fw.blocked)
    s.loaded_blocked = key_set(fw.blocked)
    s.mobile_only = key_set(fw.mobile_only)
    s.mobile_only_supported = fw.mobile_only_supported == true
    s.gate_on = fw.gate_on == true
    s.pinned = key_set(pins)
    s.loading = false
    kiri.commit(s)
  end)
end

local function matches_filter(state, app, key)
  if state.query ~= "" then
    local q = string.lower(state.query)
    local label = string.lower(app.label or "")
    local pkg = string.lower(app.package_name or "")
    if string.find(label, q, 1, true) == nil and string.find(pkg, q, 1, true) == nil then
      return false
    end
  end
  if state.filter_state == "blocked" and not state.blocked[key] then
    return false
  end
  if state.filter_state == "allowed" and state.blocked[key] then
    return false
  end
  if state.filter_kind == "user" and app.system then
    return false
  end
  if state.filter_kind == "system" and not app.system then
    return false
  end
  return true
end

local function filtered_apps(state)
  local list = {}
  local sort_map = state.keep_in_place and state.loaded_blocked or state.blocked
  for _, app in ipairs(state.apps) do
    local key = app_key(app.user_id, app.package_name)
    if matches_filter(state, app, key) then
      list[#list + 1] = app
    end
  end
  table.sort(list, function(a, b)
    local ka = app_key(a.user_id, a.package_name)
    local kb = app_key(b.user_id, b.package_name)
    local pa = state.pinned[ka] == true
    local pb = state.pinned[kb] == true
    if pa ~= pb then
      return pa
    end
    local ba = sort_map[ka] == true
    local bb = sort_map[kb] == true
    if ba ~= bb then
      return ba
    end
    return string.lower(a.label or a.package_name) < string.lower(b.label or b.package_name)
  end)
  return list
end

local function selection_count(state)
  local n = 0
  for _, v in pairs(state.selected) do
    if v then
      n = n + 1
    end
  end
  return n
end

local function apply_bulk(block)
  local s = kiri.state()
  local targets = {}
  local skipped = 0
  for key, is_sel in pairs(s.selected) do
    if is_sel then
      if s.pinned[key] then
        skipped = skipped + 1
      else
        targets[#targets + 1] = key
      end
    end
  end
  s.selected = {}
  s.confirm_bulk = nil
  if #targets == 0 then
    kiri.toast("No unpinned apps selected.")
    kiri.commit(s)
    return
  end
  s.bulk = { done = 0, total = #targets, failed = 0, skipped = skipped, block = block }
  kiri.commit(s)
  kiri.spawn(function()
    local failed = 0
    for i, key in ipairs(targets) do
      local uid, pkg = split_key(key)
      local ok = kiri.await("firewall", "set_blocked", {
        user_id = uid,
        package_name = pkg,
        block = block,
      })
      local st = kiri.state()
      if ok then
        st.blocked[key] = block and true or nil
        if not block then
          st.mobile_only[key] = nil
        end
      else
        failed = failed + 1
      end
      st.bulk = { done = i, total = #targets, failed = failed, skipped = skipped, block = block }
      kiri.commit(st)
    end
    local fin = kiri.state()
    fin.bulk = nil
    fin.bulk_done = { total = #targets, failed = failed, skipped = skipped, block = block }
    kiri.commit(fin)
  end)
end

return {
  is_supported = function()
    return kiri.call("firewall", "is_supported", {})
  end,

  is_active = function()
    return kiri.call("firewall", "is_active", {})
  end,

  switch_is_on = function()
    return kiri.call("firewall", "is_chain_on", {})
  end,

  switch_apply = function(on)
    return kiri.call("firewall", "set_chain_on", { on = on == true })
  end,

  init = function()
    local keep = kiri.call("prefs", "get_bool", { key = "keep_in_place", default = true })
    load_all()
    return {
      loading = true,
      apps = {},
      blocked = {},
      loaded_blocked = {},
      mobile_only = {},
      mobile_only_supported = false,
      gate_on = true,
      pinned = {},
      query = "",
      search_open = false,
      keep_in_place = keep == true,
      filter_state = "all",
      filter_kind = "all",
      filter_sheet = false,
      selected = {},
      confirm_bulk = nil,
      bulk = nil,
      bulk_done = nil,
    }
  end,

  update = function(state, event)
    if event.type == "resume" then
      load_all()
      return state
    end

    if event.type == "change" then
      local id = event.id
      if id == "search" then
        state.query = tostring(event.value or "")
      elseif id == "search_open" then
        state.search_open = event.value == true
      elseif id == "keep_in_place" then
        state.keep_in_place = event.value == true
        kiri.spawn(function()
          kiri.await("prefs", "put_bool", { key = "keep_in_place", value = state.keep_in_place })
        end)
      elseif id == "gate" then
        local target = event.value == true
        state.gate_on = target
        kiri.spawn(function()
          local ok = kiri.await("firewall", "set_gate", { on = target })
          if not ok then
            load_all()
          end
        end)
      elseif type(id) == "string" and string.sub(id, 1, 7) == "toggle:" then
        local key = string.sub(id, 8)
        local block = event.value == true
        local uid, pkg = split_key(key)
        state.blocked[key] = block and true or nil
        if not block then
          state.mobile_only[key] = nil
        end
        kiri.spawn(function()
          local ok = kiri.await("firewall", "set_blocked", {
            user_id = uid,
            package_name = pkg,
            block = block,
          })
          if not ok then
            kiri.toast("Could not update firewall rule.")
            load_all()
          end
        end)
      elseif type(id) == "string" and string.sub(id, 1, 6) == "scope:" then
        local key = string.sub(id, 7)
        local uid, pkg = split_key(key)
        local mobile_only = event.value == "mobile"
        state.mobile_only[key] = mobile_only and true or nil
        kiri.spawn(function()
          local ok = kiri.await("firewall", "set_mobile_only", {
            user_id = uid,
            package_name = pkg,
            mobile_only = mobile_only,
          })
          if not ok then
            kiri.toast("Could not update scope.")
            load_all()
          end
        end)
      end
      return state
    end

    if event.type == "long_click" and type(event.id) == "string" and string.sub(event.id, 1, 4) == "row:" then
      local key = string.sub(event.id, 5)
      state.selected[key] = true
      return state
    end

    if event.type == "click" then
      local id = event.id
      if id == "open_filter" then
        state.filter_sheet = true
      elseif id == "filter:dismiss" then
        state.filter_sheet = false
      elseif id == "filter_clear" then
        state.filter_state = "all"
        state.filter_kind = "all"
      elseif id == "clear_pins" then
        state.pinned = {}
        kiri.spawn(function()
          kiri.await("pins", "clear", {})
        end)
      elseif id == "selection_close" then
        state.selected = {}
      elseif id == "selection_all" then
        local shown = filtered_apps(state)
        local all_sel = #shown > 0
        for _, app in ipairs(shown) do
          if not state.selected[app_key(app.user_id, app.package_name)] then
            all_sel = false
            break
          end
        end
        state.selected = {}
        if not all_sel then
          for _, app in ipairs(shown) do
            state.selected[app_key(app.user_id, app.package_name)] = true
          end
        end
      elseif id == "bulk_block" then
        state.confirm_bulk = true
      elseif id == "bulk_allow" then
        state.confirm_bulk = false
      elseif id == "bulk_confirm:dismiss" then
        state.confirm_bulk = nil
      elseif id == "bulk_confirm:confirm" then
        apply_bulk(state.confirm_bulk == true)
      elseif id == "bulk_done:dismiss" then
        state.bulk_done = nil
      elseif id == "fs:all" then
        state.filter_state = "all"
      elseif id == "fs:blocked" then
        state.filter_state = "blocked"
      elseif id == "fs:allowed" then
        state.filter_state = "allowed"
      elseif id == "fk:all" then
        state.filter_kind = "all"
      elseif id == "fk:user" then
        state.filter_kind = "user"
      elseif id == "fk:system" then
        state.filter_kind = "system"
      elseif type(id) == "string" and string.sub(id, 1, 4) == "pin:" then
        local key = string.sub(id, 5)
        local uid, pkg = split_key(key)
        state.pinned[key] = (not state.pinned[key]) and true or nil
        kiri.spawn(function()
          kiri.await("pins", "toggle", { user_id = uid, package_name = pkg })
        end)
      elseif type(id) == "string" and string.sub(id, 1, 4) == "row:" then
        local key = string.sub(id, 5)
        if selection_count(state) > 0 then
          state.selected[key] = (not state.selected[key]) and true or nil
        end
      elseif type(id) == "string" and string.sub(id, 1, 13) == "scope_mobile:" then
        local key = string.sub(id, 14)
        local uid, pkg = split_key(key)
        state.mobile_only[key] = true
        kiri.spawn(function()
          local ok = kiri.await("firewall", "set_mobile_only", {
            user_id = uid,
            package_name = pkg,
            on = true,
          })
          if not ok then
            load_all()
          end
        end)
      elseif type(id) == "string" and string.sub(id, 1, 10) == "scope_all:" then
        local key = string.sub(id, 11)
        local uid, pkg = split_key(key)
        state.mobile_only[key] = nil
        kiri.spawn(function()
          local ok = kiri.await("firewall", "set_mobile_only", {
            user_id = uid,
            package_name = pkg,
            on = false,
          })
          if not ok then
            load_all()
          end
        end)
      end
    end
    return state
  end,

  view = function(state)
    local sel_count = selection_count(state)
    local shown = filtered_apps(state)
    local active_filters = 0
    local pills = {}
    if state.filter_state ~= "all" then
      active_filters = active_filters + 1
      pills[#pills + 1] = {
        id = "fs:all",
        label = state.filter_state == "blocked" and "Blocked" or "Allowed",
      }
    end
    if state.filter_kind ~= "all" then
      active_filters = active_filters + 1
      pills[#pills + 1] = {
        id = "fk:all",
        label = state.filter_kind == "user" and "User" or "System",
      }
    end

    local body
    if state.loading then
      body = ui.loading({})
    else
      local items = {
        ui.search_field({
          id = "search",
          query = state.query,
          hint = "Search apps",
          watch_open = state.search_open,
        }),
      }
      if #shown == 0 then
        items[#items + 1] = ui.empty({ text = "No matching apps." })
      else
        for _, app in ipairs(shown) do
          local key = app_key(app.user_id, app.package_name)
          local is_blocked = state.blocked[key] == true
          local is_mobile = state.mobile_only[key] == true
          local chips = {
            { text = app.system and "System" or "User", emphasis = app.system and "system" or "user" },
          }
          if is_blocked then
            chips[#chips + 1] = {
              text = is_mobile and "Mobile data" or "All networks",
              emphasis = "warn",
            }
          end
          local footer = nil
          if is_blocked and state.mobile_only_supported then
            footer = ui.segmented_choice({
              id = "scope:" .. key,
              selected = is_mobile and "mobile" or "all",
              options = {
                { value = "mobile", label = "Mobile data" },
                { value = "all", label = "All networks" },
              },
            })
          end
          items[#items + 1] = ui.app_row({
            id = "row:" .. key,
            package_name = app.package_name,
            user_id = app.user_id,
            label = app.label,
            subtitle = app.package_name,
            system = app.system,
            pinned = state.pinned[key] == true,
            pin_id = "pin:" .. key,
            selecting = sel_count > 0,
            selected = state.selected[key] == true,
            switch_id = "toggle:" .. key,
            switch_checked = is_blocked,
            chips = chips,
            footer = footer,
            on_long_click_id = "row:" .. key,
          })
        end
      end
      body = ui.list({ items = items, spacing_dp = 10 })
    end

    local dialog = nil
    if state.confirm_bulk ~= nil then
      dialog = ui.confirm_dialog({
        id = "bulk_confirm",
        title = state.confirm_bulk and "Block selected apps?" or "Allow selected apps?",
        message = "Pinned apps are skipped automatically.",
        confirm_label = state.confirm_bulk and "Block" or "Allow",
      })
    elseif state.bulk ~= nil then
      dialog = ui.progress_dialog({
        id = "bulk_progress",
        title = state.bulk.block and "Blocking apps…" or "Allowing apps…",
        fraction = state.bulk.total > 0 and (state.bulk.done / state.bulk.total) or 0,
        caption = tostring(state.bulk.done) .. " / " .. tostring(state.bulk.total),
      })
    elseif state.bulk_done ~= nil then
      dialog = ui.done_dialog({
        id = "bulk_done",
        title = "Done",
        message = "Updated " .. tostring(state.bulk_done.total - state.bulk_done.failed) .. " apps (" .. tostring(
          state.bulk_done.failed
        ) .. " failed, " .. tostring(state.bulk_done.skipped) .. " pinned skipped).",
      })
    end

    local sheet = nil
    if state.filter_sheet then
      sheet = ui.bottom_sheet({
        id = "filter",
        title = "Filter",
        content = ui.column({
          spacing_dp = 8,
          children = {
            ui.section_header({ text = "State" }),
            ui.flow_row({
              spacing_dp = 8,
              children = {
                ui.filter_chip({ id = "fs:all", label = "All", selected = state.filter_state == "all" }),
                ui.filter_chip({ id = "fs:blocked", label = "Blocked", selected = state.filter_state == "blocked" }),
                ui.filter_chip({ id = "fs:allowed", label = "Allowed", selected = state.filter_state == "allowed" }),
              },
            }),
            ui.section_header({ text = "Kind" }),
            ui.flow_row({
              spacing_dp = 8,
              children = {
                ui.filter_chip({ id = "fk:all", label = "All", selected = state.filter_kind == "all" }),
                ui.filter_chip({ id = "fk:user", label = "User", selected = state.filter_kind == "user" }),
                ui.filter_chip({ id = "fk:system", label = "System", selected = state.filter_kind == "system" }),
              },
            }),
          },
        }),
      })
    end

    return ui.screen({
      top_bar = ui.top_bar({
        title = "Firewall",
        subtitle = state.gate_on and nil or "Off",
        back = true,
        switch_id = "gate",
        switch_checked = state.gate_on,
        search_id = "search",
        search_hint = "Search apps",
        search_open = state.search_open,
        filter_button = { id = "open_filter", active_count = active_filters },
        display_menu = {
          id = "display",
          orders = { { value = "default", label = "Blocked first" } },
          selected_order = "default",
          switches = {
            { id = "keep_in_place", label = "Keep rows in place", checked = state.keep_in_place },
          },
          actions = {
            { id = "clear_pins", label = "Clear pinned apps", enabled = next(state.pinned) ~= nil },
          },
        },
      }),
      selection_top_bar = sel_count > 0 and ui.selection_top_bar({
        count = sel_count,
        total = #shown,
        actions = {
          { id = "bulk_block", label = "Block", enabled = true },
          { id = "bulk_allow", label = "Allow", enabled = true },
        },
      }) or nil,
      filter_bar = #pills > 0 and { pills = pills, clear_id = "filter_clear" } or nil,
      dimmed = not state.gate_on,
      body = body,
      dialog = dialog,
      sheet = sheet,
    })
  end,
}
