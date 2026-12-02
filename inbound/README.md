# Inbound package: Plan, Shipment and Shipment Notification

Sample integration flows that connect SAP ECC to the Amazon **Unified Inbounding (UIB)** API on SAP Business Technology Platform (BTP) Integration Suite. They send stock transport orders (STOs) and their deliveries to Amazon as Inbound Plans and Inbound Shipments, and post the goods receipt in SAP when Amazon receives the units.

This is one of three independent packages in this repository. See the [repository README](../README.md) for the others and the [overview](../docs/Overview.md) for how the stages fit together.

## Overview

| Stage | What it does | Result in SAP |
|---|---|---|
| **Inbound Plan** | Turns an STO (document type UB) into an Amazon Inbound Plan and tracks it until Amazon confirms it | Plan id and status on the STO |
| **Inbound Shipment** | Turns the STO's outbound delivery into an Amazon Inbound Shipment with cartons, addresses and dates | Shipment id and status on the delivery |
| **Inbound Shipment Notification (ISN)** | Receives Amazon's receipt notification and posts the goods receipt against the delivery and STO | Goods receipt posted at the receiving plant |

Key characteristics:

- **UIB via SP-API.** The flows call the Unified Inbounding API (version 2026-07-30) with the OAuth2 LWA token flow.
- **RFC/BAPI connectivity.** SAP ECC is read and written over RFC through SAP Cloud Connector (not OData).
- **Real time or scheduled.** SAP can push an IDoc the moment an order or delivery is ready, or a scheduler finds them in SAP.
- **State kept in SAP.** The action marker, plan id, shipment id, status and failure reason are stored in SAP text objects of the STO and the delivery, so a user sees them without opening BTP. A failed plan or shipment is retried from SAP by setting the action `REPROCESS`.
- **Errors are classified.** Each failure is functional, technical or retried. Retried errors go back to a JMS queue with exponential backoff; final failures are written to SAP, emailed to a functional or technical group, and can be parked in a dead-letter queue.
- **Each event is processed once.** Plans and shipments are tracked in a BTP Data Store; notifications are recorded by `NotificationId` and `updatedTime`, so a repeat is rejected.
- **Configured, not coded.** Schedules, SAP text ids, facility, unit and carrier mappings, queues, retries and endpoints are iFlow parameters.
- **Self-contained.** The package ships its own copy of the Groovy script collection its flows call (`iFlows/common`).

## Architecture

```
┌─────────────┐   Cloud Connector    ┌───────────────────────┐    SP-API (HTTPS)    ┌─────────────────────┐
│   SAP ECC   │◄───(RFC/BAPI)───────►│ SAP BTP Integration    │◄───(REST/JSON)──────►│ Amazon Unified      │
│  STO, dlv.  │◄───(IDoc push)───────│ Suite (CPI)            │◄───(Amazon SQS)──────│ Inbounding (UIB)    │
└─────────────┘                      └───────────────────────┘     receipts          └─────────────────────┘
```

- **Plan and Shipment (SAP to Amazon):** an STO or delivery is read from ECC (or pushed as an IDoc), turned into the UIB request, queued in a JMS queue, submitted with retry, and tracked in a Data Store. A poll flow checks each in-flight plan or shipment, confirms or reports constraint violations, and writes the result to the SAP texts.
- **Shipment Notification (Amazon to SAP):** Amazon sends a receipt notification to an SQS queue. A listener flow stores it in a JMS queue, a queue reader hands it to the business flow, and the business flow posts the goods receipt with `BAPI_GOODSMVT_CREATE`.

## Integration Flows

### Inbound Plan (`iFlows/plan`)

