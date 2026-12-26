local M = {}

---@param path string
---@return string|nil
function M.parent_of(path)
  if not path or path == "" or path == "/" then
    return nil
  end
  local trimmed = path:gsub("/+$", "")
  if trimmed == "" then
    return nil
  end
  local idx = trimmed:match(".*()/")
  if not idx then
    return nil
  end
  if idx == 1 then
    return "/"
  end
  return trimmed:sub(1, idx - 1)
end

---@param dir string
---@param name string
---@return string
function M.join(dir, name)
  if not dir or dir == "" then
    return "/" .. name
  end
  if dir:sub(-1) == "/" then
    return dir .. name
  end
  return dir .. "/" .. name
end

---@param path string
---@return string
function M.basename(path)
  if not path or path == "" or path == "/" then
    return "/"
  end
  local trimmed = path:gsub("/+$", "")
  return trimmed:match("[^/]+$") or "/"
end

---@param name string
---@return string
function M.extension_of(name)
  local lower = (name or ""):lower()
  if lower:sub(-7) == ".tar.gz" then
    return "tar.gz"
  end
  local ext = lower:match("%.([^%.]+)$")
  if ext and ext ~= lower:sub(2) then
    return ext
  end
  return ""
end

---@param name string
---@return string
function M.ensure_zip(name)
  if name:lower():sub(-4) == ".zip" then
    return name
  end
  return name .. ".zip"
end

---@param path string
---@return table[]
function M.breadcrumbs(path)
  local items = { { id = "crumb:/", label = "/" } }
  if not path or path == "" or path == "/" then
    return items
  end
  local acc = ""
  for part in path:gmatch("[^/]+") do
    acc = acc .. "/" .. part
    items[#items + 1] = { id = "crumb:" .. acc, label = part }
  end
  return items
end

return M
