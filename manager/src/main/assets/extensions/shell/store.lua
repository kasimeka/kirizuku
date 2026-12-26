local M = {}

local HISTORY_KEY = "history"
local BOOKMARKS_KEY = "bookmarks"
local MAX_HISTORY = 100
local next_id_counter = 0

local function load_list(key)
  local raw = kiri.await("prefs", "get_json", { key = key })
  if type(raw) == "table" then
    return raw
  end
  return {}
end

local function save_list(key, list)
  kiri.await("prefs", "put_json", { key = key, value = list })
end

function M.history_list()
  return load_list(HISTORY_KEY)
end

function M.history_record(cmd)
  local trimmed = (cmd or ""):match("^%s*(.-)%s*$")
  if trimmed == "" then
    return
  end
  local list = load_list(HISTORY_KEY)
  local out = { { command = trimmed, ran_at = 0 } }
  for _, entry in ipairs(list) do
    if entry.command ~= trimmed and #out < MAX_HISTORY then
      out[#out + 1] = entry
    end
  end
  save_list(HISTORY_KEY, out)
end

function M.history_forget(cmd)
  local list = load_list(HISTORY_KEY)
  local out = {}
  for _, entry in ipairs(list) do
    if entry.command ~= cmd then
      out[#out + 1] = entry
    end
  end
  save_list(HISTORY_KEY, out)
end

function M.history_clear()
  save_list(HISTORY_KEY, {})
end

function M.bookmarks_list()
  return load_list(BOOKMARKS_KEY)
end

function M.bookmarks_add(name, cmd)
  local list = load_list(BOOKMARKS_KEY)
  next_id_counter = next_id_counter + 1
  local max_seen = next_id_counter
  for _, b in ipairs(list) do
    local n = tonumber((b.id or ""):match("(%d+)$")) or 0
    if n >= max_seen then
      max_seen = n + 1
    end
  end
  next_id_counter = max_seen
  local out = {
    { id = "bm_" .. tostring(next_id_counter), name = name, command = cmd, added_at = max_seen },
  }
  for _, b in ipairs(list) do
    out[#out + 1] = b
  end
  save_list(BOOKMARKS_KEY, out)
end

function M.bookmarks_rename(id, name)
  local list = load_list(BOOKMARKS_KEY)
  for _, b in ipairs(list) do
    if b.id == id then
      b.name = name
    end
  end
  save_list(BOOKMARKS_KEY, list)
end

function M.bookmarks_remove(id)
  local list = load_list(BOOKMARKS_KEY)
  local out = {}
  for _, b in ipairs(list) do
    if b.id ~= id then
      out[#out + 1] = b
    end
  end
  save_list(BOOKMARKS_KEY, out)
end

function M.bookmarks_restore(b)
  local list = load_list(BOOKMARKS_KEY)
  for _, existing in ipairs(list) do
    if existing.id == b.id then
      return
    end
  end
  local out = { b }
  for _, existing in ipairs(list) do
    out[#out + 1] = existing
  end
  save_list(BOOKMARKS_KEY, out)
end

return M
