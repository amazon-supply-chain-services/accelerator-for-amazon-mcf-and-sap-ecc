# Data map: which recorded files belong to which event

The four recorded runs use the same Amazon sandbox event (EventId `a0c5ce82d66e0d32079fbc321db8fde05ad4`, facility A2BM, merchant `A1U5RF6I8HRI73`, ECC plant 1200, storage location 0002). They differ in ChangeId, TransactionType and SKU. `A` = recorded (`actual_`), `S` = made up (`synth_`). Every `actual_` file is listed with its source in [SOURCES.md](SOURCES.md).

| Scenario | ChangeId | TransactionType and SKU | Dedup key | Material document | Recorded (A) | Made up (S) |
|---|---|---|---|---|---|---|
| ice-01 happy path | `...ad556` | FOUND, TG60 | `NPB3LMX7MK3H7NYUAXBM` | 4900000121/2026 | R3: ICEIncoming, ICEDuplicateCheck, GoodsMovementRequest, ICEMappingResult, GoodsMovementResponse | the dedup entry the run wrote (`synth_ice-02_dedup_entry.json`) |
| ice-02 duplicate | `...ad556` (same text as ice-01) | FOUND, TG60 | `NPB3LMX7MK3H7NYUAXBM` | names 4900000121/2026 | R3: ICEIncoming, ICEDuplicateCheck, Last Error, Exception Message (as pasted: the ICEDuplicateCheck text), Exception Cause, Stacktrace; R2: Exception Message, Exception Cause, Stacktrace | the stored entry the Get returned (the same derived file) |
| ice-03 no Value Mapping entry | `...ad557` | FOUND123, TG60 | `TINQYNPU2WLF6IJFTFHC` | none | R2: ICEIncoming; R3: ICEDuplicateCheck, ICEMappingResult | R3's own ICEIncoming (the same text as R2's) |
| ice-04 SAP rejects | `...ad557` | FOUND, TG602 | `TINQYNPU2WLF6IJFTFHC` | none | R3: ICEIncoming, ICEDuplicateCheck, ICEMappingResult, GoodsMovementRequest, GoodsMovementResponse (E M3/351), ICERejected | the DLQ message headers (derived by the tests from the flow's own Content Modifier) |
| variants | | | | | | `synth_ice-05` (two mapped items), `synth_ice-06` (first item unmapped), `synth_ice-07` (no SKU), `synth_ice-08` (no material document, no RETURN row), `synth_ice-09` (warning row only), `synth_ice-10` (row of type A) |

ice-03 and ice-04 share the dedup key because the key is made from ChangeId and the first EventId only. The ice-03 run posted nothing and wrote no entry, so ice-04 was not a duplicate.

Not recorded at all: R1's `ICEReceived` attachment, R2's `ICEIncoming` of the happy path, the DLQ message that ice-04 left in `ICE_JMS_DLQ`, any run of R4.
