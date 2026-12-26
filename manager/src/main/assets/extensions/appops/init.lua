local ui = kiri.ui
local t = kiri.i18n
local apps_lib = require("lib.apps")
local CURATED_OPS = require("ops")

local MODES = {
  { value = "default", key = "default_label" },
  { value = "allow", key = "allow" },
  { value = "ignore", key = "app_op_mode_ignore" },
  { value = "deny", key = "deny" },
}

local app_key = apps_lib.app_key
local is_pinned = apps_lib.is_pinned
local matches_query = apps_lib.matches_query

local function sort_apps(list, order, pins)
  local out = {}
  for _, a in ipairs(list) do
    out[#out + 1] = a
  end
  table.sort(out, function(a, b)
    local pa = is_pinned(pins, a.user_id, a.package_name)
    local pb = is_pinned(pins, b.user_id, b.package_name)
    if pa ~= pb then
      return pa
    end
    if order == "installed" then
      return (a.first_install_time or 0) > (b.first_install_time or 0)
    elseif order == "updated" then
      return (a.last_update_time or 0) > (b.last_update_time or 0)
    end
    return (a.label or ""):lower() < (b.label or ""):lower()
  end)
  return out
end

local function load_all()
  kiri.spawn(function()
    local apps = kiri.await("apps.read", "list_installed_copies")
    local pins = kiri.await("pins", "all")
    local st = kiri.state()
    st.loading = false
    st.apps = apps or {}
    st.ops = CURATED_OPS
    st.pins = pins or {}
    st.sort_pins = pins or {}
    kiri.commit(st)
  end)
end

local function open_op_apps(op)
  local st0 = kiri.state()
  st0.chosen_op = op
  st0.op_loading = true
  st0.op_modes = {}
  st0.op_search = ""
  kiri.commit(st0)
  kiri.spawn(function()
    local req_apps = {}
    for _, a in ipairs(st0.apps or {}) do
      if not a.removed then
        req_apps[#req_apps + 1] = { user_id = a.user_id, package_name = a.package_name }
      end
    end
    local status = kiri.shizuku_status()
    local modes = {}
    if status and status.running then
      local raw = kiri.await("appops", "read_op_modes", { op = op.name, apps = req_apps })
      for _, entry in ipairs(raw or {}) do
        modes[app_key(entry.user_id, entry.package_name)] = entry.mode
      end
    end
    local st = kiri.state()
    if st.chosen_op and st.chosen_op.name == op.name then
      st.op_loading = false
      st.op_modes = modes
      st.op_shizuku = status and status.running == true
      kiri.commit(st)
    end
  end)
end

local function count_selected(sel)
  local n = 0
  for _, v in pairs(sel) do
    if v then
      n = n + 1
    end
  end
  return n
end

local function build_mode_chips(prefix, current_mode, _enabled)
  local options = {}
  for _, m in ipairs(MODES) do
    options[#options + 1] = { value = m.value, label = t(m.key) }
  end
  return ui.segmented_choice({
    id = prefix,
    selected = current_mode,
    options = options,
  })
end

local function render_apps_tab(state)
  local q = (state.search or ""):lower()
  local items = {
    ui.search_field({
      id = "search",
      query = state.search or "",
      hint = t("search_apps"),
      watch_open = state.search_open,
    }),
  }
  if state.loading then
    items[#items + 1] = ui.loading({})
    return ui.list({ items = items })
  end
  local filtered = {}
  for _, a in ipairs(state.apps or {}) do
    if matches_query(a, q) then
      filtered[#filtered + 1] = a
    end
  end
  local ordered = sort_apps(filtered, state.sort, state.sort_pins or state.pins)
  local selecting = count_selected(state.selected) > 0
  if #ordered == 0 then
    items[#items + 1] = ui.empty({ text = q ~= "" and t("apps_no_match") or t("manage_empty") })
    return ui.list({ items = items })
  end
  for _, app in ipairs(ordered) do
    local k = app_key(app.user_id, app.package_name)
    local chips = {}
    if app.system then
      chips[#chips + 1] = { text = t("system"), emphasis = "system" }
    end
    if app.disabled then
      chips[#chips + 1] = { text = "Disabled", emphasis = "warn" }
    end
    if app.suspended then
      chips[#chips + 1] = { text = "Suspended", emphasis = "warn" }
    end
    items[#items + 1] = ui.app_row({
      id = "app:" .. k,
      on_long_click_id = "sel_toggle:" .. k,
      package_name = app.package_name,
      user_id = app.user_id,
      label = app.label,
      subtitle = app.package_name,
      system = app.system,
      pinned = is_pinned(state.pins, app.user_id, app.package_name),
      pin_id = "pin:" .. k,
      show_pin = true,
      selecting = selecting,
      selected = state.selected[k] == true,
      trailing_chevron = not selecting,
      chips = chips,
    })
  end
  return ui.list({ items = items })
end

local function render_ops_tab(state)
  local q = (state.op_tab_search or ""):lower()
  local items = {
    ui.search_field({
      id = "op_tab_search",
      query = state.op_tab_search or "",
      hint = t("search_ops"),
    }),
  }
  local count = 0
  for i, op in ipairs(state.ops or {}) do
    local hay = ((op.label or "") .. " " .. (op.note or "") .. " " .. (op.name or "")):lower()
    if q == "" or hay:find(q, 1, true) ~= nil then
      count = count + 1
      items[#items + 1] = ui.segmented_card({
        child = ui.list_item({
          id = "open_op:" .. i,
          icon = op.icon,
          headline = op.label,
          supporting = (op.note ~= "" and (op.note .. "\n") or "") .. op.name,
          trailing_chevron = true,
        }),
      })
    end
  end
  if count == 0 then
    items[#items + 1] = ui.empty({ text = t("app_ops_empty") })
  end
  return ui.list({ items = items })
end

local function render_op_apps(state)
  local op = state.chosen_op
  local q = (state.op_search or ""):lower()
  local items = {
    ui.search_field({
      id = "op_search",
      query = state.op_search or "",
      hint = t("search_apps"),
    }),
  }
  if state.op_loading then
    items[#items + 1] = ui.loading({})
    return ui.list({ items = items })
  end
  if not state.op_shizuku then
    items[#items + 1] = ui.note({ text = t("app_ops_needs_shizuku"), error = true })
  end
  local filtered = {}
  for _, a in ipairs(state.apps or {}) do
    if not a.removed and matches_query(a, q) then
      filtered[#filtered + 1] = a
    end
  end
  local ordered = sort_apps(filtered, state.sort, state.sort_pins or state.pins)
  for _, app in ipairs(ordered) do
    local k = app_key(app.user_id, app.package_name)
    local mode = state.op_modes[k] or "default"
    items[#items + 1] = ui.app_row({
      id = "detail:" .. k,
      package_name = app.package_name,
      user_id = app.user_id,
      label = app.label,
      subtitle = app.package_name,
      pinned = is_pinned(state.pins, app.user_id, app.package_name),
      pin_id = "pin:" .. k,
      show_pin = true,
      footer = build_mode_chips("setmode|" .. op.name .. "|" .. k, mode, state.op_shizuku),
    })
  end
  return ui.list({ items = items })
end

local function render_bulk_dialog(state)
  local b = state.bulk
  if not b then
    return nil
  end
  if b.stage == "choose" then
    local children = {
      ui.note({ text = t("manage_bulk_note") }),
      ui.note({ text = t("manage_bulk_pinned_note") }),
    }
    for i, op in ipairs(state.ops or {}) do
      children[#children + 1] = ui.choice_row({
        id = "bulk_op:" .. i,
        label = op.label,
        supporting = op.name,
        selected = b.op == op.name,
      })
    end
    children[#children + 1] = ui.section_title({ text = t("manage_bulk_mode") })
    children[#children + 1] = build_mode_chips("bulk_mode", b.mode or "", true)
    return ui.alert_dialog({
      id = "bulk_choose",
      title = t("set_app_op"),
      confirm_label = t("manage_bulk_review"),
      actions = { { id = "bulk_cancel", label = t("clear") } },
      content = ui.column({ children = children }),
    })
  elseif b.stage == "confirm" then
    return ui.confirm_dialog({
      id = "bulk_confirm",
      title = t("manage_bulk_confirm_title"),
      message = t("manage_bulk_confirm_warning"),
      confirm_label = t("apply"),
      content = ui.column({
        children = {
          ui.text({ text = t("manage_bulk_confirm_op") .. ": " .. (b.op or "") }),
          ui.text({ text = t("manage_bulk_confirm_mode") .. ": " .. (b.mode or "") }),
          ui.text({ text = t("manage_bulk_confirm_targets") .. ": " .. tostring(#b.targets) }),
        },
      }),
    })
  elseif b.stage == "progress" then
    local total = math.max(1, #b.targets)
    return ui.progress_dialog({
      id = "bulk_progress",
      title = t("manage_bulk_progress_title"),
      fraction = b.done / total,
      caption = t("labs_bulk_progress", b.done, #b.targets),
    })
  elseif b.stage == "result" then
    local rows = {}
    for _, r in ipairs(b.results or {}) do
      if not b.failures_only or not r.ok then
        rows[#rows + 1] = ui.text({
          text = (r.ok and "OK " or "ERR ") .. r.key,
          monospace = true,
        })
      end
    end
    return ui.done_dialog({
      id = "bulk_result",
      title = t("manage_bulk_result_title"),
      message = t("labs_bulk_result_summary", b.changed, b.failed),
      content = ui.column({ children = rows }),
    })
  end
  return nil
end

local function split_key(k)
  local sep = k:find(":", 1, true)
  if not sep then
    return 0, k
  end
  return tonumber(k:sub(1, sep - 1)) or 0, k:sub(sep + 1)
end

return {
  init = function()
    load_all()
    return {
      tab = 1,
      loading = true,
      apps = {},
      ops = {},
      pins = {},
      sort_pins = {},
      search = "",
      search_open = false,
      op_tab_search = "",
      op_search = "",
      sort = "name",
      selected = {},
      chosen_op = nil,
      op_modes = {},
      op_shizuku = false,
      bulk = nil,
    }
  end,

  update = function(state, ev)
    if ev.type == "resume" then
      load_all()
      return state
    end

    if ev.type == "change" then
      if ev.id == "tabs" then
        state.tab = tonumber(ev.value) or 0
      elseif ev.id == "search" then
        state.search = ev.value or ""
      elseif ev.id == "search_open" then
        state.search_open = ev.value == true
      elseif ev.id == "op_tab_search" then
        state.op_tab_search = ev.value or ""
      elseif ev.id == "op_search" then
        state.op_search = ev.value or ""
      elseif ev.id == "sort" then
        state.sort = ev.value or "name"
      elseif ev.id == "bulk_mode" and state.bulk then
        state.bulk.mode = ev.value
      elseif ev.id:sub(1, 8) == "setmode|" then
        local rest = ev.id:sub(9)
        local p1 = rest:find("|", 1, true)
        if p1 then
          local op_name = rest:sub(1, p1 - 1)
          local k = rest:sub(p1 + 1)
          local mode = ev.value or "default"
          local uid, pkg = split_key(k)
          local prev = state.op_modes[k]
          state.op_modes[k] = mode
          kiri.spawn(function()
            local ok = kiri.await("appops", "set_op", {
              user_id = uid,
              package_name = pkg,
              op = op_name,
              mode = mode,
            })
            if not ok then
              local st = kiri.state()
              st.op_modes[k] = prev
              kiri.commit(st)
              kiri.toast(t("app_action_failed"))
            end
          end)
        end
      end
      return state
    end

    if ev.type == "long_click" then
      if ev.id:sub(1, 11) == "sel_toggle:" then
        local k = ev.id:sub(12)
        state.selected[k] = not state.selected[k]
      end
      return state
    end

    if ev.type == "click" then
      local id = ev.id
      if id == "back_op" then
        state.chosen_op = nil
      elseif id == "sel_close" then
        state.selected = {}
      elseif id == "sel_all" then
        local any = count_selected(state.selected)
        if any >= #(state.apps or {}) then
          state.selected = {}
        else
          for _, a in ipairs(state.apps or {}) do
            state.selected[app_key(a.user_id, a.package_name)] = true
          end
        end
      elseif id == "bulk_open" then
        local targets = {}
        for k, v in pairs(state.selected) do
          if v then
            local uid, pkg = split_key(k)
            if not is_pinned(state.pins, uid, pkg) then
              targets[#targets + 1] = k
            end
          end
        end
        if #targets > 0 then
          state.bulk = {
            stage = "choose",
            targets = targets,
            op = nil,
            mode = nil,
            done = 0,
            changed = 0,
            failed = 0,
            results = {},
          }
        end
      elseif id == "bulk_cancel" or id == "bulk_choose:dismiss" or id == "bulk_confirm:dismiss" then
        state.bulk = nil
      elseif id == "bulk_result:dismiss" then
        state.bulk = nil
        state.selected = {}
      elseif id:sub(1, 8) == "bulk_op:" then
        local idx = tonumber(id:sub(9))
        if state.bulk and idx and state.ops[idx] then
          state.bulk.op = state.ops[idx].name
        end
      elseif id:sub(1, 10) == "bulk_mode:" then
        if state.bulk then
          state.bulk.mode = id:sub(11)
        end
      elseif id == "bulk_choose:confirm" then
        if state.bulk and state.bulk.op and state.bulk.mode then
          state.bulk.stage = "confirm"
        end
      elseif id == "bulk_confirm:confirm" then
        if state.bulk and state.bulk.op and state.bulk.mode then
          local op = state.bulk.op
          local mode = state.bulk.mode
          local targets = state.bulk.targets
          state.bulk.stage = "progress"
          state.bulk.done = 0
          kiri.spawn(function()
            local changed = 0
            local failed = 0
            local results = {}
            for _, k in ipairs(targets) do
              local uid, pkg = split_key(k)
              local ok = kiri.await("appops", "set_op", {
                user_id = uid,
                package_name = pkg,
                op = op,
                mode = mode,
              })
              if ok then
                changed = changed + 1
              else
                failed = failed + 1
              end
              results[#results + 1] = { key = k, ok = ok == true }
              local st = kiri.state()
              if st.bulk then
                st.bulk.done = #results
                kiri.commit(st)
              end
            end
            local st = kiri.state()
            if st.bulk then
              st.bulk.stage = "result"
              st.bulk.changed = changed
              st.bulk.failed = failed
              st.bulk.results = results
              kiri.commit(st)
            end
          end)
        end
      elseif id:sub(1, 4) == "pin:" then
        local uid, pkg = split_key(id:sub(5))
        local k = app_key(uid, pkg)
        local next_pins = {}
        local removed = false
        for _, p in ipairs(state.pins or {}) do
          if app_key(p.user_id or 0, p.package_name or "") == k then
            removed = true
          else
            next_pins[#next_pins + 1] = p
          end
        end
        if not removed then
          next_pins[#next_pins + 1] = { user_id = uid, package_name = pkg }
        end
        state.pins = next_pins
        kiri.spawn(function()
          kiri.await("pins", "toggle", { user_id = uid, package_name = pkg })
          local pins = kiri.await("pins", "all")
          local st = kiri.state()
          st.pins = pins or {}
          kiri.commit(st)
        end)
      elseif id:sub(1, 4) == "app:" then
        local k = id:sub(5)
        if count_selected(state.selected) > 0 then
          state.selected[k] = not state.selected[k]
        else
          local uid, pkg = split_key(k)
          kiri.open_app_detail(pkg, uid)
        end
      elseif id:sub(1, 7) == "detail:" then
        local uid, pkg = split_key(id:sub(8))
        kiri.open_app_detail(pkg, uid)
      elseif id:sub(1, 8) == "open_op:" then
        local idx = tonumber(id:sub(9))
        if idx and state.ops[idx] then
          open_op_apps(state.ops[idx])
        end
      elseif id:sub(1, 8) == "setmode|" then
        local rest = id:sub(9)
        local p1 = rest:find("|", 1, true)
        local p2 = p1 and rest:find(":", p1 + 1, true)
        if p1 and p2 then
          local op_name = rest:sub(1, p1 - 1)
          local k_and_mode = rest:sub(p1 + 1)
          local last_colon = k_and_mode:match(".*():")
          local k = last_colon and k_and_mode:sub(1, last_colon - 1) or ""
          local mode = last_colon and k_and_mode:sub(last_colon + 1) or "default"
          local uid, pkg = split_key(k)
          local prev = state.op_modes[k]
          state.op_modes[k] = mode
          kiri.spawn(function()
            local ok = kiri.await("appops", "set_op", {
              user_id = uid,
              package_name = pkg,
              op = op_name,
              mode = mode,
            })
            if not ok then
              local st = kiri.state()
              st.op_modes[k] = prev
              kiri.commit(st)
              kiri.toast(t("app_action_failed"))
            end
          end)
        end
      end
    end

    return state
  end,

  view = function(state)
    local sel_count = count_selected(state.selected)
    if state.chosen_op then
      return ui.screen({
        top_bar = ui.top_bar({
          title = state.chosen_op.label,
          subtitle = state.chosen_op.name,
          back = true,
          back_id = "back_op",
          search_id = "op_search",
          search_query = state.op_search or "",
          search_open = state.search_open,
          search_hint = t("search_apps"),
          display_menu = {
            id = "sort",
            selected_order = state.sort,
            orders = {
              { value = "name", label = t("app_management_sort_alphabetical") },
              { value = "installed", label = t("app_management_sort_last_added") },
              { value = "updated", label = t("updated") },
            },
          },
        }),
        body = render_op_apps(state),
      })
    end

    return ui.screen({
      selection_top_bar = sel_count > 0 and ui.selection_top_bar({
        count = sel_count,
        total = #(state.apps or {}),
        close_id = "sel_close",
        select_all_id = "sel_all",
        actions = {
          { id = "bulk_open", label = t("set_app_op") },
        },
      }) or nil,
      top_bar = sel_count == 0 and ui.top_bar({
        title = t("app_ops"),
        back = true,
        search_id = state.tab == 0 and "search" or "op_tab_search",
        search_query = state.tab == 0 and (state.search or "") or (state.op_tab_search or ""),
        search_open = state.search_open,
        search_hint = state.tab == 0 and t("search_apps") or t("search_ops"),
        display_menu = state.tab == 0 and {
          id = "sort",
          selected_order = state.sort,
          orders = {
            { value = "name", label = t("app_management_sort_alphabetical") },
            { value = "installed", label = t("app_management_sort_last_added") },
            { value = "updated", label = t("updated") },
          },
        } or nil,
      }) or nil,
      tabs = ui.tabs({
        id = "tabs",
        selected_index = state.tab,
        swipe_enabled = sel_count == 0,
        items = {
          { id = "per_app", label = t("manage_tab_per_app"), content = render_apps_tab(state) },
          { id = "per_perm", label = t("manage_tab_per_permission"), content = render_ops_tab(state) },
        },
      }),
      dialog = render_bulk_dialog(state),
    })
  end,
}
