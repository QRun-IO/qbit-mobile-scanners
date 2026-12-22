# Security policy

This project is an initial development implementation. Security fixes are maintained on `develop`; no production release or long-term support line has been published yet.

Report suspected vulnerabilities privately to **security@qrun.io**. Include the affected commit/version, a minimal reproduction with synthetic data, the impact and relevant environment details. Do not open a public issue containing exploit details, passwords, device credentials, real scans or private identifiers. The QRun-IO maintainers coordinate investigation and disclosure.

## Security boundaries

- User authentication and device approval are both required. Installation IDs and reported hardware properties are not proof of device identity.
- Device tokens are supplied in HTTP headers and stored as hashes in a private table. They are not native QQQ process inputs.
- The host must enable `enforcePermissionsInCoreActions=true` and restrict `mobile.admin` separately from `mobile.scan`.
- Approval is checked for each scan, including async/resumed work. Direct mutations and private credential reads through generic table APIs are blocked.
- Scan event IDs make retries idempotent; server-derived user/device provenance is not accepted from client fields.

Use HTTPS for deployed servers and an appropriate production identity provider, database, backup and secret-management configuration. The loopback H2 demo and its sample accounts are for local development. Clearing app data or losing enrollment credentials requires fresh enrollment and administrator approval.

Keep dependency updates and security checks enabled. Physical TC22 acceptance, production authentication configuration and a deployment review are still required before a production rollout.

## Report a vulnerability privately

Email security@qrun.io with the affected version or commit, the impact and a reproduction using synthetic data.
Keep credentials, customer data and vulnerability details out of public issues.
The QQQ security team targets an initial response within 24 hours and assessment within 3 business days.

## Supported versions for QQQ 4.3

The 4.3 candidates are for testing. After general availability, the planned 12-month support period
for the QQQ 4.3.x line runs through December 2027. The `release/4.3` branch will receive bug fixes
and security patches, including CVE fixes, without breaking changes. Report the component version
alongside the QQQ version because they are versioned independently.
