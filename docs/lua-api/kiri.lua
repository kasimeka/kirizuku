---@meta

---@alias KiriCapability
---| "apps.read"
---| "appops"
---| "firewall"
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
---| "files.read"
---| "files.write"
---| "installer"
---| "mergesplits"
---| "wifi"
---| "logcat"
---| "quicktiles"
---| "shell"
---| "prefs"
---| "pins"
---| "switch"

---@alias UiTone "primary" | "tertiary" | "error"
---@alias CardTone "default" | "high" | "error"
---@alias UiTextStyle "display_small" | "headline_medium" | "title_medium" | "title_small" | "body_medium" | "body_small" | "label_medium" | "label_small"
---@alias ChipEmphasis "none" | "soft" | "warn" | "system" | "user" | "hidden"
---@alias LogLineTone "default" | "primary" | "tertiary" | "error" | "muted" | "crash"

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
---@field default_installed boolean?
---@field capabilities KiriCapability[]?
---@field hooks table<string, boolean>?

---@class KiriClickEvent
---@field type "click"
---@field id string

---@class KiriLongClickEvent
---@field type "long_click"
---@field id string

---@class KiriChangeEvent
---@field type "change"
---@field id string
---@field value string | boolean | number

---@class KiriRefreshEvent
---@field type "refresh"

---@class KiriDialogConfirmEvent
---@field type "dialog_confirm"
---@field id string
---@field value string?

---@class KiriDialogDismissEvent
---@field type "dialog_dismiss"
---@field id string

---@class KiriSheetDismissEvent
---@field type "sheet_dismiss"
---@field id string

---@class KiriTabEvent
---@field type "tab"
---@field id string
---@field value integer

---@class KiriBackEvent
---@field type "back"

--- Rows `offset` until `offset + limit` of a `ui.paged_list` came near the screen: answer with a `paged_list` whose
--- `items` are those rows, all `limit` of them unless the list ends before.
---@class KiriWindowEvent
---@field type "window"
---@field id string
---@field offset integer
---@field limit integer

---@alias KiriEvent
---| KiriClickEvent
---| KiriLongClickEvent
---| KiriChangeEvent
---| KiriRefreshEvent
---| KiriDialogConfirmEvent
---| KiriDialogDismissEvent
---| KiriSheetDismissEvent
---| KiriTabEvent
---| KiriBackEvent
---| KiriWindowEvent

---@class KiriChoiceOption
---@field value string
---@field label string

---@class KiriUnionInstance
---@field tag string

---@class KiriEnum<T>
---@field is fun(value: any): boolean
---@field values fun(): T[]

---@class KiriMachineSpec<S: KiriUnionInstance>
---@field states table
---@field initial fun(): S
---@field transition fun(state: S, event: KiriEvent): S?
---@field view fun(state: S): KiriUiNode
---@field is_supported? fun(): boolean
---@field is_active? fun(): boolean
---@field switch_is_on? fun(): boolean?
---@field switch_apply? fun(on: boolean): boolean?
---@field on_server_start? fun(info: { uid: integer, sdk: integer })

---@class KiriUiNode
---@field type string
---@field id string?
---@field [string] any

