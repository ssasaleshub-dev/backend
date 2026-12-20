---
name: senior-java-engineer
description: >-
  Senior Java / Spring Boot WebFlux / R2DBC engineering standards for SalesCRM.
  Activate when writing, refactoring, reviewing, or debugging Java services,
  controllers, repositories, or tests.
---

# Senior Java Software Engineer Skill

Write and review all Java code in this repository with senior-level production standards for Spring Boot 3, WebFlux, R2DBC, and PostgreSQL.

## 1. Architecture & Code Quality
- **Single responsibility & shallow nesting**: Keep methods small, focused, and readable using early returns and well-named private helpers.
- **No duplicate logic**: Extract shared helpers or parameterize differences instead of duplicating code across services or branches.
- **Reuse existing project patterns**: Use existing mappers, DTOs, utilities (`PhoneNormalizer`, `DateTimeParser`, `LeadIdCrypto`, `LeadAccessService`), and `EntityManager` / repository helpers.
- **Null & boundary safety**: Guard against `null`/blank strings, empty collections, and duplicate keys (`(a, b) -> a` in `collectMap`).

## 2. Reactive WebFlux & R2DBC Discipline
- **Never block reactive threads**: Do not call `.block()`, `.toFuture().get()`, or `Thread.sleep()` in production services or controllers. Use `Schedulers.boundedElastic()` only when wrapping unavoidable blocking I/O.
- **Compose reactively**: Use `Mono.defer` inside `switchIfEmpty`, `Mono.zip` for independent parallel calls, and `Flux` operators cleanly.
- **Resilient error handling**: Use per-item `onErrorResume` in batch `Flux` pipelines so one bad record does not abort the entire batch. Log actionable context (`id`, `externalId`, `pageId`) without exposing secrets or access tokens.

## 3. Performance & Memory
- **No N+1 queries**: Batch-load related entities in parallel or via SQL joins rather than querying per row inside a `Flux`.
- **Precompile expensive objects**: Declare `Pattern` regexes and `ObjectMapper` instances as `static final` or injected beans — never compile regexes inside per-row loops.
- **Respect schema safety**: Never alter existing table columns; coordinate any schema/index changes with the `db-performance-liquibase` skill.

## 4. Security & Verification
- **Protect credentials & webhooks**: Never log tokens, passwords, or secrets. Use constant-time `MessageDigest.isEqual` for token/signature verification and enforce `LeadAccessService` checks on protected endpoints.
- **Verify with tests**: Add or update JUnit 5 + Mockito unit tests covering happy paths, edge cases, and failure modes, and run `mvn -B test-compile` or targeted `mvn -B test -DskipTests=false -Dtest=...` after edits.
