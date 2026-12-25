---@diagnostic disable: undefined-global, duplicate-set-field
---@diagnostic disable-next-line: undefined-field
local host_call = kiri._host_call

local next_job_id = 0
local pending_jobs = {}
local current_state = nil
local current_ext = nil
local state_dirty = false

local function make_node(kind, props)
  local node = props or {}
  node.type = kind
  return node
end

local ui = {
  screen = function(props)
    return make_node("screen", props)
  end,
  top_bar = function(props)
    return make_node("top_bar", props)
  end,
  selection_top_bar = function(props)
    return make_node("selection_top_bar", props)
  end,
  tabs = function(props)
    return make_node("tabs", props)
  end,
  list = function(props)
    return make_node("list", props)
  end,
  column = function(props)
    return make_node("column", props)
  end,
  row = function(props)
    return make_node("row", props)
  end,
  flow_row = function(props)
    return make_node("flow_row", props)
  end,
  segmented_card = function(props)
    return make_node("segmented_card", props)
  end,
  segmented_column = function(props)
    return make_node("segmented_column", props)
  end,
  list_item = function(props)
    return make_node("list_item", props)
  end,
  app_row = function(props)
    return make_node("app_row", props)
  end,
  expressive_card = function(props)
    return make_node("expressive_card", props)
  end,
  section_header = function(props)
    return make_node("section_header", props)
  end,
  section_title = function(props)
    return make_node("section_title", props)
  end,
  note = function(props)
    return make_node("note", props)
  end,
  text = function(props)
    return make_node("text", props)
  end,
  button = function(props)
    return make_node("button", props)
  end,
  icon_action = function(props)
    return make_node("icon_action", props)
  end,
  icon_menu = function(props)
    return make_node("icon_menu", props)
  end,
  switch = function(props)
    return make_node("switch", props)
  end,
  choice_row = function(props)
    return make_node("choice_row", props)
  end,
  segmented_choice = function(props)
    return make_node("segmented_choice", props)
  end,
  filter_chip = function(props)
    return make_node("filter_chip", props)
  end,
  assist_chip = function(props)
    return make_node("assist_chip", props)
  end,
  status_chip = function(props)
    return make_node("status_chip", props)
  end,
  text_field = function(props)
    return make_node("text_field", props)
  end,
  search_field = function(props)
    return make_node("search_field", props)
  end,
  slider = function(props)
    return make_node("slider", props)
  end,
  progress = function(props)
    return make_node("progress", props)
  end,
  sparkline = function(props)
    return make_node("sparkline", props)
  end,
  metric_card = function(props)
    return make_node("metric_card", props)
  end,
  palette_grid = function(props)
    return make_node("palette_grid", props)
  end,
  color_bar = function(props)
    return make_node("color_bar", props)
  end,
  code_log = function(props)
    return make_node("code_log", props)
  end,
  empty = function(props)
    return make_node("empty", props)
  end,
  loading = function(props)
    return make_node("loading", props)
  end,
  error_card = function(props)
    return make_node("error_card", props)
  end,
  filter_bar = function(props)
    return make_node("filter_bar", props)
  end,
  display_menu = function(props)
    return make_node("display_menu", props)
  end,
  confirm_dialog = function(props)
    return make_node("confirm_dialog", props)
  end,
  alert_dialog = function(props)
    return make_node("alert_dialog", props)
  end,
  name_dialog = function(props)
    return make_node("name_dialog", props)
  end,
  progress_dialog = function(props)
    return make_node("progress_dialog", props)
  end,
  done_dialog = function(props)
    return make_node("done_dialog", props)
  end,
  cancel_dialog = function(props)
    return make_node("cancel_dialog", props)
  end,
  bottom_sheet = function(props)
    return make_node("bottom_sheet", props)
  end,
}

kiri.ui = ui

local function pump(co, ...)
  local ok, yielded = coroutine.resume(co, ...)
  if not ok then
    error(yielded, 0)
  end
  if coroutine.status(co) == "dead" then
    return nil
  end
  if type(yielded) == "table" and yielded.__kiri_await then
    next_job_id = next_job_id + 1
    local job_id = next_job_id
    pending_jobs[job_id] = co
    return {
      id = job_id,
      slice = yielded.slice,
      method = yielded.method,
      args = yielded.args,
    }
  end
  return nil
