local ui = kiri.ui
local M = {}

function M.facts_card(rows)
  local items = {}
  for _, pair in ipairs(rows) do
    items[#items + 1] = ui.list_item({
      headline = pair[1],
      trailing_text = pair[2],
    })
  end
  return ui.segmented_column({ items = items })
end

function M.metric_headline(value_text, subtitle, fraction, tone)
  local children = {
    ui.text({ text = value_text, style = "display_small" }),
    ui.text({ text = subtitle, style = "body_medium", muted = true }),
  }
  if fraction ~= nil then
    children[#children + 1] = ui.progress({ fraction = fraction, tone = tone or "primary", height_dp = 8 })
  end
  return ui.segmented_card({ child = ui.column({ spacing_dp = 6, children = children }) })
end

function M.metric_measure(label, detail, fraction, tone)
  local children = {
    ui.text({ text = label, style = "title_medium" }),
  }
  if detail ~= nil and detail ~= "" then
    children[#children + 1] = ui.text({ text = detail, style = "body_small", muted = true })
  end
  if fraction ~= nil then
    children[#children + 1] = ui.progress({ fraction = fraction, tone = tone or "primary", height_dp = 8 })
  end
  return ui.segmented_card({ child = ui.column({ spacing_dp = 6, children = children }) })
end

function M.filter_bar(chips)
  return ui.flow_row({
    spacing_dp = 8,
    children = chips,
  })
end

return M
