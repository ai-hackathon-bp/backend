# Backend
Java 21, Spring Boot, Maven wrapper. Előbb DB-indítás és migráció.
PowerShell: `$env:DB_PASSWORD = '<saját helyi jelszó>'`, majd `./mvnw.cmd spring-boot:run`.
Ellenőrzés: `./mvnw.cmd verify`. Linux/macOS: ./mvnw.
Health: /actuator/health. DB_URL, DB_USER és PORT opcionális.
Context smoke teszt H2-t használ: nem bizonyít MariaDB-kompatibilitást; SQL-t MariaDB-n is ellenőrizd.