end

local queued_jobs = {}

local function enqueue_job(job)
  if job ~= nil then
    queued_jobs[#queued_jobs + 1] = job
  end
end

local function drain_jobs()
  local jobs = queued_jobs
  queued_jobs = {}
  return jobs
end

function kiri.spawn(fn)
  local co = coroutine.create(fn)
  enqueue_job(pump(co))
end

function kiri.await(slice, method, args)
  local co = coroutine.running()
  if co == nil then
    return host_call(slice, method, args)
  end
  local ok, value = coroutine.yield({
    __kiri_await = true,
    slice = slice,
    method = method,
    args = args,
  })
  if not ok then
    error(value, 2)
  end
  return value
end

function kiri.call(slice, method, args)
  return host_call(slice, method, args)
end

function kiri.commit(next_state)
  current_state = next_state
  state_dirty = true
end

function kiri.state()
  return current_state or {}
end

function kiri.toast(message)
  kiri.call("core", "toast", { message = message })
end

function kiri.snackbar(message)
  kiri.call("core", "snackbar", { message = message })
end

function kiri.i18n(key, ...)
  return kiri.call("core", "i18n", { key = key, args = { ... } })
end

function kiri.i18n_plural(key, count, ...)
  return kiri.call("core", "i18n_plural", { key = key, count = count, args = { ... } })
end

function kiri.open_app_detail(package_name, user_id)
  return kiri.await("core", "open_app_detail", { package_name = package_name, user_id = user_id or 0 })
end

function kiri.open_extension(id)
  return kiri.await("core", "open_extension", { id = id })
end

function kiri.shizuku_status()
  return kiri.call("core", "shizuku_status", nil)
end

function kiri.device_info()
  return kiri.call("core", "device_info", nil)
end

function kiri.clipboard_copy(text, sensitive)
  return kiri.call("core", "clipboard_copy", { text = text, sensitive = sensitive == true })
end

function kiri.sleep_ms(ms)
  return kiri.await("core", "sleep", { ms = ms })
end

function kiri.pick_open_document(mime_types)
  return kiri.await("core", "pick_open_document", { mime_types = mime_types or { "*/*" } })
end

function kiri.pick_open_multiple(mime_types)
  return kiri.await("core", "pick_open_multiple", { mime_types = mime_types or { "*/*" } })
end

function kiri.pick_create_document(mime_type, suggested_name)
  return kiri.await("core", "pick_create_document", {
    mime_type = mime_type or "application/octet-stream",
    suggested_name = suggested_name or "",
  })
end

function kiri._register(ext)
  current_ext = ext
end

function kiri._mount()
  if current_ext == nil then
    return { view = ui.error_card({ message = "extension did not return a table" }), jobs = {} }
  end
  local initial = current_ext.init and current_ext.init() or {}
  current_state = initial
  state_dirty = false
  local view = current_ext.view and current_ext.view(current_state) or ui.screen({})
  return {
    view = view,
    jobs = drain_jobs(),
  }
end

function kiri._dispatch(event)
  if current_ext == nil then
    return { view = ui.error_card({ message = "extension not mounted" }), jobs = {} }
  end
  if current_ext.update then
    local next_state = current_ext.update(current_state, event)
    if next_state ~= nil then
      current_state = next_state
    end
  end
  state_dirty = false
  local view = current_ext.view and current_ext.view(current_state) or ui.screen({})
  return {
    view = view,
    jobs = drain_jobs(),
  }
end

function kiri._resume(payload)
  local job_id = payload.id
  local co = pending_jobs[job_id]
  pending_jobs[job_id] = nil
  if co ~= nil then
    enqueue_job(pump(co, payload.ok == true, payload.value))
  end
  local view = nil
  if state_dirty and current_ext ~= nil and current_ext.view then
    state_dirty = false
    view = current_ext.view(current_state)
  end
  return {
    view = view,
    jobs = drain_jobs(),
  }
end

function kiri._hook(payload)
  if current_ext == nil then
    return nil
  end
  local hook = current_ext[payload.name]
  if type(hook) ~= "function" then
    return nil
  end
  return hook(payload.arg)
end
