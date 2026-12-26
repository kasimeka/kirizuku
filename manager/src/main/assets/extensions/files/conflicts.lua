local ui = kiri.ui
local path_mod = require("path")

local M = {}

function M.render_dialog(conflict, apply_all)
  local buttons = {
    ui.button({ id = "conflict:skip", label = "Skip", quiet = true }),
    ui.button({ id = "conflict:replace", label = "Replace" }),
    ui.button({ id = "conflict:keep_both", label = "Keep both", quiet = true }),
  }
  if conflict.can_merge then
    buttons[#buttons + 1] = ui.button({ id = "conflict:merge", label = "Merge", quiet = true })
  end

  return ui.bottom_sheet({
    id = "conflict_sheet",
    title = "Already exists: " .. path_mod.basename(conflict.dest),
    content = ui.column({
      children = {
        ui.text({ text = "Destination: " .. conflict.dest }),
        ui.text({ text = "Source: " .. conflict.source }),
        ui.switch({
          id = "conflict_apply_all",
          label = "Apply to all conflicts",
          checked = apply_all == true,
        }),
        ui.column({ children = buttons }),
      },
    }),
  })
end

return M
