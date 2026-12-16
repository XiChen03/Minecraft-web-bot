### Changes

#### Site theme
- **Homepage theme now follows the blog theme** (`blog_theme`) and is no longer affected by the admin-panel theme
- Floating panels and the account dropdown follow the current page's theme; only the console uses `admin_theme`
- Fixed first-visit theme inconsistency: **all pages default to light** when no theme is set (including the skin site)
- Page theme is recalculated when opening the console / returning to the homepage
- The MOTD card's auto theme now follows the blog theme (a manual `motd_theme_override` still wins)

#### Inline homepage editor (font / size)
- Fixed size, bold, italic, underline, font-family and color changes being **reset after saving** (these fields now save and render HTML instead of being stripped by `textContent`)
- Removed hard-coded `font-size` on generated cards that overrode the admin font-size settings; **"Homepage layout → Text color & size" sliders now apply to cards**
- Saving "Homepage layout" in the admin panel preserves inline HTML formatting for fields that were not edited
- Toolbar: bold / italic / underline now toggle off when clicked again; added **font selection** (system default / Microsoft YaHei / SimSun / SimHei / KaiTi / monospace); sizes extended to 14–120
- Text color now works on gradient titles
- Larger admin font-size slider ranges (title up to 160, section title up to 96, etc.), current value shown on load, plus an explanatory note
- Fixed feature cards' icon/tag getting mismatched with title/description after reordering
- Fixed the edit toolbar staying visible when opening the console while editing the homepage
- Fixed feature card tag input IDs not being renumbered after deleting a card

#### Standalone edition
- On version bumps, the launcher scripts now automatically reference the new jar version
- Launchers renamed from `start.bat` / `start.sh` to **`点击启动独立版.bat` / `点击启动独立版.sh`**
- `点击启动独立版.sh` now forwards command-line arguments (`--port` etc. work)
- `README.txt` version, jar filename and launch commands are kept in sync automatically
