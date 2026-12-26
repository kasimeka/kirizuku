local path_mod = require("path")

local M = {}

M.BOOKMARKS_MAX = 64
M.RECENTS_MAX = 20

M.SortKey = kiri.enum("FileSortKey", { "name", "modified", "size", "extension" })
M.SortOrder = kiri.enum("FileSortOrder", { "asc", "desc" })
M.HiddenVisibility = kiri.enum("HiddenVisibility", { "show", "hide" })

local PREF_SORT_KEY = "sort_key"
local PREF_SORT_ORDER = "sort_order"
local PREF_HIDDEN = "hidden_visibility"
local PREF_BOOKMARKS = "bookmarks"
local PREF_RECENTS = "recents"

local function dedupe_and_cap(list, max_count)
  local seen = {}
  local out = {}
  for _, p in ipairs(list or {}) do
    if type(p) == "string" and p ~= "" and not seen[p] then
      seen[p] = true
      out[#out + 1] = p
      if #out >= max_count then
        break
      end
    end
  end
  return out
end

local function split_lines(raw)
  if type(raw) ~= "string" or raw == "" then
    return {}
  end
  local out = {}
  for line in raw:gmatch("[^\n]+") do
    out[#out + 1] = line
  end
  return out
end

function M.load()
  local sort_key = kiri.await("prefs", "get_string", { key = PREF_SORT_KEY }) or "name"
  local sort_order = kiri.await("prefs", "get_string", { key = PREF_SORT_ORDER }) or "asc"
  local hidden = kiri.await("prefs", "get_string", { key = PREF_HIDDEN }) or "hide"
  local bookmarks = split_lines(kiri.await("prefs", "get_string", { key = PREF_BOOKMARKS }))
  local recents = split_lines(kiri.await("prefs", "get_string", { key = PREF_RECENTS }))
  return {
    sort_key = (sort_key == "modified" or sort_key == "size" or sort_key == "extension") and sort_key or "name",
    sort_order = (sort_order == "desc") and "desc" or "asc",
    hidden = (hidden == "show") and "show" or "hide",
    bookmarks = dedupe_and_cap(bookmarks, M.BOOKMARKS_MAX),
    recents = dedupe_and_cap(recents, M.RECENTS_MAX),
  }
end

function M.save_sort(sort_key, sort_order)
  kiri.spawn(function()
    kiri.await("prefs", "put_string", { key = PREF_SORT_KEY, value = sort_key })
    kiri.await("prefs", "put_string", { key = PREF_SORT_ORDER, value = sort_order })
  end)
end

function M.save_hidden(hidden)
  kiri.spawn(function()
    kiri.await("prefs", "put_string", { key = PREF_HIDDEN, value = hidden })
  end)
end

function M.save_bookmarks(bookmarks)
  local capped = dedupe_and_cap(bookmarks, M.BOOKMARKS_MAX)
  kiri.spawn(function()
    kiri.await("prefs", "put_string", { key = PREF_BOOKMARKS, value = table.concat(capped, "\n") })
  end)
  return capped
end

function M.save_recents(recents)
  local capped = dedupe_and_cap(recents, M.RECENTS_MAX)
  kiri.spawn(function()
    kiri.await("prefs", "put_string", { key = PREF_RECENTS, value = table.concat(capped, "\n") })
  end)
  return capped
end

function M.push_recent(recents, target_path)
  local next_list = { target_path }
  for _, p in ipairs(recents or {}) do
    if p ~= target_path then
      next_list[#next_list + 1] = p
      if #next_list >= M.RECENTS_MAX then
        break
      end
    end
  end
  return M.save_recents(next_list)
end

function M.has_bookmark(bookmarks, target_path)
  for _, p in ipairs(bookmarks or {}) do
    if p == target_path then
      return true
    end
  end
  return false
end

function M.toggle_bookmark(bookmarks, target_path)
  local out = {}
  local removed = false
  for _, p in ipairs(bookmarks or {}) do
    if p == target_path then
      removed = true
    else
      out[#out + 1] = p
    end
  end
  if not removed then
    if #out >= M.BOOKMARKS_MAX then
      return bookmarks, false
    end
    out[#out + 1] = target_path
  end
  return M.save_bookmarks(out), not removed
end

function M.bookmark_label(target_path)
  return path_mod.basename(target_path)
end

return M
