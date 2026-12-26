local ui = kiri.ui
local path_mod = require("path")

local M = {}

local function count_lines(text)
  if not text or text == "" then
    return 0
  end
  local n = 1
  for _ in text:gmatch("\n") do
    n = n + 1
  end
  return n
end

function M.render_sheet(editor)
  local text = editor.text or ""
  local lines = count_lines(text)
  local status = tostring(lines) .. (lines == 1 and " line" or " lines")
  if editor.dirty then
    status = status .. " · Unsaved changes"
  end

  return ui.bottom_sheet({
    id = "editor_sheet",
    title = path_mod.basename(editor.path),
    content = ui.column({
      children = {
        ui.note({ text = status }),
        -- Above the text, which takes all the height that is left.
        ui.button({
          id = "editor_save",
          label = "Save",
          enabled = editor.dirty == true,
        }),
        ui.text_field({
          id = "editor_text",
          value = text,
          label = "File contents",
          single_line = false,
          monospace = true,
        }),
      },
    }),
  })
end

return M
