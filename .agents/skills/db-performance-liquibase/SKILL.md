---
name: db-performance-liquibase
description: >-
  Guidelines for database query optimization, PostgreSQL indexing, R2DBC batching,
  and safe Liquibase migrations in SalesCRM. Activate when modifying repositories,
  services with DB queries, R2DBC pool config, or Liquibase changelogs.
---

# Database Performance & Liquibase Safety Skill

Follow these rules whenever working on database queries, repositories, R2DBC configuration, or Liquibase migrations in this project.

## 1. Liquibase Schema Safety
- **Never alter, rename, or modify existing columns** on existing tables.
- **If new fields are needed**, add a **new column** (`<addColumn>`) or create a **new table** (`<createTable>`) in a new changelog rather than altering existing columns.
- **Verify exact table and column names** against existing files in `src/main/resources/config/liquibase/changelog/` before writing new changelogs.
- **Prefer additive changes** (`<createIndex>`, `<addColumn>`, `<createTable>`) over destructive or alterative changes.
- **Register every new changelog** in `src/main/resources/config/liquibase/master.xml`.

## 2. PostgreSQL Indexing Checklist
Ensure indexes exist for:
- **Foreign keys** (PostgreSQL does not auto-index FKs): e.g. `lead.customer_id`, `lead.ad_id`, `lead.lead_form_id`, `lead_preference.lead_id`, `ad_set.campaign_id`, `ad.ad_set_id`.
- **External / lookup keys**: `external_id`, `customer.phone_number`, `customer.email`.
- **Filter & sort columns**: `lead(status, created_time)`, `lead_preference.assigned_to`, `lead_preference.visa_type`, `crm_events_reminders(is_completed, notification_sent, event_date)`, `crm_notifications(user_id, is_read, created_at)`.

## 3. R2DBC & Query Optimization
- **Eliminate N+1 queries**: Never call `repository.findById(...)` or `findOneByLeadId(...)` inside a `Flux` over entities. Batch-load lookup tables in parallel with `Mono.zip` into `Map<ID, Entity>` (using a merge function `(a, b) -> a` to guard against duplicate keys) or use a single SQL query.
- **Avoid unbounded `findAll()`** in hot endpoints or per-row authorization checks (`filterWhen` doing DB calls per item).
- **Precompile regexes**: Declare `Pattern` instances as `private static final`, never inside per-row mapping methods.
- **Connection pooling**: Keep `spring.r2dbc.pool` configured in `src/main/resources/config/application-prod.yml` (`initial-size`, `max-size`, `max-idle-time`, `max-acquire-time`, `validation-query`).
