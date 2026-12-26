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
    if v then
      out[k] = true
    end
  end
  return out
end

function M.count_set(src)
  local n = 0
  for _, v in pairs(src or {}) do
    if v then
      n = n + 1
    end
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

function M.is_pinned(pins, user_id, pkg)
  local k = M.app_key(user_id, pkg)
  for _, p in ipairs(pins or {}) do
    if M.app_key(p.user_id or 0, p.package_name or "") == k then
      return true
    end
  end
  return false
end

function M.matches_query(app, q)
  if q == "" then
    return true
  end
  return string.find(string.lower(app.label or ""), q, 1, true) ~= nil
    or string.find(string.lower(app.package_name or ""), q, 1, true) ~= nil
end

function M.sort_apps(list, opts)
  local pinned = opts.pinned or {}
  local keep_in_place = opts.keep_in_place == true
  local loaded_active = opts.loaded_active or {}
  local order = opts.order or "name"
  table.sort(list, function(a, b)
    local ka = M.app_key(a.user_id, a.package_name)
    local kb = M.app_key(b.user_id, b.package_name)
    local pa = pinned[ka] == true
    local pb = pinned[kb] == true
    if pa ~= pb then
      return pa
    end
    if not keep_in_place and opts.loaded_active ~= nil then
      local aa = loaded_active[ka] == true
      local bb = loaded_active[kb] == true
      if aa ~= bb then
        return aa
      end
    end
    if order == "package" then
      return a.package_name < b.package_name
    elseif order == "installed" then
      return (a.first_install_time or 0) > (b.first_install_time or 0)
    elseif order == "updated" then
      return (a.last_update_time or 0) > (b.last_update_time or 0)
    end
    local al = string.lower(a.label or a.package_name)
    local bl = string.lower(b.label or b.package_name)
    if al ~= bl then
      return al < bl
    end
    return (a.user_id or 0) < (b.user_id or 0)
  end)
end

return M
