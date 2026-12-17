# S5 Batch C demo

**Batch C PASS · 2026-12-17**. Root Maven exit 0, 442 JUnit, 18 Vitest và 15 Playwright, zero failure/error/skip. Kiểm tra SHA-256 574 source paths và 8 JAR. [Root XML](../../logs/s5-batch-c/20261217T044341431Z-14428/root-verify.summary.xml) · [Gate summary](../../logs/s5-batch-c/20261217T044341431Z-14428/batch-c-gates.json).

Use the isolated synthetic lab from [S5 deployment](bootstrap.md#s5-isolated-deployment). The candidate uses PostgreSQL 16.16, RabbitMQ 4.4.2-management with Ra 3.2.0, Keycloak 26.8.3 and Moodle 4.5.17. The Accounting simulator is a separate SOAP service with its own ledger. The demo covers the single-node MVP. The browser journeys each start from a dedicated seed and can be replayed independently.

| Phase | Steps and expected result | Verification |
| --- | --- | --- |
| Student | Sign in with code + PKCE. Read your profile and sections. Register with an available seat, confirm the same-key result, and cancel. Open the invoice list and observe the core and sync statuses. Confirm Moodle enrolment or absence with the authorized witness. | `WebStudentBrowserIT`, `FullSystemPerformanceIT`, `MoodleRuntimeAcceptance` |
| Academic Admin | Create and update a course, create a section, publish, prepare the term and wait for READY. Open registration. At or after the scheduled deadline, close the term or observe the scheduler close it. Confirm the VERIFIED immutable snapshot before passing the term to Finance. | `WebAcademicBrowserIT` covers publish/prepare/open. Closure and verified snapshot are shown by the full-system and Finance fixtures. |
| Finance Admin | Read the fee-policy ETag, finalize after closure, verify invoice lines and record a simulated payment. Reuse the original idempotency key. Show PAID and verify the immutable payment ID and reference through Accounting SOAP read-back. | `WebFinanceBrowserIT`, `FullSystemPerformanceIT`, `RestartPersistenceIT` |
| System Admin | Open Integration tasks, inspect task detail and audit, schedule authorized reconciliation, and verify the audit reason. Check that remote degradation is reported separately from core readiness. Show Finance access denial for the System route. | `WebSystemBrowserIT`, `GatewaySecurityIT`, `ComposeSmokeIT` |
| Analytics | Compare FRESH, STALE and INCOMPLETE using their own fixtures. Show INCOMPLETE for missing required inputs and verify current freshness after reconciliation. Compare exact billed/paid amounts and the resolved integration failure alert. | `WebAnalyticsBrowserIT`, `AnalyticsOperationsIT`, `AnalyticsQuorumObserverIT` |
| Fault and recovery | Pause Moodle in the dedicated demo lab, show the registration remains ACTIVE and ESB reports RETRYING. Resume Moodle and show SUCCESS and membership. For coordinated restore, inspect the original-event receipt, authenticated Analytics certification and the single Accounting ledger row. | [Fault evidence](../../logs/s5-batch-c/t097-patched-full-20261216T103803576Z/fault-window-summary.json) · [AT-111/160 evidence](../../logs/s5-batch-c/t098-recovery-nocopy-20261216T113934848Z/recovery-report/results.json) |

### Reproduce the browser scenes

From the pinned candidate and isolated Moodle fixture, set `SDU_TEST_MOODLE_PROJECT` and `SDU_TEST_MOODLE_PORT`. Install the pinned web dependencies with `npm ci` and the corresponding Playwright Chromium. Set `SDU_BATCH_C_RECORD_DEMO=true` and `SDU_BATCH_C_EVIDENCE` to an existing operator-only directory. Run the Java infrastructure browser suites with the prepared executable JARs. The suites launch Web/Gateway, provision synthetic data and route requests through the real services. The media files contain browser viewport footage from the synthetic lab. Keep credentials, browser network traces, backup archives and raw evidence restricted.

```powershell
.\mvnw.cmd -B -ntp -pl tests/infrastructure "-Dit.test=WebStudentBrowserIT,WebAcademicBrowserIT,WebFinanceBrowserIT,WebSystemBrowserIT,WebAnalyticsBrowserIT,FoundationSmokeIT" integration-test failsafe:verify@infrastructure-integration-tests
```

### Recordings and test receipts

T-100 recorded 12 synthetic Playwright cases across the four roles and Analytics. The WebM manifest lists paths, SHA-256, dimensions and playback duration. The clips are short automation recordings. The final-frame contact sheet was checked for readability and visible credentials or personal data. The fault and coordinated restore scenes use the measured evidence linked above. Browser reports passed 12/12, JUnit passed 7/7 integration tests and 39/39 unit tests, and Gitleaks passed on the media metadata and XML. [Recording manifest](../../logs/s5-batch-c/t100-demo-20261216T155213881Z/recordings-manifest.json) · [Browser report](../../logs/s5-batch-c/t100-demo-20261216T155213881Z/media-and-browser.summary.txt) · [Contact sheet](../../logs/s5-batch-c/t100-demo-20261216T155213881Z/artifacts/recordings/review-contact-sheet.png) · [JUnit summary](../../logs/s5-batch-c/t100-demo-20261216T155213881Z/summary.txt).
