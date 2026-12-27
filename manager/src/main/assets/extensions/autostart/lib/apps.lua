local M = {}

function M.app_key(user_id, pkg)
  return tostring(user_id) .. ":" .. pkg
end

function M.split_key(key)
  local uid, pkg = string.match(key, "^(%d+):(.+)$")
  return math.tointeger(tonumber(uid) or 0) or 0, pkg or key
end

function M.copy_set(src)
  local out = {}
  for k, v in pairs(src or {}) do
    if v then out[k] = true end
  end
  return out
end

function M.count_set(src)
  local n = 0
  for _, v in pairs(src or {}) do
    if v then n = n + 1 end
  end
  return n
end

function M.pins_to_set(list)
  local out = {}
  for _, entry in ipairs(list or {}) do
    out[M.app_key(entry.user_id or 0, entry.package_name or "")] = true
  end
  return out
end

return M