| Flow | Trigger | Description |
|---|---|---|
| 01 InboundPlanScheduler | Timer | Finds open STOs in the lookback window and hands one order at a time to flow 03 |
| 02 BuildInboundPlanIDoc | ProcessDirect | Reads the STO data from ECC for one order and builds the Inbound Order IDoc. Read-only |
| 03 CreateInboundPlanFromSTO | ProcessDirect | Orchestrates one order: calls flow 02, sets the in-progress marker in SAP, sends the IDoc to the plan queue |
| 04 SubmitInboundPlan | ProcessDirect | Decides create or update, calls the UIB API, writes the plan id to SAP, stores the plan in the Data Store, handles final errors |
| 05 PollInboundPlan | Timer | Reads the Data Store and calls flow 09 once for each plan in flight |
| 06 ReceiveInboundPlanIDoc | IDoc / SOAP | Receives an IDoc pushed by SAP and forwards it to the plan queue |
| 07 TestInboundPlan | HTTPS | Test entry: runs one STO number through flow 03 |
| 08 ReadInboundPlansFromQueue | JMS queue | Reads one queued IDoc, calls flow 04 and lets the queue redeliver it with backoff on a retried error |
| 09 GetAndConfirmInboundPlan | ProcessDirect | For one plan: polls Amazon, confirms it or reports constraint violations, writes the result to SAP |
| TestBuildInboundPlan | HTTPS | Test entry: runs only the build step and returns the result |

### Inbound Shipment (`iFlows/shipment`)

| Flow | Trigger | Description |
|---|---|---|
| 01 InboundShipmentScheduler | Timer | Finds STO deliveries changed in the lookback window and hands one delivery at a time to flow 03 |
| 02 BuildInboundShipmentIDoc | ProcessDirect | Reads delivery, shipment, handling unit, plan and address data for one delivery and builds the Delivery IDoc. Read-only |
| 03 CreateInboundShipmentFromDelivery | ProcessDirect | Orchestrates one delivery: calls flow 02, sets the in-progress marker, sends the IDoc to the shipment queue |
| 04 SubmitInboundShipment | ProcessDirect | Decides create or update, calls the UIB API, writes the shipment id to the delivery, stores the shipment in the Data Store, handles final errors |
| 05 PollInboundShipment | Timer | Reads the Data Store and calls flow 09 once for each shipment in flight |
| 06 ReceiveInboundShipmentIDoc | IDoc / SOAP | Receives a delivery IDoc pushed by SAP and forwards it to the shipment queue |
| 07 TestInboundShipment | HTTPS | Test entry: runs one delivery number through flow 03 |
| 07b TestBuildInboundShipment | HTTPS | Test entry: runs only the build step and returns the result |
| 08 ReadInboundShipmentsFromQueue | JMS queue | Reads one queued IDoc, calls flow 04 and lets the queue redeliver it with backoff on a retried error |
| 09 GetInboundShipment | ProcessDirect | For one shipment: calls `getInboundShipment`, checks violations once the operation completes, writes the result to the delivery texts |

### Inbound Shipment Notification (`iFlows/isn`)

| Flow | Trigger | Description |
|---|---|---|
| R1 Receive Inbound Shipment Notifications via SQS | SQS poll | Picks up each notification with the SAP BTP AWS adapter and stores it unchanged in a JMS queue |
| R2 Read Inbound Shipment Notifications from Message Queue | JMS queue | Hands each notification to R3. On a technical error it retries with backoff, then moves the message to the dead-letter queue. A rejected duplicate is consumed without a retry |
| R3 Receive Inbound Shipment Notification from Amazon To ECC | ProcessDirect | Checks for a duplicate, finds the delivery and STO from `externalReferenceId`, posts the goods receipt, records the notification as processed. A receipt SAP rejects is parked in the dead-letter queue and emailed |
| R4 TEST - ISN HTTP Test Harness | HTTPS | Test entry: posts a notification JSON straight to R3 |

### Script collection (`iFlows/common`)

`Reusable Groovy Scripts for Amazon accelerators` holds the Groovy scripts the flows call from their Log steps. Its id is `Reusable_Groovy_Scripts_for_Amazon_accelerators_Inbound`, which every flow in this package references. Import and deploy it first.

## Prerequisites

- SAP ECC 6.0 (EHP 7.5)
- SAP BTP Integration Suite (Cloud Integration capability)
- **SAP Cloud Connector**, installed and configured on SAP BTP for RFC/BAPI access to SAP ECC
- Amazon Selling Partner API credentials (client ID, client secret, refresh token) with access to the Unified Inbounding API, and an inbound configuration id
- An Amazon SQS queue subscribed to inbound shipment receipt notifications (notification type `INBOUND_SHIPMENT_RECEIPT`) for the Shipment Notification flows
- An SMTP account for the alert emails (the credential alias and addresses are flow parameters)

## Setup

