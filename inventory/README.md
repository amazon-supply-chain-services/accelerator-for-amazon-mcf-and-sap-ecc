# Inventory package: Inventory Change Events

Sample integration flows that post the matching goods movement in SAP ECC for every change Amazon reports in the inventory it holds for a merchant: receipts, shipments, losses, finds, disposition changes and ownership changes. They run on SAP Business Technology Platform (BTP) Integration Suite and receive the **Inventory Change Event (ICE)** notifications through Amazon SQS.

This is one of three independent packages in this repository. See the [repository README](../README.md) for the others and the [overview](../docs/Overview.md) for how the stages fit together.

## Overview

Amazon sends one `InventoryLevelChange` transaction per change. The flows store it, look up the SAP movement type in a Value Mapping table, and post one material document per transaction with `BAPI_GOODSMVT_CREATE`.

Key characteristics:

- **Event-driven.** Amazon delivers each event to an SQS queue; a listener flow moves it into a BTP JMS queue; a queue reader hands it to the business flow.
- **Movement rules are data.** The movement type (`MOVE_TYPE`) and reason (`MOVE_REAS`) of each change come from a Value Mapping artifact keyed by transaction type, reason, facility type, disposition and sign. A business analyst edits it in the Integration Suite web UI; no flow is redeployed. A change with no entry in the table is ignored: no error, no retry, no email.
- **Configured, not coded.** Plant, storage location, unit of measure, GM code, header text, posting-date mode, queues, retries and the RFC destination are iFlow parameters.
- **Each event is processed once.** The key is a hash of the `ChangeId` and the first item's `EventId`, kept in a BTP Data Store and also sent to SAP as the document reference. A repeated event is rejected with an error that names the first material document and is not retried.
- **Rejections are parked, not lost.** When SAP answers with an error (for example a material that is not maintained in the plant), the event is parked in a dead-letter queue with the reason. A technical failure is retried with exponential backoff and parked once the retry count is reached.
- **Visible in BTP Monitor.** Each run carries the SKU in the Application Message ID, and attachments show the event, the duplicate check, the mapping decision per item, the BAPI request and response.
- **Self-contained.** The package ships its own copy of the Groovy script collection its flows call (`iFlows/common`).

## Architecture

```
┌─────────────┐   Cloud Connector    ┌───────────────────────┐     Amazon SQS     ┌─────────────────────┐
│   SAP ECC   │◄───(RFC/BAPI)───────►│ SAP BTP Integration    │◄───(notification)──│ Amazon              │
│ goods mvmt. │                      │ Suite (CPI)            │                    │ Inventory Change    │
└─────────────┘                      └───────────────────────┘                    │ Events              │
                                                                                   └─────────────────────┘
```

SQS, then R1 (listener), the JMS queue, R2 (queue reader with retry), R3 (business flow), and then `BAPI_GOODSMVT_CREATE` in SAP ECC. R3 parks an SAP rejection in the dead-letter queue; R2 parks a technical failure that keeps failing.

## Integration Flows

| Flow | Trigger | Description |
|---|---|---|
| R1 Receive Inventory Change Events via SQS | SQS poll | Picks up each event with the SAP BTP AWS adapter and stores it unchanged in a JMS queue |
| R2 Read Inventory Change Events from Message Queue | JMS queue | Hands each event to R3. On a technical error it retries with backoff, then moves the message to the dead-letter queue. A rejected duplicate is consumed without a retry |
| R3 Receive Inventory Change Event from Amazon MCF To ECC | ProcessDirect | Computes the dedup key and checks the Data Store, maps each item through the Value Mapping, posts one `BAPI_GOODSMVT_CREATE`, records the event as processed. A rejection from SAP is parked in the dead-letter queue |
| R4 TEST - ICE HTTP Test Harness | HTTPS | Test entry: posts an event JSON straight to R3 |
| ICE Value Mapping | n/a | The decision table (`AmazonICE` to `SAP`) that gives `MOVE_TYPE` and `MOVE_REAS` per kind of change |

`iFlows/common` holds the `Reusable Groovy Scripts for Amazon accelerators` collection with the Groovy scripts the flows call from their Log steps. Its id is `Reusable_Groovy_Scripts_for_Amazon_accelerators_Inventory`, which R1, R2 and R3 reference. Import and deploy it first.

The event is read in any of three shapes: the Amazon event (`data.InventoryLevelChangeTransaction`), the SQS notification envelope (`Payload`) or the bare transaction.

