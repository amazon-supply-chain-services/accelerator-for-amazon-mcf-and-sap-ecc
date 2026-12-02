# Offline test harness: Inbound Plan, Inbound Shipment and Inbound Shipment Notification (ISN)

This folder tests the Amazon Unified Inbounding flows for SAP ECC without SAP BTP, without SAP ECC and without Amazon. The tests load the real Groovy scripts from the iFlow folders, run them in each flow's step order against a local stub of the CPI `Message` class, and replace every adapter call with a stand-in that returns a recorded or a made-up response.

- What is tested, at which level, and what still needs the tenant: [TEST_STRATEGY.md](TEST_STRATEGY.md)
- The last run, test by test, with the fixtures each test read: [TEST_RESULTS.md](TEST_RESULTS.md)
- What each file is and where it came from: [SOURCES.md](SOURCES.md) (recorded) and [SOURCES_SYNTH.md](SOURCES_SYNTH.md) (made up)
- Which STO and delivery each real file belongs to: [DATA_MAP.md](DATA_MAP.md)

## Run

Requires a JDK 17 to 21 and, the first time, access to Maven Central (Groovy 4.0.22, JUnit 5). The Gradle wrapper is included.

```bash
cd inbound/test                       # from the repository root
export JAVA_HOME=/Library/Java/JavaVirtualMachines/amazon-corretto-21.jdk/Contents/Home   # any JDK 17 to 21
./gradlew test --rerun                  # all tests
./gradlew test --tests '*plan*'         # one feature
./gradlew test --tests '*SubmitInboundShipmentTest*'
python3 tools/write_test_results.py     # rewrite TEST_RESULTS.md from the last run
```

The flow folders are set in `build.gradle` (`flowRoots`). This folder is `inbound/test`, so the flows are `../iFlows/plan`, `../iFlows/shipment` and `../iFlows/isn`; change those paths when the flows move. The Inventory Change Event flows have their own harness in `inventory/test`.

## Layout

```
Test/
  build.gradle, settings.gradle, gradlew   Gradle build (Groovy 4, JUnit 5)
  samples/<feature>/<flow>/                inputs: actual_* (recorded) and synth_* (made up)
  expected/<feature>/<flow>/               expected outputs, same prefixes
  samples/common/                          error bodies from the UIB developer guide (synth)
  samples/postman/                         the recorded Postman requests
  src/test/groovy/
    com/sap/...                            stubs of the CPI classes the scripts use (Message, ITApiFactory, SecureStore)
    groovy/util/XmlSlurper.groovy          shim for the Groovy 2 XmlSlurper import the scripts use
    com/amazon/mcf/inbound/test/           TestSupport, IflowModel, IflowWiringTest, smoke and LWA tests
      plan/                                PlanFlows (driver), SapTables, PlanMeta and one test class per flow, PlanJourneyTest
      shipment/                            ShipmentFlows (driver), ShipmentSapTables and one test class per flow, ShipmentJourneyTest
      isn/                                 IsnFlows (drivers for R3 and R2), ReceiveIsnNotificationTest (R3), ReadIsnFromQueueTest (R2 and R4)
  tools/
    extract_attachment_log.py              recorded fixtures from the Monitor attachment log (writes SOURCES.md)
    derive_synth_fixtures.py               every synth fixture (writes SOURCES_SYNTH.md)
    iflw_steps.py                          prints a flow's steps in .iflw order, to check a driver against
    write_test_results.py                  TEST_RESULTS.md from the JUnit results
  _source/                                 the raw attachment log; git-ignored (it holds live LWA tokens)
```

## How a flow test works

`PlanFlows.submit(body, opts)` (and the other driver methods) runs one flow:

1. Sets the properties and headers of the flow's own "Set Initial Parameters" step, read from its `.iflw`, with `{{param}}` taken from its `parameters.prop`. A test can override a parameter for one case, as on the Configure tab.
2. Runs each script step in the `.iflw` order.
3. At each adapter step it calls the stand-in the test passed (`amazon`, `token`, `bapi` / `rfc`, `build`, `sap`) and records what the flow sent.
4. At each router it takes the branch whose condition in the `.iflw` holds.
5. Returns a `FlowResult`: the outcome, the branches taken, the Amazon requests, the SAP reads and writes, the Data Store entry, the email, the DLQ message and the error.

No network call is made anywhere. `SecureStoreService` is a stub holding fake credentials.
