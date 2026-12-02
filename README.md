# Accelerator for Amazon MCF and SAP ECC

Sample integration flows for connecting SAP ECC to Amazon Supply Chain Services using SAP Business Technology Platform (BTP) Integration Suite and the [Selling Partner API (SP-API)](https://developer-docs.amazon.com/sp-api/).

> 📢 **Read the announcement:** Learn more about this accelerator and how it helps SAP customers use Amazon's fulfillment network in the AWS for SAP blog post, [Expanding Amazon's Supply Chain Capabilities for SAP Customers: Multi-Channel Fulfillment Accelerator](https://aws.amazon.com/blogs/awsforsap/expanding-amazons-supply-chain-capabilities-for-sap-customers-multi-channel-fulfillment-accelerator/).

## About Amazon Supply Chain Services

[Amazon Supply Chain Services](https://supplychain.amazon.com/) provides end-to-end supply chain solutions, from global shipping and bulk storage to fulfillment and last-mile delivery, enabling merchants to leverage Amazon's logistics network for orders across any sales channel. Key services include:

- **Multi-Channel Fulfillment (MCF)**: Fast, reliable fulfillment for orders from any ecommerce channel
- **Amazon Warehousing & Distribution (AWD)**: Upstream bulk inventory storage with auto-replenishment to fulfillment centers
- **Amazon Global Logistics (AGL)**: International shipping from manufacturers to AWD
- **Multi-Channel Distribution (MCD)**: Bulk inventory distribution to wholesalers and B2B partners

This repository is maintained by the Amazon Supply Chain Services (ASCS) Solutions Architecture team.

## Packages

The repository holds three independent packages. Each one is imported into its own SAP BTP Integration Suite package, carries its own script collection, its own documentation and its own offline test harness. Use one, two or all three.

| Package | Folder | What it does | Direction |
|---|---|---|---|
| **Outbound** | [`outbound/`](outbound/README.md) | Creates Amazon MCF fulfillment orders from SAP ECC deliveries, then posts shipment and cancellation events back to the delivery | SAP to Amazon, events back |
| **Inbound** | [`inbound/`](inbound/README.md) | Sends stock transport orders and their deliveries to Amazon as Inbound Plans and Inbound Shipments (Unified Inbounding API), and posts the goods receipt when Amazon receives the units | SAP to Amazon, then receipts back |
| **Inventory** | [`inventory/`](inventory/README.md) | Posts the goods movement for every change Amazon reports in the stock it holds (Inventory Change Events), with movement types from a Value Mapping table | Amazon to SAP |

All three connect SAP ECC through RFC/BAPI over SAP Cloud Connector (not OData). The Amazon side is SP-API for requests and Amazon SQS for event delivery.

## At a glance

The [overview](docs/Overview.md) describes what each package does, what starts each stage and what it leaves in SAP: Outbound (create a fulfillment order, then shipment and cancellation events) and the four Inbound and Inventory stages (plan, ship, receive, track inventory).

## Architecture

![Amazon MCF Accelerator for SAP: outbound, inbound and inventory through SAP Integration Suite and the Amazon APIs](docs/images/architecture-end-to-end.png)

Outbound (blue) and Inbound and Inventory (purple) run as separate flow sets in the Integration Suite. SAP is reached through RFC/BAPI over SAP Cloud Connector, and Amazon through its APIs and Amazon SQS events.

- **Outbound:** deliveries created in SAP ECC become MCF fulfillment orders; shipment and cancellation events come back through SQS and update the delivery.
- **Inbound:** stock transport orders become Inbound Plans and deliveries become Inbound Shipments, by IDoc push from SAP or on a schedule; the plan and shipment ids and status are written back to SAP texts; receipt notifications come back through SQS and post the goods receipt.
- **Inventory:** stock-change notifications come through SQS and post goods movements, with the movement type taken from a Value Mapping that the business maintains.

## Prerequisites

- SAP ECC 6.0 (EHP 7.5)
- SAP BTP Integration Suite (Cloud Integration capability)
- **SAP Cloud Connector**, installed and configured on SAP BTP for RFC/BAPI access to SAP ECC
- Amazon Selling Partner API credentials (client ID, client secret, refresh token)
- For **Inbound**: access to the Amazon Unified Inbounding API, and an SQS queue subscribed to inbound shipment receipt notifications
- For **Inventory**: an SQS queue subscribed to Inventory Change Event notifications

Each package README lists its own prerequisites, setup steps and the placeholder values (AWS account number, alert mailbox, inbound configuration id) to replace before you deploy.

## Repository layout

```
.
├── README.md                this file
├── docs/                    cross-package documentation (Overview.md, diagrams)
├── outbound/                Outbound package
│   ├── iFlows/  docs/  test/  README.md
├── inbound/                 Inbound package (Plan, Shipment, Shipment Notification)
│   ├── iFlows/{plan,shipment,isn,common}/  docs/  test/  README.md
├── inventory/               Inventory package (Inventory Change Events)
│   ├── iFlows/  docs/  test/  README.md
├── LICENSE  NOTICE  MODIFICATIONS.md  CONTRIBUTING.md  CODE_OF_CONDUCT.md
└── .github/                 dependency review workflow
```

## Documentation

- **[Overview](docs/Overview.md)**: what the three packages do and the stages of each, with diagrams.
- **[Outbound package](outbound/README.md)**: setup guide, technical design and ECC trigger configuration for the MCF order flows.
- **[Inbound package](inbound/README.md)**: design documents for the Inbound Plan, Inbound Shipment and Inbound Shipment Notification flows.
- **[Inventory package](inventory/README.md)**: design document for the Inventory Change Event flows.

## Testing

Each package has an offline test harness under its own `test/` folder: [`outbound/test`](outbound/test/README.md), [`inbound/test`](inbound/test/README.md) and [`inventory/test`](inventory/test/README.md). They validate the transformation logic **without a SAP BTP / Cloud Integration runtime, without SAP ECC, and without any Amazon connectivity**: no runtime, no RFC calls, no network.

> **Note:** The offline test harnesses are provided for **experimental/development use only**, to validate transformation logic before deploying to a licensed SAP BTP Cloud Integration runtime. Users are expected to obtain a licensed **SAP BTP Cloud Integration** environment for production use.

Each harness runs the **real** production Groovy scripts from the iFlow folders against recorded or hand-written sample payloads and compares the produced output to expected fixtures. Those scripts import the SAP CPI class `com.sap.gateway.ip.core.customdev.util.Message`, which is only available in a licensed SAP BTP Cloud Integration runtime and is not redistributable, so each harness supplies a small original re-implementation of just the API shape used, plus a `groovy.util.XmlSlurper` compatibility shim. Only API names and signatures are reproduced; the implementations are original Amazon work, and **no SAP code or libraries are included or redistributed** (see [NOTICE](NOTICE), "Test Harness").

Run a package's tests (JDK 17 to 21; Gradle 8.8 does not support JDK 24 and later):
```
cd outbound/test      # or inbound/test, or inventory/test
export JAVA_HOME=/path/to/jdk-21
./gradlew test
```

## Third-Party Attribution

This repository includes internal BTP processing routines (Groovy scripts, mapping patterns) derived from the [SAP API Business Hub Integration Recipes](https://github.com/SAP/apibusinesshub-integration-recipes/tree/master/Recipes/for/amazonmcfandbuywithprimeacceleratorsforsaps4hana), originally published by SAP SE under the Apache License 2.0. The ECC interface layer (RFC/BAPI integration) is original work by Amazon. See [NOTICE](NOTICE) and [MODIFICATIONS.md](MODIFICATIONS.md) for details.

## Disclaimer

This project is provided as sample code only. It is not intended for production use without thorough review, testing, and customization. The authors make no representations or warranties of any kind, whether express or implied. See the [LICENSE](LICENSE) for the full terms.

## Security

See [CONTRIBUTING](CONTRIBUTING.md#security-issue-notifications) for more information.

## License

This project is licensed under the Apache License 2.0. See [LICENSE](LICENSE).
