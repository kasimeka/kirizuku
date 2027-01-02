---@meta

---@alias KiriCapability
---| "apps.read"
---| "access.log"
---| "trial"
---| "apps.manage"
---| "apps.manage_kirizuku"
---| "storage"
---| "gallery"
---| "clipboard.read"
---| "appops"
---| "firewall"
---| "firewall.root"
---| "network.hold"
---| "display"
---| "rotation"
---| "forcedark"
---| "ringer"
---| "power.actions"
---| "power.thermal"
---| "power.control"
---| "device.info"
---| "monet"
---| "accessibility"
---| "accessibility.any_read"
---| "accessibility.any_write"
---| "activities"
---| "files.read"
---| "files.write"
---| "files.root"
---| "files.profiles"
---| "profiles.manage"
---| "profiles.crossing"
---| "installer"
---| "mergesplits"
---| "wifi"
---| "logcat"
---| "quicktiles"
---| "shell"
---| "prefs"
---| "pins"
---| "screenshot"
---| "screenshot.secure"
---| "server.events"
---| "settings"
---| "settings.any_read"
---| "settings.any_write"
---| "shortcuts"
---| "foreground"
---| "foreground.any"
---| "auth"
---| "lockdown"
---| "notifications"
---| "switch"
---| "app"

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
---@field translations table<string, KiriManifestText>? By language tag, such as `zh-Hans`. The name and description above count as English.
---@field icon string?
---@field api 6
---@field repo string? The GitHub repository that updates come from, as `owner/name`. Without it the extension gets none.
---@field min_sdk integer?
---@field entry string?
---@field has_ui boolean?
---@field default_installed boolean?
---@field capabilities KiriCapability[]?
---@field hooks KiriHooks?
---@field introduction string[]? For one that comes with kirizuku: up to 8 short lines on what it does. It is off until the user has seen them, once after the update that brings it, and turns it on.
---@field channels KiriManifestChannel[]? Up to 8. Needs the capability `notifications`.
---@field app KiriManifestApp? Needs the capability `app`.
---@field watch_apps string[]? The package names, up to 64, that the capability `foreground` is for. The user sees them before installing.
---@field settings table<string, KiriListedUse>? The Android settings, up to 64, that the capability `settings` is for, as `["system/screen_off_timeout"] = "change"`. The user sees them before installing.
---@field accessibility table<string, KiriListedUse>? The accessibility services, up to 64, that the capability `accessibility` is for, as `["com.example/com.example.Service"] = "read"`. The user sees them before installing.

--- `change` reads it too.
---@alias KiriListedUse "read" | "change"

--- Which hooks the extension has. One that is not named here is never run.
---@class KiriHooks
---@field is_supported boolean?
---@field is_active boolean?
---@field switch boolean? Has `switch_is_on` and `switch_apply`.
---@field on_shortcut boolean?
---@field on_app_changed boolean?
---@field on_setting_changed boolean?
---@field on_first_access boolean?
---@field on_notification_action boolean?
---@field on_server_changed KiriServerEvent[]? The events that run it. Needs the capability `server.events`.

---@class KiriManifestText
---@field name string?
---@field description string?
---@field introduction string[]?
---@field channels table<string, string>? The names of the notification channels, by id.

--- A kind of notification, which the user can switch off in Android's settings by itself.
---@class KiriManifestChannel
---@field id string
---@field name string
---@field urgency ("high" | "normal" | "low")? `high` comes up over the screen. `normal` when left out.

--- What the extension is outside kirizuku: a small app with this name and icon, once the user agrees to `kiri.app.add`.
--- Every name here is shown with "kiri " before it: "Files" is "kiri Files". None can be kirizuku's own.
---@class KiriManifestApp
---@field name string At most 30 characters.
---@field icon string? A Material icon, drawn on the user's system colour. The manifest's own by default.
---@field launcher boolean? Whether it is among the user's apps. True by default; `opens` works either way.
---@field opens KiriFileHandler[]?

--- One entry in Android's "open with" list.
---@class KiriFileHandler
---@field label string At most 30 characters.
---@field mime_types string[] Such as `image/*`.
---@field extensions string[]? File endings such as `apk`. They decide for `*/*` and `application/octet-stream`, which say nothing about the file.
---@field actions KiriOpenAction[]? `{ "view" }` by default.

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

--- The screen came back to the front, or something changed that it did not do itself: a hook of the extension ran, a
--- button of its notification deleted a file, or the Shizuku service started or stopped. Read again what it shows.
---@class KiriResumeEvent
---@field type "resume"

--- Rows `offset` until `offset + limit` of a `ui.paged_list` came near the screen: answer with a `paged_list` whose
--- `items` are those rows, all `limit` of them unless the list ends before.
---@class KiriWindowEvent
---@field type "window"
---@field id string
---@field offset integer
---@field limit integer

--- An app in a `ui.app_list`, once the user has tapped, switched or picked it.
---@class KiriAppListRow : KiriApp
---@field label string
---@field installed boolean

--- A tap on a row of a `ui.app_list` that is `clickable`. `id` is the list's, as in the two events below.
---@class KiriAppClickEvent
---@field type "app_click"
---@field id string
---@field app KiriAppListRow

--- The user wants the app in `state`. The row follows once the list's `apps` say so.
---@class KiriAppSwitchEvent
---@field type "app_switch"
---@field id string
---@field app KiriAppListRow
---@field state string

--- One of the list's `actions` for one app, from its row, or for all that the user picked.
---@class KiriAppActionEvent
---@field type "app_action"
---@field id string
---@field action string
---@field apps KiriAppListRow[]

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
---| KiriResumeEvent
---| KiriAppClickEvent
---| KiriAppSwitchEvent
---| KiriAppActionEvent

---@class KiriChoiceOption
---@field value string
---@field label string

---@class KiriUnionInstance
---@field tag string

---@class KiriEnum<T>
---@field is fun(value: any): boolean
---@field values fun(): T[]

---@class KiriMachineSpec<S>
---@field states table
---@field initial fun(): S
---@field transition fun(state: S, event: KiriEvent): S?
---@field view fun(state: S): KiriUiNode
---@field is_supported? fun(): boolean
---@field is_active? fun(): boolean
---@field switch_is_on? fun(): boolean?
---@field switch_apply? fun(on: boolean): boolean?
---@field on_server_changed? fun(change: KiriServerChange)
---@field on_shortcut? fun(press: KiriShortcutPress)
---@field on_app_changed? fun(change: KiriAppChange)
---@field on_setting_changed? fun(change: KiriSettingChange)
---@field on_first_access? fun(news: { uses: KiriAccessUse[] })
---@field on_notification_action? fun(acted: KiriNotificationActed)

---@class KiriUiNode
---@field type string
---@field id string?
---@field [string] any

