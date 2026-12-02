# Offline test harness: Inventory Change Events (ICE)

This folder tests the ICE flows R1 to R4 (Amazon MCF inventory change events to SAP ECC goods movements) without SAP BTP, without SAP ECC and without Amazon. The tests load the real Groovy scripts from the iFlow folders, run them in each flow's step order against a local stub of the CPI `Message` class, and replace every adapter call with a stand-in that returns a recorded or a made-up response. The Value Mapping is the shipped artifact, read by a stand-in of the CPI `ValueMappingApi`.

It follows the harness of `inbound/test` (Plan, Shipment, ISN). The classes were copied from there and adapted; the two folders do not share code.

- What is tested, at which level, and what still needs the tenant: [TEST_STRATEGY.md](TEST_STRATEGY.md)
- The last run, test by test, with the fixtures each test read: [TEST_RESULTS.md](TEST_RESULTS.md)
- What each file is and where it came from: [SOURCES.md](SOURCES.md) (recorded) and [SOURCES_SYNTH.md](SOURCES_SYNTH.md) (made up)
- Which ChangeId, SKU and material document each scenario belongs to: [DATA_MAP.md](DATA_MAP.md)

## Run

Requires a JDK 17 to 21 and, the first time, access to Maven Central (Groovy 4.0.22, JUnit 5). The Gradle wrapper is included.

```bash
cd inventory/test                        # from the repository root
export JAVA_HOME=/Library/Java/JavaVirtualMachines/amazon-corretto-21.jdk/Contents/Home   # any JDK 17 to 21
./gradlew test --rerun                  # all tests
./gradlew test --tests '*ReceiveIceEventTest*'
python3 tools/write_test_results.py     # rewrite TEST_RESULTS.md from the last run
```

The flow folders are set in `build.gradle` (`flowRoots`). This folder is `inventory/test`, so the flows are `../iFlows` and the Value Mapping is `../iFlows/ICE Value Mapping/value_mapping.xml`; change those paths when the flows move.

## Layout

```
inventory/test/
  build.gradle, settings.gradle, gradlew   Gradle build (Groovy 4, JUnit 5)
  samples/ice/<flow>/                      inputs: actual_* (recorded) and synth_* (made up)
  expected/ice/<flow>/                     expected outputs, same prefixes
  script-collection/logMessage.groovy      the Log step of the tenant script collection (copy of the export), run by the driver
  src/test/groovy/
    com/sap/...                            stubs of the CPI classes the scripts use (Message, ITApiFactory, ValueMappingApi)
    groovy/util/XmlSlurper.groovy          shim for the Groovy 2 XmlSlurper import checkBapiReturn.groovy uses
    com/amazon/mcf/ice/test/               TestSupport, IflowModel, IflowWiringTest, HarnessSmokeTest, DataConsistencyTest
      ice/                                 IceFlows (drivers for R3, R2 and R1), ReceiveIceEventTest (R3), ReadIceFromQueueTest (R2, R1, R4)
  tools/
    write_sources.py                       SOURCES.md (the pasted tenant logs)
    derive_synth_fixtures.py               every synth fixture (writes SOURCES_SYNTH.md)
    iflw_steps.py                          prints a flow's steps in .iflw order, to check a driver against
    write_test_results.py                  TEST_RESULTS.md from the JUnit results
```

## How a flow test works

`IceFlows.process(event, opts)` (and `queue`, `receive`) runs one flow:

1. Sets the properties of the flow's own "Set ICE Config" or "Set Initial Parameters" step, read from its `.iflw`, with `{{param}}` taken from its `parameters.prop`. A test can override a parameter for one case, as on the Configure tab.
2. Runs each script step in the `.iflw` order, and the Set Title and Log steps with the collection's `logMessage.groovy`.
3. At each adapter step it calls the stand-in the test passed (`dedup` for the Data Store Get, `rfc` for BAPI_GOODSMVT_CREATE, `vm` for the Value Mapping) and records what the flow sent.
4. At each router it takes the branch whose condition in the `.iflw` holds.
5. Returns a `FlowResult`: the outcome, the branches taken, the SAP request, the Data Store entry, the DLQ message, the attachments (`r.log.attachment('ICEMappingResult')`) and the error.

No network call is made anywhere.

## The Value Mapping stand-in

The runs recorded on the tenant used a Value Mapping that differs from the shipped one in one row: `FOUND|FC_PROCESS|FC|DEFECTIVE|+` gave MOVE_TYPE 322 and no MOVE_REAS (the shipped artifact has 908 and 0001). The driver's default is therefore the shipped table with that row replaced (`IceFlows.tenantTable()`), so the recorded requests can be compared. `vm: 'shipped'` gives the shipped table; the test over every row of the shipped table uses it.
