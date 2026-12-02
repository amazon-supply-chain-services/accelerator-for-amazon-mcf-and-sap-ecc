# Overview

*Fulfil orders, send stock in and keep it in step between SAP ECC and Amazon, on SAP BTP*

**Three independent integration packages on SAP BTP, [Outbound](../outbound/README.md), [Inbound](../inbound/README.md) and [Inventory](../inventory/README.md), that connect SAP ECC to Amazon Supply Chain Services: customer deliveries that Amazon fulfils, stock a merchant sends to Amazon, and later changes in Amazon's stock.** Each stage passes its data to the other system automatically. Use one, two or all three.

![Amazon MCF Accelerator for SAP: outbound, inbound and inventory](images/architecture-end-to-end.png)

Outbound (blue) and Inbound and Inventory (purple) connect SAP to the Amazon APIs through the Integration Suite. Outbound handles customer orders; Inbound and Inventory handle stock going into Amazon. Each package has its own flows, script collection, documentation and offline test harness.

## The value

- **SAP stays the system of record.** Orders and deliveries start in SAP; Amazon's fulfillment order id, plan, shipment, receipts and stock changes all land back in SAP automatically.
- **Real time, or scheduled.** Deliveries, orders and shipments are picked up on a schedule, or pushed from SAP the moment they are ready. Amazon events (shipments, cancellations, receipts and stock changes) arrive event-driven.
- **Configured, not coded.** Schedules, SAP text IDs, unit, facility and carrier mappings, queues and retries are iFlow parameters. The stock-change rules of Inventory are a Value Mapping table the business maintains.
- **Each event is processed once (Inbound and Inventory).** Orders and deliveries are marked in progress; notifications are recorded in BTP, so a repeat is recognised and skipped.
- **Nothing is lost (Inbound and Inventory).** SAP is updated at each key milestone, so every plan and shipment shows its status as it happens. Technical errors retry on their own. If Amazon flags a constraint, the reason is saved on the SAP order or delivery for the user to act on, and a failed plan or shipment is reprocessed from SAP with the action `REPROCESS`. A receipt or stock change that SAP turns down is held with its reason in a dead-letter queue for review and replay; the receipt flow also emails the reason.
- **Visible in SAP and in BTP Monitor (Inbound and Inventory).** Amazon ids, statuses and failure reasons sit on the SAP documents. Every request and response is attached to its run in the BTP message monitor, searchable by order, delivery or SKU.

## Outbound: fulfillment orders and events

Outbound sends SAP ECC deliveries to Amazon Multi-Channel Fulfillment (MCF) as fulfillment orders, and posts Amazon's shipment and cancellation events back to the delivery.

![Outbound: SAP delivery to Amazon fulfillment order, and events back](images/outbound-flow.png)

| Stage | What it does | Starts from | Result in SAP |
|---|---|---|---|
| **Create order** | Reads the ECC delivery and its ship-to address, builds the SP-API order request and submits it to Amazon MCF | SAP: a timer flow (all eligible deliveries, or a filtered selection), or an optional ECC trigger for real time | The Amazon fulfillment order id on the delivery header, which marks the delivery as processed |
| **Shipment event** | Updates the delivery when Amazon ships: confirms picking, updates dates and tracking, posts goods issue | Amazon event, through an SQS queue | Delivery picked and goods issued |
| **Cancellation event** | Zeroes out the quantities Amazon cancelled | Amazon event, through an SQS queue | Delivery updated for the cancelled quantity |

