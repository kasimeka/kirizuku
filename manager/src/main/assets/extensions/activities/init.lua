local ui = kiri.ui
local t = kiri.i18n
local tp = kiri.i18n_plural

local function make_intent_draft()
  return {
    operation = "activity",
    uri = "",
    action = "",
    data = "",
    type = "",
    component = "",
    package_name = "",
    categories = "",
    extras = {},
    flags = {},
    next_extra_id = 1,
    targets = {},
    message = nil,
  }
end

local function has_flag(flags, val)
  for _, f in ipairs(flags) do
    if f == val then
      return true
    end
  end
  return false
end

local function toggle_flag(flags, val)
  local out = {}
  local found = false
  for _, f in ipairs(flags) do
    if f == val then
      found = true
    else
      out[#out + 1] = f
    end
  end
  if not found then
    out[#out + 1] = val
  end
  return out
end

local function is_sendable(d)
  return (d.action or "") ~= "" or (d.data or "") ~= "" or (d.component or "") ~= "" or (d.package_name or "") ~= ""
end

local function query_targets_async(d)
  if not is_sendable(d) then
    local st = kiri.state()
    st.draft.targets = {}
    kiri.commit(st)
    return
  end
  local payload = {
    broadcast = d.operation == "broadcast",
    action = d.action,
    data = d.data,
    type = d.type,
    component = d.component,
    package_name = d.package_name,
    categories = d.categories,
    extras = d.extras,
    flags = d.flags,
  }
  kiri.spawn(function()
    local ok, targets = pcall(kiri.await, "activities", "query_targets", payload)
    local st = kiri.state()
    if ok and type(targets) == "table" then
      st.draft.targets = targets
    else
      st.draft.targets = {}
    end
    kiri.commit(st)
  end)
end

local function load_initial()
  kiri.spawn(function()
    local apps = kiri.await("activities", "list_apps")
    local saved = kiri.await("activities", "saved_list")
    local flags = kiri.await("activities", "list_flags")
    local st = kiri.state()
    st.loading = false
    st.apps = apps or {}
    st.saved = saved or {}
    st.all_flags = flags or {}
    kiri.commit(st)
  end)
end

local function load_activities(app)
  kiri.spawn(function()
    local list = kiri.await("activities", "list_activities", {
      package_name = app.package_name,
      user_id = app.user_id,
    })
    local st = kiri.state()
    st.chosen_app = app
    st.activities = list or {}
    st.search = ""
    st.search_open = false
    st.error = nil
    kiri.commit(st)
  end)
end

local function outcome_message(res, is_broadcast)
  local o = res and res.outcome or "refused"
  if o == "opened" then
    return nil
  elseif o == "no_shell" then
    return t("activities_needs_shizuku")
  elseif o == "nothing" then
    return t("intent_nothing")
  elseif o == "gone" then
    return t("activities_gone")
  elseif is_broadcast then
    return t("intent_broadcast_refused")
  else
    return t("activities_refused")
  end
end

local function is_saved_key(saved, key)
  for _, s in ipairs(saved) do
    if s.key == key then
      return true
    end
  end
  return false
end

local function filter_text(s, q)
  if q == "" then
    return true
  end
  return (s or ""):lower():find(q, 1, true) ~= nil
end

local function render_apps_tab(state)
  local q = (state.search or ""):lower()
  local items = {}

  if state.chosen_app == nil then
    items[#items + 1] = ui.search_field({
      id = "search",
      query = state.search or "",
      hint = t("search_apps"),
      watch_open = state.search_open,
    })
    if state.loading then
      items[#items + 1] = ui.loading({})
      return ui.list({ items = items })
    end
    if not state.picking and #(state.saved or {}) > 0 and q == "" then
      items[#items + 1] = ui.section_header({ text = t("activities_saved") })
      for i, s in ipairs(state.saved) do
        items[#items + 1] = ui.segmented_card({
          child = ui.list_item({
            id = "saved_open:" .. i,
            headline = s.title ~= "" and s.title or s.name,
            supporting = s.name,
            icon = "outlined.widgets",
            action_id = "saved_del:" .. i,
            action_icon = "filled.star",
            action_label = t("activities_unsave"),
          }),
        })
      end
      items[#items + 1] = ui.section_header({ text = t("apps") })
    end
    local count = 0
    for i, app in ipairs(state.apps or {}) do
      local include = (not state.picking or app.own_user)
        and (filter_text(app.label, q) or filter_text(app.package_name, q))
      if include then
        count = count + 1
        items[#items + 1] = ui.app_row({
          id = "app:" .. i,
          package_name = app.package_name,
          user_id = app.user_id,
          label = app.label,
          subtitle = app.package_name,
          show_pin = false,
          trailing_text = tostring(app.activity_count),
          trailing_chevron = true,
        })
      end
    end
    if count == 0 then
      items[#items + 1] = ui.empty({ text = q ~= "" and t("apps_no_match") or t("apps_empty") })
    end
    return ui.list({ items = items })
  end

  local app = state.chosen_app
  items[#items + 1] = ui.search_field({
    id = "search",
    query = state.search or "",
    hint = t("search_apps"),
    watch_open = state.search_open,
  })
  if state.error then
    items[#items + 1] = ui.note({ text = state.error, error = true })
  end
  if not app.own_user then
    if app.user_state == "paused" then
      items[#items + 1] = ui.note({ text = t("activities_user_paused"), error = true })
    elseif app.user_state == "stopped" then
      items[#items + 1] = ui.note({ text = t("activities_user_stopped"), error = true })
    end
    items[#items + 1] = ui.note({ text = t("activities_other_user") })
  end
  items[#items + 1] = ui.note({ text = state.picking and t("intent_picking") or t("activities_long_press") })

  local count = 0
  for i, act in ipairs(state.activities or {}) do
    if filter_text(act.title, q) or filter_text(act.name, q) then
      count = count + 1
      local chip_text = act.launcher and t("activities_launcher")
        or (act.exported and t("activities_exported") or t("activities_not_exported"))
      local chip_emp = (act.launcher or not act.exported) and "soft" or "none"
      local saved_now = is_saved_key(state.saved or {}, act.key)
      local can_start = act.exported or act.launcher or app.own_user
      items[#items + 1] = ui.segmented_card({
        dimmed = not can_start,
        child = ui.list_item({
          id = "act_open:" .. i,
          on_long_click_id = "act_detail:" .. i,
          headline = act.title ~= "" and act.title or act.short_name,
          supporting = act.name,
          chip = { text = chip_text, emphasis = chip_emp },
          action_id = app.own_user and ("act_star:" .. i) or nil,
          action_icon = saved_now and "filled.star" or "outlined.star_border",
          action_label = saved_now and t("activities_unsave") or t("save"),
        }),
      })
    end
  end
  if count == 0 then
    items[#items + 1] = ui.empty({ text = t("activities_empty") })
  end
  return ui.list({ items = items })
end

local function render_builder_tab(state)
  local d = state.draft
  local items = {
    ui.note({ text = t("intent_builder_note") }),
  }
  if d.message then
    items[#items + 1] = ui.note({ text = d.message, error = true })
  end
  items[#items + 1] = ui.segmented_choice({
    id = "op",
    selected = d.operation,
    options = {
      { value = "activity", label = t("intent_operation_activity") },
      { value = "broadcast", label = t("intent_operation_broadcast") },
    },
  })
  if is_sendable(d) then
    if #(d.targets or {}) == 0 then
      items[#items + 1] = ui.note({ text = t("intent_targets_none"), error = true })
    else
      local names = {}
      for i = 1, math.min(3, #d.targets) do
        names[#names + 1] = d.targets[i].label
      end
      items[#items + 1] = ui.note({
        text = t("intent_targets", #d.targets, table.concat(names, ", ")),
      })
    end
  end
  items[#items + 1] = ui.segmented_card({
    child = ui.column({
      children = {
        ui.text_field({ id = "uri", value = d.uri, label = t("intent_uri"), single_line = true }),
        ui.button({ id = "uri_load", label = t("intent_uri_load"), quiet = true }),
      },
    }),
  })
  items[#items + 1] = ui.segmented_card({
    child = ui.column({
      children = {
        ui.text_field({ id = "action", value = d.action, label = t("action") }),
        ui.text_field({ id = "data", value = d.data, label = t("data") }),
        ui.text_field({ id = "type", value = d.type, label = t("intent_type") }),
        ui.text_field({ id = "component", value = d.component, label = t("intent_component") }),
        ui.button({ id = "pick_activity", label = t("intent_choose_activity"), quiet = true }),
        ui.text_field({ id = "package_name", value = d.package_name, label = t("package_label") }),
        ui.text_field({ id = "categories", value = d.categories, label = t("intent_categories") }),
      },
    }),
  })
  items[#items + 1] = ui.section_title({ text = t("intent_extras") })
  for idx, extra in ipairs(d.extras) do
    items[#items + 1] = ui.segmented_card({
      child = ui.column({
        children = {
          ui.row({
            children = {
              ui.text_field({ id = "extra_key:" .. idx, value = extra.key, label = t("intent_key") }),
              ui.icon_action({
                id = "extra_del:" .. idx,
                icon = "filled.close",
                label = t("intent_extra_remove"),
              }),
            },
          }),
          ui.dropdown({
            id = "extra_type:" .. idx,
            label = t("intent_type"),
            selected = extra.type,
            options = {
              { value = "string", label = "String" },
              { value = "int", label = "Int" },
              { value = "long", label = "Long" },
              { value = "float", label = "Float" },
              { value = "double", label = "Double" },
              { value = "boolean", label = "Boolean" },
            },
          }),
          ui.text_field({ id = "extra_val:" .. idx, value = extra.value, label = t("intent_value") }),
        },
      }),
    })
  end
  items[#items + 1] = ui.button({ id = "extra_add", label = t("intent_extra_add"), quiet = true })
  items[#items + 1] = ui.section_title({ text = t("intent_flags") })
  local flag_chips = {}
  for _, flag in ipairs(state.all_flags or {}) do
    flag_chips[#flag_chips + 1] = ui.filter_chip({
      id = "flag:" .. tostring(flag.value),
      label = flag.label,
      selected = has_flag(d.flags, flag.value),
    })
  end
  items[#items + 1] = ui.flow_row({ children = flag_chips })
  return ui.list({ items = items })
end

return {
  init = function()
    load_initial()
    return {
      tab = 0,
      loading = true,
      apps = {},
      saved = {},
      all_flags = {},
      chosen_app = nil,
      activities = {},
      search = "",
      search_open = false,
      picking = false,
      error = nil,
      detail = nil,
      draft = make_intent_draft(),
    }
  end,

  update = function(state, ev)
    if ev.type == "resume" then
      load_initial()
      return state
    end

    if ev.type == "change" then
      if ev.id == "tabs" then
        state.tab = tonumber(ev.value) or 0
      elseif ev.id == "search" then
        state.search = ev.value or ""
      elseif ev.id == "search_open" then
        state.search_open = ev.value == true
      elseif ev.id == "op" then
        state.draft.operation = ev.value or "activity"
        query_targets_async(state.draft)
      elseif ev.id == "uri" then
        state.draft.uri = ev.value or ""
      elseif
        ev.id == "action"
        or ev.id == "data"
        or ev.id == "type"
        or ev.id == "component"
        or ev.id == "package_name"
        or ev.id == "categories"
      then
        state.draft[ev.id] = ev.value or ""
        query_targets_async(state.draft)
      elseif ev.id:sub(1, 10) == "extra_key:" then
        local idx = tonumber(ev.id:sub(11))
        if idx and state.draft.extras[idx] then
          state.draft.extras[idx].key = ev.value or ""
          query_targets_async(state.draft)
        end
      elseif ev.id:sub(1, 10) == "extra_val:" then
        local idx = tonumber(ev.id:sub(11))
        if idx and state.draft.extras[idx] then
          state.draft.extras[idx].value = ev.value or ""
          query_targets_async(state.draft)
        end
      elseif ev.id:sub(1, 11) == "extra_type:" then
        local idx = tonumber(ev.id:sub(12))
        if idx and state.draft.extras[idx] then
          state.draft.extras[idx].type = ev.value or "string"
          query_targets_async(state.draft)
        end
      end
      return state
    end

    if ev.type == "long_click" then
      if ev.id:sub(1, 11) == "act_detail:" then
        local idx = tonumber(ev.id:sub(12))
        state.detail = idx and state.activities[idx] or nil
      end
      return state
    end

    if ev.type == "click" then
      local id = ev.id
      if id == "back" then
        if state.picking then
          state.picking = false
          state.chosen_app = nil
          state.tab = 1
        elseif state.chosen_app ~= nil then
          state.chosen_app = nil
          state.activities = {}
          state.search = ""
          state.error = nil
        end
      elseif id:sub(1, 4) == "app:" then
        local idx = tonumber(id:sub(5))
        if idx and state.apps[idx] then
          load_activities(state.apps[idx])
        end
      elseif id:sub(1, 11) == "saved_open:" then
        local idx = tonumber(id:sub(12))
        local s = idx and state.saved[idx]
        if s then
          kiri.spawn(function()
            local res = kiri.await("activities", "launch_saved", {
              package_name = s.package_name,
              name = s.name,
            })
            local msg = outcome_message(res, false)
            if msg then
              kiri.toast(msg)
            end
          end)
        end
      elseif id:sub(1, 10) == "saved_del:" then
        local idx = tonumber(id:sub(11))
        local s = idx and state.saved[idx]
        if s then
          kiri.spawn(function()
            local saved = kiri.await("activities", "saved_remove", {
              package_name = s.package_name,
              name = s.name,
            })
            local st = kiri.state()
            st.saved = saved or {}
            kiri.commit(st)
          end)
        end
      elseif id:sub(1, 9) == "act_open:" then
        local idx = tonumber(id:sub(10))
        local act = idx and state.activities[idx]
        local app = state.chosen_app
        if act and app then
          if state.picking then
            state.draft.package_name = act.package_name
            state.draft.component = act.name
            state.draft.operation = "activity"
            state.picking = false
            state.chosen_app = nil
            state.tab = 1
            query_targets_async(state.draft)
          else
            kiri.spawn(function()
              local res = kiri.await("activities", "launch_activity", {
                package_name = act.package_name,
                name = act.name,
                label = act.label,
                user_id = app.user_id,
                exported = act.exported,
                launcher = act.launcher,
              })
              local msg = outcome_message(res, false)
              local st = kiri.state()
              st.error = msg
              kiri.commit(st)
            end)
          end
        end
      elseif id:sub(1, 9) == "act_star:" then
        local idx = tonumber(id:sub(10))
        local act = idx and state.activities[idx]
        if act then
          kiri.spawn(function()
            local saved = kiri.await("activities", "saved_toggle", {
              package_name = act.package_name,
              name = act.name,
              title = act.title,
            })
            local st = kiri.state()
            st.saved = saved or {}
            kiri.commit(st)
          end)
        end
      elseif id == "detail:dismiss" then
        state.detail = nil
      elseif id == "detail:confirm" then
        local act = state.detail
        local app = state.chosen_app
        state.detail = nil
        if act and app then
          kiri.spawn(function()
            local res = kiri.await("activities", "launch_activity", {
              package_name = act.package_name,
              name = act.name,
              label = act.label,
              user_id = app.user_id,
              exported = act.exported,
              launcher = act.launcher,
            })
            local msg = outcome_message(res, false)
            if msg then
              kiri.toast(msg)
            end
          end)
        end
      elseif id == "detail_copy" then
        local det = state.detail ---@type table?
        if det then
          kiri.clipboard_copy(det.name, false)
          kiri.toast(t("activities_copied"))
        end
        state.detail = nil
      elseif id == "detail_edit" then
        local det = state.detail ---@type table?
        if det then
          state.draft.package_name = det.package_name
          state.draft.component = det.name
          state.draft.operation = "activity"
          state.tab = 1
          query_targets_async(state.draft)
        end
        state.detail = nil
      elseif id == "uri_load" then
        local raw = state.draft.uri
        kiri.spawn(function()
          local parsed = kiri.await("activities", "parse_uri", { uri = raw })
          local st = kiri.state()
          if not parsed or not parsed.ok then
            st.draft.message = t("intent_uri_invalid")
          else
            st.draft.action = parsed.action or ""
            st.draft.data = parsed.data or ""
            st.draft.type = parsed.type or ""
            st.draft.package_name = parsed.package_name or ""
            st.draft.component = parsed.component or ""
            st.draft.categories = parsed.categories or ""
            st.draft.flags = parsed.flags or {}
            st.draft.extras = parsed.extras or {}
            st.draft.message = nil
            query_targets_async(st.draft)
          end
          kiri.commit(st)
        end)
      elseif id == "pick_activity" then
        state.picking = true
        state.chosen_app = nil
        state.tab = 0
      elseif id == "extra_add" then
        local eid = state.draft.next_extra_id
        state.draft.next_extra_id = eid + 1
        state.draft.extras[#state.draft.extras + 1] = { id = eid, key = "", type = "string", value = "" }
      elseif id:sub(1, 10) == "extra_del:" then
        local idx = tonumber(id:sub(11))
        if idx then
          table.remove(state.draft.extras, math.tointeger(idx))
          query_targets_async(state.draft)
        end
      elseif id:sub(1, 5) == "flag:" then
        local val = tonumber(id:sub(6))
        if val then
          state.draft.flags = toggle_flag(state.draft.flags, val)
          query_targets_async(state.draft)
        end
      elseif id == "send_intent" then
        local d = state.draft
        local is_bc = d.operation == "broadcast"
        local method = is_bc and "send_broadcast" or "launch_intent"
        local payload = {
          action = d.action,
          data = d.data,
          type = d.type,
          component = d.component,
          package_name = d.package_name,
          categories = d.categories,
          extras = d.extras,
          flags = d.flags,
        }
        kiri.spawn(function()
          local res = kiri.await("activities", method, payload)
          local msg = outcome_message(res, is_bc)
          local st = kiri.state()
          st.draft.message = msg
          kiri.commit(st)
        end)
      end
    end

    return state
  end,

  view = function(state)
    local is_builder = state.tab == 1
    local title = is_builder and t("tab_intent_builder")
      or (state.picking and t("intent_choose_activity"))
      or (state.chosen_app and state.chosen_app.label)
      or t("tab_activities")
    local subtitle = nil
    if not is_builder then
      if state.chosen_app then
        subtitle = tp("activities_count", #(state.activities or {}), #(state.activities or {}))
      else
        subtitle = tp("activities_apps_count", #(state.apps or {}), #(state.apps or {}))
      end
    end
    local actions = {}
    if is_builder then
      local label = state.draft.operation == "broadcast" and t("intent_send_broadcast") or t("start")
      actions[#actions + 1] = { id = "send_intent", label = label, icon = "outlined.send" }
    end

    local dialog = nil
    if state.detail then
      local act = state.detail
      local state_label = act.launcher and t("activities_launcher")
        or (act.exported and t("activities_exported") or t("activities_not_exported"))
      local d_actions = { { id = "detail_copy", label = t("copy") } }
      if state.chosen_app and state.chosen_app.own_user then
        d_actions[#d_actions + 1] = { id = "detail_edit", label = t("activities_edit_as_intent") }
      end
      dialog = ui.alert_dialog({
        id = "detail",
        title = act.title ~= "" and act.title or act.short_name,
        confirm_label = t("activities_open"),
        actions = d_actions,
        content = ui.column({
          children = {
            ui.text({ text = t("package_label") .. ": " .. act.package_name }),
            ui.text({ text = t("activities_detail_activity") .. ": " .. act.name, monospace = true }),
            ui.text({ text = t("activities_detail_state") .. ": " .. state_label }),
          },
        }),
      })
    end

    return ui.screen({
      top_bar = ui.top_bar({
        title = title,
        subtitle = subtitle,
        back = true,
        back_id = (state.picking or state.chosen_app ~= nil) and "back" or nil,
        search_id = (not is_builder) and "search" or nil,
        search_query = state.search or "",
        search_open = state.search_open,
        search_hint = t("search_apps"),
        actions = actions,
      }),
      tabs = ui.tabs({
        id = "tabs",
        selected_index = state.tab,
        swipe_enabled = not state.picking,
        items = {
          { id = "list", label = t("tab_activities"), content = render_apps_tab(state) },
          { id = "builder", label = t("tab_intent_builder"), content = render_builder_tab(state) },
        },
      }),
      dialog = dialog,
    })
  end,
}