The steps below are a high-level overview. The design documents list every parameter, text id and RFC call per flow.

1. **Create a new package** in SAP BTP Integration Suite for the inbound flows.
2. **Import the script collection** from `iFlows/common` first, then the iFlows from `iFlows/plan`, `iFlows/shipment` and `iFlows/isn`:
   - From within each iFlow folder, create a zip that includes hidden files (for example `.project`):
     - macOS/Linux: `cd <iFlow folder> && zip -r <FlowName>.zip .`
     - Windows (PowerShell): `cd <iFlow folder>; Compress-Archive -Path .\* -DestinationPath <FlowName>.zip`
   - Import each zip into the package, then deploy in this order, so every flow that is called exists before the flow that calls it:
     1. The script collection `Reusable Groovy Scripts for Amazon accelerators`.
     2. A User Credentials entry in Security Material with the alias `EmailAlert` (the SMTP account for the alert emails), before the flows that send alerts.
     3. **Plan:** `02 BuildInboundPlanIDoc`, `03 CreateInboundPlanFromSTO`, `04 SubmitInboundPlan`, `09 GetAndConfirmInboundPlan`, then `01 InboundPlanScheduler`, `05 PollInboundPlan`, `06 ReceiveInboundPlanIDoc` and `08 ReadInboundPlansFromQueue`.
     4. **Shipment:** the same order with the Shipment flows: `02`, `03`, `04`, `09`, then `01`, `05`, `06` and `08`.
     5. **Shipment Notification:** `R3`, then `R2`, then `R1`.
     6. The test flows (`07 TestInboundPlan`, `TestBuildInboundPlan`, `07 TestInboundShipment`, `07b TestBuildInboundShipment`, `R4 TEST - ISN HTTP Test Harness`) are optional; deploy each after the flow it calls.

     Flows 03, 06 and 08 create the JMS queue (`{{planJmsQueue}}` or `{{shipmentJmsQueue}}`) when they deploy, and flow 04 creates the dead-letter queue the first time it parks a message.
3. **Configure SAP Cloud Connector:** add a mapping for your SAP ECC system (RFC destination) and make sure the RFC function modules the flows call are available:
   - Plan: `RFC_READ_TABLE`, `RFC_READ_TEXT`, `BAPI_PO_CHANGE` with `BAPI_TRANSACTION_COMMIT`
   - Shipment: `RFC_READ_TABLE`, `RFC_READ_TEXT`, `RFC_SAVE_TEXT`, `BAPI_DELIVERY_GETLIST`
   - Shipment Notification: `BAPI_DELIVERY_GETLIST`, `BAPI_GOODSMVT_CREATE`
