local ui = kiri.ui
local t = kiri.i18n
local tp = kiri.i18n_plural

local ROOTS = {
  { path = "/sdcard", key = "files_root_internal" },
  { path = "/sdcard/Android/data", key = "data" },
  { path = "/sdcard/Android/obb", key = "files_root_app_obb" },
  { path = "/data/local/tmp", key = "files_root_tmp" },
  { path = "/system", key = "system" },
  { path = "/", key = "files_root_root" },
}

local function is_root(path)
  for _, r in ipairs(ROOTS) do
    if r.path == path then
      return true
    end
  end
  return false
end

local function parent_of(path)
  if path == "/" then
    return nil
  end
  local trimmed = path:gsub("/+$", "")
  local idx = trimmed:match(".*()/")
  if not idx then
    return nil
  end
  if idx == 1 then
    return "/"
  end
  return trimmed:sub(1, idx - 1)
end

local function join_path(dir, name)
  if dir:sub(-1) == "/" then
    return dir .. name
  end
  return dir .. "/" .. name
end

local function count_sel(sel)
  local n = 0
  for _, v in pairs(sel) do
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
      out[#out + 1] = join_path(state.path, entry.name)
    end
  end
  return out
end

local function load_dir(path)
  kiri.spawn(function()
    local avail = kiri.await("files", "is_available")
    if not avail or not avail.available then
      local st = kiri.state()
      st.available = false
      st.loading = false
      st.entries = nil
      st.failure = nil
      kiri.commit(st)
      return
    end
    local res = kiri.await("files", "list", { path = path })
    local st = kiri.state()
    st.available = true
    st.loading = false
    if res and res.ok then
      st.entries = res.entries or {}
      st.failure = nil
    else
      st.entries = nil
      st.failure = res and res.error or "unreadable"
    end
    kiri.commit(st)
  end)
end

local function poll_op(op_id, stage_hint)
  kiri.spawn(function()
    while true do
      local status = kiri.await("files", "op_status", { op_id = op_id })
      local st = kiri.state()
      if status and status.running then
        st.active_op = {
          id = op_id,
          stage = status.stage or stage_hint,
          name = status.name or "",
          fraction = status.fraction,
        }
        kiri.commit(st)
        if not kiri.sleep_ms(200) then
          break
        end
      else
        st.active_op = nil
        if status and status.outcome == "failed" and status.error then
          kiri.toast(status.error)
        end
        if st.clipboard and st.clipboard.mode == "cut" and stage_hint == "move" then
          st.clipboard = nil
        end
        kiri.commit(st)
        load_dir(st.path)
        break
      end
    end
  end)
end

local function visible_entries(state)
  local list = {}
  for _, e in ipairs(state.entries or {}) do
    if state.show_hidden or e.name:sub(1, 1) ~= "." then
      list[#list + 1] = e
    end
  end
  table.sort(list, function(a, b)
    if a.directory ~= b.directory then
      return a.directory
    end
    local cmp = false
    if state.sort == "size" then
      cmp = (a.size or 0) < (b.size or 0)
    elseif state.sort == "modified" then
      cmp = (a.modified or 0) < (b.modified or 0)
    else
      cmp = (a.name or ""):lower() < (b.name or ""):lower()
    end
    if state.ascending then
      return cmp
    else
      return not cmp
    end
  end)
  return list
end

local function working_title(stage)
  if stage == "copy" then
    return t("files_working_copying")
  elseif stage == "move" then
    return t("files_working_moving")
  elseif stage == "delete" then
    return t("files_working_deleting")
  elseif stage == "compress" then
    return t("files_working_compressing")
  elseif stage == "extract" then
    return t("files_working_extracting")
  end
  return t("tab_files")
end

local function ensure_zip(name)
  if name:lower():sub(-4) == ".zip" then
    return name
  end
  return name .. ".zip"
end

return {
  init = function()
    load_dir("/sdcard")
    return {
      path = "/sdcard",
      available = true,
      loading = true,
      entries = nil,
      failure = nil,
      show_hidden = false,
      sort = "name",
      ascending = true,
      selected = {},
      clipboard = nil,
      preview = nil,
      dialog = nil,
      active_op = nil,
    }
  end,

  update = function(state, ev)
    if ev.type == "resume" then
      load_dir(state.path)
      return state
    end

    if ev.type == "change" then
      if ev.id == "sort_menu" then
        state.sort = ev.value or "name"
      elseif ev.id == "sort_asc" then
        state.ascending = ev.value == true
      elseif ev.id == "show_hidden" then
        state.show_hidden = ev.value == true
      elseif ev.id == "name_dlg:confirm" then
        local text = (ev.value or ""):match("^%s*(.-)%s*$")
        local d = state.dialog
        state.dialog = nil
        if d and text ~= "" then
          if d.kind == "new_folder" then
            local target = join_path(state.path, text)
            kiri.spawn(function()
              kiri.await("files", "mkdir", { path = target })
              load_dir(state.path)
            end)
          elseif d.kind == "rename" and d.from then
            local target = join_path(state.path, text)
            kiri.spawn(function()
              kiri.await("files", "rename", { from = d.from, to = target })
              load_dir(state.path)
            end)
          elseif d.kind == "compress" and d.paths then
            local dest = join_path(state.path, ensure_zip(text))
            kiri.spawn(function()
              local res = kiri.await("files", "start_op", { kind = "compress", paths = d.paths, target = dest })
              if res and res.op_id then
                poll_op(res.op_id, "compress")
              end
            end)
          end
        end
      end
      return state
    end

    if ev.type == "long_click" then
      if ev.id:sub(1, 5) == "item:" then
        local name = ev.id:sub(6)
        state.selected[name] = not state.selected[name]
      end
      return state
    end

    if ev.type == "click" then
      local id = ev.id
      if id == "refresh" then
        state.loading = true
        load_dir(state.path)
      elseif id == "back_up" or id == "parent" then
        local up = parent_of(state.path)
        if up then
          state.path = up
          state.selected = {}
          state.loading = true
          load_dir(up)
        end
      elseif id:sub(1, 5) == "root:" then
        local target = id:sub(6)
        if target ~= state.path then
          state.path = target
          state.selected = {}
          state.loading = true
          load_dir(target)
        end
      elseif id == "sel_close" then
        state.selected = {}
      elseif id == "sel_all" then
        local vis = visible_entries(state)
        if count_sel(state.selected) >= #vis then
          state.selected = {}
        else
          for _, e in ipairs(vis) do
            state.selected[e.name] = true
          end
        end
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
            local full = join_path(state.path, entry.name)
            if entry.directory then
              state.path = full
              state.selected = {}
              state.loading = true
              load_dir(full)
            else
              kiri.spawn(function()
                local is_apk = kiri.await("files", "accepts_install", { name = entry.name })
                if is_apk then
                  kiri.await("files", "open_installer", { paths = { full } })
                  kiri.open_extension("install")
                  return
                end
                local opened = kiri.await("files", "open_with", { path = full, name = entry.name })
                if not opened or not opened.opened then
                  local prev = kiri.await("files", "preview", { path = full })
                  local st = kiri.state()
                  st.preview = {
                    name = entry.name,
                    status = prev and prev.status or "unreadable",
                    text = prev and prev.text or "",
                    truncated = prev and prev.truncated == true,
                  }
                  kiri.commit(st)
                end
              end)
            end
          end
        end
      elseif id == "new_folder" then
        state.dialog = { kind = "new_folder", title = t("files_action_new_folder"), initial = "" }
      elseif id == "paste" and state.clipboard then
        local kind = state.clipboard.mode == "cut" and "move" or "copy"
        local paths = state.clipboard.paths
        local target = state.path
        kiri.spawn(function()
          local res = kiri.await("files", "start_op", { kind = kind, paths = paths, target = target })
          if res and res.op_id then
            poll_op(res.op_id, kind)
          end
        end)
      elseif id == "sel_copy" then
        local paths = selected_paths(state)
        if #paths > 0 then
          state.clipboard = { mode = "copy", paths = paths }
          state.selected = {}
        end
      elseif id == "sel_cut" then
        local paths = selected_paths(state)
        if #paths > 0 then
          state.clipboard = { mode = "cut", paths = paths }
          state.selected = {}
        end
      elseif id == "sel_rename" then
        local paths = selected_paths(state)
        if #paths == 1 then
          local base = paths[1]:match("([^/]+)$") or paths[1]
          state.dialog = { kind = "rename", title = t("rename"), initial = base, from = paths[1] }
          state.selected = {}
        end
      elseif id == "sel_install" then
        local paths = selected_paths(state)
        state.selected = {}
        if #paths > 0 then
          kiri.spawn(function()
            kiri.await("files", "open_installer", { paths = paths })
            kiri.open_extension("install")
          end)
        end
      elseif id == "sel_compress" then
        local paths = selected_paths(state)
        state.selected = {}
        if #paths == 1 and paths[1]:lower():sub(-4) == ".zip" then
          local base = paths[1]:match("([^/]+)$") or "archive.zip"
          local dest = join_path(state.path, base:sub(1, -5))
          kiri.spawn(function()
            local res = kiri.await("files", "start_op", { kind = "extract", paths = paths, target = dest })
            if res and res.op_id then
              poll_op(res.op_id, "extract")
            end
          end)
        elseif #paths > 0 then
          local def = #paths == 1 and (paths[1]:match("([^/]+)$") or "archive") or (tostring(#paths) .. " items")
          state.dialog = { kind = "compress", title = t("files_dialog_compress"), initial = def, paths = paths }
        end
      elseif id == "sel_delete" then
        local paths = selected_paths(state)
        if #paths > 0 then
          state.dialog = { kind = "delete", paths = paths }
        end
      elseif id == "del_confirm:confirm" then
        local d = state.dialog
        state.dialog = nil
        state.selected = {}
        if d and d.paths then
          local paths = d.paths
          kiri.spawn(function()
            local res = kiri.await("files", "start_op", { kind = "delete", paths = paths, target = "" })
            if res and res.op_id then
              poll_op(res.op_id, "delete")
            end
          end)
        end
      elseif
        id == "del_confirm:dismiss"
        or id == "name_dlg:dismiss"
        or id == "preview:confirm"
        or id == "preview:dismiss"
      then
        state.dialog = nil
        state.preview = nil
      elseif id == "op_dlg:cancel" and state.active_op then
        local op_id = state.active_op.id
        kiri.spawn(function()
          kiri.await("files", "cancel_op", { op_id = op_id })
        end)
      end
    end

    return state
  end,

  view = function(state)
    local sel_count = count_sel(state.selected)
    local sel_paths = sel_count > 0 and selected_paths(state) or {}
    local up = parent_of(state.path)
    local can_back_up = sel_count == 0 and not is_root(state.path) and up ~= nil

    local root_chips = {}
    for _, r in ipairs(ROOTS) do
      root_chips[#root_chips + 1] = ui.filter_chip({
        id = "root:" .. r.path,
        label = t(r.key),
        selected = state.path == r.path,
      })
    end

    local body_items = {}
    if up ~= nil then
      body_items[#body_items + 1] = ui.segmented_card({
        child = ui.list_item({
          id = "parent",
          headline = "..",
          icon = "filled.arrow_back",
        }),
      })
    end

    if state.loading then
      body_items[#body_items + 1] = ui.loading({})
    elseif not state.available then
      body_items[#body_items + 1] = ui.empty({ text = t("files_needs_shizuku") })
    elseif state.failure then
      body_items[#body_items + 1] = ui.empty({ text = t("files_failed", state.path) .. "\n\n" .. state.failure })
    else
      local vis = visible_entries(state)
      if #vis == 0 then
        local empty_key = (not state.show_hidden and #(state.entries or {}) > 0) and "files_all_hidden" or "files_empty"
        body_items[#body_items + 1] = ui.empty({ text = t(empty_key) })
      else
        for _, e in ipairs(vis) do
          local is_sel = state.selected[e.name] == true
          body_items[#body_items + 1] = ui.segmented_card({
            selected = is_sel,
            child = ui.list_item({
              id = "item:" .. e.name,
              on_long_click_id = "item:" .. e.name,
              headline = e.name,
              supporting = (not e.directory and e.detail ~= "") and e.detail or nil,
              icon = e.icon,
              checkbox_checked = sel_count > 0 and is_sel or nil,
            }),
          })
        end
      end
    end

    local top_actions = {}
    if state.clipboard then
      top_actions[#top_actions + 1] = {
        id = "paste",
        label = state.clipboard.mode == "cut" and t("files_action_paste_move") or t("files_action_paste_copy"),
        icon = "outlined.content_paste",
      }
    end
    top_actions[#top_actions + 1] = {
      id = "new_folder",
      label = t("files_action_new_folder"),
      icon = "outlined.create_new_folder",
    }

    local sel_actions = {
      { id = "sel_delete", label = t("delete") },
      { id = "sel_copy", label = t("copy") },
      { id = "sel_cut", label = t("files_action_cut") },
      { id = "sel_compress", label = t("files_action_compress") },
      { id = "sel_install", label = t("install") },
    }
    if #sel_paths == 1 then
      sel_actions[#sel_actions + 1] = { id = "sel_rename", label = t("rename") }
    end

    local dialog = nil
    if state.active_op then
      dialog = ui.progress_dialog({
        id = "op_dlg",
        title = working_title(state.active_op.stage),
        fraction = state.active_op.fraction,
        caption = state.active_op.name,
        cancellable = true,
      })
    elseif state.preview then
      local msg = state.preview.status == "binary" and t("files_preview_binary")
        or (state.preview.status == "unreadable" and t("files_preview_failed") or state.preview.text)
      local children = {
        ui.text({ text = msg, monospace = state.preview.status == "shown", scrollable = true }),
      }
      if state.preview.truncated then
        children[#children + 1] = ui.note({ text = t("files_preview_truncated") })
      end
      dialog = ui.alert_dialog({
        id = "preview",
        title = state.preview.name,
        confirm_label = "OK",
        content = ui.column({ children = children }),
      })
    elseif state.dialog then
      if state.dialog.kind == "delete" then
        local count = #(state.dialog.paths or {})
        dialog = ui.confirm_dialog({
          id = "del_confirm",
          title = tp("files_dialog_delete_title", count, count),
          message = t("files_dialog_delete_message"),
          confirm_label = t("delete"),
        })
      else
        dialog = ui.name_dialog({
          id = "name_dlg",
          title = state.dialog.title,
          label = t("name"),
          initial = state.dialog.initial or "",
        })
      end
    end

    return ui.screen({
      selection_top_bar = sel_count > 0 and ui.selection_top_bar({
        count = sel_count,
        total = #(state.entries or {}),
        close_id = "sel_close",
        select_all_id = "sel_all",
        actions = sel_actions,
      }) or nil,
      top_bar = sel_count == 0 and ui.top_bar({
        title = t("tab_files"),
        subtitle = state.path,
        back = true,
        back_id = can_back_up and "back_up" or nil,
        refresh = true,
        refreshing = state.loading,
        actions = top_actions,
        display_menu = {
          id = "sort_menu",
          selected_order = state.sort,
          orders = {
            { value = "name", label = t("files_sort_name") },
            { value = "size", label = t("files_sort_size") },
            { value = "modified", label = t("files_sort_modified") },
          },
          switches = {
            {
              id = "sort_asc",
              label = state.ascending and t("files_sort_ascending") or t("files_sort_descending"),
              checked = state.ascending,
            },
            {
              id = "show_hidden",
              label = state.show_hidden and t("files_hide_hidden") or t("files_show_hidden"),
              checked = state.show_hidden,
            },
          },
        },
      }) or nil,
      body = ui.column({
        children = {
          ui.row({ scrollable = true, children = root_chips }),
          ui.list({ items = body_items, spacing_dp = 10, fill_height = true }),
        },
      }),
      dialog = dialog,
    })
  end,
}
