# Changelog

All notable changes to MC Lua IDE are listed here. Versions follow [Semantic Versioning](https://semver.org/).

## [1.0.23] - 2026-12-01

### Added

- Optional server-wide collaborative editing with automatic saves, version-checked synchronization, author highlights and live peer cursors. Click an editor's name to customize their color locally.
- Grouped the View menu by purpose and added named workspaces for window layouts, visibility and editor tabs.
- The run log supports live keyword filtering and direct text selection. Press Ctrl+F to search and Ctrl+C to copy the selected text.

### Changed

- The ImGui IDE uses the bundled CJK font for menus and code. The classic editor screen has been removed. Existing UI APIs and extension window content remain supported, and drafts from the classic editor can be recovered in ImGui.

## [1.0.22] - 2026-11-29

### Added
- File upload and download in the Lua, data pack, and resource pack menus, plus a dedicated server file browser that starts in the server game directory.
- The server file manager opens text and image editors and media and archive previews, with rename and desktop file clipboard actions.
- `MC.Event.onBlockCreated` and `MC.Event.onBlockDestroyed` report block type changes in the server world, with player fields when a direct player action is identified.
- Entity information includes the server hitbox. The sticky piston launcher example uses it to detect falling blocks hitting players and other living entities.

### Fixed
- The IDE file manager uses native file clipboard formats for Windows Explorer, GNOME Files, KDE Dolphin and macOS Finder. Copying the same file again in the desktop file manager does not reuse an earlier IDE cut.
- Bundled a CJK font for the native UI and editor so Chinese, Japanese, and Korean text can render on Linux without system fonts.
- The native IDE verifies that its menu and editor fonts render distinct Chinese glyphs when opening. If verification fails, the classic IDE remains available with Minecraft's fonts.

### Tested
- Minecraft 26.1.2 integration checks for file transfers, editing and block events. Windows native clipboard and Linux X11 clipboard exchange passed. The macOS pasteboard script passed with simulated AppKit.

## [1.0.21] - 2026-11-23

### Fixed
- `MC.Entity.velocity(uuid, x, y, z)` now synchronizes player velocity to the affected player's client using Minecraft's built-in velocity update.

## [1.0.20] - 2026-11-22

### Fixed
- Tab completion preserves event/table/result fields as values (for example `event.x`), while functions and methods still insert calls. Callback references remain uncalled.

### Changed
- Player left/right mouse events now report both press and release via `event.pressed` (`true` / `false`). GUI-started clicks are ignored; gameplay presses retain their release after a GUI opens. The press-only 1.0.19 protocol remains compatible.

### Tested
- Full build and smoke checks, including 261 mouse transition checks and 33 member completion checks. No in-game validation of these changes.

## [1.0.19] - 2026-11-22

### Added
- `MC.Event.onPlayerLeftClick` / `onPlayerRightClick`: one event per physical mouse press in gameplay, including air, blocks and entities. Holds and GUI clicks do not repeat/trigger events. The clicking player needs the updated client mod. Event fields include player position and main-hand item components.
- MCP world tools: both MCP servers now offer the tools of [minecraft-java-fabric-mcp-server](https://github.com/chapmanjw/minecraft-java-fabric-mcp-server) (MIT), with the same names and arguments: 189 on Minecraft 26.1.2 (server, level, blocks, entities, players, inventories, commands, scoreboard, data storage, structures, datapacks, loot, recipes, tags, advancements, boss bars, world border, events and more). The client MCP also offers its client inspection tools (`view_capture`, `client_status`, `sense_*`). They use this mod's token and owner checks: read tools need no switch, tools that change the game need the execute switch, and tools that write or delete structure files need the write-file switch. No existing MC Lua IDE tool did exactly the same thing, so none was removed.
- MCP tool `lua_runtime_logs`: the recent output of every Lua script on the server (started from the IDE, a command or MCP), up to 1000 lines, read incrementally with `since`.

### Changed
- API documentation no longer repeats the forced-client-mode label in client API summaries; the category and detailed requirements remain.

### Fixed
- MCP world tools: `function_run`, and `function …` / `execute … run function …` sent through `command_execute`, failed with "This function should not run"; they now run like tick/load functions. `datapack_disable` failed for pack ids containing `/` (such as `file/<name>`). `server_reload_resources` now picks up datapacks added since the world loaded, like `/reload`. `scoreboard_set_display_slot` with an empty objective now clears the slot.
- With the default server limits (package / require off), every Lua script failed before its first line with `attempt to index ? (a nil value)`. The Lua standard libraries now always load; `package` and `require` stay hidden from scripts unless the limit allows them.

### Tested
- Full build and smoke checks, including mouse press filtering, rapid presses, packet round trips, Lua event registration/removal and editor completion. No in-game validation of the new mouse events.

## [1.0.18] - 2026-11-01

### Added
- Toolbar: a gear button next to Run opens the run settings, where you choose whether Run (Ctrl+Enter / F5) starts the current file or a specified Lua file. A Restart button next to Stop stops the running script and starts the same file again once the stop has finished. Both are in the new ImGui IDE; the classic IDE is unchanged. The choice is remembered per world or server.
- `MC.Player.leftClick(uuid)` and `MC.Player.rightClick(uuid)`: true while the player holds that mouse button, including when aiming at empty air. The player's own client reports the buttons, so the player needs the mod installed; for anyone else the call returns `nil, reason`.

### Fixed
- The code editor no longer reports `MC.Player.lookingAt(uuid, true)` as a type error ("expected string, got boolean"); the `infinite` argument is now checked as a boolean.

### Tested
- Build and smoke tests, including `lookingAt` with `true`, `false` and no second argument. The new toolbar buttons, `leftClick` and `rightClick` compile but were not run or looked at in a game: the build machine has no OpenGL driver.

## [1.0.17] - 2026-11-01

### Added
- `MC.Player.input(uuid, key?)`: reads the keys a player is holding, as the client last reported them. `key` is one of `forward`, `backward`, `left`, `right`, `jump`, `sneak`, `sprint` and returns a boolean; without `key` it returns a table of all seven. `MC.Player.movingForward` is unchanged.

### Tested
- Build and smoke tests. Not tested in a live game.

## [1.0.16] - 2026-11-01

### Changed
- An unknown or badly formed ID (block, item, entity type, dimension, registry, event name, game mode, equipment slot, config field name) or a badly formed UUID passed to an `MC.*` function no longer stops the script. It shows a yellow ⚠ warning, skips only that call, which returns `nil, reason`, and the script keeps running. Unknown IDs inside block and entity config tables are handled the same way. Wrong argument types, out-of-range values and invalid component values are still script errors.

### Tested
- Build smoke tests, including a check that an unknown item ID becomes a recoverable warning while a bad item count stays an error. Not tested in a live game.

## [1.0.15] - 2026-11-01

### Added
- `MC.Event.onBlockAttacked`, `MC.Event.onEntityAttacked` and `MC.Event.onBlockBroken` now carry the held item as `itemId`, `itemCount` and `itemComponents`, the same fields as `onItemUsed`, so a script can read `event.itemComponents["minecraft:custom_data"]["new_type"]` without calling `MC.Item.held`.

### Fixed
- Code editor find bar (Ctrl+F): the replace row (Replace / Replace all) is shown by default, and the buttons on the right are no longer pushed out of the bar.

### Tested
- The held-item fields were read back from a real `blockAttacked` event table in a game world, and the find bar was checked in a screenshot of the editor.

## [1.0.14] - 2026-11-01

### Changed
- `componentsJson`, `entityDataJson`, `blockEntityDataJson` and `itemComponentsJson` (returned by `MC.Item.held`, `MC.Item.getSlot`, `MC.Item.equipment`, `MC.Entity.equipment`, `MC.Entity.components`, `MC.Block.get`, `MC.Item.validate` and the other item-stack functions) are now Lua tables, the same table as `components`, `entityData`, `blockEntityData` and `itemComponents`, instead of JSON text. Scripts that searched these fields as strings (for example `:find(...)`) need to read the table instead; passing them back as `components` still works.
- Shorter API descriptions for 57 functions in Chinese, with the matching English and Japanese texts. The scope wording that the checks require (for example LivingEntity) is kept.

## [1.0.13] - 2026-10-31

### Added
- `MC.Player.movingForward(uuid)`: true while the player holds the forward key (W), as the client last reported it.
- `MC.Item.setSlotComponents(uuid, slot, components)` and `MC.Entity.setEquipmentComponents(uuid, equipmentSlot, components)`: change only the data components of the item already in a player inventory slot or an entity equipment slot (item and count stay; `["!minecraft:xxx"] = {}` removes a component). Reading components already existed (`MC.Item.getSlot`, `MC.Item.equipment`, `MC.Entity.equipment`).
- Ctrl+Enter in an insertable window (Ctrl+I insert, text JSON, Minecraft UI, API documentation, color picker, data component editor, datapack JSON editor) inserts the current content and closes the window.

### Changed
- API documentation code boxes use the editor font and scroll sideways, so Chinese and Japanese text no longer garbles and long lines are no longer cut off.
- Every installed CJK font now fills the glyphs the first one lacks, so Japanese kana and kanji render even when the first font is Chinese-only (this change was already in the working tree, not made by me).
- Shorter descriptions for `MC.Player.carried`, `MC.Player.relativePosition` and `MC.Item.clearCooldown` in Chinese, English and Japanese.

### Fixed
- Insert window: Up/Down no longer shows two highlighted rows, and Enter no longer also opens a drop-down list.

### Tested
- `MC.Player.movingForward`, `MC.Item.setSlotComponents` and `MC.Entity.setEquipmentComponents` were run in a real game world. The window key handling and the new code box were built and run without errors but not checked by eye.

## [1.0.12] - 2026-10-31

### Added
- `MC.Block.fill(..., dimension?, keepExisting?, dropItems?)`: `keepExisting` fills only air and leaves existing blocks alone; `dropItems` destroys replaced blocks so they drop their loot instead of vanishing. Both default to false, so existing scripts behave as before.

### Changed
- `MC.apiVersion()` now returns the MC Lua IDE mod version (for example `"1.0.12"`) instead of the fixed string `"1"`. Scripts that compared it with `"1"` need updating.

### Tested
- `MC.Block.fill` with `keepExisting` and `dropItems` was run in a real game world: existing blocks kept, replaced blocks dropped items, plain fill dropped nothing.

## [1.0.11] - 2026-10-30

### Fixed
- API documentation: long lines in code boxes were cut off at the right edge; they now wrap onto the next row, indented like the original line, and tabs are shown as spaces. Insert and Copy still use the original code.

## [1.0.10] - 2026-10-29

### Added
- `MC.Team.aggressive(entityUuid, enabled?)`: makes a mob actively attack players who are not on its team and living entities on other teams (a mob without a team attacks players only; creative and spectator players are left alone). Without `enabled` it only reports the current state. The setting is kept in memory and cleared when the server stops.
- Data component tree: Home / End jump to the first / last row and F2 edits the selected value.

### Fixed
- Data component tree: two highlight indicators could show at once (the selected row and the keyboard cursor on another row); the cursor now follows the selection.

### Tested
- `MC.Team.aggressive` was run in a real game world: a red zombie targets a blue zombie, ignores a teammate, and stops when switched off; players are rejected.

## [1.0.9] - 2026-10-28

### Fixed
- The code checker rejected a table for `MC.Entity.addData` / `MC.Block.addData` ("expected string") and for the `keys` of `hideData`; tables, lists and SNBT strings are now accepted.

### Tested
- `addData` / `hideData` were run in a real game world: entity and block `minecraft:custom_name` add and hide, SNBT strings, mixed component + NBT tables, protected fields, players, and blocks without a block entity.

## [1.0.8] - 2026-10-28

### Changed
- `MC.Entity.addData` / `hideData` and `MC.Block.addData` / `hideData` take data components: table keys with a namespace such as `["minecraft:custom_name"]` are components, other keys stay NBT fields. The API documentation examples use this table form.

## [1.0.7] - 2026-10-28

### Added
- `MC.Entity.addData` / `MC.Entity.hideData` and `MC.Block.addData` / `MC.Block.hideData`: add (SNBT string or Lua table) or hide top-level data fields on a live entity or a placed block's block entity.

### Changed
- Data component editor: the tree is keyboard driven (arrow keys move and fold, Enter opens the editing panel with the cursor in its input). The editing panel is no longer modal, so the code area stays editable.

### Fixed
- The log window and other live windows kept updating while the game had control, instead of freezing and not scrolling.

## [1.0.6] - 2026-10-28

### Added
- Events `projectileHitBlock` / `projectileHitEntity` (`MC.Event.onProjectileHitBlock`, `MC.Event.onProjectileHitEntity`) for any projectile, with the projectile, its owner, the exact hit point and the block or target.

### Changed
- An MCP change to a file with unsaved edits is applied at once (no dialog); the unsaved text stays in undo, the changed code is highlighted, clicking it selects the change and Esc clears the highlight.
- The insert window and the data component editor opened with Ctrl+I stay open after an insertion.

### Fixed
- Importing code through MCP could open the old window and leave the IDE stuck.

## [1.0.5] - 2026-10-25

### Added
- `MC.Player.lookDirection(uuid)` (the 3D view direction as a unit vector) and `MC.Player.lookingAt(uuid, infinite?)` (the exact fractional coordinates of the block surface under the crosshair, optionally with unlimited range).
- MCP access password: keep the generated token, set your own password, or turn password protection off.
- Data component editor: entities list every data component their class handles, plus their NBT fields (such as `Motion` and `ExplosionPower`) with Chinese, English and Japanese labels for the common ones.

### Fixed
- Gutter: sideways-scrolled code no longer overlaps line numbers and fold arrows.

## [1.0.4] - 2026-10-23

### Added
- Completion after `variable.`: the `event` parameter of `MC.Event` callbacks offers its fields, and so do results of MC API calls that return a table, `MC.Player.list` / `MC.Entity.list` loop entries, table constructors, and strings (`s:upper`).
- `MC.Player.facing(uuid)` (yaw, pitch and compass direction) and `MC.Player.relativePosition(uuid, direction, plane, distance)` (coordinates in front of, behind, left or right of a player, horizontally, vertically or both).

### Fixed
- The MCP "allow non-local IP addresses" toggle (and the write/execute toggles) no longer switch themselves off before they are applied.
- Sideways-scrolled code no longer runs over the line numbers, breakpoint markers and fold arrows.
- The run log follows new output even when it has reached its line cap.
- Entity icons in the insert window are drawn at the right scale instead of showing only a quarter.
- Input methods: the game is told when an ImGui text field is active, modifier keys in the terminal and Ctrl+Space under Chinese, Japanese and Korean are left to the input method (completion is Alt+/ there).

## [1.0.3] - 2026-10-23

### Added
- Command reference window: every command of the connected server with its formats, grouped into one Minecraft category and one category per mod; vanilla commands have descriptions in Chinese, English and Japanese. Double-click a format to insert it into the open file.
- The data component editor and the text JSON editor write command syntax in `.mcfunction` files (and Lua in Lua files), like the insert window already did.
- MCP: an opt-in toggle that allows connections from non-local IP addresses (off by default; the access token is still required).

### Changed
- Personalization shortcuts page: one row per window with a Set button that waits for the key combination, Clear, and translations.
- Run log follows new output; read-only text wraps instead of scrolling sideways; new windows open centred and cascaded; the text JSON preview is larger and wraps.
- Pressing the IDE key (or running `/lua`) while the IDE is controlling the game returns to the IDE you already have open.

## [1.0.2] - 2026-10-22

### Added
- The Run button has an icon: a green play triangle, a red square with a red label while a script runs, and grey when nothing can run.

### Changed
- English and Japanese translations for the main IDE windows (files, Git, resource packs, JSON and component editors, text JSON, personalization, debugger, MCP, AI, server resource packs), plus word-by-word fallback for text built at run time.

## [1.0.1] - 2026-10-21

### Changed
- Relicensed under GPL-3.0.
- In-game manual: compact layout without extra blank space, tables shown as rows, new "Copy whole manual" button.
- API reference: the navigation sidebar opens wider, and descriptions use compact wrapped text with a Copy button.

## [1.0.0] - 2026-10-21

First public release, for Minecraft 26.1.2 (Fabric Loader 0.19.3+, Fabric API 0.155.2+, Java 25).

### Scripting
- Server-authoritative Lua (LuaJ) with an allowlist sandbox and configurable execution limits.
- `MC.*` API for players, items, blocks, events, timers, chat and JSON text, virtual menus, sounds, item cooldowns and more.
- Commands: `/lua run`, `/lua testrun` (with debugging) and `/lua stop`.

### IDE (press U)
- Standalone Dear ImGui interface: dockable windows and tabs, themes and personalization, layout and session restore, file recovery after a crash.
- Chinese, English and Japanese interface and in-game manual.
- Editor: highlighting and diagnostics, completion for APIs, variables and resource IDs, find and replace with regex, go to definition, find references and rename (across files for globals and required modules), outline, snippets, multiple carets, minimap, file compare, find in files, quick open and command palette.
- Datapack and resource-pack workspaces with JSON helpers, PNG painter with layers, OGG and structure previews, and reload actions.
- Game viewport window with direct game control.
- Menus can share the window's title bar (Personalization → Window). On by default on Windows; macOS and Linux X11 are untested.

### Debugging
- Breakpoints with conditions, hit counts and log messages; call stack with frame selection; watches; hover values; step into / over / out; run to cursor; optional world freeze while paused.
- Exception breakpoints (uncaught errors only, or all errors) that stop at the line that raised the error.
- Conditions, watches and hover values run with an instruction and time budget, so an endless expression cannot hang the script.
- Coroutine list while paused, with status and position.

### Terminal
- Local terminal (ConPTY on Windows; `script` on Linux and macOS, untested) with a VT/xterm emulator: colours, alternate screen, scrollback, mouse, bracketed paste.
- Optional server terminal: disabled by default, enabled only in `config/mc_lua_ide/terminal.properties`, operator level 4 only, bounded and audited.

### Several administrators, audit and backups
- Who-is-editing hints and conflict-checked saves for Lua scripts (compare, overwrite or load the server version).
- Server audit log of saves, deletes, runs, stops and setting changes, viewable in the IDE.
- Automatic zip snapshots of the script folder with restore (and undo of a restore); IDE settings export and import.
- Split editor: a second editable view of any open file.
- First-run welcome page with a sample project.

### Integrations and extension APIs
- Git history, commit and restore for the script workspace; GitHub sign-in.
- MCP server for AI tools (off by default).
- Java APIs for other mods: Lua functions (`McLuaIdeApi`), documentation pages, registry notes, IDE windows (`McLuaIdeWindowApi`, legacy windows still work with a warning) and editor commands, snippets, completion and shells (`McLuaIdeEditorApi`).
- Data-only extension manifests (JSON) for snippets and simple commands.

### Fixed before release
- Datapack ID and category indexes no longer list the pack root, which logged `Invalid path ''` errors and returned nothing.

### Known limits
- macOS and Linux paths of the terminal and the integrated title bar have not been tested on real machines.
- Code navigation is lexical; it does not follow values through tables or function calls.
- Debugger messages from the server (pause reasons, evaluation errors) are in Chinese.
- Script snapshots cover the Lua scripts folder only, not datapacks.

[1.0.22]: https://github.com/MiaoluoYuanlina/MC_Lua_IDE/releases/tag/v1.0.22
[1.0.16]: https://github.com/MiaoluoYuanlina/MC_Lua_IDE/releases/tag/v1.0.16
[1.0.15]: https://github.com/MiaoluoYuanlina/MC_Lua_IDE/releases/tag/v1.0.15
[1.0.14]: https://github.com/MiaoluoYuanlina/MC_Lua_IDE/releases/tag/v1.0.14
[1.0.13]: https://github.com/MiaoluoYuanlina/MC_Lua_IDE/releases/tag/v1.0.13
[1.0.12]: https://github.com/MiaoluoYuanlina/MC_Lua_IDE/releases/tag/v1.0.12
[1.0.11]: https://github.com/MiaoluoYuanlina/MC_Lua_IDE/releases/tag/v1.0.11
[1.0.10]: https://github.com/MiaoluoYuanlina/MC_Lua_IDE/releases/tag/v1.0.10
[1.0.9]: https://github.com/MiaoluoYuanlina/MC_Lua_IDE/releases/tag/v1.0.9
[1.0.8]: https://github.com/MiaoluoYuanlina/MC_Lua_IDE/releases/tag/v1.0.8
[1.0.7]: https://github.com/MiaoluoYuanlina/MC_Lua_IDE/releases/tag/v1.0.7
[1.0.6]: https://github.com/MiaoluoYuanlina/MC_Lua_IDE/releases/tag/v1.0.6
[1.0.5]: https://github.com/MiaoluoYuanlina/MC_Lua_IDE/releases/tag/v1.0.5
[1.0.4]: https://github.com/MiaoluoYuanlina/MC_Lua_IDE/releases/tag/v1.0.4
[1.0.3]: https://github.com/MiaoluoYuanlina/MC_Lua_IDE/releases/tag/v1.0.3
[1.0.2]: https://github.com/MiaoluoYuanlina/MC_Lua_IDE/releases/tag/v1.0.2
[1.0.1]: https://github.com/MiaoluoYuanlina/MC_Lua_IDE/releases/tag/v1.0.1
[1.0.0]: https://github.com/MiaoluoYuanlina/MC_Lua_IDE/releases/tag/v1.0.0
