# YTMusic Client (Fabric, MC 26.3)

Server er YTMusic plugin er sathe kaj kore. Join korle nijei hidden Chromium browser e music player khule,
browser tab / Start click lage na.

## Player er jonno install
`mods/` folder e rakho (Fabric Loader + ei 3 ta):
1. Fabric API (0.169.4+26.3)
2. MCEF Modern (0.3.4+mc26.3) - Modrinth
3. ytmusic-client-1.0.0.jar (ei mod)

Prothom bar game khulle Chromium (~150 MB) auto-download hoy.
Note: audio system output diye bajbe, Minecraft er music volume slider e control hoy na (browser er volume page e ache, game e na).

## Build
JDK 25 + Gradle (9.x) lagbe.

    gradle build

Jar: `build/libs/ytmusic-client-1.0.0.jar`

Version change korte `gradle.properties` edit koro (minecraft_version, fabric_version, mcef_version).
MCEF er version list: https://github.com/DimasKama/mcef-modern (branch = MC version).

## Jodi compile error ashe
Shobcheye sambhabona: `YTMusicClient.java` er `new MouseButtonEvent(100, 100, new MouseButtonInfo(0, 0))` line
(Minecraft er input class er constructor version e version change hoy).
