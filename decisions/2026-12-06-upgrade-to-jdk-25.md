# Decision: Upgrade the backend to JDK 25 (Kotlin 2.3, Gradle 9)

**Date:** 2026-12-06
**Status:** accepted

## Context

The backend targeted JDK 21. The project is moving to JDK 25 (LTS). This needs
more than changing the toolchain:

- Gradle 8.14 cannot run on / provision a JDK 25 toolchain; Gradle 9.1+ is required.
- Kotlin 2.2.x has no `JvmTarget.JVM_25` and falls back to a JVM 24 target, which
  fails Gradle's Java/Kotlin target-consistency check. `JVM_25` arrives in Kotlin 2.3.
- Kotlin 2.3 rejects `@get:JvmName("getIdValue")` on the entity `id` property
  ("'@JvmName' annotation is not applicable to this declaration"), which our
  `Persistable` entities used to avoid a JVM clash with `override fun getId()`.

## Decision

1. JDK 25 everywhere: Gradle toolchain, Kotlin `jvmTarget`, Jib base image
   (`eclipse-temurin:25-jre-alpine`), CI and release workflows, README, standards.
2. Kotlin `2.3.21`, Gradle wrapper `9.9.3`.
3. Entities implementing `Persistable<UUID>` declare `private val id: UUID` plus
   `override fun getId()`, instead of `@get:JvmName`. A private property has no
   generated accessor, so there is no clash; Kotlin callers still use `entity.id`
   and the JPA mapping annotations are unchanged. This supersedes the `@get:JvmName`
   detail of `2026-06-22-jpa-entity-uuid-persistable-pattern.md`; the rest of that
   decision (pre-assigned UUID, `_isNew` flag) is unchanged.
