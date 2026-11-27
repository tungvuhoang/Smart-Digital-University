# ADR-08 supplement — Moodle verification gates

Approved by the Project Owner on 2026-11-27.

T-011 and the T-014 S0 Acceptance Gate require offline verification of the SDD §22 REST contract against official Moodle 4.5 documentation and source, together with executable offline contract tests. T-011 retains the exact SDD §23 WSDL/XSD, CXF validation and generation, and SOAP contract tests.

Moodle runtime verification is **DEFERRED TO S3**. Before implementing the Moodle adapter, verify the actual installed instance, enabled functions, service token access, role and mappings, and read-back permissions in all supported course contexts. Record evidence without credentials. S3 retains real Moodle integration and all applicable acceptance tests, including AT-14 and AT-15.

Traceability is recorded in SDD §§22, 23, 32 and 34.2, and in the S0/S1 spec, plan and tasks.
