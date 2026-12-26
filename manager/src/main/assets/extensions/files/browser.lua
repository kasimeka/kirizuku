local ui = kiri.ui

local M = {}

M.PAGE_ROWS = 256

-- Read here although their type is not `text/`.
local TEXT_MIMES = {
  ["*/*"] = true,
  ["application/json"] = true,
  ["application/xml"] = true,
  ["application/javascript"] = true,
  ["application/x-sh"] = true,
  ["application/sql"] = true,
  ["application/x-yaml"] = true,
}

-- What the folder shows of its files and in which order; the host works it out, since only it holds them all.
function M.view_args(state)
  return {
    path = state.path,
    sort = state.sort_key,
    descending = state.sort_order == "desc",
    show_hidden = state.hidden == "show",
    search = state.search_query,
  }
end

function M.page_args(state, offset, refresh)
  local args = M.view_args(state)
  args.offset = offset
  args.limit = M.PAGE_ROWS
  args.refresh = refresh
  return args
end

-- One list, and one scroll position, per folder and way of showing it.
function M.list_id(state)
  return table.concat({ state.path, state.sort_key, state.sort_order, state.hidden, state.search_query }, "\n")
end

function M.entry_named(state, name)
  for _, e in ipairs(state.page and state.page.entries or {}) do
    if e.name == name then
      return e
    end
  end
  return nil
end

function M.may_be_text(entry)
  local mime = entry.mime or "*/*"
  return entry.kind == "code" or mime:sub(1, 5) == "text/" or TEXT_MIMES[mime] == true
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

function M.render_body(state, sel_count)
  if state.failure then
    return ui.error_card({ message = state.failure, action_id = "refresh", action_label = "Try again" })
  end

  local page = state.page
  if not page then
    return ui.loading({})
  end

  if page.total == 0 then
    return ui.empty({ text = state.search_query ~= "" and "No matching files" or "Empty folder" })
  end

  local rows = {}
  for i, e in ipairs(page.entries) do
    local selected = state.selected[e.name] == true
    rows[i] = ui.list_item({
      id = "item:" .. e.name,
      headline = e.name,
      supporting = entry_subtitle(e),
      max_lines = 1,
      icon = e.icon or (e.directory and "outlined.folder" or "outlined.insert_drive_file"),
      thumbnail = e.thumbnail,
      selected = selected,
      checkbox_checked = sel_count > 0 and selected or nil,
      on_long_click_id = "item:" .. e.name,
    })
  end

  return ui.paged_list({
    id = M.list_id(state),
    total = page.total,
    offset = page.offset,
    items = rows,
  })
end

return M
