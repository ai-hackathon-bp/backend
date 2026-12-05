# BasketTwin backend

Java 21, Spring Boot, Maven, MariaDB and Flyway. Owns the shopping calculation, authenticated receipt feedback loop, private uploads and persistent Digital Twin. Five AI interfaces use deterministic mocks.

Follow [the full setup and demo guide](https://github.com/ai-hackathon-bp/database) to clone all three repositories side by side and run Docker Compose. Compose applies the authoritative migrations in `src/main/resources/db/migration` automatically.

For local development, start MariaDB from the sibling `database` checkout, then run `SPRING_PROFILES_ACTIVE=demo COOKIE_SECURE=false ./mvnw spring-boot:run` here. Configure database environment variables when using non-default credentials. A Java 21 JDK is required. Test with `./mvnw -Dapi.version=1.44 verify`; Docker must be running for MariaDB Testcontainers.

[REST API](https://github.com/ai-hackathon-bp/database/blob/main/docs/API.md) · [AI integration](https://github.com/ai-hackathon-bp/database/blob/main/docs/AI_INTEGRATION.md) · [Architecture](https://github.com/ai-hackathon-bp/database/blob/main/docs/ARCHITECTURE.md)
