---@meta

---@alias KiriCapability
---| "apps.read"
---| "apps.manage"
---| "appops"
---| "firewall"
---| "settings.read"
---| "settings.write"
---| "display"
---| "rotation"
---| "forcedark"
---| "ringer"
---| "power.actions"
---| "power.thermal"
---| "device.info"
---| "monet"
---| "accessibility"
---| "activities"
---| "files"
---| "installer"
---| "mergesplits"
---| "wifi"
---| "logcat"
---| "quicktiles"
---| "shell"
---| "prefs"
---| "pins"
---| "gates"
---| "switch"

---@class KiriManifest
---@field id string
---@field name string
---@field version string
---@field description string?
---@field icon string?
---@field api integer
---@field min_sdk integer?
---@field entry string?
---@field has_ui boolean?
---@field capabilities KiriCapability[]?
---@field hooks table<string, boolean>?

---@class KiriEvent
---@field type string
---@field id string?
---@field value any?

---@class KiriUiNode
---@field type string
---@field id string?
---@field [string] any

---@class KiriExtension
---@field init fun(): table
---@field update fun(state: table, event: KiriEvent): table?
---@field view fun(state: table): KiriUiNode
---@field is_supported? fun(): boolean
---@field is_active? fun(): boolean
---@field switch_is_on? fun(): boolean?
---@field switch_apply? fun(on: boolean): boolean?
---@field on_server_start? fun(info: { uid: integer, sdk: integer })

---@class KiriUiNamespace
local ui = {}

---@param props table
---@return KiriUiNode
function ui.screen(props) end

---@param props table
---@return KiriUiNode
function ui.top_bar(props) end

---@param props table
---@return KiriUiNode
function ui.selection_top_bar(props) end

---@param props table
---@return KiriUiNode
function ui.tabs(props) end

---@param props table
---@return KiriUiNode
function ui.list(props) end

---@param props table
---@return KiriUiNode
function ui.column(props) end

---@param props table
---@return KiriUiNode
function ui.row(props) end

---@param props table
---@return KiriUiNode
function ui.flow_row(props) end

---@param props table
---@return KiriUiNode
function ui.segmented_card(props) end

---@param props table
---@return KiriUiNode
function ui.segmented_column(props) end

---@param props table
---@return KiriUiNode
function ui.list_item(props) end

---@param props table
---@return KiriUiNode
function ui.app_row(props) end

---@param props table
---@return KiriUiNode
function ui.expressive_card(props) end

---@param props table
---@return KiriUiNode
function ui.section_header(props) end

---@param props table
---@return KiriUiNode
function ui.section_title(props) end

---@param props table
---@return KiriUiNode
function ui.note(props) end

---@param props table
---@return KiriUiNode
function ui.text(props) end

---@param props table
---@return KiriUiNode
function ui.button(props) end

---@param props table
---@return KiriUiNode
function ui.icon_action(props) end

---@param props table
---@return KiriUiNode
function ui.icon_menu(props) end

---@param props table
---@return KiriUiNode
function ui.switch(props) end

---@param props table
---@return KiriUiNode
function ui.choice_row(props) end

---@param props table
---@return KiriUiNode
function ui.segmented_choice(props) end

---@param props table
---@return KiriUiNode
function ui.filter_chip(props) end

---@param props table
---@return KiriUiNode
function ui.assist_chip(props) end

---@param props table
---@return KiriUiNode
function ui.status_chip(props) end

---@param props table
---@return KiriUiNode
function ui.text_field(props) end

---@param props table
---@return KiriUiNode
function ui.search_field(props) end

---@param props table
---@return KiriUiNode
function ui.slider(props) end

---@param props table
---@return KiriUiNode
function ui.progress(props) end

---@param props table
---@return KiriUiNode
function ui.sparkline(props) end

---@param props table
---@return KiriUiNode
function ui.metric_card(props) end

---@param props table
---@return KiriUiNode
function ui.palette_grid(props) end

---@param props table
---@return KiriUiNode
function ui.color_bar(props) end

---@param props table
---@return KiriUiNode
function ui.code_log(props) end

---@param props table
---@return KiriUiNode
function ui.empty(props) end

---@param props table
---@return KiriUiNode
function ui.loading(props) end

---@param props table
---@return KiriUiNode
function ui.error_card(props) end

---@param props table
---@return KiriUiNode
function ui.filter_bar(props) end

---@param props table
---@return KiriUiNode
function ui.display_menu(props) end

---@param props table
---@return KiriUiNode
function ui.confirm_dialog(props) end

---@param props table
---@return KiriUiNode
function ui.alert_dialog(props) end

---@param props table
---@return KiriUiNode
function ui.name_dialog(props) end

---@param props table
---@return KiriUiNode
function ui.progress_dialog(props) end

---@param props table
---@return KiriUiNode
function ui.done_dialog(props) end

---@param props table
---@return KiriUiNode
function ui.cancel_dialog(props) end

---@param props table
---@return KiriUiNode
function ui.bottom_sheet(props) end

---@class KiriGlobal
---@field ui KiriUiNamespace
kiri = {}

---@param fn fun()
function kiri.spawn(fn) end

---@param slice string
---@param method string
---@param args any?
---@return any
function kiri.await(slice, method, args) end

---@param slice string
---@param method string
---@param args any?
---@return any
function kiri.call(slice, method, args) end

---@param next_state table
function kiri.commit(next_state) end

---@return table
function kiri.state() end

---@param message string
function kiri.toast(message) end

---@param message string
function kiri.snackbar(message) end

---@param key string
---@param ... any
---@return string
function kiri.i18n(key, ...) end

---@param key string
---@param count integer
---@param ... any
---@return string
function kiri.i18n_plural(key, count, ...) end

---@param package_name string
---@param user_id integer?
---@return boolean
function kiri.open_app_detail(package_name, user_id) end

---@param id string
---@return boolean
function kiri.open_extension(id) end

---@return { running: boolean, uid: integer }
function kiri.shizuku_status() end

---@return { sdk: integer, model: string, manufacturer: string, watch: boolean, tv: boolean }
function kiri.device_info() end

---@param text string
---@param sensitive boolean?
---@return boolean
function kiri.clipboard_copy(text, sensitive) end

---@param ms integer
---@return boolean
function kiri.sleep_ms(ms) end

---@param mime_types string[]?
---@return string?
function kiri.pick_open_document(mime_types) end

---@param mime_types string[]?
---@return string[]
function kiri.pick_open_multiple(mime_types) end

---@param mime_type string?
---@param suggested_name string?
---@return string?
function kiri.pick_create_document(mime_type, suggested_name) end
