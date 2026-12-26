local ui = kiri.ui
local t = kiri.i18n
local tp = kiri.i18n_plural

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
  elseif level == "E" or level == "F" or level == "ERROR" then
    return "error"
  elseif level == "W" then
    return "tertiary"
  elseif level == "D" or level == "V" then
    return "muted"
  end
  return "default"
end

local function load_app_entries()
  kiri.spawn(function()
    local entries = kiri.await("logcat", "app_entries")
    local st = kiri.state()
    st.app_entries = entries or {}
    kiri.commit(st)
  end)
end

local function load_sessions()
  kiri.spawn(function()
    local sessions = kiri.await("logcat", "sessions")
    local st = kiri.state()
    st.sessions = sessions or {}
    kiri.commit(st)
  end)
end

local function sync_capture_once()
  local snap = kiri.await("logcat", "capture_state", { since_id = -1 })
  if not snap then
    return false
  end
  local st = kiri.state()
  st.capture_running = snap.running == true
  st.capture_scope_label = snap.scope_label or ""
  st.capture_bytes = snap.bytes or 0
  st.capture_lines = snap.lines or {}
  if snap.stopped_by then
    if snap.stopped_by == "size" then
      kiri.toast(t("log_capture_stopped_size"))
    elseif snap.stopped_by == "time" then
      kiri.toast(t("log_capture_stopped_time"))
    else
      kiri.toast(t("log_capture_stopped_ended"))
    end
    kiri.await("logcat", "clear_stop_reason")
  end
  kiri.commit(st)
  return st.capture_running
end

local function start_poll_loop()
  kiri.spawn(function()
    local st0 = kiri.state()
    if not st0 or st0.polling then
      return
    end
    st0.polling = true
    kiri.commit(st0)
    while true do
      local running = sync_capture_once()
      if not running then
        break
      end
      local alive = kiri.sleep_ms(350)
      if not alive then
        break
      end
    end
    local st = kiri.state()
    st.polling = false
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
      if line.crash then
        last_crash = #out
      end
      out[#out + 1] = {
        id = tostring(line.id),
        prefix = line.time_str,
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
        prefix = e.time_str,
        bold_tag = e.event,
        text = e.line,
        tone = tone_for_level(e.level, false),
        clickable_id = "record:" .. tostring(i),
      }
    end
  end
  return ui.column({
    children = {
      ui.row({
        children = {
          ui.icon_action({ id = "app_refresh", icon = "outlined.refresh", label = t("log_refresh") }),
          ui.icon_action({ id = "app_save", icon = "outlined.save_alt", label = t("save") }),
          ui.icon_action({ id = "app_share", icon = "outlined.share", label = t("log_session_share") }),
          ui.icon_action({ id = "app_clear", icon = "outlined.delete_sweep", label = t("clear") }),
        },
      }),
      ui.search_field({ id = "app_search", query = state.app_search or "", hint = t("log_search_hint") }),
      ui.code_log({
        lines = lines,
        empty_text = q ~= "" and t("apps_no_match") or t("log_empty"),
        highlight_query = state.app_search or "",
      }),
    },
  })
end

local function render_capture_tab(state)
  local lines, last_crash = map_capture_lines(state.capture_lines, state.capture_search)
  local scope_label = state.chosen_app and state.chosen_app.label or t("log_capture_device")
  local status_text = state.capture_running
      and tp(
        "log_capture_running",
        #(state.capture_lines or {}),
        state.capture_scope_label ~= "" and state.capture_scope_label or scope_label,
        #(state.capture_lines or {}),
        size_text(state.capture_bytes or 0)
      )
    or t("log_capture_idle")
  local children = {
    ui.row({
      scrollable = true,
      children = {
        ui.button({
          id = state.capture_running and "cap_stop" or "cap_start",
          label = state.capture_running and t("stop") or t("start"),
        }),
        ui.button({
          id = "cap_scope",
          label = scope_label,
          quiet = true,
          enabled = not state.capture_running,
        }),
      },
    }),
    ui.note({ text = status_text }),
  }
  if last_crash ~= nil then
    children[#children + 1] = ui.button({ id = "cap_jump_crash", label = t("log_capture_jump"), quiet = true })
  end
  children[#children + 1] = ui.search_field({
    id = "capture_search",
    query = state.capture_search or "",
    hint = t("log_search_hint"),
  })
  children[#children + 1] = ui.code_log({
    lines = lines,
    empty_text = t("log_capture_empty"),
    highlight_query = state.capture_search or "",
    auto_follow = state.capture_running,
    scroll_to_index = state.scroll_to_crash,
    scroll_to_token = state.scroll_token or 0,
    show_jump_to_bottom = true,
  })
  return ui.column({ children = children })
