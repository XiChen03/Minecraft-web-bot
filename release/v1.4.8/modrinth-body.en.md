# XingyueBot

A server-side mod that connects QQ groups with your Minecraft server.

## Features

- **QQ ↔ game chat relay** — bidirectional real-time forwarding with customizable message formats
- **AI chat** — works with any OpenAI-compatible endpoint (DeepSeek, SiliconFlow, OpenAI, …), optional web search. In-game answers are delivered to the asking player as a private message and are never broadcast
- **Web admin panel** — configure the bot, manage groups, browse logs, review player bindings, all from a browser
- **QQ ↔ account binding** — verification-code flow in both directions, optional forced binding, and fully customizable prompt texts
- **Sign-in, server status (MOTD card), QQ likes, custom commands**
- **Image host, file library, skin site and blog** — optional Telegram cloud storage so downloads use no server bandwidth
- **Join / leave / death notifications** — separate templates for the in-game and QQ channels

## Installation

1. Install **Forge 1.20.1** or **NeoForge 1.21.1** on your server
2. Drop the matching jar into `mods/`
3. Start the server, then open `http://<server-ip>:8080`
4. The default administrator is `admin` / `admin` — change the password right away

## Notes

- **Server-side only** — clients do not need this mod to join
- Supports the official QQ Bot API v2 and NapCatQQ (OneBot v11)
- Use the jar that matches your Minecraft version; do not mix them

## Links

- Source code and changelog: https://github.com/XiChen03/Minecraft-web-bot
- Bug reports: https://github.com/XiChen03/Minecraft-web-bot/issues
