local ui = kiri.ui
local path_mod = require("path")

local M = {}

function M.filter_and_sort(state)
  local query = (state.search_query or ""):lower()
  local show_hidden = state.hidden == "show"
  local list = {}
  for _, e in ipairs(state.entries or {}) do
    local name = e.name or ""
    local hidden_ok = show_hidden or name:sub(1, 1) ~= "."
    local query_ok = query == "" or name:lower():find(query, 1, true) ~= nil
    if hidden_ok and query_ok then
      list[#list + 1] = e
    end
  end

  local key = state.sort_key or "name"
  local asc = (state.sort_order or "asc") == "asc"

  table.sort(list, function(a, b)
    local ad = a.directory == true
    local bd = b.directory == true
    if ad ~= bd then
      return ad
    end
    local an = (a.name or ""):lower()
    local bn = (b.name or ""):lower()
    if key == "size" then
      local av, bv = a.size or 0, b.size or 0
      if av ~= bv then
        if asc then
          return av < bv
        end
        return av > bv
      end
    elseif key == "modified" then
      local av, bv = a.modified or 0, b.modified or 0
      if av ~= bv then
        if asc then
          return av < bv
        end
        return av > bv
      end
    elseif key == "extension" then
      local ae, be = path_mod.extension_of(a.name), path_mod.extension_of(b.name)
      if ae ~= be then
        if asc then
          return ae < be
        end
        return ae > be
      end
    end
    if an == bn then
      return false
    end
    if asc then
      return an < bn
    end
    return an > bn
  end)

  return list
end

local function entry_subtitle(e)
  local base = e.detail or ""
  if e.entry_kind == "symlink" and e.symlink_target and e.symlink_target.display then
    return "-> " .. e.symlink_target.display .. (base ~= "" and (" · " .. base) or "")
  end
  if e.mode_symbolic and e.mode_symbolic ~= "" then
    return base ~= "" and (base .. " · " .. e.mode_symbolic) or e.mode_symbolic
  end
  return base
end

function M.render_body(state, vis, sel_count)
  if not state.available then
    return ui.empty({
      icon = "outlined.folder_open",
      title = "Shizuku is not running",
      description = "Start Shizuku to browse privileged directories like Android/data and /data/local/tmp.",
    })
  end

  if state.loading and not state.entries then
    return ui.loading()
  end

  if state.failure then
    return ui.error_card({
      title = path_mod.basename(state.path),
      body = state.failure,
    })
  end

  if #vis == 0 then
    local empty_title = (state.search_query and state.search_query ~= "") and "No matching files" or "Empty folder"
    return ui.empty({
      icon = "outlined.folder_open",
      title = empty_title,
    })
  end

  local rows = {}
  if state.truncated then
    rows[#rows + 1] = ui.note({
      text = "Showing the first 8,192 entries in this directory.",
    })
  end

  for _, e in ipairs(vis) do
    local name = e.name or ""
    local selected = state.selected[name] == true
    local icon = e.icon or (e.directory and "outlined.folder" or "outlined.insert_drive_file")
    rows[#rows + 1] = ui.row({
      id = "item:" .. name,
      title = name,
      subtitle = entry_subtitle(e),
      leading_icon = icon,
      selected = selected,
      checked = sel_count > 0 and selected or nil,
      trailing = (e.directory and sel_count == 0) and "chevron" or nil,
      long_clickable = true,
    })
  end

  return ui.list({
    children = rows,
  })
end

return M
