local ui = kiri.ui
local t = require("strings")

local function size_text(bytes)
  if bytes >= 1000000 then
    return string.format("%.1f MB", bytes / 1000000)
  elseif bytes >= 1000 then
    return string.format("%.1f KB", bytes / 1000)
  end
  return tostring(bytes) .. " B"
end

local function tone_for_level(level, crash)
  if crash then
    return "crash"
  elseif level == "E" or level == "F" or level == "error" then
    return "error"
  elseif level == "W" then
    return "tertiary"
  elseif level == "D" or level == "V" then
    return "muted"
  end
  return "default"
end

-- As many as the app keeps of a capture.
local LINES_MAX = 3000

local function read_app_entries()
  return kiri.value(kiri.collect(kiri.app_log.entries), {})
end

local function load_app_entries()
  kiri.spawn(function()
    local entries = read_app_entries()
    local st = kiri.state()
    st.app_entries = entries
    kiri.commit(st)
  end)
end

local function load_sessions()
  kiri.spawn(function()
    local sessions = kiri.value(kiri.collect(kiri.logcat.sessions), {})
    local st = kiri.state()
    st.sessions = sessions
    kiri.commit(st)
  end)
end

local function with_new_lines(known, new)
  if #new == 0 then return known end
  local lines = table.move(new, 1, #new, #known + 1, table.move(known, 1, #known, 1, {}))
  local excess = #lines - LINES_MAX
  return excess > 0 and table.move(lines, excess + 1, #lines, 1, {}) or lines
end

local STOPPED = {
  size = "log_capture_stopped_size",
  time = "log_capture_stopped_time",
  ended = "log_capture_stopped_ended",
}

local function last_id()
  local lines = kiri.state().capture_lines
  return lines[#lines] and lines[#lines].id
end

local function show_capture(result, after)
  if not result.ok then return end
  local capture = result.value
  local st = kiri.state()
  st.capture_running = capture.running
  st.capture_scope_label = capture.scope
  st.capture_bytes = capture.bytes
  -- Another reading may have come first, or a new capture started over.
  if last_id() == after then st.capture_lines = with_new_lines(st.capture_lines, capture.lines) end
  if capture.stopped_by then
    kiri.toast(t(STOPPED[capture.stopped_by]))
    kiri.logcat.dismiss_stop()
  end
  kiri.commit(st)
end

local function follow_capture()
  kiri.spawn(function()
    local st0 = kiri.state()
    if st0.following then return end
    st0.following = true
    kiri.commit(st0)
    local after = nil
    local function newer()
      after = last_id()
      return { after = after }
    end
    for result in kiri.follow(kiri.logcat.capture, newer) do
      show_capture(result, after)
    end
    local st = kiri.state()
    st.following = false
    kiri.commit(st)
  end)
end

local function map_capture_lines(raw_lines, query)
  local q = (query or ""):lower()
  local out = {}
  local last_crash = nil
  for _, line in ipairs(raw_lines or {}) do
    local hay = ((line.tag or "") .. " " .. (line.message or "")):lower()
    if q == "" or hay:find(q, 1, true) ~= nil then
      if line.crash then last_crash = #out end
      out[#out + 1] = {
        id = tostring(line.id),
        prefix = line.time,
        bold_tag = line.tag,
        text = line.message,
        tone = tone_for_level(line.level, line.crash),
      }
    end
  end
  return out, last_crash
end

local function render_app_tab(state)
  local q = (state.app_search or ""):lower()
  local lines = {}
  local entries = state.app_entries or {}
  for i = #entries, 1, -1 do
    local e = entries[i]
    if q == "" or (e.line or ""):lower():find(q, 1, true) ~= nil then
      lines[#lines + 1] = {
        id = "app:" .. tostring(i),
        prefix = e.time,
        bold_tag = e.event,
        text = e.line,
        tone = tone_for_level(e.level, false),
        clickable_id = "record:" .. tostring(i),
      }
    end
  end
  return ui.column {
    children = {
      ui.row {
        children = {
          ui.icon_action { id = "app_refresh", icon = "outlined.refresh", label = t("log_refresh") },
          ui.icon_action { id = "app_save", icon = "outlined.save_alt", label = t("save") },
          ui.icon_action {
            id = "app_share",
            icon = "outlined.share",
            label = t("log_session_share"),
          },
          ui.icon_action { id = "app_clear", icon = "outlined.delete_sweep", label = t("clear") },
        },
      },
      ui.search_field {
        id = "app_search",
        query = state.app_search or "",
        hint = t("log_search_hint"),
      },
      ui.code_log {
        lines = lines,
        empty_text = q ~= "" and t("apps_no_match") or t("log_empty"),
        highlight_query = state.app_search or "",
      },
    },
  }
end

local function render_capture_tab(state)
  local lines, last_crash = map_capture_lines(state.capture_lines, state.capture_search)
  local scope_label = state.chosen_app and state.chosen_app.label or t("log_capture_device")
  local status_text = state.capture_running
      and t(
        "log_capture_running",
        #(state.capture_lines or {}),
        state.capture_scope_label or scope_label,
        size_text(state.capture_bytes or 0)
      )
    or t("log_capture_idle")
  local children = {
    ui.row {
      scrollable = true,
      children = {
        ui.button {
          id = state.capture_running and "cap_stop" or "cap_start",
          label = state.capture_running and t("stop") or t("start"),
        },
        ui.button {
          id = "cap_scope",
          label = scope_label,
          quiet = true,
          enabled = not state.capture_running,
        },
      },
    },
    ui.note { text = status_text },
  }
  if last_crash ~= nil then
    children[#children + 1] =
      ui.button { id = "cap_jump_crash", label = t("log_capture_jump"), quiet = true }
  end
  children[#children + 1] = ui.search_field {
    id = "capture_search",
    query = state.capture_search or "",
    hint = t("log_search_hint"),
  }
  children[#children + 1] = ui.code_log {
    lines = lines,
    empty_text = t("log_capture_empty"),
    highlight_query = state.capture_search or "",
    auto_follow = state.capture_running,
    scroll_to_index = state.scroll_to_crash,
    scroll_to_token = state.scroll_token or 0,
    show_jump_to_bottom = true,
  }
  return ui.column { children = children }
end

local function render_saved_tab(state)
  if state.open_session then
    local lines = map_capture_lines(state.open_session_lines, "")
    return ui.column {
      children = {
        ui.row {
          children = {
            ui.icon_action {
              id = "session_close",
              icon = "filled.arrow_back",
              label = t("navigate_up"),
            },
            ui.text { text = state.open_session.name, monospace = true },
            ui.icon_action {
              id = "session_share_open",
              icon = "outlined.share",
              label = t("log_session_share"),
            },
          },
        },
        ui.code_log { lines = lines, empty_text = t("log_empty") },
      },
    }
  end
  local items = {}
  for i, s in ipairs(state.sessions or {}) do
    local scope = s.package_name or t("log_capture_device")
    local supporting = scope
      .. " · "
      .. size_text(s.bytes or 0)
      .. (s.running and (" · " .. t("log_session_running")) or "")
    items[#items + 1] = ui.segmented_card {
      child = ui.list_item {
        id = "session_open:" .. i,
        headline = s.name,
        supporting = supporting,
        action_id = "session_share:" .. i,
        action_icon = "outlined.share",
        action_label = t("log_session_share"),
        action2_id = (not s.running) and ("session_del:" .. i) or nil,
        action2_icon = "outlined.delete_outline",
        action2_label = t("delete"),
      },
    }
  end
  if #items == 0 then items[#items + 1] = ui.empty { text = t("log_empty") } end
  return ui.list { items = items }
end

return {
  init = function()
    load_app_entries()
    load_sessions()
    follow_capture()
    return {
      tab = 0,
      app_entries = {},
      app_search = "",
      selected_record = nil,
      capture_running = false,
      capture_scope_label = nil,
      capture_bytes = 0,
      capture_lines = {},
      capture_search = "",
      chosen_app = nil,
      picker_open = false,
      picker_query = "",
      picker_apps = {},
      sessions = {},
      open_session = nil,
      open_session_lines = {},
      following = false,
      scroll_to_crash = nil,
      scroll_token = 0,
    }
  end,

  update = function(state, ev)
    if ev.type == "resume" then
      load_app_entries()
      load_sessions()
      follow_capture()
      return state
    end

    if ev.type == "change" then
      if ev.id == "tabs" then
        state.tab = tonumber(ev.value) or 0
        if state.tab == 2 then load_sessions() end
      elseif ev.id == "app_search" then
        state.app_search = ev.value or ""
      elseif ev.id == "capture_search" then
        state.capture_search = ev.value or ""
      elseif ev.id == "picker_query" then
        state.picker_query = ev.value or ""
      end
      return state
    end

    if ev.type == "click" then
      local id = ev.id
      if id == "app_refresh" then
        kiri.spawn(function()
          local added = kiri.value(kiri.app_log.collect(), 0)
          local entries = read_app_entries()
          local st = kiri.state()
          st.app_entries = entries
          kiri.commit(st)
          if added > 0 then kiri.toast(t("log_pulled", added)) end
        end)
      elseif id == "app_save" then
        kiri.spawn(function()
          local saved = kiri.app_log.export()
          kiri.toast(saved.ok and t("log_saved", saved.value.file_name) or t("log_nothing_to_save"))
        end)
      elseif id == "app_share" then
        kiri.spawn(function()
          if not kiri.app_log.share().ok then kiri.toast(t("log_share_failed")) end
        end)
      elseif id == "app_clear" then
        kiri.spawn(function()
          kiri.app_log.clear()
          local st = kiri.state()
          st.app_entries = {}
          kiri.commit(st)
          kiri.toast(t("log_cleared"))
        end)
      elseif id:sub(1, 7) == "record:" then
        local idx = tonumber(id:sub(8))
        state.selected_record = idx and state.app_entries[idx] or nil
      elseif id == "record_dlg:dismiss" then
        state.selected_record = nil
      elseif id == "cap_start" then
        local status = kiri.shizuku_status()
        if not status or not status.running then
          kiri.toast(t("log_capture_needs_shizuku"))
        else
          local app = state.chosen_app
          kiri.spawn(function()
            local result = kiri.logcat.start { package_name = app and app.package_name }
            if not result.ok then kiri.toast(result.error.message) end
            follow_capture()
          end)
        end
      elseif id == "cap_stop" then
        kiri.spawn(function()
          kiri.logcat.stop()
        end)
      elseif id == "cap_scope" then
        state.picker_open = true
        state.picker_query = ""
        kiri.spawn(function()
          local apps = kiri.value(kiri.collect(kiri.logcat.apps), {})
          local st = kiri.state()
          st.picker_apps = apps
          kiri.commit(st)
        end)
      elseif id == "picker_dlg:dismiss" then
        state.picker_open = false
      elseif id == "pick_device" then
        state.chosen_app = nil
        state.picker_open = false
      elseif id:sub(1, 9) == "pick_app:" then
        local idx = tonumber(id:sub(10))
        if idx and state.picker_apps[idx] then state.chosen_app = state.picker_apps[idx] end
        state.picker_open = false
      elseif id == "cap_jump_crash" then
        local _, last_crash = map_capture_lines(state.capture_lines, state.capture_search)
        if last_crash ~= nil then
          state.scroll_to_crash = last_crash
          state.scroll_token = (state.scroll_token or 0) + 1
        end
      elseif id == "session_close" then
        state.open_session = nil
        state.open_session_lines = {}
      elseif id == "session_share_open" then
        if state.open_session then
          local name = state.open_session.name
          kiri.spawn(function()
            if not kiri.logcat.share({ name = name }).ok then kiri.toast(t("log_share_failed")) end
          end)
        end
      elseif id:sub(1, 13) == "session_open:" then
        local idx = tonumber(id:sub(14))
        local s = idx and state.sessions[idx]
        if s then
          kiri.spawn(function()
            local lines = kiri.value(kiri.collect(kiri.logcat.read, { name = s.name }), {})
            local st = kiri.state()
            st.open_session = s
            st.open_session_lines = lines
            kiri.commit(st)
          end)
        end
      elseif id:sub(1, 14) == "session_share:" then
        local idx = tonumber(id:sub(15))
        local s = idx and state.sessions[idx]
        if s then
          kiri.spawn(function()
            if not kiri.logcat.share({ name = s.name }).ok then
              kiri.toast(t("log_share_failed"))
            end
          end)
        end
      elseif id:sub(1, 12) == "session_del:" then
        local idx = tonumber(id:sub(13))
        local s = idx and state.sessions[idx]
        if s then
          kiri.spawn(function()
            kiri.toast(
              kiri.logcat.delete({ name = s.name }).ok and t("log_session_deleted", s.name)
                or t("log_session_busy", s.name)
            )
            load_sessions()
          end)
        end
      end
    end

    return state
  end,

  view = function(state)
    local tab_titles = { t("log_tab_app"), t("log_tab_capture"), t("saved") }
    local dialog = nil
    if state.selected_record then
      dialog = ui.cancel_dialog {
        id = "record_dlg",
        title = state.selected_record.event,
        content = ui.text {
          text = state.selected_record.json,
          monospace = true,
          scrollable = true,
        },
      }
    elseif state.picker_open then
      local q = (state.picker_query or ""):lower()
      local picker_items = {
        ui.search_field {
          id = "picker_query",
          query = state.picker_query or "",
          hint = t("search_apps"),
        },
        ui.list_item {
          id = "pick_device",
          headline = t("log_capture_device"),
          icon = "outlined.phone_android",
        },
      }
      for i, app in ipairs(state.picker_apps or {}) do
        if
          q == ""
          or (app.label or ""):lower():find(q, 1, true) ~= nil
          or (app.package_name or ""):lower():find(q, 1, true) ~= nil
        then
          picker_items[#picker_items + 1] = ui.list_item {
            id = "pick_app:" .. i,
            headline = app.label,
            supporting = app.package_name,
          }
        end
      end
      dialog = ui.cancel_dialog {
        id = "picker_dlg",
        title = t("log_capture_choose"),
        content = ui.list { items = picker_items, spacing_dp = 4 },
      }
    end

    return ui.screen {
      top_bar = ui.top_bar {
        title = t("tab_log"),
        subtitle = tab_titles[state.tab + 1],
        back = true,
        back_id = state.open_session and "session_close" or nil,
      },
      tabs = ui.tabs {
        id = "tabs",
        selected_index = state.tab,
        items = {
          { id = "app", label = tab_titles[1], content = render_app_tab(state) },
          { id = "capture", label = tab_titles[2], content = render_capture_tab(state) },
          { id = "saved", label = tab_titles[3], content = render_saved_tab(state) },
        },
      },
      dialog = dialog,
    }
  end,
}
