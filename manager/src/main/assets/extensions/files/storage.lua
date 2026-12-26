local path_mod = require("path")

local M = {}

local DEFAULT_STORAGES = {
  { path = "/sdcard", label = "Internal storage", kind = "internal" },
  { path = "/sdcard/Android/data", label = "Android/data", kind = "app_data" },
  { path = "/sdcard/Android/obb", label = "Android/obb", kind = "app_obb" },
  { path = "/data/local/tmp", label = "Temp", kind = "tmp" },
  { path = "/system", label = "System", kind = "system" },
  { path = "/", label = "Root (/)", kind = "root" },
}

local function storage_icon(kind)
  if kind == "internal" then
    return "outlined.phone_android"
  elseif kind == "app_data" or kind == "app_obb" then
    return "outlined.android"
  elseif kind == "tmp" then
    return "outlined.terminal"
  elseif kind == "system" then
    return "outlined.shield"
  end
  return "outlined.folder_open"
end

function M.default_storages()
  return DEFAULT_STORAGES
end

function M.build_drawer(state)
  local storages = state.storages or DEFAULT_STORAGES
  local storage_items = {}
  for _, s in ipairs(storages) do
    storage_items[#storage_items + 1] = {
      id = "nav:" .. s.path,
      label = s.label,
      icon = storage_icon(s.kind),
      selected = state.path == s.path,
    }
  end

  local sections = {
    { title = "Storages", items = storage_items },
  }

  local bookmarks = state.bookmarks or {}
  if #bookmarks > 0 then
    local bm_items = {}
    for _, p in ipairs(bookmarks) do
      bm_items[#bm_items + 1] = {
        id = "nav:" .. p,
        label = path_mod.basename(p),
        icon = "outlined.bookmark_border",
        selected = state.path == p,
      }
    end
    sections[#sections + 1] = { title = "Bookmarks", items = bm_items }
  end

  local recents = state.recents or {}
  if #recents > 0 then
    local rec_items = {}
    for i = 1, math.min(#recents, 6) do
      local p = recents[i]
      rec_items[#rec_items + 1] = {
        id = "nav:" .. p,
        label = path_mod.basename(p),
        icon = "outlined.history",
        selected = state.path == p,
      }
    end
    sections[#sections + 1] = { title = "Recent", items = rec_items }
  end

  return kiri.ui.drawer({
    id = "nav_drawer",
    open = state.drawer_open == true,
    title = "Files",
    sections = sections,
  })
end

return M
