local ui = kiri.ui
local store = require("store")
local t = require("strings")

local MAX_COPY_BYTES = 256 * 1024
local LINES_MAX = 2000

local function list_packages(query)
  local q = (query or ""):match("^%s*(.-)%s*$"):lower()
  local installed = kiri.value(kiri.collect(kiri.apps.installed), {})
  local filtered = {}
  local seen = {}
  for _, app in ipairs(installed) do
    local label = app.label or app.package_name or ""
    local pkg = app.package_name or ""
    -- A command names the package alone, so the copies of a work profile are the same choice.
    if not seen[pkg] and (q == "" or (label .. " " .. pkg):lower():find(q, 1, true) ~= nil) then
      seen[pkg] = true
      filtered[#filtered + 1] = { package_name = pkg, label = label }
    end
  end
  table.sort(filtered, function(a, b)
    return a.label:lower() < b.label:lower()
  end)
  if #filtered > 200 then
    local capped = {}
    for i = 1, 200 do
      capped[i] = filtered[i]
    end
    return capped
  end
  return filtered
end

local function fill_template(template, values)
  return (
    template:gsub("<([%w_%-]+)>", function(key)
      local v = values and values[key]
      if v ~= nil and v:match("%S") ~= nil then return v end
      return "<" .. key .. ">"
    end)
  )
end

local QUICK = {
  { key = "battery", cmd = "dumpsys battery", run = true },
  { key = "storage", cmd = "df -h /data /sdcard", run = true },
  {
    key = "device",
    cmd = "getprop ro.product.model; getprop ro.build.version.release",
    run = true,
  },
  { key = "shell_quick_apps", cmd = "pm list packages -3 | sort", run = true },
  { key = "grant_permission", template = "pm grant %s ", run = false },
  { key = "revoke_permission", template = "pm revoke %s ", run = false },
  { key = "shell_quick_app_ops", template = "cmd appops set %s ", run = false },
  { key = "force_stop", template = "am force-stop %s", run = false },
}

local function tone_for_kind(kind)
  if kind == "command" then
    return "primary"
  elseif kind == "error" or kind == "exit" then
    return "error"
  elseif kind == "info" then
    return "muted"
  end
  return "default"
end

local function find_matches(lines, query)
  local q = (query or ""):lower()
  if q == "" then return {} end
  local out = {}
  for i, line in ipairs(lines or {}) do
    if (line.text or ""):lower():find(q, 1, true) ~= nil then out[#out + 1] = i - 1 end
  end
  return out
end

local function apply_reading(st, reading)
  st.uid = reading.uid
  st.running = reading.running
  st.shizuku_running = reading.shizuku_running
  st.cwd = reading.cwd
  st.cursor = reading.next
end

local function next_lines()
  return { next = kiri.state().cursor }
end

local function show_output(result)
  if not result.ok then return end
  local reading = result.value
  local st = kiri.state()
  -- Two readings can overlap, and the one that asked first may answer last.
  if reading.next < st.cursor then return end
  for _, line in ipairs(reading.lines) do
    if line.id >= st.cursor then st.lines[#st.lines + 1] = line end
  end
  apply_reading(st, reading)
  local excess = #st.lines - LINES_MAX
  if excess > 0 then st.lines = table.move(st.lines, excess + 1, #st.lines, 1, {}) end
  kiri.commit(st)
end

local function follow_output()
  local st0 = kiri.state()
  if st0.following then return end
  st0.following = true
  kiri.commit(st0)
  kiri.spawn(function()
    for result in kiri.follow(kiri.shell.output, next_lines) do
      show_output(result)
    end
    local st = kiri.state()
    st.following = false
    kiri.commit(st)
  end)
end

local function submit_command(cmd)
  local text = (cmd or ""):match("^%s*(.-)%s*$")
  if text == "" then return end
  kiri.spawn(function()
    local result = kiri.shell.run { command = text }
    if not result.ok then
      kiri.toast(result.error.message)
      return
    end
    if text ~= "clear" then store.history_record(text) end
    local st = kiri.state()
    st.field = ""
    st.suggestions = {}
    st.history_idx = nil
    if result.value.cleared then st.lines = {} end
    kiri.commit(st)
    follow_output()
  end)
end

local function update_suggestions(input)
  if input == "" then
    local st = kiri.state()
    st.suggestions = {}
    kiri.commit(st)
    return
  end
  kiri.spawn(function()
    local list = kiri.value(kiri.shell.suggestions { input = input }, {})
    local st = kiri.state()
    if st.field == input then
      st.suggestions = list
      kiri.commit(st)
    end
  end)
end

local function load_library(query)
  kiri.spawn(function()
    local list = kiri.value(kiri.collect(kiri.shell.library, { query = query }), {})
    local st = kiri.state()
    if st.library_query == query then
      st.library = list
      kiri.commit(st)
    end
  end)
end

local function init_shell()
  kiri.spawn(function()
    local reading = kiri.value(kiri.shell.open())
    local hist = store.history_list()
    local st = kiri.state()
    -- Output that was followed meanwhile can be newer.
    if reading and reading.next >= st.cursor then
      st.lines = reading.lines
      apply_reading(st, reading)
    end
    st.history = hist
    kiri.commit(st)
    if st.running then follow_output() end
  end)
end

local function ellipsize_cwd(cwd)
  if #cwd <= 24 then return cwd end
  return "…" .. cwd:sub(-23)
end

return {
  init = function()
    init_shell()
    return {
      uid = nil,
      running = false,
      shizuku_running = false,
      cwd = "/",
      cursor = 0,
      lines = {},
      field = "",
      expanded = false,
      search_mode = false,
      search_query = "",
      match_at = 0,
      scroll_to = nil,
      scroll_token = 0,
      suggestions = {},
      history = {},
      history_idx = nil,
      bookmarks = {},
      library = {},
      library_query = "",
      sheet = nil,
      dialog = nil,
      pkg_apps = {},
      pkg_query = "",
      pkg_callback = nil,
      vars_item = nil,
      vars_values = {},
      undo_bookmark = nil,
      following = false,
    }
  end,

  update = function(state, ev)
    if ev.type == "resume" then
      init_shell()
      return state
    end

    if ev.type == "change" then
      if ev.id == "field" then
        state.field = ev.value or ""
        state.history_idx = nil
        update_suggestions(state.field)
      elseif ev.id == "search_query" then
        state.search_query = ev.value or ""
        state.match_at = 0
        local matches = find_matches(state.lines, state.search_query)
        if #matches > 0 then
          state.scroll_to = matches[1]
          state.scroll_token = state.scroll_token + 1
        end
      elseif ev.id == "library_query" then
        state.library_query = ev.value or ""
        load_library(state.library_query)
      elseif ev.id == "pkg_query" then
        state.pkg_query = ev.value or ""
        local q = state.pkg_query
        kiri.spawn(function()
          local apps = list_packages(q)
          local st = kiri.state()
          st.pkg_apps = apps
          kiri.commit(st)
        end)
      elseif ev.id:sub(1, 4) == "var:" then
        local name = ev.id:sub(5)
        state.vars_values[name] = ev.value or ""
      elseif ev.id == "bm_save:confirm" then
        local name = (ev.value or ""):match("^%s*(.-)%s*$")
        local cmd = state.field
        state.dialog = nil
        if name ~= "" and cmd ~= "" then
          kiri.spawn(function()
            store.bookmarks_add(name, cmd)
            kiri.toast(t("saved"))
          end)
        end
      elseif ev.id == "bm_rename:confirm" then
        local name = (ev.value or ""):match("^%s*(.-)%s*$")
        local target_id = state.dialog and state.dialog.bookmark_id
        state.dialog = nil
        if name ~= "" and target_id then
          kiri.spawn(function()
            store.bookmarks_rename(target_id, name)
            local bm = store.bookmarks_list()
            local st = kiri.state()
            st.bookmarks = bm
            kiri.commit(st)
          end)
        end
      end
      return state
    end

    if ev.type == "click" then
      local id = ev.id
      if id == "run_cmd" then
        submit_command(state.field)
      elseif id == "stop_cmd" then
        kiri.spawn(function()
          kiri.shell.stop()
        end)
      elseif id == "paste" then
        kiri.spawn(function()
          local copied = kiri.clipboard.read()
          if not copied.ok then return end
          local raw = copied.value
          local first = nil
          if raw ~= nil then
            for line in raw:gmatch("[^\r\n]+") do
              local trimmed = line:match("^%s*(.-)%s*$")
              if trimmed ~= "" then
                first = trimmed
                break
              end
            end
          end
          if first and first ~= "" then
            local st = kiri.state()
            st.field = first
            kiri.commit(st)
            update_suggestions(first)
          else
            kiri.toast(t("shell_paste_empty"))
          end
        end)
      elseif id == "bookmark_add" and state.field ~= "" then
        local first = state.field:match("^(%S+)") or state.field
        state.dialog = { kind = "bm_save", initial = first }
      elseif id == "search_open" then
        state.search_mode = true
      elseif id == "search_close" then
        state.search_mode = false
        state.search_query = ""
      elseif id == "search_prev" or id == "search_next" then
        local matches = find_matches(state.lines, state.search_query)
        if #matches > 0 then
          if id == "search_next" then
            state.match_at = (state.match_at + 1) % #matches
          else
            state.match_at = (state.match_at - 1 + #matches) % #matches
          end
          state.scroll_to = matches[state.match_at + 1]
          state.scroll_token = state.scroll_token + 1
        end
      elseif id == "copy_output" then
        kiri.spawn(function()
          local parts = {}
          for _, line in ipairs(kiri.state().lines or {}) do
            parts[#parts + 1] = line.text or ""
          end
          local text = table.concat(parts, "\n")
          if #text > MAX_COPY_BYTES then
            kiri.toast(t("shell_copy_too_large"))
          elseif kiri.clipboard_copy(text, false) then
            kiri.toast(t("toast_copied_to_clipboard"))
          else
            kiri.toast(t("shell_copy_failed"))
          end
        end)
      elseif id == "save_output" then
        kiri.spawn(function()
          local uri = kiri.pick_create_document("text/plain", "shell-output.txt")
          if uri then
            local parts = {}
            for _, line in ipairs(kiri.state().lines or {}) do
              parts[#parts + 1] = line.text or ""
            end
            local ok = kiri.write_uri(uri, table.concat(parts, "\n"))
            if not ok then kiri.toast(t("shell_output_save_failed")) end
          end
        end)
      elseif id == "toggle_expand" then
        state.expanded = not state.expanded
      elseif id == "clear_output" then
        kiri.spawn(function()
          kiri.shell.clear()
          local st = kiri.state()
          st.lines = {}
          kiri.commit(st)
        end)
      elseif id == "hist_prev" or id == "hist_next" then
        kiri.spawn(function()
          local hist = store.history_list()
          local st = kiri.state()
          st.history = hist
          if #st.history == 0 then return end
          local idx = st.history_idx
          if id == "hist_prev" then
            idx = idx == nil and 1 or math.min(#st.history, idx + 1)
          else
            idx = (idx == nil or idx <= 1) and nil or (idx - 1)
          end
          st.history_idx = idx
          st.field = idx and st.history[idx].command or ""
          kiri.commit(st)
        end)
      elseif id == "open_history" then
        state.sheet = "history"
        kiri.spawn(function()
          local hist = store.history_list()
          local st = kiri.state()
          st.history = hist
          kiri.commit(st)
        end)
      elseif id == "open_bookmarks" then
        state.sheet = "bookmarks"
        state.undo_bookmark = nil
        kiri.spawn(function()
          local bm = store.bookmarks_list()
          local st = kiri.state()
          st.bookmarks = bm
          kiri.commit(st)
        end)
      elseif id == "open_library" then
        state.sheet = "library"
        state.library_query = ""
        load_library("")
      elseif id == "sheet:dismiss" then
        state.sheet = nil
      elseif id == "hist_clear" then
        kiri.spawn(function()
          store.history_clear()
          local st = kiri.state()
          st.history = {}
          kiri.commit(st)
        end)
      elseif id:sub(1, 9) == "hist_use:" then
        local idx = tonumber(id:sub(10))
        if idx and state.history[idx] then
          state.field = state.history[idx].command
          state.sheet = nil
        end
      elseif id:sub(1, 9) == "hist_run:" then
        local idx = tonumber(id:sub(10))
        if idx and state.history[idx] then
          state.sheet = nil
          submit_command(state.history[idx].command)
        end
      elseif id:sub(1, 9) == "hist_del:" then
        local idx = tonumber(id:sub(10))
        local entry = idx and state.history[idx]
        if entry then
          kiri.spawn(function()
            store.history_forget(entry.command)
            local hist = store.history_list()
            local st = kiri.state()
            st.history = hist
            kiri.commit(st)
          end)
        end
      elseif id == "bm_undo" and state.undo_bookmark then
        local b = state.undo_bookmark
        state.undo_bookmark = nil
        kiri.spawn(function()
          store.bookmarks_restore(b)
          local bm = store.bookmarks_list()
          local st = kiri.state()
          st.bookmarks = bm
          kiri.commit(st)
        end)
      elseif id:sub(1, 7) == "bm_use:" then
        local idx = tonumber(id:sub(8))
        if idx and state.bookmarks[idx] then
          state.field = state.bookmarks[idx].command
          state.sheet = nil
        end
      elseif id:sub(1, 7) == "bm_run:" then
        local idx = tonumber(id:sub(8))
        if idx and state.bookmarks[idx] then
          state.sheet = nil
          submit_command(state.bookmarks[idx].command)
        end
      elseif id:sub(1, 8) == "bm_edit:" then
        local idx = tonumber(id:sub(9))
        local b = idx and state.bookmarks[idx]
        if b then state.dialog = { kind = "bm_rename", bookmark_id = b.id, initial = b.name } end
      elseif id:sub(1, 7) == "bm_del:" then
        local idx = tonumber(id:sub(8))
        local b = idx and state.bookmarks[idx]
        if b then
          state.undo_bookmark = b
          kiri.spawn(function()
            store.bookmarks_remove(b.id)
            local bm = store.bookmarks_list()
            local st = kiri.state()
            st.bookmarks = bm
            kiri.commit(st)
          end)
        end
      elseif id:sub(1, 4) == "lib:" then
        local idx = tonumber(id:sub(5))
        local item = idx and state.library[idx]
        if item then
          if #(item.variables or {}) == 0 then
            state.field = item.command
            state.sheet = nil
          else
            state.vars_item = item
            state.vars_values = {}
            state.dialog = { kind = "vars" }
          end
        end
      elseif id == "vars:confirm" and state.vars_item then
        local item = state.vars_item
        local vals = state.vars_values
        state.dialog = nil
        state.sheet = nil
        state.field = fill_template(item.command, vals)
      elseif
        id == "vars:dismiss"
        or id == "bm_save:dismiss"
        or id == "bm_rename:dismiss"
        or id == "pkg:dismiss"
      then
        state.dialog = nil
      elseif id:sub(1, 6) == "quick:" then
        local idx = tonumber(id:sub(7))
        local q = idx and QUICK[idx]
        if q then
          if q.run then
            submit_command(q.cmd)
          else
            state.pkg_callback = { kind = "quick", template = q.template }
            state.pkg_query = ""
            state.dialog = { kind = "pkg" }
            kiri.spawn(function()
              local apps = list_packages("")
              local st = kiri.state()
              st.pkg_apps = apps
              kiri.commit(st)
            end)
          end
        end
      elseif id:sub(1, 9) == "pick_var:" then
        local var_name = id:sub(10)
        state.pkg_callback = { kind = "var", name = var_name }
        state.pkg_query = ""
        state.dialog = { kind = "pkg" }
        kiri.spawn(function()
          local apps = list_packages("")
          local st = kiri.state()
          st.pkg_apps = apps
          kiri.commit(st)
        end)
      elseif id:sub(1, 9) == "pick_pkg:" then
        local idx = tonumber(id:sub(10))
        local app = idx and state.pkg_apps[idx]
        local cb = state.pkg_callback
        if app and cb then
          if cb.kind == "quick" then
            state.field = string.format(cb.template, app.package_name)
            state.dialog = nil
            update_suggestions(state.field)
          elseif cb.kind == "var" then
            state.vars_values[cb.name] = app.package_name
            state.dialog = { kind = "vars" }
          end
        end
      elseif id:sub(1, 5) == "sugg:" then
        local idx = tonumber(id:sub(6))
        local s = idx and state.suggestions[idx]
        if s then
          local cur = state.field
          kiri.spawn(function()
            local updated = kiri.value(kiri.shell.complete { input = cur, insert = s.insert }, cur)
            local st = kiri.state()
            st.field = updated
            kiri.commit(st)
            update_suggestions(st.field)
          end)
        end
      end
    end

    return state
  end,

  view = function(state)
    local subtitle = state.uid and t("shell_backend_shizuku_status", state.uid)
      or t("shell_backend_offline")
    local matches = find_matches(state.lines, state.search_query)
    local active_match = #matches > 0 and matches[(state.match_at % #matches) + 1] or -1

    local log_lines = {}
    for i, line in ipairs(state.lines or {}) do
      log_lines[#log_lines + 1] = {
        id = line.id or tostring(i),
        text = line.text or "",
        tone = tone_for_kind(line.kind),
      }
    end

    local chip_items = {
      ui.assist_chip { id = "open_history", label = t("history"), enabled = not state.running },
      ui.assist_chip { id = "open_bookmarks", label = t("saved"), enabled = not state.running },
      ui.assist_chip { id = "open_library", label = t("shell_library"), enabled = not state.running },
    }
    if state.field == "" then
      for i, q in ipairs(QUICK) do
        chip_items[#chip_items + 1] = ui.assist_chip { id = "quick:" .. i, label = t(q.key) }
      end
    else
      for i, s in ipairs(state.suggestions or {}) do
        chip_items[#chip_items + 1] = ui.assist_chip { id = "sugg:" .. i, label = s.label }
      end
    end

    local body_children = {
      ui.note { text = ellipsize_cwd(state.cwd or "/") },
    }
    if not state.shizuku_running then
      body_children[#body_children + 1] =
        ui.note { text = t("shell_needs_a_backend"), error = true }
    end
    body_children[#body_children + 1] = ui.code_log {
      lines = log_lines,
      highlight_query = state.search_mode and state.search_query or "",
      active_match_index = state.search_mode and active_match or -1,
      scroll_to_index = state.scroll_to,
      scroll_to_token = state.scroll_token,
      auto_follow = true,
      selectable = true,
      show_jump_to_bottom = true,
      jump_to_bottom_label = t("shell_jump_to_newest"),
    }
    if not state.expanded then
      body_children[#body_children + 1] = ui.row { scrollable = true, children = chip_items }
      body_children[#body_children + 1] = ui.row {
        ime_padding = true,
        children = {
          ui.text_field {
            id = "field",
            value = state.field,
            placeholder = t("shell_input_hint"),
            monospace = true,
            pill = true,
            submit_id = "run_cmd",
          },
          ui.icon_action {
            id = "hist_prev",
            icon = "outlined.keyboard_arrow_up",
            label = t("shell_history_previous"),
          },
          ui.icon_action {
            id = "hist_next",
            icon = "outlined.keyboard_arrow_down",
            label = t("shell_history_next"),
          },
          ui.icon_action {
            id = state.running and "stop_cmd" or "run_cmd",
            icon = state.running and "outlined.stop" or "outlined.send",
            label = state.running and t("stop") or t("run"),
            enabled = state.running or state.field ~= "",
          },
        },
      }
    end

    local actions = {
      { id = "paste", label = t("shell_paste"), icon = "outlined.content_paste" },
    }
    if state.field ~= "" then
      actions[#actions + 1] =
        { id = "bookmark_add", label = t("shell_bookmark_save"), icon = "outlined.bookmark_add" }
    end
    if #(state.lines or {}) > 0 then
      actions[#actions + 1] =
        { id = "search_open", label = t("shell_search"), icon = "outlined.search" }
    end

    local menu = {}
    if #(state.lines or {}) > 0 then
      menu = {
        { id = "copy_output", label = t("copy"), icon = "outlined.content_copy" },
        { id = "save_output", label = t("save"), icon = "outlined.save_alt" },
        {
          id = "toggle_expand",
          label = state.expanded and t("shell_collapse") or t("shell_expand"),
        },
        { id = "clear_output", label = t("clear"), icon = "outlined.delete_sweep" },
      }
    end

    local sheet = nil
    if state.sheet == "history" then
      local rows = {
        ui.button { id = "hist_clear", label = t("clear"), quiet = true },
      }
      if #(state.history or {}) == 0 then
        rows[#rows + 1] = ui.empty { text = t("shell_history_empty") }
      else
        for i, h in ipairs(state.history) do
          rows[#rows + 1] = ui.list_item {
            id = "hist_use:" .. i,
            headline = h.command,
            action_id = "hist_run:" .. i,
            action_icon = "outlined.play_arrow",
            action_label = t("shell_history_run"),
            action2_id = "hist_del:" .. i,
            action2_icon = "filled.close",
            action2_label = t("shell_history_forget"),
          }
        end
      end
      sheet = ui.bottom_sheet {
        id = "sheet",
        title = t("history"),
        content = ui.list { items = rows, spacing_dp = 4 },
      }
    elseif state.sheet == "bookmarks" then
      local head = {}
      if state.undo_bookmark then
        head[#head + 1] = ui.row {
          children = {
            ui.note { text = t("log_session_deleted", state.undo_bookmark.name) },
            ui.button { id = "bm_undo", label = t("action_undo"), quiet = true },
          },
        }
      end
      if #(state.bookmarks or {}) == 0 then
        head[#head + 1] = ui.empty { text = t("shell_bookmark_empty") }
      end
      sheet = ui.bottom_sheet {
        id = "sheet",
        title = t("saved"),
        content = ui.rows {
          id = "bookmarks",
          spacing_dp = 4,
          head = head,
          count = #(state.bookmarks or {}),
          row = function(index)
            local b = state.bookmarks[index]
            return ui.list_item {
              id = "bm_use:" .. index,
              headline = b.name,
              supporting = b.command,
              action_id = "bm_run:" .. index,
              action_icon = "outlined.play_arrow",
              action_label = t("run"),
              action2_id = "bm_del:" .. index,
              action2_icon = "outlined.delete_outline",
              action2_label = t("delete"),
            }
          end,
        },
      }
    elseif state.sheet == "library" then
      local rows = {
        ui.search_field {
          id = "library_query",
          query = state.library_query,
          hint = t("shell_library_hint"),
        },
      }
      if #(state.library or {}) == 0 then
        rows[#rows + 1] = ui.empty { text = t("shell_library_empty") }
      else
        for i, item in ipairs(state.library) do
          rows[#rows + 1] = ui.list_item {
            id = "lib:" .. i,
            headline = item.command,
            supporting = item.description,
          }
        end
      end
      sheet = ui.bottom_sheet {
        id = "sheet",
        title = t("shell_library"),
        content = ui.list { items = rows, spacing_dp = 4 },
      }
    end

    local dialog = nil
    if state.dialog then
      if state.dialog.kind == "bm_save" then
        dialog = ui.name_dialog {
          id = "bm_save",
          title = t("shell_bookmark_save"),
          label = t("name"),
          initial = state.dialog.initial or "",
        }
      elseif state.dialog.kind == "bm_rename" then
        dialog = ui.name_dialog {
          id = "bm_rename",
          title = t("rename"),
          label = t("name"),
          initial = state.dialog.initial or "",
        }
      elseif state.dialog.kind == "vars" and state.vars_item then
        local children = { ui.text { text = state.vars_item.command, monospace = true } }
        for _, v in ipairs(state.vars_item.variables or {}) do
          children[#children + 1] = ui.row {
            children = {
              ui.text_field {
                id = "var:" .. v.name,
                value = state.vars_values[v.name] or "",
                label = v.name,
              },
              v.is_package and ui.icon_action {
                id = "pick_var:" .. v.name,
                icon = "outlined.search",
                label = t("shell_variables_pick_app"),
              } or nil,
            },
          }
        end
        dialog = ui.alert_dialog {
          id = "vars",
          title = t("shell_variables_title"),
          confirm_label = t("apply"),
          content = ui.column { children = children },
        }
      elseif state.dialog.kind == "pkg" then
        local rows = {
          ui.search_field { id = "pkg_query", query = state.pkg_query, hint = t("search_apps") },
        }
        for i, app in ipairs(state.pkg_apps or {}) do
          rows[#rows + 1] = ui.list_item {
            id = "pick_pkg:" .. i,
            headline = app.label,
            supporting = app.package_name,
          }
        end
        dialog = ui.cancel_dialog {
          id = "pkg",
          title = t("shell_variables_pick_app"),
          content = ui.list { items = rows, spacing_dp = 4 },
        }
      end
    end

    return ui.screen {
      top_bar = ui.top_bar {
        title = t("shell"),
        subtitle = subtitle,
        back = true,
        search_mode = state.search_mode,
        -- Only while it is open: the app adds a search button of its own for a screen that has one.
        search_id = state.search_mode and "search_query" or nil,
        search_query = state.search_query,
        search_hint = t("shell_search_hint"),
        search_match_text = #matches > 0
            and t("shell_search_position", (state.match_at % #matches) + 1, #matches)
          or "0",
        search_prev_id = "search_prev",
        search_next_id = "search_next",
        search_close_id = "search_close",
        actions = actions,
        menu = menu,
      },
      body = ui.column { children = body_children, spacing_dp = 6 },
      sheet = sheet,
      dialog = dialog,
    }
  end,
}
