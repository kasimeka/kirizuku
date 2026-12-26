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

local function count_sel(sel)
  local n = 0
  for _, v in pairs(sel or {}) do
    if v then
      n = n + 1
    end
  end
  return n
end

local function selected_paths(state)
  local out = {}
  for _, entry in ipairs(state.entries or {}) do
    if state.selected[entry.name] then
      out[#out + 1] = path_mod.join(state.path, entry.name)
    end
  end
  return out
end

local function load_dir(path, push_recent)
  kiri.spawn(function()
    local avail = kiri.await("files_read", "is_available")
    local res = kiri.await("files_read", "list", { path = path })
    local st = kiri.state()
    if st.path ~= path then
      return
    end
    st.available = true
    st.privileged = (avail and avail.privileged == true) or false
    st.loading = false
    if res and res.ok then
      st.entries = res.entries or {}
      st.truncated = res.truncated == true
      st.failure = nil
      if push_recent then
        st.recents = prefs_mod.push_recent(st.recents, path)
      end
    else
      st.entries = nil
      st.truncated = false
      st.failure = res and res.error or "Unreadable directory"
    end
    kiri.commit(st)
  end)
end

local function navigate_to(state, target_path)
  if not target_path or target_path == "" or target_path == state.path then
    state.drawer_open = false
    return
  end
  state.path = target_path
  state.selected = {}
  state.search_query = ""
  state.drawer_open = false
  state.fab_expanded = false
  state.loading = true
  load_dir(target_path, true)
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
      if tag == "Done" then
        st.job_id = nil
        st.job_state = jobs_mod.idle()
        st.conflict_apply_all = false
        if st.clipboard and st.clipboard.mode == "cut" and status and status.op == "move" then
          st.clipboard = nil
        end
        kiri.commit(st)
        load_dir(st.path, false)
        break
      elseif tag == "Failed" then
        st.job_id = nil
        st.conflict_apply_all = false
        kiri.commit(st)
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
    kiri.commit(st)
    load_dir(st.path, false)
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
      hint = "Folder name",
      confirm_label = "Create",
    })
  elseif d.kind == "new_file" then
    return ui.name_dialog({
      id = "name_dlg",
      title = "New file",
      hint = "File name",
      confirm_label = "Create",
    })
      elseif d.kind == "rename" then
    return ui.name_dialog({
      id = "name_dlg",
      title = "Rename",
      initial = d.initial or "",
      confirm_label = "Rename",
    })
  elseif d.kind == "compress" then
    return ui.name_dialog({
      id = "name_dlg",
      title = "Create archive",
      hint = "archive.zip",
      initial = "archive.zip",
      confirm_label = "Create",
    })
  elseif d.kind == "confirm_delete" then
    local n = #(d.paths or {})
    return ui.confirm_dialog({
      id = "del_dlg",
      title = "Delete " .. n .. (n == 1 and " item?" or " items?"),
      body = "This cannot be undone.",
      confirm_label = "Delete",
    })
  elseif d.kind == "preview" then
    return ui.done_dialog({
      id = "preview_dlg",
      title = d.title or "Preview",
      body = d.text or "",
    })
  end
  return nil
end

