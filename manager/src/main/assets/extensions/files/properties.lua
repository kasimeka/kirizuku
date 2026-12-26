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
    ui.list_item({ headline = "Path", supporting = prop.path }),
    ui.list_item({ headline = "Type", supporting = entry.entry_kind or "unknown" }),
    ui.list_item({ headline = "Size", supporting = tostring(entry.size or 0) .. " bytes" }),
    ui.list_item({ headline = "Owner / Group", supporting = tostring(entry.uid or 0) .. ":" .. tostring(entry.gid or 0) }),
    ui.list_item({ headline = "Mode", supporting = (entry.mode_symbolic or "") .. " (" .. M.octal_of(mode_bits) .. ")" }),
  }
  if entry.symlink_target and entry.symlink_target.display then
    rows[#rows + 1] = ui.list_item({ headline = "Symlink target", supporting = entry.symlink_target.display })
  end
  if entry.selinux and entry.selinux ~= "" then
    rows[#rows + 1] = ui.list_item({ headline = "SELinux context", supporting = entry.selinux })
  end

  rows[#rows + 1] = ui.section_header({ text = "Permissions" })
  for _, def in ipairs(BIT_DEFS) do
    rows[#rows + 1] = ui.list_item({
      id = "prop_bit:" .. def.key,
      headline = def.label,
      switch_id = "prop_bit:" .. def.key,
      switch_checked = has_bit(mode_bits, def.bit),
    })
  end

  rows[#rows + 1] = ui.button({
    id = "prop_apply_mode",
    label = "Apply permissions (" .. M.octal_of(mode_bits) .. ")",
  })

  return ui.bottom_sheet({
    id = "prop_sheet",
    title = path_mod.basename(prop.path),
    content = ui.list({ items = rows, spacing_dp = 6 }),
  })
end

return M
