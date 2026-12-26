local ui = kiri.ui
local path_mod = require("path")

local M = {}

function M.render_dialog(conflict, apply_all)
  local buttons = {
    ui.button({ id = "conflict:skip", label = "Skip", style = "outlined" }),
    ui.button({ id = "conflict:replace", label = "Replace", style = "filled" }),
    ui.button({ id = "conflict:keep_both", label = "Keep both", style = "tonal" }),
  }
  if conflict.can_merge then
    buttons[#buttons + 1] = ui.button({ id = "conflict:merge", label = "Merge", style = "tonal" })
  end

  return ui.sheet({
    id = "conflict_sheet",
    title = "Already exists: " .. path_mod.basename(conflict.dest),
    content = ui.column({
      children = {
        ui.text({ text = "Destination: " .. conflict.dest }),
        ui.text({ text = "Source: " .. conflict.source }),
        ui.row({
          id = "conflict_apply_all",
          title = "Apply to all conflicts",
          switch = apply_all == true,
        }),
        ui.column({ children = buttons }),
      },
    }),
  })
end

return M
