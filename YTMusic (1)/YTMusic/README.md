# YTMusic (Paper 26.x)

In-game YouTube search + personal browser player. Per-player music, with premium sharing via permissions.

## Build
Requirements: JDK 25, Maven.

    mvn clean package

Jar: `target/YTMusic-1.0.0.jar` -> server er `plugins/` folder e rakho.

## Setup
1. Server ek bar start koro, `plugins/YTMusic/config.yml` toiri hobe.
2. Google Cloud Console e "YouTube Data API v3" enable kore API key banao, `youtube-api-key` e boshao.
3. `web.public-url` e server er public IP/domain dao (e.g. `http://123.45.67.89:8765`).
4. `web.port` (default 8765, TCP) firewall / hosting panel e open koro.
5. Restart.

## Player flow
1. `/music link` -> link e click -> browser tab e **Start** press koro (tab khola rakho)
2. `/music search <name>` -> chat e result click kore queue te add
3. `/music pause|resume|skip|stop|queue`

## Premium permissions (LuckPerms etc.)
| Permission | Meaning |
|---|---|
| `ytmusic.use` | Own music (default: everyone) |
| `ytmusic.share.view` | **Je player er ache**, tar music onno shobai dekhte pabe (`/music who`, `/music view <player>`) |
| `ytmusic.share.listen` | **Je player er ache**, onno shobai tar session e join kore tar sathe shunte pabe (`/music join <player>`) |

Example: `lp group vip permission set ytmusic.share.view true`

## Notes
- Audio YouTube er embedded player diye chole (ToS-friendly). Quality YouTube nijei best available dey.
- Search er jonno API quota: ~100 search/din (free 10,000 unit, per search 100). Cache + cooldown ache.
- Link token memory te thake; server restart holey notun `/music link` lagbe.

## Client mod (optional, no browser tab needed)
`YTMusicClient.zip` (Fabric, MC 26.3) install thakle join korle music nijei hidden browser e bajbe.
Plugin ta mod ache kina nijei bujhe ne (plugin channel `ytmusic:link`), mod na thakle ager moto link/browser tab.
