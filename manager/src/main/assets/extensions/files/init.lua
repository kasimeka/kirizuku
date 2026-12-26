local ui = kiri.ui
local path_mod = require("path")
local prefs_mod = require("prefs")
local storage_mod = require("storage")
local browser_mod = require("browser")
local jobs_mod = require("jobs")
local conflicts_mod = require("conflicts")
local properties_mod = require("properties")
local archives_mod = require("archives")
local editor_mod = require("editor")

-- Folders that Back returns to, newest last.
local TRAIL_MAX = 64

local function count_sel(sel)
  local n = 0
  for _, v in pairs(sel or {}) do
    if v then
      n = n + 1
    end
  end
  return n
end

local function selected_names(state)
  local out = {}
  for name, v in pairs(state.selected) do
    if v then
      out[#out + 1] = name
    end
  end
  table.sort(out)
  return out
end

local function selected_paths(state)
  local out = {}
  for i, name in ipairs(selected_names(state)) do
    out[i] = path_mod.join(state.path, name)
  end
  return out
end

---@param state table
---@param opts { offset?: integer, refresh?: boolean, push_recent?: boolean }
local function load_page(state, opts)
  -- Only the newest request is answered, so a reading of the folder that it overtakes becomes its own.
  local refresh = opts.refresh == true or state.refreshing == true
  state.refreshing = refresh
  state.load_seq = state.load_seq + 1
  local seq = state.load_seq
  local args = browser_mod.page_args(state, opts.offset or (state.page and state.page.offset) or 0, refresh)
  kiri.spawn(function()
    local avail = refresh and kiri.await("files_read", "is_available") or nil
    local answered, res = pcall(kiri.await, "files_read", "list", args)
    local st = kiri.state()
    if st.load_seq ~= seq then
      return
    end
    st.refreshing = false
    if avail then
      st.privileged = avail.privileged == true
    end
    if answered and res and res.ok then
      st.page = { offset = res.offset, total = res.total, entries = res.entries or {} }
      st.truncated = res.truncated == true
      st.failure = nil
      if opts.push_recent then
        st.recents = prefs_mod.push_recent(st.recents, st.path)
      end
    else
      st.page = nil
      st.failure = answered and (res and res.error or "Unreadable directory") or tostring(res)
    end
    kiri.commit(st)
  end)
end

local function reload()
  load_page(kiri.state(), { refresh = true })
end

local function show_folder(state, path)
  state.path = path
  state.page = nil
  state.failure = nil
  state.selected = {}
  state.search_query = ""
  state.drawer_open = false
  state.fab_expanded = false
  load_page(state, { offset = 0, refresh = true, push_recent = true })
end

local function navigate_to(state, target_path)
  if not target_path or target_path == "" or target_path == state.path then
    state.drawer_open = false
    return
  end
  if #state.trail == TRAIL_MAX then
    table.remove(state.trail, 1)
  end
  state.trail[#state.trail + 1] = state.path
  show_folder(state, target_path)
end

-- Runs one change to the folder shown, then reads it again; `done` is what to say when it worked.
local function change(method, args, done)
  kiri.spawn(function()
    local res = kiri.await("files_write", method, args)
    if res and res.ok then
      if done then
        kiri.toast(done)
      end
    else
      kiri.toast(res and res.error or "That did not work")
    end
    reload()
  end)
end

local function open_elsewhere(path, name, choose)
  local res = kiri.await("files_read", "open_with", { path = path, name = name, choose = choose })
  if not (res and res.opened) then
    kiri.toast("No app can open " .. name)
  end
end

local function open_file(entry, full)
  local name = entry.name
  if kiri.await("files_read", "accepts_install", { name = name }) then
    kiri.await("files_read", "open_installer", { paths = { full } })
    kiri.open_extension("install")
    return
  end
  if entry.is_archive then
    local arch = kiri.await("files_read", "archive_list", { path = full })
    if arch and arch.ok then
      local st = kiri.state()
      st.archive = { path = full, format = arch.format or "zip", entries = arch.entries or {} }
      kiri.commit(st)
      return
    end
  end
  if browser_mod.may_be_text(entry) then
    local ed = kiri.await("files_read", "read_text", { path = full })
    if ed and ed.ok and ed.text then
      local st = kiri.state()
      st.editor = { path = full, text = ed.text, dirty = false }
      kiri.commit(st)
      return
    end
    local pv = kiri.await("files_read", "preview", { path = full })
    if pv and pv.status == "shown" then
      local st = kiri.state()
      st.dialog =
        { kind = "preview", title = name, path = full, text = pv.text or "", truncated = pv.truncated == true }
      kiri.commit(st)
      return
    end
  end
  open_elsewhere(full, name, false)
end

local function poll_job(job_id)
  kiri.spawn(function()
    while true do
      local status = kiri.await("files_write", "job_status", { job_id = job_id })
      local js = jobs_mod.from_wire(status)
      local st = kiri.state()
      st.job_id = job_id
      st.job_state = js
      local tag = js._tag or js.tag
      -- A job the host no longer knows is over too.
      if tag == "Done" or tag == "Idle" then
        st.job_id = nil
        st.job_state = jobs_mod.idle()
        st.conflict_apply_all = false
        if st.clipboard and st.clipboard.mode == "cut" and status and status.op == "move" then
          st.clipboard = nil
        end
        kiri.commit(st)
        reload()
        break
      elseif tag == "Failed" then
        st.job_id = nil
        st.conflict_apply_all = false
        kiri.commit(st)
        reload()
        break
      else
        kiri.commit(st)
        if not kiri.sleep_ms(150) then
          break
        end
      end
    end
  end)
end

local function start_job(op, paths, target)
  kiri.spawn(function()
    local res = kiri.await("files_write", "start_job", { op = op, paths = paths, target = target })
    if res and res.job_id then
      poll_job(res.job_id)
    else
      kiri.toast(res and res.error or "That did not work")
    end
  end)
end

local function init_async()
  kiri.spawn(function()
    local loaded = prefs_mod.load()
    local storages_res = kiri.await("files_read", "storages")
    local st = kiri.state()
    st.sort_key = loaded.sort_key
    st.sort_order = loaded.sort_order
    st.hidden = loaded.hidden
    st.bookmarks = loaded.bookmarks
    st.recents = loaded.recents
    if storages_res and storages_res.storages then
      st.storages = storages_res.storages
    end
    load_page(st, { refresh = true })
    kiri.commit(st)
  end)
end

local function build_dialog(state)
  local d = state.dialog
  if not d then
    return nil
  end
  if d.kind == "new_folder" then
    return ui.name_dialog({
      id = "name_dlg",
      title = "New folder",
      label = "Folder name",
      confirm_label = "Create",
    })
  elseif d.kind == "new_file" then
    return ui.name_dialog({
      id = "name_dlg",
      title = "New file",
      label = "File name",
      confirm_label = "Create",
    })
  elseif d.kind == "rename" then
    return ui.name_dialog({
      id = "name_dlg",
      title = "Rename",
      label = "New name",
      initial = d.initial or "",
      confirm_label = "Rename",
    })
  elseif d.kind == "compress" then
    return ui.name_dialog({
      id = "name_dlg",
      title = "Create archive",
      label = "Archive name",
      initial = "archive.zip",
      confirm_label = "Create",
    })
  elseif d.kind == "confirm_delete" then
    local n = #(d.paths or {})
    return ui.confirm_dialog({
      id = "del_dlg",
      title = "Delete " .. n .. (n == 1 and " item?" or " items?"),
      message = "This cannot be undone.",
      confirm_label = "Delete",
    })
  elseif d.kind == "preview" then
    return ui.alert_dialog({
      id = "preview_dlg",
      title = d.title,
      message = d.truncated and "The start of the file, read only" or "Read only",
      confirm_label = "Done",
      actions = { { id = "preview_open_with", label = "Open with" } },
      content = ui.text({ text = d.text, monospace = true, scrollable = true }),
    })
  end
  return nil
end

local function build_top_bar(state, sel_count)
  if sel_count > 0 then
    local actions = {
      { id = "sel_copy", label = "Copy", icon = "outlined.content_copy" },
      { id = "sel_cut", label = "Cut", icon = "outlined.content_cut" },
      { id = "sel_delete", label = "Delete", icon = "outlined.delete_outline" },
    }
    if sel_count == 1 then
      local entry = browser_mod.entry_named(state, selected_names(state)[1])
      if not (entry and entry.directory) then
        actions[#actions + 1] = { id = "sel_open_with", label = "Open with", icon = "filled.open_in_new" }
      end
      actions[#actions + 1] = { id = "sel_rename", label = "Rename", icon = "outlined.drive_file_rename_outline" }
      actions[#actions + 1] = { id = "sel_props", label = "Properties", icon = "outlined.info" }
    end
    actions[#actions + 1] = { id = "sel_archive", label = "Compress", icon = "outlined.folder_zip" }
    return nil,
      ui.selection_top_bar({
        count = sel_count,
        total = state.page and state.page.total or sel_count,
        close_id = "sel_close",
        select_all_id = "sel_all",
        actions = actions,
      })
  end

  local bookmarked = prefs_mod.has_bookmark(state.bookmarks, state.path)
  local menu = {
    {
      id = "toggle_bookmark",
      label = bookmarked and "Remove bookmark" or "Bookmark folder",
      icon = "outlined.bookmark_border",
    },
    { id = "open_drawer", label = "Storages & bookmarks", icon = "outlined.folder_open" },
  }
  local display_menu = {
    id = "sort_menu",
    selected_order = state.sort_key,
    orders = {
      { value = "name", label = "Name" },
      { value = "modified", label = "Modified" },
      { value = "size", label = "Size" },
      { value = "extension", label = "Extension" },
    },
    switches = {
      { id = "sort_asc", label = "Ascending", checked = state.sort_order == "asc" },
      { id = "show_hidden", label = "Show hidden files", checked = state.hidden == "show" },
    },
  }

  local subtitle = state.path
  if state.truncated and state.page then
    subtitle = subtitle .. " · First " .. state.page.total .. " files"
  end
  if state.privileged == false then
    subtitle = subtitle .. " · Local"
  end
  return ui.top_bar({
    title = path_mod.basename(state.path),
    subtitle = subtitle,
    back = true,
    back_id = #state.trail > 0 and "back" or nil,
    refresh = true,
    refreshing = state.refreshing,
    -- One search per folder: going to another closes it.
    search_id = "search:" .. state.path,
    search_query = state.search_query,
    search_hint = "Search this folder",
    display_menu = display_menu,
    menu = menu,
  }),
    nil
end

local function build_fab_menu(state, sel_count)
  if sel_count > 0 then
    return nil
  end
  local items = {
    { id = "fab_new_folder", label = "New folder", icon = "outlined.create_new_folder" },
    { id = "fab_new_file", label = "New file", icon = "outlined.insert_drive_file" },
  }
  if state.clipboard and state.clipboard.paths and #state.clipboard.paths > 0 then
    items[#items + 1] = { id = "fab_paste", label = "Paste here", icon = "outlined.content_paste" }
  end
  return ui.fab_menu({
    id = "fab_menu",
    label = "Create",
    icon = "filled.add",
    expanded = state.fab_expanded == true,
    items = items,
  })
end

return {
  init = function()
    init_async()
    return {
      path = "/sdcard",
      trail = {},
      privileged = true,
      page = nil,
      load_seq = 0,
      refreshing = false,
      truncated = false,
      failure = nil,
      storages = storage_mod.default_storages(),
      bookmarks = {},
      recents = {},
      drawer_open = false,
      fab_expanded = false,
      sort_key = "name",
      sort_order = "asc",
      hidden = "hide",
      search_query = "",
      selected = {},
      clipboard = nil,
      dialog = nil,
      properties = nil,
      archive = nil,
      editor = nil,
      job_id = nil,
      job_state = jobs_mod.idle(),
      conflict_apply_all = false,
    }
  end,

  update = function(state, ev)
    if ev.type == "resume" then
      load_page(state, { refresh = true })
      return state
    end

    if ev.type == "window" then
      if ev.id == browser_mod.list_id(state) then
        load_page(state, { offset = ev.offset })
      end
      return state
    end

    if ev.type == "change" then
      if ev.id == "search:" .. state.path then
        state.search_query = ev.value or ""
        load_page(state, { offset = 0 })
      elseif ev.id == "nav_drawer" then
        state.drawer_open = ev.value == true
      elseif ev.id == "fab_menu" then
        state.fab_expanded = ev.value == true
      elseif ev.id == "sort_menu" then
        state.sort_key = ev.value or "name"
        load_page(state, { offset = 0 })
        prefs_mod.save_sort(state.sort_key, state.sort_order)
      elseif ev.id == "sort_asc" then
        state.sort_order = (ev.value == true) and "asc" or "desc"
        load_page(state, { offset = 0 })
        prefs_mod.save_sort(state.sort_key, state.sort_order)
      elseif ev.id == "show_hidden" then
        state.hidden = (ev.value == true) and "show" or "hide"
        load_page(state, { offset = 0 })
        prefs_mod.save_hidden(state.hidden)
      elseif ev.id == "conflict_apply_all" then
        state.conflict_apply_all = ev.value == true
      elseif ev.id == "editor_text" and state.editor then
        state.editor.text = ev.value or ""
        state.editor.dirty = true
      elseif ev.id:sub(1, 9) == "prop_bit:" and state.properties then
        local key = ev.id:sub(10)
        state.properties.mode_bits = properties_mod.toggle_bit(state.properties.mode_bits, key)
      elseif ev.id == "name_dlg:confirm" then
        local text = (ev.value or ""):match("^%s*(.-)%s*$")
        local d = state.dialog
        state.dialog = nil
        if text:find("/", 1, true) then
          kiri.toast("A name cannot contain /")
        elseif d and text ~= "" then
          local target = path_mod.join(state.path, text)
          if d.kind == "new_folder" then
            change("mkdir", { path = target })
          elseif d.kind == "new_file" then
            change("create_file", { path = target })
          elseif d.kind == "rename" and text ~= d.initial then
            change("rename", { from = d.from, to = target })
          elseif d.kind == "compress" then
            local dest = path_mod.join(state.path, path_mod.ensure_archive(text))
            local format = archives_mod.format_for_ext(dest)
            change("archive_create", { dest = dest, format = format, paths = d.paths }, "Archive created")
          end
        end
      end
      return state
    end

    if ev.type == "long_click" and ev.id:sub(1, 5) == "item:" then
      local name = ev.id:sub(6)
      state.selected[name] = not state.selected[name]
      return state
    end

    if ev.type == "click" then
      local id = ev.id
      if id == "refresh" then
        load_page(state, { refresh = true })
      elseif id == "back" then
        local previous = table.remove(state.trail)
        if previous then
          show_folder(state, previous)
        end
      elseif id == "open_drawer" then
        state.drawer_open = true
      elseif id == "toggle_bookmark" then
        local updated, added = prefs_mod.toggle_bookmark(state.bookmarks, state.path)
        state.bookmarks = updated
        kiri.toast(added and "Bookmarked" or "Bookmark removed")
      elseif id:sub(1, 6) == "crumb:" then
        navigate_to(state, id:sub(7))
      elseif id:sub(1, 4) == "nav:" then
        navigate_to(state, id:sub(5))
      elseif id == "fab_new_folder" then
        state.dialog = { kind = "new_folder" }
      elseif id == "fab_new_file" then
        state.dialog = { kind = "new_file" }
      elseif id == "fab_paste" and state.clipboard then
        start_job(state.clipboard.mode == "cut" and "move" or "copy", state.clipboard.paths, state.path)
      elseif id == "sel_close" then
        state.selected = {}
      elseif id == "sel_all" then
        if state.page and count_sel(state.selected) >= state.page.total then
          state.selected = {}
        else
          local path = state.path
          local args = browser_mod.view_args(state)
          kiri.spawn(function()
            local res = kiri.await("files_read", "names", args)
            local st = kiri.state()
            if not res or st.path ~= path then
              return
            end
            st.selected = {}
            for _, name in ipairs(res.names) do
              st.selected[name] = true
            end
            if #res.names < res.total then
              kiri.toast("Selected the first " .. #res.names .. " of " .. res.total)
            end
            kiri.commit(st)
          end)
        end
      elseif id == "sel_copy" then
        local paths = selected_paths(state)
        if #paths > 0 then
          state.clipboard = { mode = "copy", paths = paths }
          state.selected = {}
          kiri.toast(#paths .. " copied")
        end
      elseif id == "sel_cut" then
        local paths = selected_paths(state)
        if #paths > 0 then
          state.clipboard = { mode = "cut", paths = paths }
          state.selected = {}
          kiri.toast(#paths .. " cut")
        end
      elseif id == "sel_rename" then
        local name = selected_names(state)[1]
        if name then
          state.dialog = { kind = "rename", from = path_mod.join(state.path, name), initial = name }
          state.selected = {}
        end
      elseif id == "sel_open_with" then
        local name = selected_names(state)[1]
        if name then
          local full = path_mod.join(state.path, name)
          state.selected = {}
          kiri.spawn(function()
            open_elsewhere(full, name, true)
          end)
        end
      elseif id == "preview_open_with" and state.dialog then
        local path, name = state.dialog.path, state.dialog.title
        state.dialog = nil
        kiri.spawn(function()
          open_elsewhere(path, name, true)
        end)
      elseif id == "sel_props" then
        for name, v in pairs(state.selected) do
          if v then
            local full = path_mod.join(state.path, name)
            state.selected = {}
            kiri.spawn(function()
              local res = kiri.await("files_read", "stat", { path = full })
              if res and res.ok and res.entry then
                local st = kiri.state()
                st.properties = {
                  path = full,
                  entry = res.entry,
                  mode_bits = (res.entry.mode or 0) % 4096,
                }
                kiri.commit(st)
              else
                kiri.toast(res and res.error or "Cannot read properties")
              end
            end)
            break
          end
        end
      elseif id == "prop_apply_mode" and state.properties then
        local target_path = state.properties.path
        local new_mode = state.properties.mode_bits
        state.properties = nil
        change("chmod", { path = target_path, mode = new_mode }, "Permissions updated")
      elseif id == "sel_archive" then
        local paths = selected_paths(state)
        if #paths > 0 then
          state.dialog = { kind = "compress", paths = paths }
          state.selected = {}
        end
      elseif id == "archive_extract" and state.archive then
        local archive_path = state.archive.path
        local target_dir = state.path
        state.archive = nil
        change("archive_extract", { path = archive_path, target_dir = target_dir }, "Extracted")
      elseif id == "archive_sheet:dismiss" then
        state.archive = nil
      elseif id == "editor_save" and state.editor then
        local ed_path = state.editor.path
        local ed_text = state.editor.text or ""
        kiri.spawn(function()
          local res = kiri.await("files_write", "write_text", { path = ed_path, text = ed_text })
          local st = kiri.state()
          if res and res.ok then
            if st.editor and st.editor.path == ed_path then
              st.editor.dirty = false
            end
            kiri.toast("Saved")
            kiri.commit(st)
            reload()
          else
            kiri.toast(res and res.error or "Save failed")
          end
        end)
      elseif id == "editor_sheet:dismiss" then
        state.editor = nil
      elseif id == "prop_sheet:dismiss" then
        state.properties = nil
      elseif id:sub(1, 9) == "conflict:" and state.job_id then
        local action = id:sub(10)
        local scope = state.conflict_apply_all and "apply_all" or "this_item"
        local job_id = state.job_id
        kiri.spawn(function()
          kiri.await("files_write", "resolve_conflict", { job_id = job_id, action = action, scope = scope })
        end)
      elseif id == "conflict_sheet:dismiss" and state.job_id then
        local job_id = state.job_id
        kiri.spawn(function()
          kiri.await("files_write", "resolve_conflict", { job_id = job_id, action = "skip", scope = "this_item" })
        end)
      elseif id == "sel_delete" then
        local paths = selected_paths(state)
        if #paths > 0 then
          state.dialog = { kind = "confirm_delete", paths = paths }
        end
      elseif id == "del_dlg:confirm" and state.dialog and state.dialog.paths then
        local paths = state.dialog.paths
        state.dialog = nil
        state.selected = {}
        start_job("delete", paths, "")
      elseif id == "job_err_dlg:dismiss" or id == "job_err_dlg:confirm" then
        state.job_state = jobs_mod.idle()
      elseif
        id == "name_dlg:dismiss"
        or id == "del_dlg:dismiss"
        or id == "preview_dlg:dismiss"
        or id == "preview_dlg:confirm"
      then
        state.dialog = nil
      elseif id == "job_dlg:cancel" and state.job_id then
        local job_id = state.job_id
        kiri.spawn(function()
          kiri.await("files_write", "cancel_job", { job_id = job_id })
        end)
      elseif id:sub(1, 5) == "item:" then
        local name = id:sub(6)
        if count_sel(state.selected) > 0 then
          state.selected[name] = not state.selected[name]
        else
          local entry = browser_mod.entry_named(state, name)
          if entry then
            local full = path_mod.join(state.path, name)
            if entry.directory then
              navigate_to(state, full)
            else
              kiri.spawn(function()
                open_file(entry, full)
              end)
            end
          end
        end
      end
    end

    return state
  end,

  view = function(state)
    local sel_count = count_sel(state.selected)
    local top_bar, sel_top_bar = build_top_bar(state, sel_count)
    local dialog = build_dialog(state) or jobs_mod.render_progress(state.job_state)
    local sheet = nil
    local jtag = state.job_state and (state.job_state._tag or state.job_state.tag)
    if jtag == "Conflict" then
      sheet = conflicts_mod.render_dialog(state.job_state, state.conflict_apply_all)
    elseif state.editor then
      sheet = editor_mod.render_sheet(state.editor)
    elseif state.archive then
      sheet = archives_mod.render_sheet(state.archive)
    elseif state.properties then
      sheet = properties_mod.render_sheet(state.properties)
    end

    return ui.screen({
      top_bar = top_bar,
      selection_top_bar = sel_top_bar,
      breadcrumbs = ui.breadcrumbs({ items = path_mod.breadcrumbs(state.path) }),
      body = browser_mod.render_body(state, sel_count),
      fab_menu = build_fab_menu(state, sel_count),
      drawer = storage_mod.build_drawer(state),
      dialog = dialog,
      sheet = sheet,
    })
  end,
}