end

local function render_saved_tab(state)
  if state.open_session then
    local lines = map_capture_lines(state.open_session_lines, "")
    return ui.column({
      children = {
        ui.row({
          children = {
            ui.icon_action({ id = "session_close", icon = "filled.arrow_back", label = "Back" }),
            ui.text({ text = state.open_session.name, monospace = true }),
            ui.icon_action({ id = "session_share_open", icon = "outlined.share", label = t("log_session_share") }),
          },
        }),
        ui.code_log({ lines = lines, empty_text = t("log_empty") }),
      },
    })
  end
  local items = {}
  for i, s in ipairs(state.sessions or {}) do
    local scope = s.package_name ~= "" and s.package_name or t("log_capture_device")
    local supporting = scope
      .. " · "
      .. size_text(s.bytes or 0)
      .. (s.running and (" · " .. t("log_session_running")) or "")
    items[#items + 1] = ui.segmented_card({
      child = ui.list_item({
        id = "session_open:" .. i,
        headline = s.name,
        supporting = supporting,
        action_id = "session_share:" .. i,
        action_icon = "outlined.share",
        action_label = t("log_session_share"),
        action2_id = (not s.running) and ("session_del:" .. i) or nil,
        action2_icon = "outlined.delete_outline",
        action2_label = t("delete"),
      }),
    })
  end
  if #items == 0 then
    items[#items + 1] = ui.empty({ text = t("log_empty") })
  end
  return ui.list({ items = items })
end

return {
  init = function()
    load_app_entries()
    load_sessions()
    start_poll_loop()
    return {
      tab = 0,
      app_entries = {},
      app_search = "",
      selected_record = nil,
      capture_running = false,
      capture_scope_label = "",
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
      polling = false,
      scroll_to_crash = nil,
      scroll_token = 0,
    }
  end,

  update = function(state, ev)
    if ev.type == "resume" then
      load_app_entries()
      load_sessions()
      start_poll_loop()
      return state
    end

    if ev.type == "change" then
      if ev.id == "tabs" then
        state.tab = tonumber(ev.value) or 0
        if state.tab == 2 then
          load_sessions()
        end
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
          local added = kiri.await("logcat", "app_pull_spool")
          local entries = kiri.await("logcat", "app_entries")
          local st = kiri.state()
          st.app_entries = entries or {}
          kiri.commit(st)
          if (added or 0) > 0 then
            kiri.toast(tp("log_pulled", added, added))
          end
        end)
      elseif id == "app_save" then
        kiri.spawn(function()
          local res = kiri.await("logcat", "app_export")
          kiri.toast(res and res.ok and t("log_saved") or t("log_nothing_to_save"))
        end)
      elseif id == "app_share" then
        kiri.spawn(function()
          local ok = kiri.await("logcat", "app_share")
          if not ok then
            kiri.toast(t("log_share_failed"))
          end
        end)
      elseif id == "app_clear" then
        kiri.spawn(function()
          kiri.await("logcat", "app_clear")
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
            kiri.await(
              "logcat",
              "capture_start",
              app and { package_name = app.package_name, label = app.label, uid = app.uid } or {}
            )
            start_poll_loop()
          end)
        end
      elseif id == "cap_stop" then
        kiri.spawn(function()
          kiri.await("logcat", "capture_stop")
          sync_capture_once()
        end)
      elseif id == "cap_scope" then
        state.picker_open = true
        state.picker_query = ""
        kiri.spawn(function()
          local apps = kiri.await("logcat", "list_capture_apps")
          local st = kiri.state()
          st.picker_apps = apps or {}
          kiri.commit(st)
        end)
      elseif id == "picker_dlg:dismiss" then
        state.picker_open = false
      elseif id == "pick_device" then
        state.chosen_app = nil
        state.picker_open = false
      elseif id:sub(1, 9) == "pick_app:" then
        local idx = tonumber(id:sub(10))
        if idx and state.picker_apps[idx] then
          state.chosen_app = state.picker_apps[idx]
        end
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
            if not kiri.await("logcat", "session_share", { name = name }) then
              kiri.toast(t("log_share_failed"))
            end
          end)
        end
      elseif id:sub(1, 13) == "session_open:" then
        local idx = tonumber(id:sub(14))
        local s = idx and state.sessions[idx]
        if s then
          kiri.spawn(function()
            local lines = kiri.await("logcat", "session_read", { name = s.name })
            local st = kiri.state()
            st.open_session = s
            st.open_session_lines = lines or {}
            kiri.commit(st)
          end)
        end
      elseif id:sub(1, 14) == "session_share:" then
        local idx = tonumber(id:sub(15))
        local s = idx and state.sessions[idx]
        if s then
          kiri.spawn(function()
            if not kiri.await("logcat", "session_share", { name = s.name }) then
              kiri.toast(t("log_share_failed"))
            end
          end)
        end
      elseif id:sub(1, 12) == "session_del:" then
        local idx = tonumber(id:sub(13))
        local s = idx and state.sessions[idx]
        if s then
          kiri.spawn(function()
            local ok = kiri.await("logcat", "session_delete", { name = s.name })
            kiri.toast(ok and t("log_session_deleted") or t("log_session_busy"))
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
      dialog = ui.cancel_dialog({
        id = "record_dlg",
        title = state.selected_record.event,
        content = ui.text({
          text = state.selected_record.pretty_json or state.selected_record.line,
          monospace = true,
          scrollable = true,
        }),
      })
    elseif state.picker_open then
      local q = (state.picker_query or ""):lower()
      local picker_items = {
        ui.search_field({ id = "picker_query", query = state.picker_query or "", hint = t("search_apps") }),
        ui.list_item({
          id = "pick_device",
          headline = t("log_capture_device"),
          icon = "outlined.phone_android",
        }),
      }
      for i, app in ipairs(state.picker_apps or {}) do
        if
          q == ""
          or (app.label or ""):lower():find(q, 1, true) ~= nil
          or (app.package_name or ""):lower():find(q, 1, true) ~= nil
        then
          picker_items[#picker_items + 1] = ui.list_item({
            id = "pick_app:" .. i,
            headline = app.label,
            supporting = app.package_name,
          })
        end
      end
      dialog = ui.cancel_dialog({
        id = "picker_dlg",
        title = t("log_capture_choose"),
        content = ui.list({ items = picker_items, spacing_dp = 4 }),
      })
    end

    return ui.screen({
      top_bar = ui.top_bar({
        title = t("tab_log"),
        subtitle = tab_titles[state.tab + 1],
        back = true,
        back_id = state.open_session and "session_close" or nil,
      }),
      tabs = ui.tabs({
        id = "tabs",
        selected_index = state.tab,
        items = {
          { id = "app", label = tab_titles[1], content = render_app_tab(state) },
          { id = "capture", label = tab_titles[2], content = render_capture_tab(state) },
          { id = "saved", label = tab_titles[3], content = render_saved_tab(state) },
        },
      }),
      dialog = dialog,
    })
  end,
}