4. **Configure credentials** in SAP BTP Secure Store: the Selling Partner API client credentials and refresh token (the aliases are set in the flow parameters `Selling Partner API Security Material` and `Selling Partner API Security Parameter`), the mail credential for alerts, and the AWS access and secret key aliases used by the SQS listener.
5. **Update `parameters.prop`** of each flow with your environment values: RFC destination, UIB endpoint and inbound configuration id, marketplace id, facility and unit mappings, queue names, alert addresses. The shipped files carry placeholders for the AWS account, the alert mailbox and the inbound configuration id. Replace them as listed in [Placeholder values to replace](#placeholder-values-to-replace) before you deploy.
6. **Event delivery** (Shipment Notification): subscribe the SQS queue to the notification type and point the R1 flow's AWS adapter at it (queue name, account number, region, credential aliases).
7. **Optional, real-time push:** SAP emits the order or delivery IDoc to flow 06 (ReceiveInboundPlanIDoc or ReceiveInboundShipmentIDoc); the SAP-side output configuration is in Appendix F of the Plan and Shipment design documents.

## Placeholder values to replace

The shipped files contain example values in place of account-specific ones. Set each in the iFlow's **Configure** tab after import, or in its `parameters.prop` before you zip the flow. Paths are relative to `inbound/iFlows/`; each `parameters.prop` is at `<flow folder>/src/main/resources/parameters.prop`.

| Flow | Parameter | Placeholder | Replace with |
|------|-----------|-------------|--------------|
| `plan/04 SubmitInboundPlan` | `inboundConfigurationId` | `0123456789` | Your Amazon inbound configuration id. Use the same value in all four flows below |
| `plan/09 GetAndConfirmInboundPlan` | `inboundConfigurationId` | `0123456789` | The same inbound configuration id |
| `shipment/04 SubmitInboundShipment` | `inboundConfigurationId` | `0123456789` | The same inbound configuration id |
| `shipment/09 GetInboundShipment` | `inboundConfigurationId` | `0123456789` | The same inbound configuration id |
| `plan/04 SubmitInboundPlan` | `alertMailFrom`, `alertMailToFunctional`, `alertMailToTechnical` | `alerts@example.com` | Sender address, functional recipients and technical recipients of the alert emails |
| `plan/08 ReadInboundPlansFromQueue` | `alertMailFrom`, `alertMailToTechnical` | `alerts@example.com` | Sender address and technical recipients (this flow has no functional address) |
| `plan/09 GetAndConfirmInboundPlan` | `alertMailFrom`, `alertMailToFunctional`, `alertMailToTechnical` | `alerts@example.com` | As in flow 04 |
| `shipment/04 SubmitInboundShipment` | `alertMailFrom`, `alertMailToFunctional`, `alertMailToTechnical` | `alerts@example.com` | As in Plan flow 04 |
| `shipment/08 ReadInboundShipmentsFromQueue` | `alertMailFrom`, `alertMailToTechnical` | `alerts@example.com` | As in Plan flow 08 |
| `shipment/09 GetInboundShipment` | `alertMailFrom`, `alertMailToFunctional`, `alertMailToTechnical` | `alerts@example.com` | As in Plan flow 04 |
| `isn/R3 Receive Inbound Shipment Notification from Amazon To ECC` | `ISN Alert Mail From`, `ISN Alert Mail To` | `alerts@example.com` | Sender address and recipients of the rejection email (a blank `ISN Alert Mail To` sends none) |
| `isn/R1 Receive Inbound Shipment Notifications via SQS` | `ISN SQS Account Number` | `123456789012` | The AWS account that owns the SQS queue the notifications arrive on |

To find every place at once, run this from the `inbound/` folder:

```
grep -rn -e "0123456789" -e "alerts@example.com" -e "123456789012" iFlows --include=parameters.prop
```

The same placeholders also appear in files you do not need to change:

- **Design document:** [ISN design](docs/ISN_Architecture_Design.md) shows `123456789012` and `alerts@example.com` in its configuration tables.
- **Test files:** the recorded and made-up fixtures under `test/samples` and `test/expected`, and the tests that read them, use `0123456789`, `alerts@example.com` and `123456789012`. They also hold the SP-API application id `amzn1.sp.solution.00000000-0000-0000-0000-000000000000` in the notification fixtures and the SAP user `TESTUSR` in the recorded IDocs and BAPI responses. The tests compare these values with each other, so leave them as they are.

## Documentation

- **[Inbound Plan design](docs/InboundPlan_Architecture_Design.md)**: the nine plan flows, data contracts, the order lifecycle and its text markers, configuration, error classes, SAP read and write catalogs.
- **[Inbound Shipment design](docs/InboundShipment_Architecture_Design.md)**: the delivery flows, the delivery text markers, configuration, error handling, mappings to the UIB request.
- **[Shipment Notification design](docs/ISN_Architecture_Design.md)**: the four notification flows, posting rules, idempotency, configuration.
- **[Testing and validation](test/README.md)**: offline JUnit harness for all three features.

## SP-API versions

- **Unified Inbounding API 2026-07-30** for inbound plans and inbound shipments.
- **`INBOUND_SHIPMENT_RECEIPT` notifications** (SP-API Notifications) for receipts.

## Testing

An offline test harness is included under [`test/`](test/README.md). It runs the real Groovy scripts of the flows in their step order, with a stand-in for every adapter, against recorded and hand-written fixtures, **without a SAP BTP runtime, SAP ECC or Amazon connectivity**. It is for experimental and development use only; production use needs a licensed SAP BTP Cloud Integration environment. See the [repository README](../README.md#testing) and [NOTICE](../NOTICE) ("Test Harness").

```
cd inbound/test
export JAVA_HOME=/path/to/jdk-21
./gradlew test
```

## License

This project is licensed under the Apache License 2.0. See [LICENSE](../LICENSE).