## Prerequisites

- SAP ECC 6.0 (EHP 7.5)
- SAP BTP Integration Suite (Cloud Integration capability)
- **SAP Cloud Connector**, installed and configured on SAP BTP for RFC access to SAP ECC
- An Amazon SQS queue subscribed to Inventory Change Event notifications for your Amazon account (a one-time SP-API Notifications setup, outside the flows)
- The AWS access and secret key aliases for that queue in the BTP Secure Store

## Setup

The steps below are a high-level overview. The design document lists every parameter, the posting rules and the BAPI call.

1. **Create a new package** in SAP BTP Integration Suite for the inventory flows.
2. **Import the script collection** from `iFlows/common` first, then the Value Mapping and the four iFlows:
   - From within each folder, create a zip that includes hidden files (for example `.project`):
     - macOS/Linux: `cd <folder> && zip -r <Name>.zip .`
     - Windows (PowerShell): `cd <folder>; Compress-Archive -Path .\* -DestinationPath <Name>.zip`
   - Import each zip into the package and deploy. Deploy R3 before R2 and R2 before R1, so each flow's ProcessDirect or JMS counterpart exists before it is called.
3. **Maintain the Value Mapping:** open `ICE Value Mapping` in the Integration Suite UI and set the movement type and reason for each kind of change you want posted. [`docs/ICE_ValueMapping_UI_Import.csv`](docs/ICE_ValueMapping_UI_Import.csv) lists the shipped rows in the UI import format.
4. **Configure SAP Cloud Connector:** add a mapping for your SAP ECC system (RFC destination); the flow calls `BAPI_GOODSMVT_CREATE` with a transaction commit.
5. **Update `parameters.prop`** of each flow with your environment values: SQS queue name, AWS account number, region and credential aliases (R1), queue names and retry count (R1, R2), RFC destination, plant, storage location, GM code, unit of measure, header text and posting-date mode (R3). The shipped R1 file carries a placeholder for the AWS account. Replace it as listed in [Placeholder values to replace](#placeholder-values-to-replace) before you deploy.
6. **Event delivery:** point R1's AWS adapter at the queue that receives the notifications.

## Placeholder values to replace

The shipped files contain an example value in place of the AWS account. Set it in the iFlow's **Configure** tab after import, or in its `parameters.prop` before you zip the flow. The path is relative to `inventory/iFlows/`; the file is at `<flow folder>/src/main/resources/parameters.prop`.

| Flow | Parameter | Placeholder | Replace with |
|------|-----------|-------------|--------------|
| `R1 Receive Inventory Change Events via SQS` | `ICE SQS Account Number` | `123456789012` | The AWS account that owns the SQS queue the notifications arrive on |

The inventory flows send no alert email and use no inbound configuration id, so this is the only value to set.

To find it, run this from the `inventory/` folder:

```
grep -rn "123456789012" iFlows --include=parameters.prop
```

The same placeholder also appears in files you do not need to change:

- **Design document:** [ICE design](docs/ICE_Architecture_Design.md) shows `123456789012` in its configuration table.
- **Test files:** the tests that read R1's parameters use `123456789012`, and one test asserts that the account is not written as a literal in the channel (it checks for `210987654321`). The notification fixtures under `test/samples` and `test/expected` hold the SP-API application id `amzn1.sp.solution.00000000-0000-0000-0000-000000000000`. The tests compare these values with each other, so leave them as they are.

## Documentation

- **[Inventory Change Events design](docs/ICE_Architecture_Design.md)**: the four flows, the event contract, posting rules, error handling, configuration, idempotency and logging.
- **[Testing and validation](test/README.md)**: offline JUnit harness with recorded and hand-written events, and the scenario catalogue.

## Testing

An offline test harness is included under [`test/`](test/README.md). It runs the real Groovy scripts of the flows in their step order, with a stand-in for every adapter and for the Value Mapping API, against recorded and hand-written fixtures, **without a SAP BTP runtime, SAP ECC or Amazon connectivity**. It is for experimental and development use only; production use needs a licensed SAP BTP Cloud Integration environment. See the [repository README](../README.md#testing) and [NOTICE](../NOTICE) ("Test Harness").

```
cd inventory/test
export JAVA_HOME=/path/to/jdk-21
./gradlew test
```

## License

This project is licensed under the Apache License 2.0. See [LICENSE](../LICENSE).