A listener flow polls the SQS queue and hands each event to an event router, which sends it to the Shipment or the Cancel handler. The setup, parameters and ECC trigger are in the [Outbound README](../outbound/README.md#documentation).

## Inbound and Inventory: the four stages

![Inbound and Inventory lifecycle](images/00-inventory-lifecycle.png)

| Stage | What it does | Starts from | Result in SAP | Package |
|---|---|---|---|---|
| **1. Plan** | Turns a stock transport order into an Amazon Inbound Plan | SAP, real time (IDoc) or scheduled | Amazon plan id and status on the order | [Inbound](../inbound/README.md) |
| **2. Ship** | Turns the delivery into an Amazon Inbound Shipment with cartons and dates | SAP, real time (IDoc) or scheduled | Amazon shipment id and status on the delivery | [Inbound](../inbound/README.md) |
| **3. Receive** | Posts the goods receipt when Amazon receives the units | Amazon notification | Goods receipt against the delivery and order | [Inbound](../inbound/README.md) |
| **4. Track inventory** | Posts damage, lost, found and adjustments as Amazon reports them | Amazon notification | Goods movement | [Inventory](../inventory/README.md) |

---

### 1. Inbound Plan

![Inbound Plan](../inbound/docs/images/01-inbound-plan.png)

Takes the IDoc SAP pushes in real time, or finds open stock transport orders on a schedule, and creates the Inbound Plan in Amazon. It tracks the plan until Amazon confirms it and saves the plan id and status on the order.

**Constraint violations.** Amazon checks every plan against its rules. If it raises a blocking violation, the order is marked failed and the reason is saved on it, so the user sees it in SAP without opening BTP. The user corrects the order in SAP, and it is sent again, on the next scheduled run or as a new IDoc push. Because the plan still exists in Amazon, it goes as an **update to the same Amazon plan**: one plan per order, with no duplicates to clean up.

### 2. Inbound Shipment

![Inbound Shipment](../inbound/docs/images/02-inbound-shipment.png)

Takes each delivery for those orders, as an IDoc in real time or on a schedule, with its cartons, addresses and dates, and creates the Inbound Shipment in Amazon. The shipment id and Amazon's status are saved on the delivery.

**Constraint violations** work the same way. A blocking violation marks the delivery failed with the reason; the user corrects it in SAP, it is sent again (next scheduled run or a new IDoc push), and the same Amazon shipment is updated. Warnings do not stop the shipment; they are saved with its status for information.

### 3. Inbound Shipment Notification

![Inbound Shipment Notification](../inbound/docs/images/03-isn.png)

When Amazon receives the units it sends a receipt notification. BTP finds the delivery and order in SAP and posts the goods receipt, so SAP stock matches what Amazon counted. A repeated notification is rejected as a duplicate, and a receipt SAP turns down is parked in a dead-letter queue and emailed.

### 4. Inventory Change Event

![Inventory Change Event](../inventory/docs/images/04-ice.png)

Every later change to the stock at Amazon arrives as a notification. A Value Mapping table turns each kind of change into the right SAP movement, and BTP posts it. A change with no entry in the table is ignored.

---

## What is in the packages

| Stage | Package | Flows | Test entry |
|---|---|---|---|
| Create order | [`outbound`](../outbound/README.md) | Create Fulfillment Order, Sync All, Sync Selected | Offline test harness |
| Shipment and cancellation events | [`outbound`](../outbound/README.md) | SQS listener, event router, Shipment handler, Cancel handler | Offline test harness |
| Inbound Plan | [`inbound`](../inbound/README.md) | Scheduler, Build, Create, Submit, Poll (with a per-plan flow), queue reader, real-time IDoc receiver | HTTP test flows |
| Inbound Shipment | [`inbound`](../inbound/README.md) | Scheduler, Build, Create, Submit, Poll (with a per-shipment flow), queue reader, real-time IDoc receiver | HTTP test flows |
| Inbound Shipment Notification | [`inbound`](../inbound/README.md) | SQS listener, queue reader with retry, business flow | HTTP test flow |
| Inventory Change Event | [`inventory`](../inventory/README.md) | SQS listener, queue reader with retry, business flow, Value Mapping | HTTP test flow |

**Supported SAP release:** SAP ECC 6.0 (EHP 7.5).

Each stage has its own design document with the full detail; the links are in the [Outbound](../outbound/README.md#documentation), [Inbound](../inbound/README.md#documentation) and [Inventory](../inventory/README.md#documentation) READMEs.
