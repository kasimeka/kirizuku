local ui = kiri.ui
local path_mod = require("path")

local M = {}

local BIT_DEFS = {
  { key = "or", label = "Owner read", bit = 256 },
  { key = "ow", label = "Owner write", bit = 128 },
  { key = "ox", label = "Owner execute", bit = 64 },
  { key = "gr", label = "Group read", bit = 32 },
  { key = "gw", label = "Group write", bit = 16 },
  { key = "gx", label = "Group execute", bit = 8 },
  { key = "tr", label = "Other read", bit = 4 },
  { key = "tw", label = "Other write", bit = 2 },
  { key = "tx", label = "Other execute", bit = 1 },
}

local function has_bit(mode, bit)
  return (math.floor((mode or 0) / bit) % 2) == 1
end

function M.toggle_bit(mode, key)
  local current = mode or 0
  for _, def in ipairs(BIT_DEFS) do
    if def.key == key then
      if has_bit(current, def.bit) then
        return current - def.bit
      else
        return current + def.bit
      end
    end
  end
  return current
end

function M.octal_of(mode)
  return string.format("%04o", (mode or 0) % 4096)
end

function M.render_sheet(prop)
  local entry = prop.entry
  local mode_bits = prop.mode_bits or ((entry.mode or 0) % 4096)
  local rows = {
    ui.row({ title = "Path", subtitle = prop.path }),
    ui.row({ title = "Type", subtitle = entry.entry_kind or "unknown" }),
    ui.row({ title = "Size", subtitle = tostring(entry.size or 0) .. " bytes" }),
    ui.row({ title = "Owner / Group", subtitle = tostring(entry.uid or 0) .. ":" .. tostring(entry.gid or 0) }),
    ui.row({ title = "Mode", subtitle = (entry.mode_symbolic or "") .. " (" .. M.octal_of(mode_bits) .. ")" }),
  }
  if entry.symlink_target and entry.symlink_target.display then
    rows[#rows + 1] = ui.row({ title = "Symlink target", subtitle = entry.symlink_target.display })
  end
  if entry.selinux and entry.selinux ~= "" then
    rows[#rows + 1] = ui.row({ title = "SELinux context", subtitle = entry.selinux })
  end

  rows[#rows + 1] = ui.section_header({ title = "Permissions" })
  for _, def in ipairs(BIT_DEFS) do
    rows[#rows + 1] = ui.row({
      id = "prop_bit:" .. def.key,
      title = def.label,
      switch = has_bit(mode_bits, def.bit),
    })
  end

  rows[#rows + 1] = ui.button({
    id = "prop_apply_mode",
    label = "Apply permissions (" .. M.octal_of(mode_bits) .. ")",
    style = "filled",
  })

  return ui.sheet({
    id = "prop_sheet",
    title = path_mod.basename(prop.path),
    content = ui.list({ children = rows }),
  })
end

return M
