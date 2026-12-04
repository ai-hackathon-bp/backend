# Struktúra
## Frontend
React + TypeScript + Vite. src/app: összeszerelés; src/features/<feature>: UI, hook, teszt; src/shared/api: HTTP adapter; src/shared/ui: közös komponensek. Könyvtár csak valódi kóddal jöjjön létre.
Feature más feature belső fájlját ne importálja; publikus exportot használjon. VITE_ változó publikus, titkot nem tartalmazhat.
Fejlesztéskor /api és /actuator/health proxy a 8080-as backendhez. Éles reverse proxy külön feladat.
## Backend
Java 21, Spring Boot, Maven wrapper. com.hackathon.backend.<feature> csomagonként api (controller/DTO), application (use case/tranzakció), domain (szabály), infrastructure (perzisztencia/integráció). Csak szükség szerinti rétegek.
DTO az API-határon, JPA entity nem publikus szerződés. Validáció a bemeneten. REST prefix: /api/v1. API-szerződés: backend/docs/api, bemenet/kimenet/hibák példáival.
## Database
MariaDB Compose. migrations/: egyetlen hiteles sémaforrás; seed/: csak opcionális fejlesztői adatok.
Flyway migrációt a database migrate szolgáltatás futtat; backend Hibernate csak validate módban.
Fájlnév: V<UTC timestamp>__<description>.sql. Ütközést integráció előtt ellenőrizd; alkalmazott migráció nem írható át.
Integráció: kompatibilis séma-bővítés, backend, frontend; bontó törlés külön kiadásban. UTC, utf8mb4, DB port csak loopbackre kötve.
Éles jogosultságszétválasztás, mentés/visszaállítás, hitelesítés és deployment külön feladat.