local function build_top_bar(state, sel_count, vis_count)
    if sel_count > 0 then
      local actions = {
        { id = "sel_copy", label = "Copy", icon = "outlined.content_copy" },
        { id = "sel_cut", label = "Cut", icon = "outlined.content_cut" },
        { id = "sel_archive", label = "Compress", icon = "outlined.folder_zip" },
        { id = "sel_delete", label = "Delete", icon = "outlined.delete" },
      }
    if sel_count == 1 then
      actions[#actions + 1] = { id = "sel_rename", label = "Rename", icon = "outlined.drive_file_rename_outline" }
      actions[#actions + 1] = { id = "sel_props", label = "Properties", icon = "outlined.info" }
    end
    return nil, ui.selection_top_bar({
      count = sel_count,
      total = vis_count,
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

  local up = path_mod.parent_of(state.path)
  local subtitle = state.privileged == false and (state.path .. " · Local") or state.path
  return ui.top_bar({
    title = path_mod.basename(state.path),
    subtitle = subtitle,
    back = true,
    back_id = up and "back_up" or nil,
    refresh = true,
    refreshing = state.loading,
    search_id = "search",
    search_query = state.search_query,
    search_hint = "Search this folder",
    display_menu = display_menu,
    menu = menu,
  }), nil
end

local function build_fab_menu(state, sel_count)
  if not state.available or sel_count > 0 then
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
      available = true,
      privileged = true,
      loading = true,
      truncated = false,
      entries = nil,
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
      load_dir(state.path, false)
      return state
    end

    if ev.type == "change" then
      if ev.id == "search" then
        state.search_query = ev.value or ""
      elseif ev.id == "nav_drawer" then
        state.drawer_open = ev.value == true
      elseif ev.id == "fab_menu" then
        state.fab_expanded = ev.value == true
      elseif ev.id == "sort_menu" then
        state.sort_key = ev.value or "name"
        prefs_mod.save_sort(state.sort_key, state.sort_order)
      elseif ev.id == "sort_asc" then
        state.sort_order = (ev.value == true) and "asc" or "desc"
        prefs_mod.save_sort(state.sort_key, state.sort_order)
      elseif ev.id == "show_hidden" then
        state.hidden = (ev.value == true) and "show" or "hide"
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
        if d and text ~= "" then
          if d.kind == "new_folder" then
            local target = path_mod.join(state.path, text)
            kiri.spawn(function()
              local res = kiri.await("files_write", "mkdir", { path = target })
              if res and not res.ok and res.error then
                kiri.toast(res.error)
              end
              load_dir(state.path, false)
            end)
          elseif d.kind == "new_file" then
            local target = path_mod.join(state.path, text)
            kiri.spawn(function()
              local res = kiri.await("files_write", "create_file", { path = target })
              if res and not res.ok and res.error then
                kiri.toast(res.error)
              end
              load_dir(state.path, false)
            end)
          elseif d.kind == "rename" and d.from then
            local target = path_mod.join(state.path, text)
            kiri.spawn(function()
              local res = kiri.await("files_write", "rename", { from = d.from, to = target })
              if res and not res.ok and res.error then
                kiri.toast(res.error)
              end
              load_dir(state.path, false)
            end)
          elseif d.kind == "compress" and d.paths then
            local dest_name = path_mod.ensure_zip(text)
            local dest = path_mod.join(state.path, dest_name)
            local fmt = archives_mod.format_for_ext(dest_name)
            local paths = d.paths
            kiri.spawn(function()
              local res = kiri.await("files_write", "archive_create", { dest = dest, format = fmt, paths = paths })
              if res and not res.ok and res.error then
                kiri.toast(res.error)
              else
                kiri.toast("Archive created")
              end
              load_dir(state.path, false)
            end)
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
        state.loading = true
        load_dir(state.path, false)
      elseif id == "back_up" then
        local up = path_mod.parent_of(state.path)
        if up then
          navigate_to(state, up)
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
        local op = state.clipboard.mode == "cut" and "move" or "copy"
        local paths = state.clipboard.paths
        local target = state.path
        kiri.spawn(function()
          local res = kiri.await("files_write", "start_job", { op = op, paths = paths, target = target })
          if res and res.job_id then
            poll_job(res.job_id)
          end
        end)
      elseif id == "sel_close" then
        state.selected = {}
      elseif id == "sel_all" then
        local vis = browser_mod.filter_and_sort(state)
        if count_sel(state.selected) >= #vis then
          state.selected = {}
        else
          for _, e in ipairs(vis) do
            state.selected[e.name] = true
          end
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
        for name, v in pairs(state.selected) do
          if v then
            state.dialog = { kind = "rename", from = path_mod.join(state.path, name), initial = name }
            state.selected = {}
            break
          end
        end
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
        kiri.spawn(function()
          local res = kiri.await("files_write", "chmod", { path = target_path, mode = new_mode })
          if res and not res.ok and res.error then
            kiri.toast(res.error)
          else
            kiri.toast("Permissions updated")
          end
          load_dir(state.path, false)
        end)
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
        kiri.spawn(function()
          local res = kiri.await("files_write", "archive_extract", { path = archive_path, target_dir = target_dir })
          if res and not res.ok and res.error then
            kiri.toast(res.error)
          else
            kiri.toast("Extracted")
          end
          load_dir(state.path, false)
        end)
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
            load_dir(st.path, false)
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
        kiri.spawn(function()
          local res = kiri.await("files_write", "start_job", { op = "delete", paths = paths, target = "" })
          if res and res.job_id then
            poll_job(res.job_id)
          end
        end)
      elseif id == "job_err_dlg:dismiss" or id == "job_err_dlg:confirm" then
        state.job_state = jobs_mod.idle()
      elseif id == "name_dlg:dismiss" or id == "del_dlg:dismiss" or id == "preview_dlg:dismiss" or id == "preview_dlg:confirm" then
        state.dialog = nil
      elseif id == "job_cancel" and state.job_id then
        local job_id = state.job_id
        kiri.spawn(function()
          kiri.await("files_write", "cancel_job", { job_id = job_id })
        end)
      elseif id:sub(1, 5) == "item:" then
        local name = id:sub(6)
        if count_sel(state.selected) > 0 then
          state.selected[name] = not state.selected[name]
        else
          local entry = nil
          for _, e in ipairs(state.entries or {}) do
            if e.name == name then
              entry = e
              break
            end
          end
          if entry then
            local full = path_mod.join(state.path, name)
            if entry.directory then
              navigate_to(state, full)
            else
              kiri.spawn(function()
                local is_apk = kiri.await("files_read", "accepts_install", { name = name })
                if is_apk then
                  kiri.await("files_read", "open_installer", { paths = { full } })
                  kiri.open_extension("install")
                  return
                end
                if entry.is_archive then
                  local arch = kiri.await("files_read", "archive_list", { path = full })
                  if arch and arch.ok then
                    local st = kiri.state()
                    st.archive = {
                      path = full,
                      format = arch.format or "zip",
                      entries = arch.entries or {},
                    }
                    kiri.commit(st)
                    return
                  end
                end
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
                  st.dialog = { kind = "preview", title = name, text = pv.text or "" }
                  kiri.commit(st)
                else
                  kiri.await("files_read", "open_with", { path = full, name = name })
                end
              end)
            end
          end
        end
      end
    end

    return state
  end,

  view = function(state)
    local vis = browser_mod.filter_and_sort(state)
    local sel_count = count_sel(state.selected)
    local top_bar, sel_top_bar = build_top_bar(state, sel_count, #vis)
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
      body = browser_mod.render_body(state, vis, sel_count),
      fab_menu = build_fab_menu(state, sel_count),
      drawer = storage_mod.build_drawer(state),
      dialog = dialog,
      sheet = sheet,
    })
  end,
}
