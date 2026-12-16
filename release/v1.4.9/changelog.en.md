### Changes

#### Console — user management
- **Nicknames can now be edited by double-clicking** them in the user list
  - `Enter` or blur commits the edit, `Esc` cancels
  - Saving an empty value **clears** the user's nickname
  - Edits are staged and applied when you click **Save changes** (together with role edits)
- Existing validation applies: max 24 characters, reserved names such as `admin` / `管理员` are rejected

#### Scheduled backups
- New **Scheduled backup** card under the Console tab
- Backs up web configuration and user data: the whole `config/xingyuebot/` directory (config.json, users.json, landing.json, ai_providers.json, signins.json, bindings.json, member_cache.json, bg/, …)
- **Interval configurable in hours or days** (e.g. every 24 hours, every 3 days)
- Configurable retention count; oldest backups are pruned automatically
- Backups are stored as `backups/backup-<date>-<time>.zip` on the server
- Supports "Back up now", refreshing the list, and deleting individual backups
- "Last backup" time is derived from the newest backup file, so it survives restarts
