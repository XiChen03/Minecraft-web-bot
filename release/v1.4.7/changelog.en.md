### Changes

- **Configurable prompts for unbound players**: the login tutorial and the bottom action-bar hint are now editable, and can be left empty to hide them
- **All six binding-verification messages are configurable** (separate sets for in-game and QQ); `{confirm}` renders as `/xingyue confirm` in game and `<prefix>confirm` on QQ
- **Notification templates for both channels**: in-game and QQ each have their own template (`{player}` `{event}` `{message}` `{server}`)
- **In-game AI replies are now private messages**: only the asking player sees the answer — nothing is broadcast, nothing is posted to the QQ group
- **Telegram Worker fixes**: `X-File-Name` added to CORS preflight, preflight `Max-Age`, cacheable 206 range responses, corrected thumbnail `Content-Type`
- **Thumbnails registered for chunked uploads**, which noticeably cuts Cloudflare Worker invocations

All default texts are unchanged, so upgrading players see exactly the same messages.
