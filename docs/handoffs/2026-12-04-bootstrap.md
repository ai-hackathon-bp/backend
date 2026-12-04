# Bootstrap átadás — 2026-12-04
- Feladó: inicializáló agent. Címzett: integrátor és következő fejlesztőagentek.
- Elkészült: három önálló repo, frontend/backend scaffold, MariaDB Compose, Flyway baseline, dokumentált struktúra és együttműködési protokoll.
- Repók: frontend, backend, database (main); gyökér koordináció (master). Commit és remote nincs; fájlok még untracked állapotban.
- Ellenőrzések: frontend npm install (0 audit sérülékenység), npm run lint és npm run build sikeres. Backend ./mvnw.cmd verify sikeres, H2 context smoke teszttel. Database docker compose --env-file .env.example --profile tools config --quiet sikeres.
- A Spring Initializr 4.2.0.RELEASE parentet generált; a Maven Centralban létező 4.2.0 értékre javítva.
- Docker engine nem fut. Valódi MariaDB-kapcsolat, migráció és end-to-end futás NEM ellenőrzött.
- A root .gitignore szándékosan kizárja a termékrepo-kat. Külön commit/push szükséges; gyökér commit nem menti azokat.
- Következő: Docker Desktop indítás, saját database/.env jelszavak, DB-indítás/migráció, backend, frontend, health ellenőrzés. Utána csapatfelelősök és remote-ok.
- Minden agent olvassa AGENTS.md-t, foglaljon feladatot és munkamenet végén hagyjon saját handoffot. A helyi MD nem helyettesít megosztott koordinációt.
