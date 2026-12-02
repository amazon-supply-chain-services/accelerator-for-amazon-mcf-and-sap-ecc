# Outbound package: Amazon MCF fulfillment orders from SAP ECC

Sample integration flows that connect SAP ECC to Amazon Multi-Channel Fulfillment (MCF) on SAP Business Technology Platform (BTP) Integration Suite, using the [Selling Partner API (SP-API)](https://developer-docs.amazon.com/sp-api/). They turn SAP outbound deliveries into MCF fulfillment orders, then post Amazon's shipment and cancellation events back to the delivery.

This is one of three independent packages in this repository. See the [repository README](../README.md) for the others and the [overview](../docs/Overview.md) for how they fit together.

## Overview

| Stage | What it does | Result in SAP |
|---|---|---|
| **Create fulfillment order** | Reads an ECC delivery, builds the SP-API `createOrder` request and submits it to Amazon MCF | The Amazon fulfillment order id on the delivery header |
| **Shipment events** | Receives Amazon's shipment event, confirms picking, updates dates and tracking, posts Goods Issue | Delivery picked and goods issued |
| **Cancellation events** | Receives Amazon's cancellation event and zeroes out the cancelled quantities | Delivery updated for the cancelled quantity |

Key characteristics:

- **MCF via SP-API.** All flows integrate with Amazon MCF through SP-API directly.
- **RFC/BAPI connectivity.** SAP ECC is read and written over RFC/BAPI through SAP Cloud Connector (not OData).
- **Self-contained.** No external base package is required. Import and configure the flows in a single CPI package. The package ships its own Groovy script collection (`iFlows/Reusable Groovy Scripts for Amazon accelerators`, id `Reusable_Groovy_Scripts_for_Amazon_accelerators`), which the flows reference.

## Architecture

```
┌─────────────┐     Cloud Connector      ┌─────────────────────┐       SP-API        ┌─────────────┐
│   SAP ECC   │◄──────(RFC/BAPI)─────────►│  SAP BTP Integration │◄────(REST/JSON)────►│  Amazon MCF │
│             │                           │       Suite (CPI)    │                     │  (SP-API)   │
└─────────────┘                           └─────────────────────┘                     └─────────────┘
```

![Outbound: SAP delivery to Amazon fulfillment order, and events back](../docs/images/outbound-flow.png)

- **Order creation (SAP to Amazon):** deliveries created in SAP ECC are extracted via RFC/BAPI, transformed to SP-API format, and submitted to Amazon MCF as fulfillment orders. The Amazon fulfillment order id is stamped back onto the ECC delivery document header to mark it as processed.
- **Events (Amazon to SAP):** shipment and cancellation events are delivered by Amazon MCF to an **Amazon SQS** queue. A dedicated SQS listener iFlow polls the queue using the SAP BTP **Amazon Web Services (AWS) adapter** and hands each event to the event router, which routes it to the appropriate handler flow (Shipment or Cancel). That handler transforms the event and posts back to ECC via RFC/BAPI to update the existing delivery document: confirming picking, updating dates and tracking, posting Goods Issue, or zeroing out cancelled quantities.

## Integration Flows

| Flow | Direction | Description |
|------|-----------|-------------|
| Create Fulfillment Order in Amazon MCF From ECC | SAP → Amazon | Creates a fulfillment order in Amazon MCF from an ECC delivery document (fetches ship-to address, submits to SP-API, and stamps the order ID back on the delivery header) |
| Sync All Fulfillment Orders from SAP ECC to Amazon_MCF | SAP → Amazon | Batch replication of all eligible orders from ECC to Amazon MCF |
| Sync Selected Fulfillment Orders from SAP ECC to Amazon ECC | SAP → Amazon | Selective order replication based on filter criteria |
| Receive Delivery Notifications via SQS | Amazon → SAP | Polls the Amazon SQS queue using the SAP BTP AWS adapter and forwards each delivery notification to the event router (via ProcessDirect). Basic reference implementation, enhance as needed |
| Receive Delivery Event from Amazon MCF To ECC | Amazon → SAP | Event router, receives notifications from the SQS listener and routes each to the appropriate handler based on event type |
| Receive Package Delivery Fulfillment from Amazon MCF To ECC | Amazon → SAP | Processes shipment events, updates the delivery document, confirms picking, and posts Goods Issue in ECC |
| Receive Package Delivery Cancel from Amazon_MCF To ECC | Amazon → SAP | Receives and processes order cancellation events |

## Prerequisites

- SAP ECC 6.0 (EHP 7.5)
- SAP BTP Integration Suite (Cloud Integration capability)
- **SAP Cloud Connector**, installed and configured on SAP BTP for RFC/BAPI access to SAP ECC
- Amazon Selling Partner API credentials (client ID, client secret, refresh token)
- An Amazon SQS queue that receives the MCF shipment and cancellation notifications, for the event flows

## Setup

The steps below are a high-level overview. For detailed, step-by-step configuration, including per-iFlow parameters, SAP Cloud Connector and RFC destination setup, credential aliases, and event delivery, see the **[Setup Guide](docs/Setup_Guide.md)**.

1. **Create a new package** in SAP BTP Integration Suite for the MCF-ECC flows.
2. **Import the iFlows** from `iFlows/` in this package:
   - From within each iFlow folder, create a zip that includes hidden files (e.g., `.project`):
     - macOS/Linux: `cd <iFlow folder> && zip -r <FlowName>.zip .`
     - Windows (PowerShell): `cd <iFlow folder>; Compress-Archive -Path .\* -DestinationPath <FlowName>.zip`
   - Import the zip into your CPI package
3. **Configure SAP Cloud Connector:**
   - Add a mapping for your SAP ECC system (RFC destination)
   - Ensure the required BAPIs/RFCs are exposed (see [docs/MCF_SAP_ECC_Integration_Flows_Technical_Design.md](docs/MCF_SAP_ECC_Integration_Flows_Technical_Design.md) for the full list of RFC/BAPI calls per flow)
4. **Configure credentials** in SAP BTP Secure Store:
   - `Amazon_SP_REST_Credentials`: SP-API client ID and secret
   - `Amazon_SP_REST_Refresh_Token`: SP-API refresh token
   - ECC credentials are configured on the BTP RFC Destination (not in the Secure Store)
5. **Update `parameters.prop`** in each iFlow with your environment-specific values (RFC destination name, plant, shipping point, etc.)
6. **Event delivery** (event flows): Amazon MCF publishes shipment and cancellation notifications to an **Amazon SQS** queue. The **Receive Delivery Notifications via SQS** iFlow polls that queue using the SAP BTP **Amazon Web Services (AWS) adapter** and forwards each message to the event router. Configure the AWS adapter's queue, region, and credential aliases as described in the [Setup Guide](docs/Setup_Guide.md#step-6-event-delivery-setup-inbound-flows).

## Documentation

- **[AWS Blog: MCF Accelerator for SAP](https://aws.amazon.com/blogs/awsforsap/expanding-amazons-supply-chain-capabilities-for-sap-customers-multi-channel-fulfillment-accelerator/)**: overview of the accelerator, the business use cases it supports, and how it extends Amazon's supply chain capabilities to SAP customers.
- **[Setup Guide](docs/Setup_Guide.md)**: step-by-step configuration and deployment, including per-iFlow parameters, Cloud Connector and RFC destination setup, credential aliases, and event delivery.
- **[Technical Design](docs/MCF_SAP_ECC_Integration_Flows_Technical_Design.md)**: flow architecture, RFC/BAPI calls per flow, and sequence diagrams.
- **[ECC Trigger Configuration Guide](docs/ECC_Trigger_Configuration_Guide.md)**: optional ECC-side NACE output determination setup to trigger real-time order push.
- **[Testing and validation](test/README.md)**: offline JUnit test harness (no SAP or Amazon access needed) plus sample payloads validating the outbound create-order and event flows.

## SP-API Version

This package uses:

- **Fulfillment Outbound API v2026-07-04** for outbound order creation (SAP → Amazon).
- **Fulfillment Outbound API 2020-07-01 notifications** (`FulfillmentOrderStatusNotification`) for Shipment (`EventType` = `Shipment`) and Cancel (`EventType` = `Order`) events (Amazon → SAP).

## Testing

An offline test harness is included under [`test/`](test/README.md). It validates the SP-API **2026-07-04** transformation logic **without a SAP BTP / Cloud Integration runtime, without SAP ECC, and without any Amazon connectivity**. It runs the real production Groovy transformation scripts from the `iFlows/` folders against sample payloads and compares the produced output (SP-API `createOrder` JSON for the order flow; RFC/BAPI XML for the event flows) to expected fixtures. The harness is for experimental and development use only; production use needs a licensed SAP BTP Cloud Integration environment. See the [repository README](../README.md#testing) and [NOTICE](../NOTICE) ("Test Harness") for the harness scope and what it does and does not include.

Run it (JDK 17 to 21; Gradle 8.8 does not support JDK 24 and later):
```
cd outbound/test
export JAVA_HOME=/path/to/jdk-21
./gradlew test
```

## Third-Party Attribution

The internal BTP processing routines in this package (Groovy scripts, mapping patterns) are derived from the [SAP API Business Hub Integration Recipes](https://github.com/SAP/apibusinesshub-integration-recipes/tree/master/Recipes/for/amazonmcfandbuywithprimeacceleratorsforsaps4hana), originally published by SAP SE under the Apache License 2.0. The ECC interface layer (RFC/BAPI integration) is original work by Amazon. See [NOTICE](../NOTICE) and [MODIFICATIONS.md](../MODIFICATIONS.md) for details.

## License

This project is licensed under the Apache License 2.0. See [LICENSE](../LICENSE).
