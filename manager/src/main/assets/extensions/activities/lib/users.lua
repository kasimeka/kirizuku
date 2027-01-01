local ui = kiri.ui
local M = {}

local PREFIX = "user:"

-- One filter chip for each user that has any of the `apps`, or none where there is only one user.
function M.chips(apps, chosen)
  local names, ids = {}, {}
  for _, app in ipairs(apps or {}) do
    if names[app.user_id] == nil then
      names[app.user_id] = app.user_name or tostring(app.user_id)
      ids[#ids + 1] = app.user_id
    end
  end
  if #ids < 2 then return {} end
  table.sort(ids)
  local chips = {}
  for i, id in ipairs(ids) do
    chips[i] = ui.filter_chip { id = PREFIX .. id, label = names[id], selected = id == chosen }
  end
  return chips
end

-- The chosen user while any of the `apps` is theirs, so that a user who is gone leaves no empty list behind.
function M.among(apps, chosen)
  for _, app in ipairs(apps or {}) do
    if app.user_id == chosen then return chosen end
  end
  return nil
end

function M.shows(app, chosen)
  return chosen == nil or app.user_id == chosen
end

function M.is_chip(id)
  return type(id) == "string" and id:sub(1, #PREFIX) == PREFIX
end

-- A tap on the chosen user's chip shows every user again.
function M.tapped(id, chosen)
  local user = math.tointeger(tonumber(id:sub(#PREFIX + 1)))
  return user ~= chosen and user or nil
end

return M
