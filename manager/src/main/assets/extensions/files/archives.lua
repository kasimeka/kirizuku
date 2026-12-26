local ui = kiri.ui
local path_mod = require("path")

local M = {}

function M.format_for_ext(name)
  local lower = (name or ""):lower()
  if lower:sub(-7) == ".tar.gz" or lower:sub(-4) == ".tgz" then
    return "tar_gz"
  elseif lower:sub(-4) == ".tar" then
    return "tar"
  end
  return "zip"
end

function M.render_sheet(archive)
  local rows = {
    ui.list_item({ headline = "Archive", supporting = archive.path }),
    ui.list_item({
      headline = "Format",
      supporting = (archive.format or "zip"):upper() .. " · " .. tostring(#(archive.entries or {})) .. " entries",
    }),
    ui.button({ id = "archive_extract", label = "Extract here" }),
    ui.section_header({ text = "Contents" }),
  }

  local entries = archive.entries or {}
  local limit = math.min(#entries, 200)
  for i = 1, limit do
    local e = entries[i]
    rows[#rows + 1] = ui.list_item({
      headline = e.path or "",
      supporting = e.directory and "Folder" or (tostring(e.size or 0) .. " bytes"),
      icon = e.directory and "outlined.folder" or "outlined.insert_drive_file",
    })
  end
  if #entries > limit then
    rows[#rows + 1] = ui.note({ text = "Showing first " .. limit .. " of " .. #entries .. " entries." })
  end

  return ui.bottom_sheet({
    id = "archive_sheet",
    title = path_mod.basename(archive.path),
    content = ui.list({ items = rows, spacing_dp = 6 }),
  })
end

return M
