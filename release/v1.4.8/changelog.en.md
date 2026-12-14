### Changes

#### Official QQ Bot (qqbot mode)
- **Command replies now use passive replies**: `msg_id` / `event_id` are threaded through, with an incrementing `msg_seq` for multiple replies to the same message, so replies no longer fail silently when active-message permission is missing
- **Game event pushes** (join / death / chat relay) reuse the most recent inbound message for a passive reply
- **Images**: falls back to base64 upload when the public URL path is unavailable; custom-command images now work in official mode
- **Kick**: resolves QQ number to `member_openid` and calls the official API instead of reporting "unsupported"
- **Stability**: heartbeat ACK timeout triggers a reconnect; reconnect uses exponential backoff (1→60s); webhook mode reports online state from the token result; token refresh no longer double-schedules; message dedupe uses a concurrent set

#### Server status card
- New **TPS badge** to the left of the "online" badge; ≥18 green, ≥15 yellow, otherwise red
- **TPS is only shown when querying your own server** (host compared against the configured default address / motd address / public domain)
- **Default query address now follows the panel setting** (`MOTD default address → motdAddress → publicDomain`); the hard-coded third-party fallback is gone

#### File library / image host
- Both "move" dialogs are now **collapsible folder trees** (▶ expand / collapse, click name to select)
- File library hierarchy bug fixed: subfolders of the current directory are no longer excluded (moving files into a subfolder is valid); only the selected folders and their descendants are blocked
- Image host keeps its two independent scroll areas with per-section expansion state
- Search support in the file library, current path expanded by default

#### Other
- Reserved nicknames are rejected: `admin` / `administrator` / `管理员` / `系统` / `root` (on registration and profile update)
- The image-host "auto compress" checkbox is now centered
- Scheduled reconnect also applies to **official mode** (previously NapCat only)
- `/cmd` now posts the command's console feedback back to the QQ group (up to 12 lines)
- The "like" message distinguishes "mode unsupported" from "feature disabled"

All default texts are unchanged, so upgrading players see the same messages.
