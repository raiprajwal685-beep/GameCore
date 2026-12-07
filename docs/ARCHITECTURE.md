# Architecture

Single-module Android app with package-level boundaries: UI, domain, data, recognition, performance, monitoring, overlay, and system access.

System operations must be capability-checked, permission-gated, auditable, and reversible. Never interpolate user-controlled values into shell commands. Never bypass thermal protections. Unavailable device metrics must be represented explicitly.

The initial scaffold contains contracts and placeholders; feature implementations are separate milestones.