---@class UiPagedListProps
---@field id string One id per list shown (a folder's path, say): a new id starts at the top, a known one where it was.
---@field total integer Rows in the whole list.
---@field offset integer Rows before the first of `items`.
---@field items KiriUiNode[] At most 256 rows; the rest are asked for with `KiriWindowEvent`.

---@class UiErrorCardProps
---@field message string
---@field action_id string?
---@field action_label string?

---@class UiConfirmDialogProps
---@field id string
---@field title string
---@field message string
---@field confirm_label string
---@field dismiss_label string?
---@field content KiriUiNode?

---@class UiNameDialogProps
---@field id string
---@field title string
---@field label string
---@field initial string?

---@class UiProgressDialogProps
---@field id string
---@field title string
---@field fraction number?
---@field caption string?
---@field cancellable boolean? Cancelling sends a click on `<id>:cancel`.
---@field content KiriUiNode?

---@class UiDoneDialogProps
---@field id string
---@field title string
---@field message string?
---@field content KiriUiNode?

---@class UiTextProps
---@field text string
---@field monospace boolean?
---@field scrollable boolean?
---@field style UiTextStyle?
---@field muted boolean?
---@field max_lines integer?

---@class UiButtonProps
---@field id string
---@field label string
---@field quiet boolean?
---@field enabled boolean?

---@class UiSwitchProps
---@field id string
---@field label string
---@field supporting string?
---@field checked boolean
---@field enabled boolean?

---@class UiChoiceRowProps
---@field id string
---@field label string
---@field supporting string?
---@field selected boolean
---@field enabled boolean?

---@class UiChoiceGroupProps
---@field id string
---@field selected string
---@field options KiriChoiceOption[]

---@class UiDropdownProps : UiChoiceGroupProps
---@field label string?
---@field supporting string?
---@field enabled boolean?

---@class UiChipProps
---@field id string
---@field label string
---@field enabled boolean?

---@class UiFilterChipProps : UiChipProps
---@field selected boolean

---@class UiTextFieldProps
---@field id string
---@field value string
---@field label string?
---@field placeholder string?
---@field error string?
---@field single_line boolean?
---@field pill boolean?

---@class UiProgressProps
---@field fraction number?
---@field caption string?
---@field tone UiTone?
---@field height_dp integer?

---@class UiSparklineProps
---@field caption string
---@field detail string
---@field values number[]
---@field tone UiTone?

---@class UiSegmentedCardProps
---@field child KiriUiNode
---@field tone CardTone?
---@field selected boolean?
---@field dimmed boolean?
---@field on_click_id string?
---@field on_long_click_id string?

---@class UiSurfaceProps
---@field id string?
---@field value string?
---@field selected boolean?
---@field color_argb integer?
---@field content_color_argb integer?
---@field border_color_argb integer?
---@field border_width_dp integer?
---@field radius_dp integer?
---@field padding_dp integer?
---@field child KiriUiNode

---@class UiGridProps
---@field columns integer?
---@field spacing_dp integer?
---@field children KiriUiNode[]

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
---@field tone KiriEnum<UiTone> | { primary: "primary", tertiary: "tertiary", error: "error" }
---@field card_tone KiriEnum<CardTone> | { default: "default", high: "high", error: "error" }
---@field text_style KiriEnum<UiTextStyle> | { display_small: "display_small", headline_medium: "headline_medium", title_medium: "title_medium", title_small: "title_small", body_medium: "body_medium", body_small: "body_small", label_medium: "label_medium", label_small: "label_small" }
---@field chip_emphasis KiriEnum<ChipEmphasis> | { none: "none", soft: "soft", warn: "warn", system: "system", user: "user", hidden: "hidden" }
---@field log_tone KiriEnum<LogLineTone> | { default: "default", primary: "primary", tertiary: "tertiary", error: "error", muted: "muted", crash: "crash" }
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

--- A continuous list of any length, of which the extension holds only the rows near the screen.
---@param props UiPagedListProps
---@return KiriUiNode
function ui.paged_list(props) end

---@param props table
---@return KiriUiNode
function ui.column(props) end

---@param props table
---@return KiriUiNode
function ui.row(props) end

---@param props table
---@return KiriUiNode
function ui.flow_row(props) end

---@param props UiSegmentedCardProps
---@return KiriUiNode
function ui.segmented_card(props) end

---@param props table
---@return KiriUiNode
function ui.segmented_column(props) end

--- `thumbnail` takes that of a `files.read` entry; the row shows its `icon` until, or unless, there is a picture.
---@param props table
---@return KiriUiNode
function ui.list_item(props) end

---@param props table
---@return KiriUiNode
function ui.app_row(props) end

---@param props table
---@return KiriUiNode
function ui.section_header(props) end

---@param props table
---@return KiriUiNode
function ui.section_title(props) end

---@param props table
---@return KiriUiNode
function ui.note(props) end

---@param props UiTextProps
---@return KiriUiNode
function ui.text(props) end

---@param props UiButtonProps
---@return KiriUiNode
function ui.button(props) end

---@param props { id: string, icon: string, label: string, enabled?: boolean }
---@return KiriUiNode
function ui.icon_action(props) end

---@param props UiSwitchProps
---@return KiriUiNode
function ui.switch(props) end

---@param props UiChoiceRowProps
---@return KiriUiNode
function ui.choice_row(props) end

---@param props UiChoiceGroupProps
---@return KiriUiNode
function ui.segmented_choice(props) end

---@param props UiDropdownProps
---@return KiriUiNode
function ui.dropdown(props) end

---@param props UiFilterChipProps
---@return KiriUiNode
function ui.filter_chip(props) end

---@param props UiChipProps
---@return KiriUiNode
function ui.assist_chip(props) end

---@param props UiTextFieldProps
---@return KiriUiNode
function ui.text_field(props) end

--- Inline search box for sheets or embedded pickers without a top_bar.
--- For full screens and app lists, use `ui.top_bar({ search_id = ..., search_query = ..., search_hint = ... })` instead.
---@param props UiTextFieldProps
---@return KiriUiNode
function ui.search_field(props) end

---@param props { id: string, value: number, min: number, max: number, label?: string }
---@return KiriUiNode
function ui.slider(props) end

---@param props UiProgressProps
---@return KiriUiNode
function ui.progress(props) end

---@param props UiSparklineProps
---@return KiriUiNode
function ui.sparkline(props) end

---@param props UiGridProps
---@return KiriUiNode
function ui.grid(props) end

---@param props UiSurfaceProps
---@return KiriUiNode
function ui.surface(props) end

---@param props { argbs: integer[], height_dp?: integer, radius_dp?: integer }
---@return KiriUiNode
function ui.swatch_strip(props) end

---@param props { text: string, bg_argb?: integer, fg_argb?: integer, radius_dp?: integer, full_width?: boolean }
---@return KiriUiNode
function ui.badge(props) end

---@param props table
---@return KiriUiNode
function ui.code_log(props) end

---@param props { text: string }
---@return KiriUiNode
function ui.empty(props) end

---@param props { text?: string }
---@return KiriUiNode
function ui.loading(props) end

---@param props UiErrorCardProps
---@return KiriUiNode
function ui.error_card(props) end

---@param props table
---@return KiriUiNode
function ui.display_menu(props) end

---@param props UiConfirmDialogProps
---@return KiriUiNode
function ui.confirm_dialog(props) end

---@param props table
---@return KiriUiNode
function ui.alert_dialog(props) end

---@param props UiNameDialogProps
---@return KiriUiNode
function ui.name_dialog(props) end

---@param props UiProgressDialogProps
---@return KiriUiNode
function ui.progress_dialog(props) end

---@param props UiDoneDialogProps
---@return KiriUiNode
function ui.done_dialog(props) end

---@param props table
---@return KiriUiNode
function ui.cancel_dialog(props) end

---@param props table
---@return KiriUiNode
function ui.bottom_sheet(props) end

---@param props { items: { id: string, label: string }[] }
---@return KiriUiNode
function ui.breadcrumbs(props) end

---@param props { id: string, label: string, icon?: string, expanded?: boolean, items?: { id: string, label: string, icon?: string, enabled?: boolean }[] }
---@return KiriUiNode
function ui.fab_menu(props) end

---@param props { id: string, open?: boolean, title?: string, sections: { title?: string, items: { id: string, label: string, icon?: string, selected?: boolean, badge?: string }[] }[] }
---@return KiriUiNode
function ui.drawer(props) end

---@class KiriGlobal
---@field ui KiriUiNamespace
kiri = {}

---@param name string
---@param values string[]
---@return KiriEnum<string>
function kiri.enum(name, values) end

---@param name string
---@param variants table<string, string[]>
---@return table
function kiri.union(name, variants) end

---@generic R
---@param value KiriUnionInstance
---@param cases table<string, fun(variant: any): R>
---@return R
function kiri.match(value, cases) end

---@generic R
---@param enum_type KiriEnum<string>
---@param value string
---@param cases table<string, fun(member: string): R>
---@return R
function kiri.match_enum(enum_type, value, cases) end

---@generic S: KiriUnionInstance
---@param spec KiriMachineSpec<S>
---@return KiriExtension
function kiri.machine(spec) end

---@param fn fun()
function kiri.spawn(fn) end

---@param slice KiriCapability | "core" | "files_read" | "files_write"
---@param method string
---@param args table?
---@return any
function kiri.await(slice, method, args) end

---@param slice KiriCapability | "core" | "files_read" | "files_write"
---@param method string
---@param args table?
---@return any
function kiri.call(slice, method, args) end

---@param next_state table
function kiri.commit(next_state) end

---@return table
function kiri.state() end

---@param message string
function kiri.toast(message) end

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

---@param text string
---@param sensitive boolean?
---@return boolean
function kiri.clipboard_copy(text, sensitive) end

---@return string?
function kiri.clipboard_read() end

---@param uri string
---@return string?
function kiri.read_uri(uri) end

---@param uri string
---@param text string
---@return boolean
function kiri.write_uri(uri, text) end

---@param value any
---@return string
function kiri.json_encode(value) end

---@param text string
---@return table?
function kiri.json_decode(text) end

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