---@class UiRowsProps
---@field id string One id per list shown (a folder's path, say): a new id starts at the top, a known one where it was.
---@field count integer
---@field row fun(index: integer): KiriUiNode Makes the row number `index`, from 1, when it comes near the screen.
---@field head KiriUiNode[]? What scrolls with the rows above them, such as a note or a `ui.empty`.
---@field spacing_dp integer? 12 if left out.

---@class UiPagedListProps
---@field id string One id per list shown (a folder's path, say): a new id starts at the top, a known one where it was.
---@field total integer Rows in the whole list.
---@field offset integer Rows before the first of `items`.
---@field items KiriUiNode[] At most 256 rows; the rest are asked for with `KiriWindowEvent`.
---@field spacing_dp integer? Left out, the rows reach the edges of the screen and touch each other.

---@class UiAppListState
---@field id string
---@field label string Its name in the filter, and at the end of the row when there is no switch.

---@class UiAppListApp : KiriApp
---@field state string? The id of one of the list's states. The first of them by default.
---@field chips string[]? Up to 3 texts of up to 24 characters that tell the user more about the app. They are drawn and nothing else: no filter, search or event has them.

---@class UiAppListAction
---@field id string
---@field label string
---@field icon string?
---@field uninstalled boolean? For uninstalled apps, such as Restore. An action is for installed ones by default.
---@field on_row boolean? Also a button on each row that it is for.

---@class UiAppListProps
---@field id string At most 64 characters. The user's filter, sorting and search belong to it.
---@field states UiAppListState[]? Up to 16. The first is that of every app that `apps` does not name.
---@field switch boolean? A switch on each row, for a list with exactly two states: off, then on.
---@field apps UiAppListApp[]? Up to 8192. Only those that are not in the first state or have chips.
---@field actions UiAppListAction[]? Up to 6, for the apps that the user picks with a long press.
---@field uninstalled boolean? Adds the apps that are gone for a user but still on the phone. They start out hidden.
---@field clickable boolean? Whether a tap on a row sends `KiriAppClickEvent`. It flips the switch otherwise, if there is one.
---@field enabled boolean? When false, nothing in the list can be changed.
---@field loading boolean? While the extension does not know the states yet.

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
---@field confirm_label string?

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

---@class UiSearchFieldProps
---@field id string
---@field query string?
---@field hint string?
---@field watch_open boolean? Whether opening and closing it sends events.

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
---@field on_server_changed? fun(change: KiriServerChange)
---@field on_shortcut? fun(press: KiriShortcutPress)
---@field on_app_changed? fun(change: KiriAppChange)
---@field on_setting_changed? fun(change: KiriSettingChange)
---@field on_first_access? fun(news: { uses: KiriAccessUse[] })
---@field on_notification_action? fun(acted: KiriNotificationActed)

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

--- `navigation` is the button before the title: `"back"` by default, `"drawer"` to open the screen's drawer, or
--- `"none"`.
---@param props table
---@return KiriUiNode
function ui.top_bar(props) end

---@param props table
---@return KiriUiNode
function ui.selection_top_bar(props) end

---@param props table
---@return KiriUiNode
function ui.tabs(props) end

--- Up to 256 `items`, all of which are made each time the screen is drawn. `ui.rows` is for more.
---@param props table
---@return KiriUiNode
function ui.list(props) end

--- A list of any length, of which only the rows near the screen are made.
---@param props UiRowsProps
---@return KiriUiNode
function ui.rows(props) end

--- A list whose rows the extension has to ask for as well, such as the pages of `kiri.files.list`.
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

--- `thumbnail` takes what a picture's `source` in `ui.image_viewer` does; the row shows its `icon` until, or unless, there is a picture.
---@param props table
---@return KiriUiNode
function ui.list_item(props) end

---@param props table
---@return KiriUiNode
function ui.app_row(props) end

--- Every app of every user, which kirizuku loads, filters, sorts and lets the user search, pin and pick. The extension
--- hears only of the apps that the user touches. For a screen's `body` or a tab's `content`, alone or in a column: the
--- buttons for filter and sorting are in the screen's top bar, which gives way to the `actions` while apps are picked.
---@param props UiAppListProps
---@return KiriUiNode
function ui.app_list(props) end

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
---@param props UiSearchFieldProps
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

--- A log that the app draws by itself as it grows: the extension neither reads its lines nor is woken by them.
--- `query` leaves only the lines that contain it.
---@param props { source: "logcat.capture", query?: string, empty_text?: string, jump_to_crash_label?: string }
---@return KiriUiNode
function ui.live_log(props) end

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

--- Stays below what scrolls, for the screen's main actions: the `bottom_bar` of a `ui.screen`. `buttons` are up to three
--- `ui.button`s, side by side, and `child` stands above them.
---@param props { buttons: KiriUiNode[], child?: KiriUiNode }
---@return KiriUiNode
function ui.bottom_bar(props) end

--- Pictures over the whole screen, to swipe between and zoom: the `viewer` of a `ui.screen`. A `source` is the `thumbnail` of
--- a `files.read` entry that is an image, the `uri` of a private screenshot, or that of a file the user picked. `index`
--- counts from 1. Swiping sends a "change" with the new index, and closing a "click" on `<id>:close`.
---@param props { id: string, pictures: { source: string, title?: string }[], index?: integer, actions?: { id: string, label: string, icon?: string, enabled?: boolean }[] }
---@return KiriUiNode
function ui.image_viewer(props) end

---@param props { items: { id: string, label: string }[] }
---@return KiriUiNode
function ui.breadcrumbs(props) end

---@param props { id: string, label: string, icon?: string, expanded?: boolean, items?: { id: string, label: string, icon?: string, enabled?: boolean }[] }
---@return KiriUiNode
function ui.fab_menu(props) end

---@param props { id: string, open?: boolean, title?: string, sections: { title?: string, items: { id: string, label: string, icon?: string, selected?: boolean, badge?: string, action?: { id: string, label: string, icon: string, enabled?: boolean } }[] }[] }
---@return KiriUiNode
function ui.drawer(props) end

---@alias KiriIntentExtraType "string" | "int" | "long" | "float" | "double" | "boolean"
---@alias KiriOpenAction "view" | "share" | "install"
---@alias KiriExtensionAppState "absent" | "outdated" | "installed"
---@alias KiriIntentTargetKind "activity" | "broadcast"
---@alias KiriAppOpMode "default" | "allow" | "ignore" | "deny"
---@alias KiriDisplayOverride "size" | "density" | "min_refresh" | "max_refresh"
---@alias KiriArchiveFormat "zip" | "tar" | "tar_gz"
---@alias KiriConflictAction "skip" | "replace" | "keep_both" | "merge"
---@alias KiriConflictScope "this_item" | "apply_all"
---@alias KiriFileOperation "copy" | "move" | "delete" | "archive" | "extract" | "save"
---@alias KiriSortOrder "ascending" | "descending"
---@alias KiriFileSort "name" | "modified" | "size" | "extension"
---@alias KiriInstallLocation "auto" | "internal" | "shared"
---@alias KiriMonetStyle "TONAL_SPOT" | "VIBRANT" | "EXPRESSIVE" | "SPRITZ" | "RAINBOW" | "FRUIT_SALAD" | "CONTENT" | "MONOCHROMATIC" | "FIDELITY"
--- `soft` restarts Android and not the phone, and needs a server that runs as root.
---@alias KiriRebootMode "normal" | "recovery" | "bootloader" | "soft"
---@alias KiriRotationMode "off" | "auto" | "portrait" | "landscape"
--- A button alone counts as it comes up within half a second, with no other pressed meanwhile; two together as the second
--- goes down.
---@alias KiriAppChangeEvent "changed" | "grace_ended" | "grace_skipped"
---@alias KiriShortcutEvent "power" | "volume_up" | "volume_down" | "power_volume_down" | "volume_up_down"
---@alias KiriPowerMode "saver" | "balanced" | "performance" | "fixed"
---@alias KiriWifiSecurity "open" | "owe" | "wep" | "wpa2" | "wpa3"

---@alias KiriErrorCode
---| "denied" The user said no, or the value is not this extension's to use.
---| "unavailable" Something it needs is not there, mostly a running Shizuku.
---| "unsupported" This device, this app or this file cannot do it.
---| "invalid" An argument is missing or wrong.
---| "not_found"
---| "exists"
---| "too_large"
---| "busy" The limit of what runs at once is reached, or the thing is in use.
---| "in_use" Another extension holds it.
---| "failed" It was tried and did not work.

---@class KiriError
---@field code KiriErrorCode
---@field message string In English, for people.
---@field holder string? The name of the extension that holds it, with `in_use`.

---@class KiriErr
---@field ok false
---@field error KiriError

---@class KiriOk<T>
---@field ok true
---@field value T

--- Rows `offset` until `offset + #items` of a list of `total`.
---@class KiriPage<T>
---@field items T[]
---@field offset integer
---@field total integer

---@class KiriPageArgs
---@field offset integer? How many rows to skip.
---@field limit integer? At most 1024, which is also the default.

---@class KiriApp
---@field package_name string
---@field user_id integer

---@class KiriAppArgs
---@field package_name string
---@field user_id integer? The user of this app when left out.

---@class KiriPackageArgs
---@field package_name string

---@class KiriEnabledArgs
---@field enabled boolean

---@class KiriJobStarted
---@field job integer

---@class KiriJobArgs
---@field job integer

---@class KiriJobCancelled
---@field state "cancelled"

---@class KiriJobFailed
---@field state "failed"
---@field message string

---@class KiriAccessibilityService
---@field id string Such as `com.example/com.example.Service`.
---@field label string
---@field app_label string
---@field package_name string

---@class KiriAccessibilityServiceState : KiriAccessibilityService
---@field enabled boolean

---@class KiriAccessibilityKeepOnArgs
---@field services string[] Up to 64.
---@field on_boot boolean? Also after the phone restarts. True by default.

---@class KiriAccessibilityKeepAnyOnArgs
---@field services string[]? Up to 64; without it every service that is on now, and those that this extension turns on later.
---@field on_boot boolean? Also after the phone restarts. True by default.

---@class KiriAccessibilityKeptOn
---@field keeping boolean Whether this extension keeps any service on.
---@field on_boot boolean
---@field services string[] The ones it keeps on, of those whose state it may read.

---@class KiriAccessibilitySetEnabledArgs
---@field id string
---@field enabled boolean

---@class KiriActivitiesApp : KiriApp
---@field own_user boolean
---@field user_name string
---@field user_state "running" | "paused" | "stopped"
---@field label string
---@field activity_count integer

---@class KiriActivity
---@field package_name string
---@field name string
---@field label string?
---@field title string
---@field short_name string
---@field exported boolean
---@field launcher boolean

---@class KiriActivityListArgs : KiriPageArgs
---@field package_name string
---@field user_id integer? The user of this app when left out.

---@class KiriFavoriteActivity
---@field package_name string
---@field name string
---@field title string

---@class KiriToggleFavoriteArgs
---@field package_name string
---@field name string
---@field title string?

---@class KiriRemoveFavoriteArgs
---@field package_name string
---@field name string

---@class KiriIntentFlag
---@field value integer
---@field label string

---@class KiriIntentExtra
---@field key string
---@field type KiriIntentExtraType
---@field value string As text, whatever the type.

--- At least one of `action`, `data`, `component` and `package_name` is needed.
---@class KiriIntent
---@field action string?
---@field data string?
---@field type string? The MIME type.
---@field package_name string?
---@field component string?
---@field categories string?
---@field flags integer[]?
---@field extras KiriIntentExtra[]?

---@class KiriParseUriArgs
---@field uri string An `intent:` URI.

---@class KiriIntentArgs
---@field intent KiriIntent

---@class KiriIntentTargetsArgs
---@field intent KiriIntent
---@field kind KiriIntentTargetKind

---@class KiriIntentTarget
---@field label string
---@field package_name string

---@class KiriActivityLaunchArgs : KiriAppArgs
---@field name string

---@class KiriApkSplit
---@field name string
---@field size integer
---@field base boolean
---@field matches_device boolean

---@class KiriApkBundle
---@field bundle string Names the open bundle in `merge`; the newest four stay open.
---@field file_name string
---@field suggested_output string
---@field device_defaults string[] The splits this device needs.
---@field splits KiriApkSplit[]

---@class KiriApkOpenArgs
---@field uri string From `kiri.pick_open_document`.

---@class KiriApkMergeArgs
---@field bundle string
---@field entries string[] Names of splits.
---@field target_uri string From `kiri.pick_create_document`.

---@class KiriApkMergeRunning
---@field state "running"
---@field stage "extracting" | "merging" | "signing"

---@class KiriApkMergeDone
---@field state "done"
---@field size integer

---@alias KiriApkMergeJob KiriApkMergeRunning | KiriApkMergeDone | KiriJobFailed | KiriJobCancelled

---@class KiriAppLogEntry
---@field id string
---@field at integer Milliseconds since 1970.
---@field time string
---@field level "error" | "info"
---@field event string
---@field line string

---@class KiriAppLogJsonArgs
---@field id string

---@class KiriAppLogExport
---@field file_name string

---@class KiriAppOpModesArgs
---@field op string The name of an app op, such as `CAMERA`.
---@field apps KiriAppArgs[] At most 4096.

---@class KiriAppOpApp : KiriApp
---@field mode KiriAppOpMode

---@class KiriAppOpDeniedArgs : KiriPageArgs
---@field op string

---@class KiriAppOpSetModeArgs : KiriAppArgs
---@field op string
---@field mode KiriAppOpMode

---@class KiriAppOpSetModesArgs
---@field op string
---@field mode KiriAppOpMode
---@field apps KiriAppArgs[] At most 64, which take one command together.

---@class KiriAppOpSetBlockedArgs : KiriAppArgs
---@field op string
---@field blocked boolean

---@class KiriInstalledApp : KiriApp
---@field own_user boolean
---@field user_name string? Missing in kirizuku before 3.1.1.
---@field label string
---@field system boolean
---@field disabled boolean
---@field has_launcher boolean

---@class KiriAppCopy : KiriInstalledApp
---@field user_name string
---@field suspended boolean
---@field removed boolean Uninstalled with its data kept.
---@field first_install_time integer
---@field last_update_time integer

--- `suspend` leaves the icon, greyed out; `disable` takes it away too.
---@alias KiriFreezeHow "suspend" | "disable"

--- From the least to the most limited. Android itself gives `exempted`, which cannot be set.
---@alias KiriBackgroundLimit "exempted" | "active" | "working_set" | "frequent" | "rare" | "restricted" | "never"

---@class KiriAppBackground : KiriApp
---@field limit KiriBackgroundLimit? Absent when Android does not say.
---@field battery_exempt boolean Whether battery optimisation leaves it alone. One answer for the app in every user.

---@class KiriAppsArgs
---@field apps KiriAppArgs[] Up to 1024.

---@class KiriFreezeArgs : KiriAppsArgs
---@field frozen boolean
---@field how KiriFreezeHow? To freeze: `suspend` by default. Unfreezing undoes both.

---@class KiriBackgroundLimitArgs : KiriAppsArgs
---@field limit KiriBackgroundLimit

---@class KiriBatteryExemptArgs : KiriAppsArgs
---@field exempt boolean

---@class KiriUninstallArgs : KiriAppsArgs
---@field keep_data boolean?

--- What came of a call for several apps, as Android has it afterwards.
---@class KiriAppsChanged
---@field done KiriApp[]
---@field failed KiriApp[]

---@class KiriLaunchableApp
---@field package_name string
---@field label string
---@field also_in integer[] Ids of the other users that have it.

---@class KiriAutostartStatus
---@field op string The app op that `kiri.appops` sets to block one app.
---@field gate_on boolean
---@field blocked_count integer? Absent without Shizuku.

---@class KiriBattery
---@field level integer?
---@field charging boolean
---@field status ("charging" | "discharging" | "full" | "not_charging")?
---@field health ("good" | "overheat" | "dead" | "over_voltage" | "cold" | "failure")?
---@field plug ("ac" | "usb" | "wireless")?
---@field temperature_c number?
---@field voltage_mv integer?
---@field current_ua integer?
---@field current_average_ua integer?
---@field charge_uah integer?
---@field technology string?
---@field charging_current_max_ma integer?
---@field charging_voltage_max_mv integer?

---@class KiriSamsungBattery
---@field bsoh_percent integer?
---@field asoc_percent integer?
---@field cycles number?
---@field first_use string?
---@field temperature_max_c number?
---@field current_max_ma integer?

---@class KiriBatteryUsage
---@field screen_on string?
---@field on_battery string?
---@field screen_off string?
---@field doze string?

---@class KiriDrain
---@field component string
---@field mah number

---@class KiriBatteryCapacity
---@field estimated_mah integer?
---@field learned_mah integer?
---@field learned_min_mah integer?
---@field learned_max_mah integer?
---@field rated_mah integer?
---@field typical_mah integer?

---@class KiriBatterySample
---@field level integer?
---@field temperature_c number?

---@class KiriSystemInfo
---@field model string
---@field android string
---@field sdk integer
---@field kernel string
---@field abi string
---@field cpu_cores integer
---@field uptime_ms integer
---@field memory_used_mb integer?
---@field memory_total_mb integer?
---@field storage_free_mb integer?
---@field storage_total_mb integer?

---@class KiriThermalZone
---@field name string
---@field temperature_c number

---@class KiriProcess
---@field name string
---@field percent number

---@class KiriCpu
---@field load number[]
---@field processes KiriProcess[]

---@class KiriShizukuInfo
---@field running boolean
---@field uid integer?
---@field start_method string
---@field transport string
---@field watchdog boolean
---@field app_in_front string? The app that signals are hidden from right now.
---@field hiding_held string[]

---@class KiriDeviceSnapshot
---@field battery KiriBattery
---@field samsung KiriSamsungBattery?
---@field usage KiriBatteryUsage?
---@field drain KiriDrain[]
---@field capacity KiriBatteryCapacity?
---@field history KiriBatterySample[] Oldest first.
---@field system KiriSystemInfo
---@field thermal KiriThermalZone[]
---@field thermal_total integer
---@field cpu KiriCpu
---@field shizuku KiriShizukuInfo

---@class KiriDisplaySize
---@field width integer
---@field height integer

---@class KiriDisplayStatus
---@field size KiriDisplaySize?
---@field density integer?
---@field min_refresh_hz number?
---@field max_refresh_hz number?
---@field refresh_rates number[]

---@class KiriDensityArgs
---@field density integer

---@class KiriRefreshArgs
---@field hz integer

---@class KiriDisplayResetArgs
---@field override KiriDisplayOverride

---@class KiriFilesStatus
---@field access "privileged" | "local" `privileged` reads what Shizuku can, `local` only what the app itself can.

---@class KiriSystemPartitions
---@field writable boolean
---@field root boolean Whether Shizuku runs as root, without which nothing can be changed.

---@class KiriSystemWritableArgs
---@field writable boolean

---@class KiriStorage
---@field path string
---@field label string? None for a work profile without a name.
---@field kind "internal" | "app_data" | "app_obb" | "tmp" | "system" | "root" | "profile" `profile` is a work profile's storage, for an extension with `files.profiles`.
---@field user_id integer? The profile's.
---@field paused boolean? Whether the profile is paused, and its files cannot be reached.

---@class KiriFolderArgs
---@field path string
---@field sort KiriFileSort?
---@field order KiriSortOrder?
---@field show_hidden boolean?
---@field offset integer?
---@field limit integer?

---@class KiriFileListArgs : KiriFolderArgs
---@field refresh boolean? Read the folder again instead of the listing kept from the last page.

---@class KiriFileEntry
---@field name string
---@field raw_hex string The bytes of the name, for one that is not UTF-8.
---@field ext string
---@field directory boolean
---@field entry_kind "regular_file" | "directory" | "symlink" | "socket" | "fifo" | "block_device" | "char_device" | "unknown"
---@field mode integer
---@field mode_octal string
---@field mode_symbolic string
---@field uid integer
---@field gid integer
---@field size integer
---@field modified integer Milliseconds since 1970.
---@field symlink_target string?
---@field selinux string?
---@field is_archive boolean
---@field mime string
---@field kind "folder" | "image" | "video" | "audio" | "archive" | "package" | "document" | "code" | "font" | "other"
---@field icon string
---@field thumbnail string? For `ui.list_item`.
---@field detail string Size and date, for people.

---@class KiriFilePage : KiriPage<KiriFileEntry>
---@field truncated boolean The folder has more entries than the app reads.

---@class KiriSearchArgs
---@field path string The folder to search, with every folder in it.
---@field query string Part of the name to find; upper and lower case are the same.
---@field show_hidden boolean?

---@class KiriSearchStarted
---@field search integer For `kiri.files.found`. The extension's next search ends this one.

---@class KiriSearchIdArgs
---@field search integer

---@class KiriFoundArgs : KiriPageArgs
---@field search integer

---@class KiriFoundFile : KiriFileEntry
---@field folder string The folder it lies in.

---@class KiriFoundPage<T> : KiriPage<T>
---@field state "running" | "done" | "failed" While it is `running`, `total` grows and what was found keeps its place.
---@field truncated boolean? Once `done`: there is more than the 10000 files that a search gives.
---@field message string? Once `failed`: why.

---@class KiriPathArgs
---@field path string

---@class KiriTextPreview
---@field kind "text"
---@field text string
---@field truncated boolean

---@class KiriBinaryPreview
---@field kind "binary"

---@class KiriPreviewArgs : KiriPathArgs
---@field as_text boolean? Show as text even what is none.

---@class KiriArchiveEntriesArgs : KiriPageArgs
---@field path string

---@class KiriArchivePage : KiriPage<KiriArchiveEntry>
---@field format "zip" | "apks" | "xapk" | "tar" | "tar_gz" What the file turned out to be, whatever its name says.

---@class KiriArchiveEntry
---@field path string
---@field directory boolean
---@field size integer
---@field modified integer

---@class KiriOpenWithArgs
---@field path string
---@field name string?
---@field chooser boolean? Let the user pick the app.
---@field mime_type string? Open it as a file of this kind, like `text/plain` or `image/*`, whatever its name says.

---@class KiriShareFilesArgs
---@field paths string[]

---@class KiriCanInstallArgs
---@field name string

---@class KiriInstallFilesArgs
---@field paths string[]

---@class KiriRenameArgs
---@field from string
---@field to string

---@class KiriChmodArgs
---@field path string
---@field mode integer

---@class KiriChownArgs
---@field path string
---@field uid integer
---@field gid integer

---@class KiriWriteTextArgs
---@field path string
---@field text string At most 2 MiB.

---@class KiriTransferRequest
---@field op "copy" | "move"
---@field paths string[]
---@field target string The folder to put them in.

---@class KiriDeleteRequest
---@field op "delete"
---@field paths string[]

---@class KiriArchiveRequest
---@field op "archive"
---@field paths string[]
---@field target string The archive to make.
---@field format KiriArchiveFormat

---@class KiriExtractRequest
---@field op "extract"
---@field path string
---@field target string The folder to put its files in.

---@class KiriIncomingFile
---@field uri string From `kiri.app.opened`, or picked by the user.
---@field name string What to call it.

--- Saves files that another app handed over in the folder `target`.
---@class KiriSaveRequest
---@field op "save"
---@field files KiriIncomingFile[]
---@field target string

---@alias KiriFileJobRequest KiriTransferRequest | KiriDeleteRequest | KiriArchiveRequest | KiriExtractRequest | KiriSaveRequest

---@class KiriFileJobRunning
---@field state "running"
---@field op KiriFileOperation
---@field done_count integer
---@field total_count integer
---@field bytes_done integer
---@field current_name string

--- The job waits for `kiri.files.resolve`.
---@class KiriFileJobConflict
---@field state "conflict"
---@field op KiriFileOperation
---@field source string
---@field target string
---@field kind "file_on_file" | "dir_on_dir" | "file_on_dir" | "dir_on_file"
---@field can_merge boolean

---@class KiriFileJobDone
---@field state "done"
---@field op KiriFileOperation
---@field changed_count integer
---@field skipped_count integer

---@class KiriFileJobCancelled
---@field state "cancelled"
---@field op KiriFileOperation
---@field changed_count integer
---@field skipped_count integer

---@class KiriFileJobFailed
---@field state "failed"
---@field op KiriFileOperation
---@field message string

---@alias KiriFileJob KiriFileJobRunning | KiriFileJobConflict | KiriFileJobDone | KiriFileJobCancelled | KiriFileJobFailed

---@class KiriResolveArgs
---@field job integer
---@field action KiriConflictAction
---@field scope KiriConflictScope? `this_item` when left out.

---@class KiriFirewallStatus
---@field supported boolean
---@field mobile_only_supported boolean
---@field gate_on boolean Whether the rules are put back after a restart.
---@field chain_on boolean? Whether Android enforces them right now; absent when unknown.
---@field blocked_count integer
---@field wifi_supported boolean Whether `set_wifi_blocked` works now, as Shizuku runs as root.
---@field rules_restored boolean Whether every rule is back in force since Shizuku started. `on_server_changed` runs for `started` once this is known.

---@class KiriFirewallRule : KiriApp
---@field blocked boolean
---@field mobile_only boolean Blocked on mobile data only.
---@field wifi_blocked boolean Blocked on Wi-Fi.

---@class KiriFirewallSetBlockedArgs : KiriAppArgs
---@field blocked boolean

---@class KiriFirewallSetMobileOnlyArgs : KiriAppArgs
---@field mobile_only boolean

---@class KiriNetworkHoldStatus
---@field supported boolean Whether `set` works now: Shizuku runs, and can start offline.
---@field is_set boolean Whether this extension has a hold.
---@field waiting boolean Whether the phone is offline now and waits for this extension.

---@class KiriWorkProfile
---@field user_id integer
---@field name string?
---@field paused boolean Whether its apps are switched off.
---@field can_pause boolean Not on Android 11.
---@field owner string? The package name of the app that manages it, such as Island. Without one, `delete` works.
---@field blocks_debugging boolean Whether its owner keeps ADB out. Then only `pick_files`, `pick_photos`, `links_to_work` and `set_paused` work.

---@class KiriProfileArgs
---@field user_id integer

---@class KiriProfileCreateArgs
---@field name string Up to 50 characters.

---@class KiriProfileCreated
---@field user_id integer

---@class KiriProfilePausedArgs : KiriProfileArgs
---@field paused boolean

---@class KiriProfileAppArgs : KiriProfileArgs
---@field package_name string

---@class KiriProfileCrossing : KiriProfileArgs
---@field kind "pick_files" | "pick_photos" | "share_to_personal" | "links_to_personal" | "links_to_work"

---@class KiriProfileCrossingArgs : KiriProfileArgs
---@field kind "pick_files" | "pick_photos" | "share_to_personal" | "links_to_personal" | "links_to_work"
---@field allowed boolean

---@class KiriProfileReach
---@field apps KiriConnectableApp[] Apps with a copy on both sides that ask to be connected.
---@field shared_accounts KiriPhoneAccount[]? Accounts with the same name and type on both sides. Nil when they cannot be read.
---@field directory_search boolean? Whether personal apps can search the directory of the work account's organization. Nil when it cannot be read.

---@class KiriConnectableApp
---@field package_name string
---@field connected boolean Whether either copy may act on the other side.

---@class KiriPhoneAccount
---@field name string
---@field type string The account type, such as `com.google`.

---@class KiriProfileConnectedArgs : KiriProfileArgs
---@field package_name string
---@field connected boolean

---@class KiriProfileDirectorySearchArgs : KiriProfileArgs
---@field allowed boolean

---@class KiriForceDarkStatus
---@field enabled boolean
---@field applied boolean
---@field has_work boolean
---@field shizuku_running boolean
---@field apps string[] Packages that are forced dark.

---@class KiriSetForcedArgs
---@field package_name string
---@field forced boolean
---@field restart boolean? Restart the app so that it shows.

---@class KiriInstallUserCurrent
---@field kind "current"

---@class KiriInstallUserAll
---@field kind "all"

---@class KiriInstallUserOne
---@field kind "one"
---@field id integer

---@alias KiriInstallUser KiriInstallUserCurrent | KiriInstallUserAll | KiriInstallUserOne

---@class KiriInstallOptions
---@field replace boolean?
---@field grant_all boolean?
---@field allow_test boolean?
---@field keep_running boolean?
---@field skip_verification boolean?
---@field bypass_low_target_sdk boolean?
---@field instant boolean?
---@field rollback boolean?
---@field ignore_dexopt_profile boolean?
---@field user KiriInstallUser?
---@field location KiriInstallLocation?
---@field dexopt_filter string?
---@field installer_package string?
---@field referrer string? Not saved.

---@class KiriSavedInstallOptions : KiriInstallOptions
---@field sdk integer The Android version of this device.

---@class KiriInstallUserChoice
---@field user KiriInstallUser
---@field name string?

---@class KiriPackageFile
---@field path string
---@field name string

---@class KiriPackageFiles
---@field packages KiriPackageFile[]
---@field unread string[] Names of files that could not be read.

---@class KiriStageArgs
---@field uris string[] From `kiri.pick_open_multiple`.

---@class KiriInstalledVersion
---@field version_name string?
---@field version_code integer?

---@class KiriPackageDetails
---@field title string
---@field label string?
---@field package_name string
---@field version_name string?
---@field version_code integer
---@field target_sdk integer
---@field android_name string?
---@field permissions string[]
---@field installed KiriInstalledVersion?

---@class KiriInstallArgs
---@field packages KiriPackageFile[] At most 256.
---@field options KiriInstallOptions? The saved ones when left out.

---@class KiriInstallSucceeded
---@field state "installed"
---@field can_open boolean
---@field path string
---@field name string
---@field package_name string?
---@field flags string[]
---@field output string

---@class KiriInstallFailed
---@field state "failed"
---@field message string
---@field path string
---@field name string
---@field package_name string?
---@field flags string[]
---@field output string

---@class KiriInstallJob
---@field state "running" | "done" | "cancelled"
---@field results (KiriInstallSucceeded | KiriInstallFailed)[] In order, as far as it got.

---@class KiriLogcatCapture
---@field running boolean
---@field scope string? The app whose lines are captured; absent for all.
---@field bytes integer
---@field file_name string?
---@field stopped_by ("size" | "time" | "ended")? Why the capture ended by itself.
---@field line_count integer How many the app keeps of it.
---@field lines KiriLogcatLine[] The newest `limit` of them; none for a `limit` of 0.

---@class KiriLogcatLine
---@field id integer
---@field at integer Milliseconds since 1970.
---@field time string
---@field level string One letter, as logcat has it.
---@field pid integer
---@field tag string
---@field message string
---@field crash boolean

---@class KiriLogcatCaptureArgs
---@field after integer? The id of the last line you have.
---@field limit integer? With 0, `kiri.follow` answers as a capture starts and ends, and not by its lines.

---@class KiriLogcatStartArgs
---@field package_name string? All of the device when left out.

---@class KiriLogcatApp
---@field package_name string
---@field label string

---@class KiriLogcatSession
---@field name string
---@field package_name string?
---@field started_at integer
---@field bytes integer
---@field running boolean

---@class KiriLogcatSessionArgs
---@field name string

---@class KiriLogcatReadArgs : KiriPageArgs
---@field name string

---@class KiriMonetTheme
---@field dark boolean
---@field source "unavailable" | "absent" | "preset" | "wallpaper" | "unreadable"
---@field hex string? With `preset`.
---@field style KiriMonetStyle? With `preset` and `wallpaper`.
---@field raw string? With `unreadable`.

---@class KiriMonetStylesArgs
---@field hex string RRGGBB.
---@field dark boolean?

---@class KiriMonetStylePreview
---@field style KiriMonetStyle
---@field label string
---@field roles table<string, integer> ARGB by role, such as `on_primary`.
---@field palettes table<string, table<string, integer>> ARGB by tone, such as `palettes.primary["90"]`.

---@class KiriWallpaperSeed
---@field hex string
---@field argb integer
---@field source "system" | "miui"

---@class KiriMonetPresetArgs
---@field hex string RRGGBB.
---@field style KiriMonetStyle

---@class KiriMonetApplied
---@field confirmed boolean Whether Android took it over.

---@class KiriRebootArgs
---@field mode KiriRebootMode? `normal` when left out.

---@class KiriCharging
---@field supported boolean Whether the phone has a limit that is safe to set, and Shizuku runs as root.
---@field limit_percent integer? Absent when it charges fully.

---@class KiriChargeLimitArgs
---@field percent integer? From 50 to 95. Charges fully when left out.

---@class KiriCpu
---@field supported boolean Whether Shizuku runs as root and the phone can be changed.
---@field clusters KiriCpuPolicy[]

---@class KiriCpuPolicy
---@field policy integer
---@field first_core integer
---@field last_core integer
---@field governor string
---@field governors string[]
---@field max_khz integer
---@field frequencies_khz integer[] What `max_khz` can be, lowest first.

---@class KiriCpuArgs
---@field policy integer
---@field max_khz integer?
---@field governor string?

---@class KiriPrefsGetArgs
---@field key string At most 256 characters.
---@field default any

---@class KiriPrefsSetArgs
---@field key string
---@field value any Text, a number, a boolean or a table of them.

---@class KiriPrefsDeleteArgs
---@field key string

---@class KiriQuickTile
---@field component string
---@field label string
---@field icon_drawable string?
---@field enabled boolean

---@class KiriQuickTileSetEnabledArgs
---@field component string
---@field enabled boolean

---@class KiriNotificationsStatus
---@field allowed boolean Whether Android lets this app show notifications.

---@class KiriNotification
---@field id string A second one with the same id replaces the first.
---@field title string
---@field text string?
---@field image_uri string? A picture this extension took or the user picked.
---@field open_uri string? What a tap opens: a picture this extension took or a file the user picked.
---@field share_uri string? What the Share button hands to another app, likewise.
---@field edit_uri string? What the Edit button opens in an editor, which may write to it, likewise.
---@field delete_uri string? What the Delete button deletes, without asking, likewise.
---@field channel string? One of the manifest's `channels`. Without it, the channel that every extension has.
---@field actions KiriNotificationAction[]? Up to 3 buttons, each of which runs the hook `on_notification_action`.

---@class KiriNotificationAction
---@field id string
---@field label string

---@class KiriNotificationActed
---@field id string The notification, which is gone.
---@field action string

---@alias KiriAccessKind "camera" | "microphone" | "location" | "contacts" | "calendar" | "clipboard"

--- One time that an app used something, or several in quick succession.
---@class KiriAccessUse : KiriApp
---@field label string The app's name.
---@field user_name string? Whose copy it is, when that is not this user.
---@field access KiriAccessKind
---@field in_front boolean Whether the app was on the screen.
---@field refused boolean Whether Android refused it.
---@field at integer When, in milliseconds since 1970.
---@field duration_ms integer?
---@field first boolean Whether it is the first time since the log began.

--- From when an app came to the front until it left it.
---@class KiriAccessVisit : KiriApp
---@field label string The app's name.
---@field user_name string? Whose copy it is, when that is not this user.
---@field from integer In milliseconds since 1970.
---@field to integer
---@field received_bytes integer?
---@field sent_bytes integer?
---@field uses KiriAccessUse[] What it used meanwhile.

---@class KiriAccessApp : KiriApp
---@field label string The app's name.
---@field user_name string? Whose copy it is, when that is not this user.
---@field visits integer
---@field uses integer
---@field last_at integer

---@class KiriAccessStatus
---@field on boolean Whether this extension keeps the log going.
---@field running boolean Whether anything is logged now, which needs Shizuku.

---@class KiriAccessArgs : KiriPageArgs
---@field app KiriAppArgs? Only this one's.

---@class KiriTrialStartArgs : KiriAppArgs
---@field internet boolean Whether it is cut off from the internet too.

---@class KiriTrialTry
---@field access KiriAccessKind
---@field count integer At least so many times: several within a second or two are seen as one.
---@field last_at integer

---@class KiriTrial : KiriApp
---@field label string The app's name.
---@field user_name string? Whose copy it is, when that is not this user.
---@field internet boolean
---@field started_at integer
---@field tries KiriTrialTry[]
---@field over boolean Whether everything is as it was again.

---@class KiriScreenshotStatus
---@field shizuku_running boolean
---@field always_allowed boolean Whether a hook, which cannot ask, may take one.
---@field protected_supported boolean Whether `protected` works now, as Shizuku runs as root.
---@field protected_always_allowed boolean Whether a hook may take one with `protected`.

---@class KiriScreenshotCheckArgs
---@field public protected boolean? Ask for `screenshot.secure` too, as `take` does with it.

---@class KiriScreenshotTakeArgs
---@field public protected boolean? Show protected windows too, which needs `screenshot.secure` as well. `unavailable` without root.
---@field sound boolean? Play the shutter sound, unless the phone is on silent or vibrate. Off by default.

---@class KiriScreenshot
---@field stream KiriStream The picture, a lossless PNG. Read or closed within 10 seconds, or it is cut off.
---@field name string A file name for it that no other screenshot has.
---@field width_px integer
---@field height_px integer
---@field contains_protected boolean? Whether a protected window is in it; absent when `protected` was not set.

---@class KiriStorageWriteArgs
---@field name string A file name. One that is there is replaced once the new one is whole.
---@field stream KiriStream? Either this or `bytes`.
---@field bytes string?

---@class KiriStorageNameArgs
---@field name string

---@class KiriStorageNamesArgs
---@field names string[]

---@class KiriStorageListArgs
---@field offset integer?
---@field limit integer?

---@class KiriStoredFile
---@field uri string For a picture or a notification of this extension.
---@field name string
---@field size_bytes integer
---@field modified integer Milliseconds since 1970.

---@class KiriStoragePage
---@field items KiriStoredFile[] By name, from Z to A.
---@field offset integer
---@field total integer

---@class KiriGallerySaveArgs
---@field name string A file name, whose ending says what kind of picture or video it is.
---@field folder string In `DCIM` or `Pictures`, such as `DCIM/Screenshots`.
---@field stream KiriStream? Either this or `bytes`.
---@field bytes string?

---@class KiriGalleryPicture
---@field uri string
---@field path string
---@field name string
---@field size_bytes integer

---@class KiriOpenedStream
---@field stream KiriStream

---@class KiriFilesWriteArgs
---@field path string
---@field stream KiriStream? Either this or `bytes`.
---@field bytes string?
---@field append boolean? Add to the end of a file that is there, which is emptied first otherwise.

---@class KiriBytesWritten
---@field size_bytes integer

---@class KiriShortcutPress
---@field event KiriShortcutEvent

---@alias KiriServerEvent
---| "starting" A start has begun.
---| "started" The server runs, whoever started it. Not again when only kirizuku itself restarted.
---| "start_failed" A start ended without a server.
---| "stopping" The server is about to stop, and waits for this hook: up to 3 seconds for all extensions together.
---| "stopped" The server was stopped, and is gone.
---| "crashed" The server died by itself. What was not cleaned up can be, in the next `started`.

--- What an extension is told is what happens from now on: an event that kirizuku was not running for is not repeated.
--- When kirizuku is back, the hook runs once if the server is not as this extension last heard.
---@class KiriServerChange
---@field event KiriServerEvent
---@field state KiriServerState What the server is now.
---@field previous KiriServerState
---@field can_use_shizuku boolean Whether calls that need Shizuku work now. In `stopping` they still do.
---@field by_user boolean The user pressed start or stop in kirizuku.
---@field will_restart boolean The watchdog will start the server again.
---@field uid integer? 2000 for adb and 0 for root, while the server runs.
---@field sdk integer? The version of Android, while the server runs.

---@alias KiriServerState "starting" | "running" | "stopping" | "stopped" | "crashed"

---@class KiriFrontApp
---@field package_name string
---@field user_id integer
---@field is_home boolean Whether it is the home screen.

---@class KiriAppChange
---@field event KiriAppChangeEvent `changed` as soon as another app is in front, whether or not a grace starts. `grace_ended` when `previous` has been away for its whole grace, `grace_skipped` when the user ended that early.
---@field app KiriFrontApp? What is in front now; nil when nothing is, as on the lock screen, or an app that `watch_apps` does not list.
---@field previous KiriFrontApp? What was in front before, or the app whose grace is over; nil like `app`.

---@class KiriForegroundStatus
---@field listening boolean
---@field apps string[] The apps it listens for; empty for every app.
---@field grace_s integer
---@field shizuku_running boolean

---@class KiriSettingChange
---@field name string Such as `system/screen_off_timeout`.
---@field value string? Nil when the setting is gone.
---@field previous string? Nil when it was not there.

---@class KiriSettingsStatus
---@field held string[] What this extension has changed for as long as it is on.
---@field watched string[] What `on_setting_changed` runs for.
---@field shizuku_running boolean

---@class KiriShortcutStatus
---@field events KiriShortcutEvent[] What this extension listens for; empty when it does not.
---@field shizuku_running boolean
---@field system_action_waits boolean Whether the phone's own screenshot only comes when its buttons are held for 3 seconds.

---@class KiriRingerStatus
---@field supported boolean
---@field enabled boolean
---@field locked boolean
---@field has_work boolean
---@field current_mode string?
---@field held_mode string?
---@field shizuku_running boolean

---@class KiriRotationStatus
---@field supported boolean
---@field enabled boolean
---@field has_work boolean
---@field shizuku_running boolean
---@field modes table<string, KiriRotationMode> By package.

---@class KiriRotationSetModeArgs
---@field package_name string
---@field mode KiriRotationMode

---@class KiriShellLine
---@field id integer
---@field text string
---@field kind string

---@class KiriShellReading
---@field uid integer? Absent without Shizuku.
---@field running boolean
---@field shizuku_running boolean
---@field cwd string
---@field next integer Pass it to `output` for the lines after these.
---@field lines KiriShellLine[]

---@class KiriShellOutputArgs
---@field next integer

---@class KiriShellRunArgs
---@field command string

---@class KiriShellRun
---@field cleared boolean The command was `clear`, which empties the transcript.

---@class KiriShellSuggestionsArgs
---@field input string

---@class KiriShellSuggestion
---@field label string
---@field detail string
---@field insert string
---@field kind string

---@class KiriShellCompleteArgs
---@field input string
---@field insert string

---@class KiriShellLibraryArgs : KiriPageArgs
---@field query string?

---@class KiriShellVariable
---@field name string
---@field is_package boolean

---@class KiriShellCommand
---@field command string
---@field description string
---@field variables KiriShellVariable[]

---@class KiriClusterLabel
---@field kind "whole" | "little" | "big" | "prime" | "numbered"
---@field index integer? With `numbered`.

---@class KiriCpuCluster
---@field label KiriClusterLabel
---@field first_core integer?
---@field last_core integer?
---@field governor string?
---@field now_khz integer?
---@field max_khz integer?
---@field hardware_max_khz integer
---@field cap_percent integer?
---@field capped boolean

---@class KiriThrottle
---@field kind "none" | "mi_thermald" | "android_hal"
---@field worst_cap_percent integer?
---@field profile integer? With `mi_thermald`.
---@field thermal_status integer? With `android_hal`.

---@class KiriTelemetry
---@field uid integer?
---@field can_set_profile boolean
---@field mode KiriPowerMode
---@field board_temperature_c number?
---@field battery_temperature_c number?
---@field battery_level integer?
---@field charging boolean
---@field thermal_status integer?
---@field profile integer?
---@field throttle KiriThrottle
---@field clusters KiriCpuCluster[]

---@class KiriThermalChange
---@field confirmed boolean Whether the readings show it.
---@field telemetry KiriTelemetry?

---@class KiriPowerModeArgs
---@field mode KiriPowerMode

---@class KiriThermalProfileArgs
---@field profile integer 0 to 999.

---@class KiriWifiStatus
---@field enabled boolean
---@field connected string? The SSID.

---@class KiriWifiNetwork
---@field ssid string
---@field password string?
---@field security KiriWifiSecurity

---@class KiriWifiConnectArgs
---@field ssid string
---@field security KiriWifiSecurity
---@field password string?

---@class KiriWifiForgetArgs
---@field ssid string

---@class KiriWifiCount
---@field count integer

---@class KiriWifiBackupNameArgs
---@field compressed boolean?
---@field encrypted boolean?

---@class KiriWifiExportArgs
---@field uri string From `kiri.pick_create_document`.
---@field compressed boolean?
---@field password string? Encrypts the backup.

---@class KiriWifiImportArgs
---@field uri string From `kiri.pick_open_document`.
---@field password string?

---@class KiriWifiNeedsPassword
---@field state "needs_password"

---@class KiriWifiImported
---@field state "imported"
---@field added integer
---@field total integer

---@class KiriAccessibilityNamespace
local accessibility = {}

--- Every installed service, without its state.
--- Needs `accessibility`, `accessibility.any_read` or `accessibility.any_write`.
---@param args? KiriPageArgs
---@return KiriOk<KiriPage<KiriAccessibilityService>> | KiriErr
function accessibility.services(args) end

--- The installed services among those that the manifest lists, with their state.
--- Needs `accessibility`, and asks the user.
---@return KiriOk<KiriAccessibilityServiceState[]> | KiriErr
function accessibility.get() end

--- Every installed service with its state.
--- Needs `accessibility.any_read`, and asks the user.
---@param args? KiriPageArgs
---@return KiriOk<KiriPage<KiriAccessibilityServiceState>> | KiriErr
function accessibility.get_any(args) end

--- For a service that the manifest lists as `change`. One that is turned off here is no longer kept on by anyone.
--- Needs `accessibility`, and asks the user.
---@param args KiriAccessibilitySetEnabledArgs
---@return KiriOk<nil> | KiriErr
function accessibility.set_enabled(args) end

--- `set_enabled` for any service.
--- Needs `accessibility.any_write`, and asks the user.
---@param args KiriAccessibilitySetEnabledArgs
---@return KiriOk<nil> | KiriErr
function accessibility.set_any_enabled(args) end

--- Turns services that the manifest lists as `change` back on whenever something turns them off, for as long as this
--- extension is on and has the permission. One that is off now is skipped. It replaces what this extension kept on.
--- Needs `accessibility`, and asks the user.
---@param args KiriAccessibilityKeepOnArgs
---@return KiriOk<nil> | KiriErr
function accessibility.keep_on(args) end

--- `keep_on` for any services.
--- Needs `accessibility.any_write`, and asks the user.
---@param args? KiriAccessibilityKeepAnyOnArgs
---@return KiriOk<nil> | KiriErr
function accessibility.keep_any_on(args) end

--- Needs `accessibility` or `accessibility.any_write`.
---@return KiriOk<nil> | KiriErr
function accessibility.stop_keeping_on() end

--- Needs `accessibility`, `accessibility.any_read` or `accessibility.any_write`.
---@return KiriOk<KiriAccessibilityKeptOn> | KiriErr
function accessibility.kept_on() end

---@class KiriActivitiesNamespace
---@field extra_type KiriEnum<KiriIntentExtraType> | { string: "string", int: "int", long: "long", float: "float", double: "double", boolean: "boolean" }
---@field target_kind KiriEnum<KiriIntentTargetKind> | { activity: "activity", broadcast: "broadcast" }
local activities = {}

--- Needs `activities`.
---@param args? KiriPageArgs
---@return KiriOk<KiriPage<KiriActivitiesApp>> | KiriErr
function activities.apps(args) end

--- Needs `activities`.
---@param args KiriActivityListArgs
---@return KiriOk<KiriPage<KiriActivity>> | KiriErr
function activities.list(args) end

--- Needs `activities`.
---@param args? KiriPageArgs
---@return KiriOk<KiriPage<KiriFavoriteActivity>> | KiriErr
function activities.favorites(args) end

--- Answers whether it is a favorite afterwards.
--- Needs `activities`.
---@param args KiriToggleFavoriteArgs
---@return KiriOk<boolean> | KiriErr
function activities.toggle_favorite(args) end

--- Needs `activities`.
---@param args KiriRemoveFavoriteArgs
---@return KiriOk<nil> | KiriErr
function activities.remove_favorite(args) end

--- Needs `activities`.
---@return KiriOk<KiriIntentFlag[]> | KiriErr
function activities.flags() end

--- Needs `activities`.
---@param args KiriParseUriArgs
---@return KiriOk<KiriIntent> | KiriErr
function activities.parse_uri(args) end

--- At most 256.
--- Needs `activities`.
---@param args KiriIntentTargetsArgs
---@return KiriOk<KiriIntentTarget[]> | KiriErr
function activities.targets(args) end

--- Needs `activities`, and asks the user.
---@param args KiriActivityLaunchArgs
---@return KiriOk<nil> | KiriErr
function activities.launch(args) end

--- Needs `activities`, and asks the user.
---@param args KiriIntentArgs
---@return KiriOk<nil> | KiriErr
function activities.start(args) end

--- Needs `activities`, and asks the user.
---@param args KiriIntentArgs
---@return KiriOk<nil> | KiriErr
function activities.broadcast(args) end

---@class KiriApksNamespace
local apks = {}

--- Needs `mergesplits`.
---@param args KiriApkOpenArgs
---@return KiriOk<KiriApkBundle> | KiriErr
function apks.open(args) end

--- Needs `mergesplits`.
---@param args KiriApkMergeArgs
---@return KiriOk<KiriJobStarted> | KiriErr
function apks.merge(args) end

--- `kiri.follow` takes it, until the job is over.
--- Needs `mergesplits`.
---@param args KiriJobArgs
---@return KiriOk<KiriApkMergeJob> | KiriErr
function apks.job(args) end

--- Needs `mergesplits`.
---@param args KiriJobArgs
---@return KiriOk<nil> | KiriErr
function apks.cancel(args) end

---@class KiriExtensionAppStatus
---@field state KiriExtensionAppState `outdated` is one from another version of the manifest's `app` or of kirizuku.

---@class KiriOpenedFile
---@field uri string Counts as picked by the user.
---@field name string
---@field mime_type string?

---@class KiriOpened
---@field action KiriOpenAction
---@field files KiriOpenedFile[]
---@field refused string[] The names of files that none of the manifest's `opens` covers.

---@class KiriAppNamespace
local app = {}

--- Needs `app`.
---@return KiriOk<KiriExtensionAppStatus> | KiriErr
function app.status() end

--- Installs what the manifest's `app` describes, or brings it up to date. Android may ask the user as well.
--- Needs `app`, and asks the user.
---@return KiriOk<nil> | KiriErr
function app.add() end

--- Needs `app`, and asks the user.
---@return KiriOk<nil> | KiriErr
function app.remove() end

--- The files that the extension was opened with, once; `nil` when it was opened without any.
--- Needs `app`.
---@return KiriOk<KiriOpened?> | KiriErr
function app.opened() end

---@class KiriAppLogNamespace
local app_log = {}

--- The app's own log, not Android's.
--- Needs `logcat`.
---@param args? KiriPageArgs
---@return KiriOk<KiriPage<KiriAppLogEntry>> | KiriErr
function app_log.entries(args) end

--- An entry in full, one field per line.
--- Needs `logcat`.
---@param args KiriAppLogJsonArgs
---@return KiriOk<string> | KiriErr
function app_log.json(args) end

--- Fetches what the server logged and answers with the number of entries.
--- Needs `logcat`, and asks the user.
---@return KiriOk<integer> | KiriErr
function app_log.collect() end

--- Needs `logcat`.
---@return KiriOk<KiriAppLogExport> | KiriErr
function app_log.export() end

--- Needs `logcat`.
---@return KiriOk<nil> | KiriErr
function app_log.share() end

--- Needs `logcat`.
---@return KiriOk<nil> | KiriErr
function app_log.clear() end

---@class KiriAppopsNamespace
---@field mode KiriEnum<KiriAppOpMode> | { default: "default", allow: "allow", ignore: "ignore", deny: "deny" }
local appops = {}

--- Needs `appops`.
---@param args KiriAppOpModesArgs
---@return KiriOk<KiriAppOpApp[]> | KiriErr
function appops.modes(args) end

--- Needs `appops`.
---@param args KiriAppOpDeniedArgs
---@return KiriOk<KiriPage<KiriApp>> | KiriErr
function appops.denied(args) end

--- Needs `appops`, and asks the user.
---@param args KiriAppOpSetModeArgs
---@return KiriOk<nil> | KiriErr
function appops.set_mode(args) end

--- Answers the mode that each app has afterwards, as Android can keep one as it was.
--- Needs `appops`, and asks the user.
---@param args KiriAppOpSetModesArgs
---@return KiriOk<KiriAppOpApp[]> | KiriErr
function appops.set_modes(args) end

--- Needs `appops`, and asks the user.
---@param args KiriAppOpSetBlockedArgs
---@return KiriOk<nil> | KiriErr
function appops.set_blocked(args) end

---@class KiriAppsNamespace
---@field background_limit KiriEnum<KiriBackgroundLimit> | { active: "active", working_set: "working_set", frequent: "frequent", rare: "rare", restricted: "restricted", never: "never" }
---@field freeze_how KiriEnum<KiriFreezeHow> | { suspend: "suspend", disable: "disable" }
local apps = {}

--- Needs `apps.read`.
---@param args? KiriPageArgs
---@return KiriOk<KiriPage<KiriInstalledApp>> | KiriErr
function apps.installed(args) end

--- One row per app and user.
--- Needs `apps.read`.
---@param args? KiriPageArgs
---@return KiriOk<KiriPage<KiriAppCopy>> | KiriErr
function apps.copies(args) end

--- Needs `apps.read`.
---@param args? KiriPageArgs
---@return KiriOk<KiriPage<KiriLaunchableApp>> | KiriErr
function apps.launchable(args) end

--- How each app may work in the background, one row per app and user.
--- Needs `apps.read`.
---@param args? KiriPageArgs
---@return KiriOk<KiriPage<KiriAppBackground>> | KiriErr
function apps.background(args) end

--- Opens the app's page in Android's settings, which has Force stop and Clear data.
--- Needs `apps.read`.
---@param args KiriAppArgs
---@return KiriOk<nil> | KiriErr
function apps.open_settings(args) end

--- Keeps apps off until they are unfrozen, with their data. The change stays when the extension is turned off.
---
--- `apps.manage` is for every app but kirizuku, `apps.manage_kirizuku` for kirizuku alone, with the icons of its
--- extensions and Android's shell app. A call that names both kinds needs both and otherwise does nothing.
--- Needs `apps.manage` or `apps.manage_kirizuku`, and asks the user.
---@param args KiriFreezeArgs
---@return KiriOk<KiriAppsChanged> | KiriErr
function apps.set_frozen(args) end

--- Android moves an app to another limit by itself when it is used. Where the phone has app standby turned off, no limit
--- holds and every app is in `failed`.
--- Needs `apps.manage` or `apps.manage_kirizuku`, and asks the user.
---@param args KiriBackgroundLimitArgs
---@return KiriOk<KiriAppsChanged> | KiriErr
function apps.set_background_limit(args) end

--- For the app in every user, whichever one is named.
--- Needs `apps.manage` or `apps.manage_kirizuku`, and asks the user.
---@param args KiriBatteryExemptArgs
---@return KiriOk<KiriAppsChanged> | KiriErr
function apps.set_battery_exempt(args) end

--- Brings back apps that are still on the phone but gone for that user, as system apps are after `uninstall`.
--- Needs `apps.manage` or `apps.manage_kirizuku`, and asks the user.
---@param args KiriAppsArgs
---@return KiriOk<KiriAppsChanged> | KiriErr
function apps.restore(args) end

--- For the named users only. The user always sees the whole list first, and can leave some out: those are in neither
--- `done` nor `failed`. `denied` is the answer when none is left. It needs this extension's screen to be open: from a
--- hook, show a notification that opens it.
---
--- When Android refuses an app, it is in `failed`, and `set_frozen` with `how = "disable"` comes closest. When it refuses
--- all of them, the error's `message` has Android's reason.
--- Needs `apps.manage` or `apps.manage_kirizuku`.
---@param args KiriUninstallArgs
---@return KiriOk<KiriAppsChanged> | KiriErr
function apps.uninstall(args) end

---@class KiriAutostartNamespace
local autostart = {}

--- Needs `appops`.
---@return KiriOk<KiriAutostartStatus> | KiriErr
function autostart.status() end

--- Whether the blocks are in force at all.
--- Needs `appops`, and asks the user.
---@param args KiriEnabledArgs
---@return KiriOk<nil> | KiriErr
function autostart.set_gate(args) end

---@class KiriClipboardNamespace
local clipboard = {}

--- The text that was copied last, if there is any.
--- Needs `clipboard.read`, and asks the user.
---@return KiriOk<string?> | KiriErr
function clipboard.read() end

---@class KiriDeviceNamespace
local device = {}

--- Takes a second or more: call it from `kiri.spawn`.
--- Needs `device.info`.
---@return KiriOk<KiriDeviceSnapshot> | KiriErr
function device.snapshot() end

---@class KiriDisplayNamespace
---@field override KiriEnum<KiriDisplayOverride> | { size: "size", density: "density", min_refresh: "min_refresh", max_refresh: "max_refresh" }
local display = {}

--- Needs `display`.
---@return KiriOk<KiriDisplayStatus> | KiriErr
function display.status() end

--- Needs `display`, and asks the user.
---@param args KiriDisplaySize
---@return KiriOk<nil> | KiriErr
function display.set_size(args) end

--- Needs `display`, and asks the user.
---@param args KiriDensityArgs
---@return KiriOk<nil> | KiriErr
function display.set_density(args) end

--- Needs `display`, and asks the user.
---@param args KiriRefreshArgs
---@return KiriOk<nil> | KiriErr
function display.set_min_refresh(args) end

--- Needs `display`, and asks the user.
---@param args KiriRefreshArgs
---@return KiriOk<nil> | KiriErr
function display.set_max_refresh(args) end

--- Needs `display`, and asks the user.
---@param args KiriDisplayResetArgs
---@return KiriOk<nil> | KiriErr
function display.reset(args) end

---@class KiriFilesNamespace
---@field archive_format KiriEnum<KiriArchiveFormat> | { zip: "zip", tar: "tar", tar_gz: "tar_gz" }
---@field conflict_action KiriEnum<KiriConflictAction> | { skip: "skip", replace: "replace", keep_both: "keep_both", merge: "merge" }
---@field conflict_scope KiriEnum<KiriConflictScope> | { this_item: "this_item", apply_all: "apply_all" }
---@field operation KiriEnum<KiriFileOperation> | { copy: "copy", move: "move", delete: "delete", archive: "archive", extract: "extract" }
---@field order KiriEnum<KiriSortOrder> | { ascending: "ascending", descending: "descending" }
---@field sort KiriEnum<KiriFileSort> | { name: "name", modified: "modified", size: "size", extension: "extension" }
--- While Shizuku runs as root, a path outside the shared storage and `/data/local/tmp` needs `files.root` beside
--- `files.read` or `files.write`, but for `/` itself and for reading the system's partitions. `denied` is the answer
--- without it. Over ADB, Android decides.
--- What lies in `/storage/emulated/<id>` of another user, such as a work profile, needs `files.profiles` beside them.
local files = {}

--- Needs `files.read`.
---@return KiriOk<KiriFilesStatus> | KiriErr
function files.status() end

--- Needs `files.read`.
---@return KiriOk<KiriStorage[]> | KiriErr
function files.storages() end

--- Needs `files.read` and maybe `files.root` and maybe `files.profiles`, and asks the user.
---@param args KiriFileListArgs
---@return KiriOk<KiriFilePage> | KiriErr
function files.list(args) end

--- The names alone, up to 16384 in one page.
--- Needs `files.read` and maybe `files.root` and maybe `files.profiles`, and asks the user.
---@param args KiriFolderArgs
---@return KiriOk<KiriPage<string>> | KiriErr
function files.names(args) end

--- Starts to look for files by name, the nearest folders first. Read what it finds with `kiri.files.found`.
--- Needs `files.read` and maybe `files.root` and maybe `files.profiles`, and asks the user.
---@param args KiriSearchArgs
---@return KiriOk<KiriSearchStarted> | KiriErr
function files.search(args) end

--- What the search has found so far, in the order it was found. `kiri.follow` takes it, until the search is over.
--- Needs `files.read`.
---@param args KiriFoundArgs
---@return KiriOk<KiriFoundPage<KiriFoundFile>> | KiriErr
function files.found(args) end

--- The paths alone, up to 16384 in one page.
--- Needs `files.read`.
---@param args KiriFoundArgs
---@return KiriOk<KiriFoundPage<string>> | KiriErr
function files.found_paths(args) end

--- Ends the search and forgets what it found.
--- Needs `files.read`.
---@param args KiriSearchIdArgs
---@return KiriOk<nil> | KiriErr
function files.stop_search(args) end

--- Needs `files.read` and maybe `files.root` and maybe `files.profiles`, and asks the user.
---@param args KiriPathArgs
---@return KiriOk<KiriFileEntry> | KiriErr
function files.stat(args) end

--- The first 64 KiB.
--- Needs `files.read` and maybe `files.root` and maybe `files.profiles`, and asks the user.
---@param args KiriPreviewArgs
---@return KiriOk<KiriTextPreview | KiriBinaryPreview> | KiriErr
function files.preview(args) end

--- A text file of at most 256 KiB, whole.
--- Needs `files.read` and maybe `files.root` and maybe `files.profiles`, and asks the user.
---@param args KiriPathArgs
---@return KiriOk<string> | KiriErr
function files.read_text(args) end

--- Needs `files.read` and maybe `files.root` and maybe `files.profiles`, and asks the user.
---@param args KiriArchiveEntriesArgs
---@return KiriOk<KiriArchivePage> | KiriErr
function files.archive_entries(args) end

--- Hands the file to another app, which may read it while its screen is open.
--- Needs `files.read` and maybe `files.root` and maybe `files.profiles`, and asks the user.
---@param args KiriOpenWithArgs
---@return KiriOk<nil> | KiriErr
function files.open_with(args) end

--- Lets the user pick an app to send the files to, which may read them.
--- Needs `files.read` and maybe `files.root` and maybe `files.profiles`, and asks the user.
---@param args KiriShareFilesArgs
---@return KiriOk<nil> | KiriErr
function files.share(args) end

--- A file of any size, to be read in pieces or sent on.
--- Needs `files.read` and maybe `files.root` and maybe `files.profiles`, and asks the user.
---@param args KiriPathArgs
---@return KiriOk<KiriOpenedStream> | KiriErr
function files.open(args) end

--- Needs `files.read`.
---@param args KiriCanInstallArgs
---@return KiriOk<boolean> | KiriErr
function files.can_install(args) end

--- Hands packages to the app's installer, where the user goes on.
--- Needs `files.read` and maybe `files.root` and maybe `files.profiles`, and asks the user.
---@param args KiriInstallFilesArgs
---@return KiriOk<nil> | KiriErr
function files.install(args) end

--- Needs `files.write` and maybe `files.root` and maybe `files.profiles`, and asks the user.
---@param args KiriPathArgs
---@return KiriOk<nil> | KiriErr
function files.mkdir(args) end

--- Needs `files.write` and maybe `files.root` and maybe `files.profiles`, and asks the user.
---@param args KiriPathArgs
---@return KiriOk<nil> | KiriErr
function files.create_file(args) end

--- Needs `files.write` and maybe `files.root` and maybe `files.profiles`, and asks the user.
---@param args KiriRenameArgs
---@return KiriOk<nil> | KiriErr
function files.rename(args) end

--- Needs `files.write` and maybe `files.root` and maybe `files.profiles`, and asks the user.
---@param args KiriChmodArgs
---@return KiriOk<nil> | KiriErr
function files.chmod(args) end

--- Needs `files.write` and maybe `files.root` and maybe `files.profiles`, and asks the user.
---@param args KiriChownArgs
---@return KiriOk<nil> | KiriErr
function files.chown(args) end

--- Of any size: the bytes go from the stream to the file without passing through Lua.
--- Needs `files.write` and maybe `files.root` and maybe `files.profiles`, and asks the user.
---@param args KiriFilesWriteArgs
---@return KiriOk<KiriBytesWritten> | KiriErr
function files.write(args) end

--- Needs `files.write` and maybe `files.root` and maybe `files.profiles`, and asks the user.
---@param args KiriWriteTextArgs
---@return KiriOk<nil> | KiriErr
function files.write_text(args) end

--- Needs `files.write` and maybe `files.root` and maybe `files.profiles`, and asks the user.
---@param args KiriFileJobRequest
---@return KiriOk<KiriJobStarted> | KiriErr
function files.start(args) end

--- `kiri.follow` takes it, until the job is over.
--- Needs `files.write`.
---@param args KiriJobArgs
---@return KiriOk<KiriFileJob> | KiriErr
function files.job(args) end

--- Needs `files.write`.
---@param args KiriResolveArgs
---@return KiriOk<nil> | KiriErr
function files.resolve(args) end

--- Needs `files.write`.
---@param args KiriJobArgs
---@return KiriOk<nil> | KiriErr
function files.cancel(args) end

--- Whether the system's partitions can be written to, which a restart of the phone ends.
--- Needs `files.root`.
---@return KiriOk<KiriSystemPartitions> | KiriErr
function files.system() end

--- Makes the system's partitions writable, or read-only again. Strongly advised against: one wrong file, and the phone
--- no longer starts. A module that mounts over the partition does the same and can be taken out. `unsupported` is the
--- answer where the phone cannot, with the reason.
--- Needs `files.root`, and asks the user.
---@param args KiriSystemWritableArgs
---@return KiriOk<nil> | KiriErr
function files.set_system_writable(args) end

---@class KiriFirewallNamespace
local firewall = {}

--- Needs `firewall`.
---@return KiriOk<KiriFirewallStatus> | KiriErr
function firewall.status() end

--- Needs `firewall`.
---@param args? KiriPageArgs
---@return KiriOk<KiriPage<KiriFirewallRule>> | KiriErr
function firewall.rules(args) end

--- Needs `firewall`, and asks the user.
---@param args KiriFirewallSetBlockedArgs
---@return KiriOk<nil> | KiriErr
function firewall.set_blocked(args) end

--- Needs `firewall`, and asks the user.
---@param args KiriFirewallSetMobileOnlyArgs
---@return KiriOk<nil> | KiriErr
function firewall.set_mobile_only(args) end

--- Needs `firewall`, and asks the user.
---@param args KiriEnabledArgs
---@return KiriOk<nil> | KiriErr
function firewall.set_chain(args) end

--- Needs `firewall`, and asks the user.
---@param args KiriEnabledArgs
---@return KiriOk<nil> | KiriErr
function firewall.set_gate(args) end

--- Needs a server that runs as root. Blocks the app on Wi-Fi, whatever its other rules say, until the phone restarts;
--- Shizuku blocks it again as soon as it runs. What goes through a VPN is the VPN app's.
--- Needs `firewall.root`, and asks the user.
---@param args KiriFirewallSetBlockedArgs
---@return KiriOk<nil> | KiriErr
function firewall.set_wifi_blocked(args) end

---@class KiriForceDarkNamespace
local force_dark = {}

--- Needs `forcedark`.
---@return KiriOk<KiriForceDarkStatus> | KiriErr
function force_dark.status() end

--- Needs `forcedark`, and asks the user.
---@param args KiriEnabledArgs
---@return KiriOk<nil> | KiriErr
function force_dark.set_enabled(args) end

--- Needs `forcedark`, and asks the user.
---@param args KiriSetForcedArgs
---@return KiriOk<nil> | KiriErr
function force_dark.set_forced(args) end

--- Needs `forcedark`, and asks the user.
---@param args KiriPackageArgs
---@return KiriOk<nil> | KiriErr
function force_dark.restart(args) end

---@class KiriInstallerNamespace
---@field location KiriEnum<KiriInstallLocation> | { auto: "auto", internal: "internal", shared: "shared" }
local installer = {}

--- Needs `installer`.
---@return KiriOk<KiriSavedInstallOptions> | KiriErr
function installer.options() end

--- Needs `installer`.
---@param args KiriInstallOptions
---@return KiriOk<nil> | KiriErr
function installer.save_options(args) end

--- Needs `installer`.
---@return KiriOk<KiriInstallUserChoice[]> | KiriErr
function installer.users() end

--- The packages another app or extension handed over, once.
--- Needs `installer`.
---@return KiriOk<KiriPackageFiles?> | KiriErr
function installer.take_inbox() end

--- Copies picked files to where Android can install them from.
--- Needs `installer`.
---@param args KiriStageArgs
---@return KiriOk<KiriPackageFiles> | KiriErr
function installer.stage(args) end

--- Before the user allows `installer`, only what `stage` or `take_inbox` gave; anything else is `denied`.
--- Needs `installer`.
---@param args KiriPathArgs
---@return KiriOk<KiriPackageDetails> | KiriErr
function installer.inspect(args) end

--- Needs `installer`, and asks the user. From a screen it ends a Stop and Harakiri, like Start on Home, so call it
--- for a tap of the user only. From a hook it does nothing while Shizuku is stopped that way.
---@return KiriOk<nil> | KiriErr
function installer.start_server() end

--- Needs `installer`, and asks the user.
---@param args KiriInstallArgs
---@return KiriOk<KiriJobStarted> | KiriErr
function installer.start(args) end

--- `kiri.follow` takes it, until the job is over.
--- Needs `installer`.
---@param args KiriJobArgs
---@return KiriOk<KiriInstallJob> | KiriErr
function installer.job(args) end

--- The package that is being installed is finished.
--- Needs `installer`.
---@param args KiriJobArgs
---@return KiriOk<nil> | KiriErr
function installer.cancel(args) end

--- Needs `installer`.
---@param args KiriPackageArgs
---@return KiriOk<nil> | KiriErr
function installer.open_app(args) end

---@class KiriLogcatNamespace
local logcat = {}

--- The capture that runs or ran last, with its newest lines, oldest first. `kiri.follow` takes it, until the capture is over.
--- Needs `logcat`.
---@param args? KiriLogcatCaptureArgs
---@return KiriOk<KiriLogcatCapture> | KiriErr
function logcat.capture(args) end

--- Needs `logcat`.
---@return KiriOk<nil> | KiriErr
function logcat.dismiss_stop() end

--- Needs `logcat`.
---@param args? KiriPageArgs
---@return KiriOk<KiriPage<KiriLogcatApp>> | KiriErr
function logcat.apps(args) end

--- Needs `logcat`.
---@param args? KiriPageArgs
---@return KiriOk<KiriPage<KiriLogcatSession>> | KiriErr
function logcat.sessions(args) end

--- Needs `logcat`.
---@param args KiriLogcatReadArgs
---@return KiriOk<KiriPage<KiriLogcatLine>> | KiriErr
function logcat.read(args) end

--- Needs `logcat`.
---@param args KiriLogcatSessionArgs
---@return KiriOk<nil> | KiriErr
function logcat.share(args) end

--- Needs `logcat`.
---@param args KiriLogcatSessionArgs
---@return KiriOk<nil> | KiriErr
function logcat.delete(args) end

--- Needs `logcat`, and asks the user.
---@param args? KiriLogcatStartArgs
---@return KiriOk<nil> | KiriErr
function logcat.start(args) end

--- Needs `logcat`, and asks the user.
---@return KiriOk<nil> | KiriErr
function logcat.stop() end

---@class KiriMonetNamespace
---@field style KiriEnum<KiriMonetStyle> | { TONAL_SPOT: "TONAL_SPOT", VIBRANT: "VIBRANT", EXPRESSIVE: "EXPRESSIVE", SPRITZ: "SPRITZ", RAINBOW: "RAINBOW", FRUIT_SALAD: "FRUIT_SALAD", CONTENT: "CONTENT", MONOCHROMATIC: "MONOCHROMATIC", FIDELITY: "FIDELITY" }
local monet = {}

--- Needs `monet`.
---@return KiriOk<KiriMonetTheme> | KiriErr
function monet.theme() end

--- Every style in one colour.
--- Needs `monet`.
---@param args KiriMonetStylesArgs
---@return KiriOk<KiriMonetStylePreview[]> | KiriErr
function monet.styles(args) end

--- Needs `monet`.
---@return KiriOk<KiriWallpaperSeed> | KiriErr
function monet.wallpaper_seed() end

--- Needs `monet`, and asks the user.
---@param args KiriMonetPresetArgs
---@return KiriOk<KiriMonetApplied> | KiriErr
function monet.apply_preset(args) end

--- Needs `monet`, and asks the user.
---@return KiriOk<KiriMonetApplied> | KiriErr
function monet.apply_wallpaper() end

---@class KiriNetworkHoldNamespace
local network_hold = {}

--- Needs `network.hold`.
---@return KiriOk<KiriNetworkHoldStatus> | KiriErr
function network_hold.status() end

--- From now on the phone turns Wi-Fi and mobile data off as it shuts down, and those that were on come back once every
--- extension with a hold has called `ready`. `unavailable` when Shizuku cannot start offline, and `denied` without the
--- permanent permission. An empty battery, a forced restart and a soft one are not covered. Lasts until `unset`; a second
--- call changes nothing.
--- Needs `network.hold`, and asks the user.
---@return KiriOk<nil> | KiriErr
function network_hold.set() end

--- This extension is done for this restart; its hold stays for the next one. Call it after each start of Shizuku, from
--- `on_server_changed`. Does nothing when the phone does not wait for it.
--- Needs `network.hold`.
---@return KiriOk<nil> | KiriErr
function network_hold.ready() end

--- Gives the hold up permanently: the phone no longer waits for this extension, now or after a later restart.
--- Needs `network.hold`.
---@return KiriOk<nil> | KiriErr
function network_hold.unset() end

---@class KiriAuthStatus
---@field available boolean Whether the phone has a screen lock, without which nobody can confirm.

---@class KiriAuthNamespace
local auth = {}

--- Needs `auth`.
---@return KiriOk<KiriAuthStatus> | KiriErr
function auth.status() end

--- Asks for the user's fingerprint or screen lock, and waits. Only `ok` is a yes: `denied` when they did not confirm
--- or the extension's screen is not open, `unavailable` when the phone has no screen lock. Android shows `reason`, up to
--- 200 characters, under the extension's name. The extension never sees how they confirmed.
--- Needs `auth`.
---@param args { reason: string }
---@return KiriOk<nil> | KiriErr
function auth.confirm(args) end

---@class KiriNamedApp : KiriApp
---@field label string The app's name, with its user's when that is another one.

---@class KiriLockdownStatus
---@field available boolean Whether the phone has a screen lock, without which nobody could end a lockdown.
---@field on boolean Also when another extension began it.
---@field only KiriApp? The one app that is left, when that is the kind of lockdown.
---@field never_locked string[] The packages that stay usable whatever is asked: calls, alarms, the keyboard, the home screen and the like.

--- One of the three.
---@class KiriLockdownStartArgs
---@field apps KiriAppArgs[]? Lock these, and the app stores.
---@field only KiriAppArgs? Lock every other app and open this one.
---@field only_front boolean? Lock every app but the one in front.

---@class KiriLockdownNamespace
local lockdown = {}

--- Needs `lockdown`.
---@return KiriOk<KiriLockdownStatus> | KiriErr
function lockdown.status() end

--- Asks for the permission without locking anything, for a hook that starts a lockdown later.
--- Needs `lockdown`, and asks the user.
---@return KiriOk<nil> | KiriErr
function lockdown.check() end

--- Locks apps until the phone's owner confirms in kirizuku that it's them; no extension can end it. Calls, alarms, the
--- keyboard always work, and the home screen unless one app is left. `busy` while a lockdown is on, `not_found` when `only_front` has no app to
--- leave.
--- `still_open` are the apps that were to be locked and are not.
--- Needs `lockdown`, and asks the user.
---@param args KiriLockdownStartArgs
---@return KiriOk<{ still_open: KiriNamedApp[] }> | KiriErr
function lockdown.start(args) end

---@class KiriAccessNamespace
local access = {}

--- Needs `access.log`.
---@return KiriOk<KiriAccessStatus> | KiriErr
function access.status() end

--- Keeps the log going for this extension, also without its screen, until `stop` or until the extension is turned off.
--- Something is read when an app is left and every 15 minutes. What an app does for the first time runs the hook
--- `on_first_access`. Rows are kept for 90 days. An "Allow once" is not enough.
--- Needs `access.log`, and asks the user.
---@return KiriOk<nil> | KiriErr
function access.start() end

--- Needs `access.log`.
---@return KiriOk<nil> | KiriErr
function access.stop() end

--- Reads what the phone knows now, so that what follows is up to date. `unavailable` unless this extension keeps the log.
--- Needs `access.log`, and asks the user.
---@return KiriOk<nil> | KiriErr
function access.read() end

--- The latest first.
--- Needs `access.log`, and asks the user.
---@param args? KiriAccessArgs
---@return KiriOk<KiriPage<KiriAccessUse>> | KiriErr
function access.uses(args) end

--- The latest first.
--- Needs `access.log`, and asks the user.
---@param args? KiriAccessArgs
---@return KiriOk<KiriPage<KiriAccessVisit>> | KiriErr
function access.visits(args) end

--- Every app in the log, the one that did something last first.
--- Needs `access.log`, and asks the user.
---@param args? KiriPageArgs
---@return KiriOk<KiriPage<KiriAccessApp>> | KiriErr
function access.apps(args) end

--- Empties the log, for every extension that reads it.
--- Needs `access.log`.
---@return KiriOk<nil> | KiriErr
function access.clear() end

---@class KiriTrialNamespace
local trial = {}

--- The one that runs, or the last one of this extension.
--- Needs `trial`.
---@return KiriOk<KiriTrial?> | KiriErr
function trial.status() end

--- Blocks the camera, microphone, location, contacts, calendar and clipboard for one app, and opens it. The app is told
--- that there is nothing to see, not that it is blocked. `busy` while another trial runs,
--- and `unsupported` with `internet` before Android 13. What was changed is put back at
--- `stop`, when the extension is turned off, and at the next start of Shizuku should it stop meanwhile.
--- Needs `trial`, and asks the user.
---@param args KiriTrialStartArgs
---@return KiriOk<nil> | KiriErr
function trial.start(args) end

--- Puts everything back as it was.
--- Needs `trial`.
---@return KiriOk<KiriTrial> | KiriErr
function trial.stop() end

---@class KiriNotificationsNamespace
local notifications = {}

--- Of one of the manifest's channels with `channel`.
--- Needs `notifications`.
---@param args? { channel?: string }
---@return KiriOk<KiriNotificationsStatus> | KiriErr
function notifications.status(args) end

--- Shows one without a sound, under this extension's name.
--- Needs `notifications`.
---@param args KiriNotification
---@return KiriOk<nil> | KiriErr
function notifications.show(args) end

--- Needs `notifications`.
---@param args { id: string }
---@return KiriOk<nil> | KiriErr
function notifications.cancel(args) end

---@class KiriPinsNamespace
local pins = {}

--- Apps the user pinned to the top of app lists, in every extension.
--- Needs `pins`.
---@param args? KiriPageArgs
---@return KiriOk<KiriPage<KiriApp>> | KiriErr
function pins.list(args) end

--- Answers whether it is pinned afterwards.
--- Needs `pins`.
---@param args KiriAppArgs
---@return KiriOk<boolean> | KiriErr
function pins.toggle(args) end

--- Needs `pins`.
---@return KiriOk<nil> | KiriErr
function pins.clear() end

---@class KiriPowerNamespace
---@field reboot_mode KiriEnum<KiriRebootMode> | { normal: "normal", recovery: "recovery", bootloader: "bootloader", soft: "soft" }
local power = {}

--- Needs `power.actions`, and asks the user.
---@param args? KiriRebootArgs
---@return KiriOk<nil> | KiriErr
function power.reboot(args) end

--- Needs `power.actions`, and asks the user.
---@return KiriOk<nil> | KiriErr
function power.shutdown() end

--- Needs `power.actions`, and asks the user.
---@return KiriOk<nil> | KiriErr
function power.screen_off() end

--- Needs a server that runs as root.
--- Needs `power.actions`, and asks the user.
---@return KiriOk<nil> | KiriErr
function power.restart_system_ui() end

--- Needs `power.control`.
---@return KiriOk<KiriCharging> | KiriErr
function power.charging() end

--- Needs a server that runs as root, and a phone whose charger stops by itself: `unsupported` on any other. Ends when
--- Shizuku is stopped and when the phone restarts.
--- Needs `power.control`, and asks the user.
---@param args KiriChargeLimitArgs
---@return KiriOk<KiriCharging> | KiriErr
function power.set_charge_limit(args) end

--- Needs `power.control`.
---@return KiriOk<KiriCpu> | KiriErr
function power.cpu() end

--- Needs a server that runs as root. What is left out stays as it is. The phone's own protection against heat goes on,
--- and may hold the speed lower. When the phone keeps one of the two and not the other, the answer is `failed`, and
--- `reset_cpu` takes back the one it kept. Ends when Shizuku is stopped and when the phone restarts.
--- Needs `power.control`, and asks the user.
---@param args KiriCpuArgs
---@return KiriOk<KiriCpu> | KiriErr
function power.set_cpu(args) end

--- Gives every cluster back the governor it had before the first `set_cpu`, and lifts the limits that were set.
--- Needs `power.control`, and asks the user.
---@return KiriOk<KiriCpu> | KiriErr
function power.reset_cpu() end

---@class KiriPrefsNamespace
local prefs = {}

--- This extension's own settings, 256 KiB in all.
--- Needs `prefs`.
---@param args KiriPrefsGetArgs
---@return KiriOk<any> | KiriErr
function prefs.get(args) end

--- Needs `prefs`.
---@param args KiriPrefsSetArgs
---@return KiriOk<nil> | KiriErr
function prefs.set(args) end

--- Answers whether there was one.
--- Needs `prefs`.
---@param args KiriPrefsDeleteArgs
---@return KiriOk<boolean> | KiriErr
function prefs.delete(args) end

--- Needs `prefs`.
---@return KiriOk<string[]> | KiriErr
function prefs.keys() end

---@class KiriProfilesNamespace
--- Work profiles. Only kirizuku in the phone's main user can manage them; `unsupported` is the answer elsewhere.
local profiles = {}

--- Needs `profiles.manage` or `profiles.crossing`.
---@return KiriOk<KiriWorkProfile[]> | KiriErr
function profiles.list() end

--- Opens Android's page with the accounts, where a profile that an app manages can be removed.
--- Needs `profiles.manage`.
---@return KiriOk<nil> | KiriErr
function profiles.open_settings() end

--- Makes a work profile that no app manages, and starts it. `list` has it as `paused` when that failed. Android allows one on most phones.
--- Needs `profiles.manage`, and asks the user.
---@param args KiriProfileCreateArgs
---@return KiriOk<KiriProfileCreated> | KiriErr
function profiles.create(args) end

--- Answers false while Android asks the user for the profile's own lock first. `unsupported` on Android 11.
--- Needs `profiles.manage`, and asks the user.
---@param args KiriProfilePausedArgs
---@return KiriOk<boolean> | KiriErr
function profiles.set_paused(args) end

--- Gives the profile its own copy of an app that is on the phone.
--- Needs `profiles.manage`, and asks the user.
---@param args KiriProfileAppArgs
---@return KiriOk<nil> | KiriErr
function profiles.add_app(args) end

--- Removes the profile's copy of an app with its data.
--- Needs `profiles.manage`, and asks the user.
---@param args KiriProfileAppArgs
---@return KiriOk<nil> | KiriErr
function profiles.remove_app(args) end

--- Deletes the profile with everything in it. `denied` when an app manages it.
--- Needs `profiles.manage`, and asks the user.
---@param args KiriProfileArgs
---@return KiriOk<nil> | KiriErr
function profiles.delete(args) end

--- What this extension lets through. Shizuku does not have to run for it.
--- Needs `profiles.crossing`.
---@return KiriOk<KiriProfileCrossing[]> | KiriErr
function profiles.crossings() end

--- Stays while Shizuku is stopped and after a restart, until the extension takes it back, is turned off or is removed.
--- `denied` without the permanent permission.
--- Needs `profiles.crossing`, and asks the user.
---@param args KiriProfileCrossingArgs
---@return KiriOk<nil> | KiriErr
function profiles.set_crossing(args) end

--- What one side can reach of the other, apart from the crossings. `denied` when the profile's owner keeps ADB out.
--- Needs `profiles.crossing`, and asks the user.
---@param args KiriProfileArgs
---@return KiriOk<KiriProfileReach> | KiriErr
function profiles.reach(args) end

--- Connects the two copies of an app that `reach` lists, or disconnects them. What was connected here stays and ends as with `set_crossing`. `failed` while another extension keeps it connected.
--- `denied` without the permanent permission, and when the profile's owner keeps ADB out.
--- Needs `profiles.crossing`, and asks the user.
---@param args KiriProfileConnectedArgs
---@return KiriOk<nil> | KiriErr
function profiles.set_connected(args) end

--- A setting of Android's, which stays as it is when the extension goes. `denied` when the profile's owner keeps ADB out.
--- Needs `profiles.crossing`, and asks the user.
---@param args KiriProfileDirectorySearchArgs
---@return KiriOk<nil> | KiriErr
function profiles.set_directory_search(args) end

---@class KiriQuickTilesNamespace
local quick_tiles = {}

--- The app's own tiles.
--- Needs `quicktiles`.
---@return KiriOk<KiriQuickTile[]> | KiriErr
function quick_tiles.list() end

--- Needs `quicktiles`.
---@param args KiriQuickTileSetEnabledArgs
---@return KiriOk<nil> | KiriErr
function quick_tiles.set_enabled(args) end

---@class KiriRingerNamespace
local ringer = {}

--- Needs `ringer`.
---@return KiriOk<KiriRingerStatus> | KiriErr
function ringer.status() end

--- Whether the ringer mode is locked.
--- Needs `ringer`, and asks the user.
---@param args KiriEnabledArgs
---@return KiriOk<nil> | KiriErr
function ringer.set_enabled(args) end

---@class KiriRotationNamespace
---@field mode KiriEnum<KiriRotationMode> | { off: "off", auto: "auto", portrait: "portrait", landscape: "landscape" }
local rotation = {}

--- Needs `rotation`.
---@return KiriOk<KiriRotationStatus> | KiriErr
function rotation.status() end

--- Needs `rotation`, and asks the user.
---@param args KiriEnabledArgs
---@return KiriOk<nil> | KiriErr
function rotation.set_enabled(args) end

--- Needs `rotation`, and asks the user.
---@param args KiriRotationSetModeArgs
---@return KiriOk<nil> | KiriErr
function rotation.set_mode(args) end

---@class KiriScreenshotNamespace
local screenshot = {}

--- Needs `screenshot`.
---@return KiriOk<KiriScreenshotStatus> | KiriErr
function screenshot.status() end

--- Asks for the permission without taking a screenshot, for a hook that takes them later.
--- Needs `screenshot` and maybe `screenshot.secure`, and asks the user.
---@param args? KiriScreenshotCheckArgs
---@return KiriOk<nil> | KiriErr
function screenshot.check(args) end

--- Takes one and hands it over; where it goes is up to the extension. The screen lights up each time, which nothing
--- can turn off. Protected windows are black in it, unless `protected` is set and Shizuku runs as root; a video under
--- hardware protection stays black even then.
--- Needs `screenshot` and maybe `screenshot.secure`, and asks the user.
---@param args? KiriScreenshotTakeArgs
---@return KiriOk<KiriScreenshot> | KiriErr
function screenshot.take(args) end

--- The extension's own files, which no other app can see. They stay when the extension is uninstalled.
---@class KiriStorageNamespace
local storage = {}

--- Needs `storage`.
---@param args KiriStorageWriteArgs
---@return KiriOk<KiriStoredFile> | KiriErr
function storage.write(args) end

--- Needs `storage`.
---@param args KiriStorageNameArgs
---@return KiriOk<KiriOpenedStream> | KiriErr
function storage.open(args) end

--- Needs `storage`.
---@param args? KiriStorageListArgs
---@return KiriOk<KiriStoragePage> | KiriErr
function storage.list(args) end

--- Lets the user pick an app to send the files to, which may read them.
--- Needs `storage`.
---@param args KiriStorageNamesArgs
---@return KiriOk<nil> | KiriErr
function storage.share(args) end

--- Deletes them permanently.
--- Needs `storage`.
---@param args KiriStorageNamesArgs
---@return KiriOk<nil> | KiriErr
function storage.delete(args) end

---@class KiriGalleryNamespace
local gallery = {}

--- Adds a picture or a video, which every app that reads pictures can then see.
--- Needs `gallery`.
---@param args KiriGallerySaveArgs
---@return KiriOk<KiriGalleryPicture> | KiriErr
function gallery.save(args) end

---@class KiriServerNamespace
---@field event KiriEnum<KiriServerEvent> | { starting: "starting", started: "started", start_failed: "start_failed", stopping: "stopping", stopped: "stopped", crashed: "crashed" }
local server = {}

--- Android's own settings. Each is named by its table and its name, as `system/screen_off_timeout`; the tables are
--- `system`, `secure` and `global`. Values are always text. No extension can change what gives a computer or another
--- app more power, such as USB debugging, the accessibility services or the keyboard, whatever the user allowed.
---@class KiriSettingsNamespace
local settings = {}

--- The names of every setting there is, without their values.
--- Needs `settings`, `settings.any_read` or `settings.any_write`.
---@param args? KiriPageArgs
---@return KiriOk<KiriPage<string>> | KiriErr
function settings.names(args) end

--- Needs `settings`, `settings.any_read` or `settings.any_write`.
---@return KiriOk<KiriSettingsStatus> | KiriErr
function settings.status() end

--- The values of up to 64 settings that the manifest lists, by name. One that does not exist is left out.
--- Needs `settings`, and asks the user.
---@param args { names: string[] }
---@return KiriOk<table<string, string>> | KiriErr
function settings.get(args) end

--- `get` for any setting.
--- Needs `settings.any_read`, and asks the user.
---@param args { names: string[] }
---@return KiriOk<table<string, string>> | KiriErr
function settings.get_any(args) end

--- Temporarily overrides up to 64 settings that the manifest lists as `change`: all of them, or none when one does not
--- work. `false` removes a setting. An override lasts for as long as this extension is on: `reset`, turning it off and
--- removing it restore the original values, unless something else has changed them since. Another extension gets `in_use`
--- meanwhile.
--- Needs `settings`, and asks the user.
---@param args { values: table<string, string|false> }
---@return KiriOk<nil> | KiriErr
function settings.set(args) end

--- `set` for any setting.
--- Needs `settings.any_write`, and asks the user.
---@param args { values: table<string, string|false> }
---@return KiriOk<nil> | KiriErr
function settings.set_any(args) end

--- Restores the original values of what this extension overrides: `names`, or all of it.
--- Needs `settings` or `settings.any_write`.
---@param args? { names?: string[] }
---@return KiriOk<nil> | KiriErr
function settings.reset(args) end

--- Changes up to 64 settings permanently: they stay when this extension is turned off or removed. `false` removes a
--- setting. The user always sees the whole list first, and can leave some out. `kept` are those that went through, which those that nobody may change never do. `denied` is the answer when the user said no,
--- and `failed` when none went through. It needs this extension's screen to be open: from a
--- hook, show a notification that opens it.
--- Needs `settings` or `settings.any_write`.
---@param args { values: table<string, string|false> }
---@return KiriOk<{ kept: string[] }> | KiriErr
function settings.keep(args) end

--- Runs the `on_setting_changed` hook when something else changes a setting that the manifest lists, with or without a
--- screen of this extension. It lasts as long as the user's permission does. The manifest needs
--- `hooks.on_setting_changed`.
--- Needs `settings`, and asks the user.
---@return KiriOk<nil> | KiriErr
function settings.watch() end

--- `watch` for any settings, up to 64, in place of those it was called with before.
--- Needs `settings.any_read`, and asks the user.
---@param args { names: string[] }
---@return KiriOk<nil> | KiriErr
function settings.watch_any(args) end

--- Needs `settings` or `settings.any_read`.
---@return KiriOk<nil> | KiriErr
function settings.unwatch() end

---@class KiriShellNamespace
local shell = {}

--- This extension's own terminal, with what it still holds.
--- Needs `shell`.
---@return KiriOk<KiriShellReading> | KiriErr
function shell.open() end

--- The lines from number `next` on. `kiri.follow` takes it, until no command runs.
--- Needs `shell`.
---@param args KiriShellOutputArgs
---@return KiriOk<KiriShellReading> | KiriErr
function shell.output(args) end

--- Runs with the identity of the server: `adb` or root.
--- Needs `shell`, and asks the user.
---@param args KiriShellRunArgs
---@return KiriOk<KiriShellRun> | KiriErr
function shell.run(args) end

--- Needs `shell`, and asks the user.
---@return KiriOk<nil> | KiriErr
function shell.stop() end

--- Needs `shell`.
---@return KiriOk<nil> | KiriErr
function shell.clear() end

--- Needs `shell`.
---@param args KiriShellSuggestionsArgs
---@return KiriOk<KiriShellSuggestion[]> | KiriErr
function shell.suggestions(args) end

--- Needs `shell`.
---@param args KiriShellCompleteArgs
---@return KiriOk<string> | KiriErr
function shell.complete(args) end

--- Needs `shell`.
---@param args? KiriShellLibraryArgs
---@return KiriOk<KiriPage<KiriShellCommand>> | KiriErr
function shell.library(args) end

---@class KiriForegroundNamespace
---@field event KiriEnum<KiriAppChangeEvent> | { changed: "changed", grace_ended: "grace_ended", grace_skipped: "grace_skipped" }
local foreground = {}

--- Needs `foreground` or `foreground.any`.
---@return KiriOk<KiriForegroundStatus> | KiriErr
function foreground.status() end

--- Runs the `on_app_changed` hook when an app of the manifest's `watch_apps` comes to the front or leaves it, with or
--- without a screen of this extension. Any other app is nil in the change. With `grace_s`, 1 to 1800, the hook also runs
--- once an app has been away that long, and kirizuku shows the wait with buttons to end it or add a minute.
--- It replaces what this extension listened for before, and lasts as long as the user's permission does.
--- The manifest needs `hooks.on_app_changed`.
--- Needs `foreground`, and asks the user.
---@param args? { grace_s?: integer }
---@return KiriOk<nil> | KiriErr
function foreground.set(args) end

--- `set` for apps that the manifest cannot know, such as those that the user picks: `apps`, up to 256, or every app
--- without it. Each change names both apps. `grace_s` needs `apps`.
--- Needs `foreground.any`, and asks the user.
---@param args? { apps?: string[], grace_s?: integer }
---@return KiriOk<nil> | KiriErr
function foreground.set_any(args) end

--- Needs `foreground` or `foreground.any`.
---@return KiriOk<nil> | KiriErr
function foreground.clear() end

---@class KiriShortcutsNamespace
---@field event KiriEnum<KiriShortcutEvent> | { power: "power", volume_up: "volume_up", volume_down: "volume_down", power_volume_down: "power_volume_down", volume_up_down: "volume_up_down" }
local shortcuts = {}

--- Needs `shortcuts`.
---@return KiriOk<KiriShortcutStatus> | KiriErr
function shortcuts.status() end

--- Runs the `on_shortcut` hook for each of `events`, and for nothing else that is pressed, with or without a screen of
--- this extension. An event is two buttons pressed together. It replaces what this extension listened for before. The
--- buttons keep what they do, but until `clear` the phone's own screenshot on power and volume down only runs when they
--- are held for 3 seconds. The manifest needs `hooks.on_shortcut`. It lasts for as long as the user allows it, so a
--- permission for one time only is `denied`.
--- Needs `shortcuts`, and asks the user.
---@param args { events: KiriShortcutEvent[] }
---@return KiriOk<nil> | KiriErr
function shortcuts.set(args) end

--- Needs `shortcuts`.
---@return KiriOk<nil> | KiriErr
function shortcuts.clear() end

---@class KiriThermalNamespace
---@field mode KiriEnum<KiriPowerMode> | { saver: "saver", balanced: "balanced", performance: "performance", fixed: "fixed" }
local thermal = {}

--- Needs `power.thermal`.
---@return KiriOk<KiriTelemetry> | KiriErr
function thermal.telemetry() end

--- Needs `power.thermal`, and asks the user.
---@param args KiriPowerModeArgs
---@return KiriOk<KiriThermalChange> | KiriErr
function thermal.set_mode(args) end

--- Needs a server that runs as root.
--- Needs `power.thermal`, and asks the user.
---@param args KiriThermalProfileArgs
---@return KiriOk<KiriThermalChange> | KiriErr
function thermal.set_profile(args) end

---@class KiriWifiNamespace
---@field security KiriEnum<KiriWifiSecurity> | { open: "open", owe: "owe", wep: "wep", wpa2: "wpa2", wpa3: "wpa3" }
local wifi = {}

--- Needs `wifi`, and asks the user.
---@return KiriOk<KiriWifiStatus> | KiriErr
function wifi.status() end

--- The saved networks with their passwords.
--- Needs `wifi`, and asks the user.
---@param args? KiriPageArgs
---@return KiriOk<KiriPage<KiriWifiNetwork>> | KiriErr
function wifi.networks(args) end

--- Needs `wifi`, and asks the user.
---@param args KiriWifiConnectArgs
---@return KiriOk<nil> | KiriErr
function wifi.connect(args) end

--- Needs `wifi`, and asks the user.
---@param args KiriWifiForgetArgs
---@return KiriOk<nil> | KiriErr
function wifi.forget(args) end

--- Needs `wifi`, and asks the user.
---@return KiriOk<KiriWifiCount> | KiriErr
function wifi.forget_all() end

--- Needs `wifi`.
---@param args? KiriWifiBackupNameArgs
---@return KiriOk<string> | KiriErr
function wifi.backup_name(args) end

--- Needs `wifi`, and asks the user.
---@param args KiriWifiExportArgs
---@return KiriOk<KiriWifiCount> | KiriErr
function wifi.export_backup(args) end

--- Needs `wifi`, and asks the user.
---@param args KiriWifiImportArgs
---@return KiriOk<KiriWifiNeedsPassword | KiriWifiImported> | KiriErr
function wifi.import_backup(args) end

---@class KiriGlobal
---@field ui KiriUiNamespace
---@field access KiriAccessNamespace
---@field accessibility KiriAccessibilityNamespace
---@field activities KiriActivitiesNamespace
---@field apks KiriApksNamespace
---@field app KiriAppNamespace
---@field app_log KiriAppLogNamespace
---@field appops KiriAppopsNamespace
---@field apps KiriAppsNamespace
---@field auth KiriAuthNamespace
---@field autostart KiriAutostartNamespace
---@field clipboard KiriClipboardNamespace
---@field device KiriDeviceNamespace
---@field display KiriDisplayNamespace
---@field files KiriFilesNamespace
---@field firewall KiriFirewallNamespace
---@field force_dark KiriForceDarkNamespace
---@field installer KiriInstallerNamespace
---@field lockdown KiriLockdownNamespace
---@field logcat KiriLogcatNamespace
---@field monet KiriMonetNamespace
---@field network_hold KiriNetworkHoldNamespace
---@field notifications KiriNotificationsNamespace
---@field storage KiriStorageNamespace
---@field gallery KiriGalleryNamespace
---@field pins KiriPinsNamespace
---@field power KiriPowerNamespace
---@field prefs KiriPrefsNamespace
---@field profiles KiriProfilesNamespace
---@field quick_tiles KiriQuickTilesNamespace
---@field ringer KiriRingerNamespace
---@field rotation KiriRotationNamespace
---@field screenshot KiriScreenshotNamespace
---@field server KiriServerNamespace
---@field settings KiriSettingsNamespace
---@field shell KiriShellNamespace
---@field foreground KiriForegroundNamespace
---@field shortcuts KiriShortcutsNamespace
---@field thermal KiriThermalNamespace
---@field trial KiriTrialNamespace
---@field wifi KiriWifiNamespace
kiri = {}

--- Another file of the extension: `require("lib.apps")` is `lib/apps.lua`.
---@param name string
---@return any
function require(name) end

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

--- Starts a task, which is the only place that can wait for an answer: `init`, `update` and `view` may only call what
--- says that it answers at once. Up to 64 tasks are under way at once. Tasks can keep the phone busy for a tenth of the
--- time, and call the API 20 times a second, after a burst of one second's work and 256 calls; then they wait. While the
--- screen is not shown they call it twice a second, after a burst of 64 calls.
---@param fn fun()
function kiri.spawn(fn) end

--- As `kiri.spawn`, and ends the task that was started before under the same `name`, wherever it waits. For what a newer
--- request makes useless, such as a page that is left or a search that has another word by now.
---@param name string
---@param fn fun()
function kiri.latest(name, fn) end

--- The value of a result, or `fallback` for one that failed.
---@generic T, D
---@param result KiriOk<T> | KiriErr
---@param fallback D?
---@return T | D
function kiri.value(result, fallback) end

--- The result of `call`, and a new one after each change of what it reads, until that is over or it fails: `for result in kiri.follow(kiri.files.job, { job = id }) do`. Changes in quick succession come as one, and while the screen is not shown only the last one comes. After 5 minutes without a change it answers where things stand. An extension follows up to 16 things at once. Only inside `kiri.spawn`.
---@generic T, A
---@param call fun(args: A): (KiriOk<T> | KiriErr) One that says that `kiri.follow` takes it.
---@param args (table | fun(): table)? A function is asked again for each result.
---@return fun(): (KiriOk<T> | KiriErr)?
function kiri.follow(call, args) end

--- All rows of a function that answers in pages, asked for page by page.
---@generic T, A
---@param list fun(args: A): (KiriOk<KiriPage<T>> | KiriErr)
---@param args table?
---@return KiriOk<T[]> | KiriErr
function kiri.collect(list, args) end

--- Only for the slices an app adds to this library itself, and for extensions of `api` 2 and below.
---@param slice string
---@param method string
---@param args table?
---@return any
function kiri.await(slice, method, args) end

--- `kiri.await` that never waits for the user: a function that asks is refused unless it was allowed before.
---@param slice string
---@param method string
---@param args table?
---@return any
function kiri.call(slice, method, args) end

--- Has the screen drawn with `next_state`, together with what else is committed in the meantime.
---@param next_state table
function kiri.commit(next_state) end

---@return table
function kiri.state() end

---@param message string
function kiri.toast(message) end

--- `{1}`, `{2}` and so on stand for what is given after the key. With plural forms, `{1}` is the count.
---@alias KiriText string | { other: string, zero?: string, one?: string, two?: string, few?: string, many?: string }

--- Looks texts up in the user's language. A text that has no translation is taken from the `fallback` language.
--- Call what it returns with a key while the extension runs, not while its files load.
---@param fallback string A language tag, such as `en`.
---@param languages table<string, table<string, KiriText>> The texts of each language, by its tag (`zh-Hans`, `pt-BR`).
---@return fun(key: string, ...: any): string
function kiri.strings(fallback, languages) end

---@param package_name string
---@param user_id integer?
---@return boolean
function kiri.open_app_detail(package_name, user_id) end

---@param id string
---@return boolean
function kiri.open_extension(id) end

---@return { running: boolean, uid: integer? }
function kiri.shizuku_status() end

--- As the phone writes it: the time alone for today, and with the date for any other day.
---@param at integer In milliseconds since 1970.
---@return string
function kiri.time_text(at) end

---@param text string
---@param sensitive boolean?
---@return boolean
function kiri.clipboard_copy(text, sensitive) end

--- Only for a document the user picked in this session.
---@param uri string
---@return string?
function kiri.read_uri(uri) end

--- Only for a document the user picked in this session.
---@param uri string
---@param text string
---@return boolean
function kiri.write_uri(uri, text) end

--- Bytes that the app holds for the extension, which pass from where they come from to where they are sent without
--- filling the memory. Send it on whole, as with `kiri.files.write { path = path, stream = stream }`, or read it in
--- pieces. It is read once; up to 4 can be open.
---@alias KiriStream integer

--- Only for a document the user picked in this session.
---@param uri string
---@return KiriOk<KiriOpenedStream> | KiriErr
function kiri.open_uri(uri) end

--- The next piece, as a string of bytes; nil at the end, where the stream closes by itself.
---@param stream KiriStream
---@param bytes_max integer? At most 1048576; 65536 if left out.
---@return KiriOk<string?> | KiriErr
function kiri.read_stream(stream, bytes_max) end

--- For one that is not read to its end or sent on.
---@param stream KiriStream
function kiri.close_stream(stream) end

---@param value any
---@return string
function kiri.json_encode(value) end

---@param text string
---@return table?
function kiri.json_decode(text) end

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
