/*
 * Copyright (c) 2026 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

package com.kingsrook.examples.echo;


import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.kingsrook.qbits.documentgeneration.GenerationPorts;
import com.kingsrook.qbits.mobilescanners.EchoMobileFixture;
import com.kingsrook.qbits.mobilescanners.MobileDeviceAuthorization;
import com.kingsrook.qbits.mobilescanners.MobileScannerActions;
import com.kingsrook.qqq.backend.core.actions.processes.CancelProcessAction;
import com.kingsrook.qqq.backend.core.actions.processes.RunProcessAction;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.instances.QInstanceValidator;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunBackendStepInput;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunProcessInput;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunProcessOutput;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.possiblevalues.QPossibleValue;
import com.kingsrook.qqq.backend.core.model.metadata.possiblevalues.QPossibleValueSource;
import com.kingsrook.qqq.backend.core.model.metadata.possiblevalues.QPossibleValueSourceType;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;


/*******************************************************************************
 ** Real QQQ process state, approved mobile attribution and H2 persistence.
 ** Synthetic destination/generation fixtures do not qualify real media or output.
 *******************************************************************************/
class EchoTest
{
   private JdbcDataSource dataSource;
   private EchoMobileFixture mobile;
   private EchoConfig config;
   private final List<String> requests = new ArrayList<>();
   private final Map<String, String> accepted = new java.util.concurrent.ConcurrentHashMap<>();
   private final Map<String, EchoDestinations.Plan> acceptedPlans = new java.util.concurrent.ConcurrentHashMap<>();
   private final Map<String, EchoDestinations.Destination> acceptedDestinations = new java.util.concurrent.ConcurrentHashMap<>();
   private int setupChoices;
   private boolean destinationAvailable;
   private boolean uncertain;
   private boolean tooSmall;
   private String mediaRevision;
   private java.util.concurrent.CountDownLatch entered;
   private java.util.concurrent.CountDownLatch release;
   private java.util.concurrent.CyclicBarrier planGate;
   private Runnable planHook;
   private Runnable afterAccept;
   private Runnable afterLookup;
   private QInstance metadata;
   private boolean rejectQr;
   private boolean documentWithdrawn;
   private int documentRevisionShift;
   private final List<Integer> plannedDocuments = new java.util.concurrent.CopyOnWriteArrayList<>();



   /***************************************************************************
    ** Each test receives real isolated tables and a currently approved scanner.
    ***************************************************************************/
   @BeforeEach
   void setup() throws Exception
   {
      com.kingsrook.qqq.backend.module.rdbms.jdbc.ConnectionManager.resetConnectionProviders();
      dataSource = new JdbcDataSource();
      dataSource.setURL("jdbc:h2:mem:echo_" + UUID.randomUUID().toString().replace("-", "") + ";DATABASE_TO_UPPER=FALSE;DB_CLOSE_DELAY=-1");
      dataSource.setUser("sa");
      QInstance instance = new QInstance();
      metadata = instance;
      mobile = new EchoMobileFixture(instance, dataSource.getURL());
      instance.addPossibleValueSource(new QPossibleValueSource().withName("echoFixturePrinters").withType(QPossibleValueSourceType.ENUM)
         .withEnumValues(List.of(new QPossibleValue<>("printer", "Fixture printer"))));
      instance.addPossibleValueSource(new QPossibleValueSource().withName("echoFixtureMedia").withType(QPossibleValueSourceType.ENUM)
         .withEnumValues(List.of(new QPossibleValue<>("4x6", "Fixture 4 x 6 in"))));
      destinationAvailable = true;
      requests.clear();
      accepted.clear();
      acceptedPlans.clear();
      acceptedDestinations.clear();
      setupChoices = 0;
      uncertain = false;
      tooSmall = false;
      mediaRevision = "a".repeat(64);
      entered = null;
      release = null;
      planGate = null;
      planHook = null;
      afterAccept = null;
      afterLookup = null;
      documentWithdrawn = false;
      documentRevisionShift = 0;
      plannedDocuments.clear();
      EchoDestinations destinations = new EchoDestinations()
      {
         /*******************************************************************
          ** Fixture authority rejects forged/unavailable IDs, not just labels.
          *******************************************************************/
         @Override
         public Destination authorize(MobileDeviceAuthorization.Identity identity, String printer, String media) throws QException
         {
            setupChoices++;
            if(!destinationAvailable || !List.of("printer", "printer2").contains(printer) || !"4x6".equals(media))
            {
               throw new QException("The printer/media choice is unavailable.");
            }
            return new Destination(printer, media, mediaRevision, 101600, 152400, 300, 300);
         }

         /*******************************************************************
          ** Fixed qualified-fixture plan is not a production fitting algorithm.
          *******************************************************************/
         @Override
         public Document authorizeDocument(MobileDeviceAuthorization.Identity identity, Destination destination, Integer templateId) throws QException
         {
            if(documentWithdrawn || !List.of(7, 8).contains(templateId))
            {
               throw new QException("The chosen document is not available.");
            }
            return new Document(templateId, templateId * 10 + documentRevisionShift);
         }

         /*******************************************************************
          ** Two compatible published documents for the one fixture printer/size.
          *******************************************************************/
         @Override
         public List<DocumentChoice> documents(String printer, String media) throws QException
         {
            if(!"printer".equals(printer) || !"4x6".equals(media))
            {
               throw new QException("The printer/media choice is unavailable.");
            }
            return documentWithdrawn ? List.of() : List.of(new DocumentChoice(7, "Label A"), new DocumentChoice(8, "Label B"));
         }

         /*******************************************************************
          ** The pinned document must still be the current published revision.
          *******************************************************************/
         @Override
         public Plan plan(MobileDeviceAuthorization.Identity identity, Destination destination, Document document, EchoService.Scan scan) throws QException
         {
            if(rejectQr && "QRCODE".equals(scan.symbology()))
            {
               throw new EchoScanRejected("Wrong barcode type; no print was requested.");
            }
            plannedDocuments.add(document.templateId());
            if(!authorizeDocument(identity, destination, document.templateId()).equals(document))
            {
               throw new QException("The chosen document changed or was withdrawn.");
            }
            if(planHook != null)
            {
               planHook.run();
            }
            if(planGate != null)
            {
               try
               {
                  planGate.await(5, java.util.concurrent.TimeUnit.SECONDS);
               }
               catch(Exception failure)
               {
                  throw new IllegalStateException("Fixture plan gate failed.", failure);
               }
            }
            return tooSmall ? null : new Plan(document.templateId(), document.templateRevisionId(), new GenerationPorts.Stock(101600, 152400, 5000, 5000, 5000, 5000, 300), GenerationPorts.Format.PDF);
         }
      };
      config = new EchoConfig("db", dataSource, "echoFixturePrinters", "echoFixtureMedia", destinations, new EchoGenerator()
      {
         /*******************************************************************
          ** The fixture records an accepted job before losing its HTTP receipt.
          *******************************************************************/
         @Override
         public String accept(EchoDestinations.Plan plan, String source, String key, EchoDestinations.Destination destination) throws QException
         {
            requests.add(key);
            if(entered != null)
            {
               entered.countDown();
               try
               {
                  if(!release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                  {
                     throw new QException("Fixture generation gate timed out.");
                  }
               }
               catch(InterruptedException failure)
               {
                  Thread.currentThread().interrupt();
                  throw new QException("Fixture interrupted.");
               }
            }
            String job = "job:" + source;
            acceptedPlans.put(key, plan);
            acceptedDestinations.put(key, destination);
            accepted.put(key, job);
            if(afterAccept != null)
            {
               afterAccept.run();
            }
            if(uncertain)
            {
               throw new QException("Fixture lost acceptance response.");
            }
            return job;
         }

         /*******************************************************************
          ** This test owner lookup never invokes render or enqueue again.
          *******************************************************************/
         @Override
         public String lookupAccepted(EchoDestinations.Plan plan, String source, String key, EchoDestinations.Destination destination)
         {
            if(afterLookup != null)
            {
               afterLookup.run();
            }
            if(accepted.containsKey(key))
            {
               assertEquals("echo:" + source, key);
               assertEquals(acceptedPlans.get(key), plan);
               assertEquals(acceptedDestinations.get(key), destination);
            }
            return accepted.get(key);
         }
      });
      new EchoQBitProducer().produce(instance, config);
      new QInstanceValidator().validate(instance);
      try(Connection connection = dataSource.getConnection(); var resource = getClass().getResourceAsStream("/db/echo-h2.sql"))
      {
         String sql = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
         for(String statement : sql.split(";"))
         {
            if(!statement.isBlank())
            {
               try(var command = connection.createStatement())
               {
                  command.execute(statement);
               }
            }
         }
      }
   }



   /***************************************************************************
    ** No thread-bound user/device identity survives the test boundary.
    ***************************************************************************/
   @AfterEach
   void clear()
   {
      EchoMobileFixture.clear();
   }



   /***************************************************************************
    ** Setup is a real frontend, then both scans return to the same scan step.
    ***************************************************************************/
   @Test
   void echoPrintingUsesProcessIdentityAndIcon()
   {
      var process = QContext.getQInstance().getProcess(EchoQBitProducer.PROCESS);
      assertEquals("echoPrint", process.getName());
      assertEquals("Echo Printing", process.getLabel());
      assertEquals("account_tree", process.getIcon().getName());
      assertEquals("Echo Scans", QContext.getQInstance().getTable(EchoQBitProducer.SCAN_TABLE).getLabel());
   }



   /*******************************************************************************
    ** Existing runtime behavior remains unchanged by presentation metadata.
    *******************************************************************************/
   @Test
   void processChoosesOnceAndLoopsWithExactSymbology() throws Exception
   {
      RunProcessOutput setup = new RunProcessAction().execute(new RunProcessInput().withInputSource(com.kingsrook.qqq.backend.core.model.actions.tables.QInputSource.USER).withProcessName(EchoQBitProducer.PROCESS));
      assertEquals(0, setupChoices);
      RunProcessInput selection = resume(setup, "setup");
      selection.addValue("printerId", "printer");
      selection.addValue("mediaId", "4x6");
      selection.addValue("templateId", 7);
      RunProcessOutput scanning = new RunProcessAction().execute(selection);
      String run = scanning.getValueString("echoRunId");
      assertNotNull(run);
      Map<?, ?> scannerValues = (Map<?, ?>) new EchoWidget.Data().getSubBlocks().getFirst().get("values");
      assertEquals("Print queued", scannerValues.get("acknowledgmentLabel"));
      assertEquals(false, scannerValues.get("manualEntryEnabled"));
      RunProcessOutput first = scan(scanning, "CODE128", "001234567890");
      assertEquals(true, first.getValue("scanSaved"));
      assertEquals("QUEUED", first.getValue("printStatus"));
      assertEquals(first.getValue("scanId"), ((Map<?, ?>) first.getValue("scanContext")).get("scanId"));
      RunProcessOutput second = scan(first, "QRCODE", "001234567890");
      assertEquals(run, second.getValueString("echoRunId"));
      assertEquals(2, requests.size());
      assertEquals(3, setupChoices);
      try(Connection connection = dataSource.getConnection(); var query = connection.createStatement(); var rows = query.executeQuery("SELECT barcode,symbology,rendererSymbology FROM echo_scan ORDER BY symbology"))
      {
         assertTrue(rows.next());
         assertEquals("001234567890", rows.getString("barcode"));
         assertEquals("CODE128", rows.getString("symbology"));
         assertEquals("code128", rows.getString("rendererSymbology"));
         assertTrue(rows.next());
         assertEquals("001234567890", rows.getString("barcode"));
         assertEquals("QRCODE", rows.getString("symbology"));
         assertEquals("qr", rows.getString("rendererSymbology"));
      }
   }



   /***************************************************************************
    ** Rejection releases scanning without losing setup or retaining receipts.
    ***************************************************************************/
   @Test
   void rejectedBarcodeKeepsSetupAndClearsReceipts() throws Exception
   {
      rejectQr = true;
      RunProcessOutput setup = new RunProcessAction().execute(new RunProcessInput().withInputSource(com.kingsrook.qqq.backend.core.model.actions.tables.QInputSource.USER).withProcessName(EchoQBitProducer.PROCESS));
      RunProcessOutput ready = new RunProcessAction().execute(resume(setup, "setup").withValue("printerId", "printer").withValue("mediaId", "4x6").withValue("templateId", 7).withValue("copies", 3));
      for(int index = 0; index < 2; index++)
      {
         RunProcessInput wrong = resume(ready, "scan");
         wrong.getValues().putAll(event("QRCODE", "synthetic-wrong-type"));
         String rejectedEvent = wrong.getValueString("eventId");
         RunProcessOutput rejected = new RunProcessAction().execute(wrong);
         assertEquals(true, rejected.getValue("scanRejected"));
         assertEquals(rejectedEvent, rejected.getValue("rejectedEventId"));
         assertEquals(false, rejected.getValue("scanSaved"));
         assertNull(rejected.getValue("acknowledgedEventId"));
         assertNull(rejected.getValue("scanId"));
         assertNull(rejected.getValue("printJobId"));
         assertEquals(index, requests.size());
         for(String field : List.of("echoRunId", "printerId", "mediaId", "templateId", "copies"))
         {
            assertEquals(ready.getValue(field), rejected.getValue(field));
         }
         ready = scan(rejected, "CODE128", "synthetic-valid");
         assertEquals(true, ready.getValue("scanSaved"));
         assertEquals(false, ready.getValue("scanRejected"));
         assertNull(ready.getValue("rejectedEventId"));
         assertNull(ready.getValue("rejectionMessage"));
         assertEquals(index + 1, requests.size());
      }
   }



   /***************************************************************************
    ** Rejected replays never print; a won pin cannot be relabeled as rejection.
    ***************************************************************************/
   @Test
   void rejectionCannotReleasePinnedWorkAndReplayRemainsRejected() throws Exception
   {
      rejectQr = true;
      String run = config.service.start("printer", "4x6", 7, 3);
      var wrong = captured("QRCODE", "synthetic-wrong-type");
      assertThrows(EchoScanRejected.class, () -> config.service.print(run, wrong));
      assertThrows(EchoScanRejected.class, () -> config.service.print(run, wrong));
      assertTrue(requests.isEmpty());
      var valid = captured("CODE128", "synthetic-valid");
      var receipt = config.service.print(run, valid);
      var store = new EchoStore(dataSource);
      assertThrows(QException.class, () -> store.reject(run, receipt.scanId(), receipt.eventId()));
      assertEquals(receipt, config.service.print(run, valid));
      assertEquals(1, requests.size());
      assertThrows(QException.class, () -> store.pin(wrong.get("scanId").toString(), acceptedPlans.get("echo:" + receipt.scanId())));
   }



   /***************************************************************************
    ** Unsupported types and invalid GS1 return ready without losing setup.
    ***************************************************************************/
   @Test
   void unsupportedAndInvalidGs1RecoverButUncertainWorkDoesNot() throws Exception
   {
      RunProcessOutput setup = new RunProcessAction().execute(new RunProcessInput().withInputSource(com.kingsrook.qqq.backend.core.model.actions.tables.QInputSource.USER).withProcessName(EchoQBitProducer.PROCESS));
      RunProcessOutput ready = new RunProcessAction().execute(resume(setup, "setup").withValue("printerId", "printer").withValue("mediaId", "4x6").withValue("templateId", 7));
      RunProcessOutput unsupported = scan(ready, "MAXICODE", "synthetic");
      assertEquals(true, unsupported.getValue("scanRejected"));
      RunProcessInput invalid = resume(unsupported, "scan");
      invalid.getValues().putAll(event("CODE128", "invalid-gs1"));
      invalid.addValue("aimIdentifier", "]C1");
      invalid.addValue("rawDataBase64", java.util.Base64.getEncoder().encodeToString("invalid-gs1".getBytes(StandardCharsets.US_ASCII)));
      RunProcessOutput rejected = new RunProcessAction().execute(invalid);
      assertEquals(true, rejected.getValue("scanRejected"));
      assertTrue(requests.isEmpty());
      assertEquals(true, scan(rejected, "CODE128", "synthetic-valid").getValue("scanSaved"));
      String run = ready.getValueString("echoRunId");
      uncertain = true;
      assertThrows(QException.class, () -> config.service.print(run, captured("CODE128", "uncertain")));
      QException blocked = assertThrows(QException.class, () -> config.service.print(run, captured("MAXICODE", "unsupported")));
      assertFalse(blocked instanceof EchoScanRejected);
   }



   /***************************************************************************
    ** Runs without a chosen count print exactly one copy, and the run stores it.
    ***************************************************************************/
   @Test
   void copiesDefaultToOne() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      var accepted = config.service.print(run, captured("CODE128", "001234567890"));
      assertEquals(1, accepted.copies());
      assertEquals(1, acceptedPlans.get("echo:" + accepted.scanId()).copies());
      assertEquals(1, runCopies(run));
   }



   /***************************************************************************
    ** The chosen count applies to every scan of the run, as ONE job per scan:
    ** two scans make two requests, never one per copy.
    ***************************************************************************/
   @Test
   void chosenCopiesApplyToEveryScanAsOneJobEach() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7, 3);
      assertEquals(3, runCopies(run));
      var first = config.service.print(run, captured("CODE128", "001234567890"));
      var second = config.service.print(run, captured("QRCODE", "001234567890"));
      assertEquals(2, requests.size());
      assertEquals(2, accepted.size());
      assertEquals(3, first.copies());
      assertEquals(3, second.copies());
      assertEquals(3, acceptedPlans.get("echo:" + first.scanId()).copies());
      assertEquals(3, acceptedPlans.get("echo:" + second.scanId()).copies());
      assertEquals(1, requestsFor(first.scanId()));
   }



   /***************************************************************************
    ** An exact retry returns the same job, and a lost response recovers through
    ** read-only lookup with the very same pinned count; neither adds a job.
    ***************************************************************************/
   @Test
   void retriesKeepTheSameCopiesAndAddNoJobs() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7, 5);
      Map<String, Serializable> context = captured("CODE128", "retry-copies");
      var first = config.service.print(run, context);
      assertEquals(first, config.service.print(run, context));
      assertEquals(1, requests.size());
      Map<String, Serializable> lost = captured("CODE128", "lost-response");
      uncertain = true;
      assertThrows(QException.class, () -> config.service.print(run, lost));
      uncertain = false;
      var recovered = config.service.print(run, lost);
      assertEquals(5, recovered.copies());
      assertEquals(2, requests.size());
   }



   /***************************************************************************
    ** Only whole numbers within Printing's 1..100 and the generator's own limit
    ** are accepted, before anything is pinned or printed.
    ***************************************************************************/
   @Test
   void invalidCopiesAreRefusedDuringSetup() throws Exception
   {
      for(Integer invalid : new Integer[] { 0, -1, 101, 1000, Integer.MAX_VALUE, Integer.MIN_VALUE })
      {
         var failure = assertThrows(QException.class, () -> config.service.start("printer", "4x6", 7, invalid));
         assertTrue(failure.getMessage().contains("1 to 100"), failure.getMessage());
      }
      for(java.io.Serializable raw : new java.io.Serializable[] { "2.5", "1e1", "-2", "abc", 2.5, 3.0, true, "1234567", "0", 0, "101", 101, 1000L })
      {
         assertThrows(QException.class, () -> EchoSteps.copies(raw));
      }
      // a cleared or omitted optional field is no choice at all: setup resolves it to one
      assertNull(EchoSteps.copies(null));
      assertNull(EchoSteps.copies(""));
      assertNull(EchoSteps.copies("   "));
      assertEquals(7, EchoSteps.copies("7"));
      assertEquals(1, EchoSteps.copies(1));
      assertEquals(100, EchoSteps.copies(100L));
      // Printing's cap is the only bound: the largest value is accepted, and one past it is not
      config.service.start("printer", "4x6", 7, 100);
      assertTrue(requests.isEmpty());
      try(Connection connection = dataSource.getConnection(); var query = connection.createStatement(); var rows = query.executeQuery("SELECT COUNT(*) FROM echo_run WHERE state='OPEN'"))
      {
         assertTrue(rows.next());
         assertEquals(1, rows.getInt(1));
      }
   }



   /***************************************************************************
    ** The server pins the count: setup replay cannot change it and a scan-stage
    ** value that differs is refused before any event, job or pending state.
    ***************************************************************************/
   @Test
   void serverPinsCopiesAgainstForgedChanges() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7, 3);
      config.service.select(run, "printer", "4x6", 7, 3);
      assertThrows(QException.class, () -> config.service.select(run, "printer", "4x6", 7, 4));
      assertThrows(QException.class, () -> config.service.select(run, "printer", "4x6", 7, null));
      assertEquals(3, runCopies(run));
      Map<String, Serializable> context = captured("CODE128", "forged-copies");
      for(int forged : new int[] { 1, 2, 4, 100 })
      {
         assertTrue(assertThrows(QException.class, () -> config.service.print(run, context, forged)).getMessage().contains("cannot change"));
      }
      assertTrue(requests.isEmpty());
      try(Connection connection = dataSource.getConnection(); var query = connection.createStatement(); var rows = query.executeQuery("SELECT COUNT(*) FROM echo_scan"))
      {
         assertTrue(rows.next());
         assertEquals(0, rows.getInt(1));
      }
      var result = config.service.print(run, context, 3);
      assertEquals(3, result.copies());
      assertEquals(result, config.service.print(run, context, 3));
      assertEquals(1, requests.size());
   }



   /***************************************************************************
    ** Through the real process: setup asks for copies (default 1), the running
    ** step shows the count, and a changed scan-stage value is refused.
    ***************************************************************************/
   @Test
   void processAsksCopiesAtSetupAndPinsThemForTheLoop() throws Exception
   {
      RunProcessOutput setup = new RunProcessAction().execute(new RunProcessInput().withInputSource(com.kingsrook.qqq.backend.core.model.actions.tables.QInputSource.USER).withProcessName(EchoQBitProducer.PROCESS));
      var field = metadata.getProcess(EchoQBitProducer.PROCESS).getFrontendStep("setup").getFormFields().stream().filter(candidate -> "copies".equals(candidate.getName())).findFirst().orElseThrow();
      assertEquals("Copies per scan", field.getLabel());
      assertEquals(1, field.getDefaultValue());
      assertFalse(field.getIsRequired());
      assertEquals(com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType.INTEGER, field.getType());
      var range = field.getBehaviorOnlyIfSet(com.kingsrook.qqq.backend.core.model.metadata.fields.ValueRangeBehavior.class);
      assertEquals(1, range.getMinValue().intValue());
      assertEquals(100, range.getMaxValue().intValue());
      assertTrue(range.getMinAllowEqualTo() && range.getMaxAllowEqualTo());
      assertEquals(com.kingsrook.qqq.backend.core.model.metadata.fields.ValueRangeBehavior.Behavior.ERROR, range.getMinBehavior());
      assertEquals(com.kingsrook.qqq.backend.core.model.metadata.fields.ValueRangeBehavior.Behavior.ERROR, range.getMaxBehavior());
      RunProcessInput selection = resume(setup, "setup").withValue("printerId", "printer").withValue("mediaId", "4x6").withValue("templateId", 7).withValue("copies", 2);
      RunProcessOutput scanning = new RunProcessAction().execute(selection);
      assertEquals(2, scanning.getValue("copies"));
      RunProcessOutput first = scan(scanning, "CODE128", "001234567890");
      assertEquals("QUEUED", first.getValue("printStatus"));
      assertEquals(2, first.getValue("copies"));
      RunProcessOutput second = scan(first, "QRCODE", "001234567890");
      assertEquals(2, second.getValue("copies"));
      assertEquals(2, requests.size());
      assertTrue(acceptedPlans.values().stream().allMatch(plan -> plan.copies() == 2));
      RunProcessInput forged = resume(second, "scan").withValue("copies", 9);
      forged.getValues().putAll(event("CODE128", "forged-process"));
      assertThrows(QException.class, () -> new RunProcessAction().execute(forged));
      RunProcessInput invalid = resume(setup, "setup").withValue("printerId", "printer").withValue("mediaId", "4x6").withValue("templateId", 7).withValue("copies", 0);
      assertThrows(QException.class, () -> new RunProcessAction().execute(invalid));
      assertEquals(2, requests.size());
   }



   /***************************************************************************
    ** Omitting or clearing the optional field resolves to one in the real process.
    ***************************************************************************/
   @Test
   void blankOrOmittedCopiesResolveToOneInTheProcess() throws Exception
   {
      for(java.io.Serializable blank : new java.io.Serializable[] { null, "", "  " })
      {
         RunProcessOutput setup = new RunProcessAction().execute(new RunProcessInput().withInputSource(com.kingsrook.qqq.backend.core.model.actions.tables.QInputSource.USER).withProcessName(EchoQBitProducer.PROCESS));
         RunProcessInput selection = resume(setup, "setup").withValue("printerId", "printer").withValue("mediaId", "4x6").withValue("templateId", 7);
         if(blank != null)
         {
            selection.withValue("copies", blank);
         }
         RunProcessOutput scanning = new RunProcessAction().execute(selection);
         assertEquals(1, scanning.getValue("copies"));
         assertEquals(1, runCopies(scanning.getValueString("echoRunId")));
         assertEquals(1, scan(scanning, "CODE128", "blank-" + String.valueOf(blank).length()).getValue("copies"));
      }
      assertEquals(3, acceptedPlans.size());
      assertTrue(acceptedPlans.values().stream().allMatch(plan -> plan.copies() == 1));
   }



   /***************************************************************************
    ** The scanner instructions state a chosen count and stay unchanged for one.
    ***************************************************************************/
   @Test
   void instructionsShowTheChosenCount()
   {
      assertFalse(instructions(new EchoWidget.Data(1)).contains("copies"));
      assertFalse(instructions(new EchoWidget.Data()).contains("copies"));
      assertTrue(instructions(new EchoWidget.Data(4)).contains("Each scan prints 4 copies."));
      assertTrue(instructions(new EchoWidget.Data(4)).contains("Leaving stops new scans"));
   }



   /***************************************************************************
    ** Read the widget's instruction text.
    ***************************************************************************/
   private static String instructions(EchoWidget.Data data)
   {
      return String.valueOf(((Map<?, ?>) data.getSubBlocks().getFirst().get("values")).get("instructions"));
   }



   /***************************************************************************
    ** The persisted run count.
    ***************************************************************************/
   private int runCopies(String run) throws Exception
   {
      try(Connection connection = dataSource.getConnection(); var query = connection.prepareStatement("SELECT copies FROM echo_run WHERE id=?"))
      {
         query.setString(1, run);
         try(var rows = query.executeQuery())
         {
            assertTrue(rows.next());
            return rows.getInt(1);
         }
      }
   }



   /***************************************************************************
    ** Generation requests the fixture saw for one scan.
    ***************************************************************************/
   private long requestsFor(String scanId)
   {
      return requests.stream().filter(("echo:" + scanId)::equals).count();
   }



   /***************************************************************************
    ** Accepted retry returns one queue identity; different type cannot reuse it.
    ***************************************************************************/
   @Test
   void retryUsesSameRequestAndRefusesChangedType() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      Map<String, Serializable> context = captured("CODE128", "001234567890");
      var first = config.service.print(run, context);
      assertEquals(first, config.service.print(run, context));
      Map<String, Serializable> persistedPrecision = new HashMap<>(context);
      persistedPrecision.put("receivedAt", "2026-11-01T18:00:00.123456Z");
      assertEquals(first, config.service.print(run, persistedPrecision));
      assertEquals(1, requests.size());
      Map<String, Serializable> changed = new HashMap<>(context);
      changed.put("symbology", "QRCODE");
      assertThrows(QException.class, () -> config.service.print(run, changed));
      assertEquals(1, requests.size());
   }



   /***************************************************************************
    ** A canonical physical event cannot become a second job by reopening Echo.
    ** Deliberate new trigger events with the same value still print normally.
    ***************************************************************************/
   @Test
   void reopeningCannotReassignTheSameCanonicalScanToAnotherPrint() throws Exception
   {
      String firstRun = config.service.start("printer", "4x6", 7);
      Map<String, Serializable> context = captured("CODE128", "001234567890");
      var first = config.service.print(firstRun, context);
      assertEquals(context.get("scanId"), first.scanId());
      config.service.close(firstRun);
      String secondRun = config.service.start("printer", "4x6", 7);
      assertThrows(QException.class, () -> config.service.print(secondRun, context));
      assertEquals(1, requests.size());
      config.service.print(secondRun, captured("CODE128", "001234567890"));
      assertEquals(2, requests.size());
   }



   /***************************************************************************
    ** Uncertainty blocks a new event and reconciles using the original key.
    ***************************************************************************/
   @Test
   void lostResponseNeverCreatesANewPrintIdentity() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      Map<String, Serializable> original = captured("CODE128", "000001");
      uncertain = true;
      assertThrows(QException.class, () -> config.service.print(run, original));
      assertThrows(QException.class, () -> config.service.print(run, captured("QRCODE", "000002")));
      assertEquals(1, requests.size());
      uncertain = false;
      config.service.print(run, original);
      assertEquals(1, requests.size());
   }



   /***************************************************************************
    ** Unsupported/manual/unknown inputs never request a substitute barcode.
    ***************************************************************************/
   @Test
   void unsupportedAndControlPayloadsFailWithoutPrinting() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      for(String type : List.of("UNKNOWN", "MANUAL", "GS1_128", "unsupported", "EAN13", "EAN8", "UPCA", "UPCE0",
         "LABEL-TYPE-EAN13", "LABEL-TYPE-EAN8", "LABEL-TYPE-UPCA", "LABEL-TYPE-UPCE0"))
      {
         assertThrows(QException.class, () -> config.service.print(run, captured(type, "001234")));
      }
      assertThrows(QException.class, () -> config.service.print(run, captured("QRCODE", "A\nB")));
      assertTrue(requests.isEmpty());
      try(Connection connection = dataSource.getConnection(); var query = connection.createStatement(); var rows = query.executeQuery("SELECT COUNT(*) FROM echo_scan"))
      {
         assertTrue(rows.next());
         assertEquals(0, rows.getInt(1));
      }
   }



   /***************************************************************************
    ** Persisted AIM/raw evidence may confirm the plain profile, but a GS1/ECI
    ** modifier or raw bytes that differ from the display value fail before any
    ** intent is stored. Absent evidence stays admitted as legacy capture.
    ***************************************************************************/
   @Test
   void scannerEvidenceConfirmsPlainProfileAndRefusesOtherModesBeforePrinting() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      byte[] raw = "001234".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
      for(String[] mode : new String[][] { { "CODE128", "]C2" }, { "CODE128", "]C4" }, { "QRCODE", "]Q3" }, { "QRCODE", "]Q2" },
         { "CODE39", "]A4" }, { "DATAMATRIX", "]d2" }, { "PDF417", "]L2" }, { "AZTEC", "]z1" }, { "CODE128", "]Q1" } })
      {
         var failure = assertThrows(QException.class, () -> config.service.print(run, capturedWithEvidence(mode[0], "001234", mode[1], raw)));
         assertTrue(failure.getMessage().contains("mode"));
      }
      for(byte[] differing : new byte[][] { "00123".getBytes(), "001234\u001d".getBytes(), { 0x30, 0x30, (byte) 0xc3, (byte) 0xa9, 0x33, 0x34 }, { 0 } })
      {
         var failure = assertThrows(QException.class, () -> config.service.print(run, capturedWithEvidence("CODE128", "001234", "]C0", differing)));
         assertTrue(failure.getMessage().contains("raw bytes differ"));
      }
      assertThrows(QException.class, () -> config.service.print(run, capturedWithEvidence("EAN13", "5901234123457", "]C0", "5901234123457".getBytes())));
      assertTrue(requests.isEmpty());
      try(Connection connection = dataSource.getConnection(); var query = connection.createStatement(); var rows = query.executeQuery("SELECT COUNT(*) FROM echo_scan"))
      {
         assertTrue(rows.next());
         assertEquals(0, rows.getInt(1));
      }
      config.service.print(run, capturedWithEvidence("CODE128", "001234", "]C0", raw));
      config.service.print(run, capturedWithEvidence("QRCODE", "001234", "]Q1", raw));
      config.service.print(run, capturedWithEvidence("CODE39", "ABC", null, "ABC".getBytes()));
      config.service.print(run, capturedWithEvidence("AZTEC", "ABC", "]z0", null));
      assertEquals(4, requests.size());
   }



   /***************************************************************************
    ** SDK raw bytes may carry the configured AIM prefix: that exact framing and
    ** the unframed value are both tied to the value; anything else is refused.
    ***************************************************************************/
   @Test
   void rawBytesMustBeTheValueOrTheValueBehindItsAimPrefix() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      config.service.print(run, capturedWithEvidence("CODE128", "]C0123", "]C0", "]C0]C0123".getBytes()));
      config.service.print(run, capturedWithEvidence("CODE128", "]C0123", "]C0", "]C0123".getBytes()));
      for(byte[] wrong : new byte[][] { "]Q1]C0123".getBytes(), "]C0]C0123 ".getBytes(), "]C0".getBytes() })
      {
         assertThrows(QException.class, () -> config.service.print(run, capturedWithEvidence("CODE128", "]C0123", "]C0", wrong)));
      }
      // no AIM identifier means no accepted framing: a prefixed raw value does not match
      assertThrows(QException.class, () -> config.service.print(run, capturedWithEvidence("CODE128", "123", null, "]C0123".getBytes())));
      assertEquals(2, requests.size());
   }



   /***************************************************************************
    ** GS1 retains original input separately from renderer data and deduplicates.
    ***************************************************************************/
   @Test
   void gs1PersistsCanonicalAndReadableValuesAndRequiresEvidence() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      String payload = "01095011015300031120101421TEST000123";
      Map<String, Serializable> scan = capturedWithEvidence("EAN128", payload, "]C1", payload.getBytes(StandardCharsets.US_ASCII));
      var first = config.service.print(run, scan);
      assertEquals(first, config.service.print(run, scan));
      assertEquals(1, requests.size());
      try(Connection connection = dataSource.getConnection(); var query = connection.createStatement(); var rows = query.executeQuery("SELECT barcode,rendererValue,humanReadable,rendererSymbology FROM echo_scan"))
      {
         assertTrue(rows.next());
         assertEquals(payload, rows.getString("barcode"));
         assertEquals("[01]09501101530003[11]201014[21]TEST000123", rows.getString("rendererValue"));
         assertEquals("(01)09501101530003(11)201014(21)TEST000123", rows.getString("humanReadable"));
         assertEquals("gs1-128", rows.getString("rendererSymbology"));
         assertFalse(rows.next());
      }
      assertThrows(QException.class, () -> config.service.print(run, capturedWithEvidence("EAN128", payload, null, payload.getBytes(StandardCharsets.US_ASCII))));
      assertThrows(QException.class, () -> config.service.print(run, capturedWithEvidence("EAN128", payload, "]C1", null)));
      assertThrows(QException.class, () -> config.service.print(run, capturedWithEvidence("EAN128", payload, "]C1", "changed".getBytes(StandardCharsets.US_ASCII))));
      assertEquals(1, requests.size());
   }



   /***************************************************************************
    ** EAN/UPC with a valid check digit and matching AIM are admitted, persisted
    ** with their AIM and bound to it on retry; everything else fails before any
    ** intent or generation request.
    ***************************************************************************/
   @Test
   void retailBarcodesNeedValidDigitsAndTheirOwnAimIdentifier() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      String[][] valid = { { "EAN13", "5901234123457", "]E0" }, { "EAN8", "12345670", "]E4" }, { "UPCA", "036000291452", "]E0" },
         { "UPCE0", "04252614", "]E0" }, { "LABEL-TYPE-EAN13", "4006381333931", "]E0" }, { "UPCE0", "01234565", "]E0" } };
      for(String[] row : valid)
      {
         Map<String, Serializable> context = capturedWithEvidence(row[0], row[1], row[2], row[1].getBytes());
         var first = config.service.print(run, context);
         assertEquals(first, config.service.print(run, context));
      }
      assertEquals(valid.length, requests.size());
      try(Connection connection = dataSource.getConnection(); var query = connection.createStatement(); var rows = query.executeQuery("SELECT barcode,aimIdentifier,rendererSymbology FROM echo_scan WHERE barcode='04252614'"))
      {
         assertTrue(rows.next());
         assertEquals("]E0", rows.getString("aimIdentifier"));
         assertEquals("upce", rows.getString("rendererSymbology"));
      }
      Map<String, Serializable> original = capturedWithEvidence("EAN13", "9780306406157", "]E0", null);
      config.service.print(run, original);
      Map<String, Serializable> changed = new HashMap<>(original);
      changed.put("aimIdentifier", "]E4");
      assertThrows(QException.class, () -> config.service.print(run, changed));
      Map<String, Serializable> dropped = new HashMap<>(original);
      dropped.remove("aimIdentifier");
      assertThrows(QException.class, () -> config.service.print(run, dropped));
      // an admissible type: the stored AIM, not the type rules, binds the retry
      Map<String, Serializable> plain = capturedWithEvidence("CODE128", "bound", "]C0", null);
      config.service.print(run, plain);
      Map<String, Serializable> plainWithout = new HashMap<>(plain);
      plainWithout.remove("aimIdentifier");
      var conflict = assertThrows(QException.class, () -> config.service.print(run, plainWithout));
      assertTrue(conflict.getMessage().contains("different barcode context"));
      Map<String, Serializable> legacy = captured("CODE128", "legacy");
      config.service.print(run, legacy);
      Map<String, Serializable> legacyWith = new HashMap<>(legacy);
      legacyWith.put("aimIdentifier", "]C0");
      assertTrue(assertThrows(QException.class, () -> config.service.print(run, legacyWith)).getMessage().contains("different barcode context"));
      int before = requests.size();
      String[][] invalid = { { "EAN13", "5901234123458", "]E0" }, { "EAN13", "590123412345", "]E0" }, { "EAN13", "5901234123457", "]E4" }, { "EAN13", "5901234123457", null },
         { "EAN8", "12345671", "]E4" }, { "EAN8", "12345670", "]E0" }, { "UPCA", "036000291453", "]E0" }, { "UPCA", "03600029145", "]E0" },
         { "UPCE0", "14252614", "]E0" }, { "UPCE0", "04252615", "]E0" }, { "UPCE0", "0425261", "]E0" }, { "UPCE0", "04252614", "]C0" },
         { "EAN13", "59012341234AB", "]E0" }, { "EAN13", "５９０１２３４１２３４５７", "]E0" }, { "UPCE1", "14252614", "]E0" }, { "EAN13", "5901234123457", "]E3" } };
      for(String[] row : invalid)
      {
         assertThrows(QException.class, () -> config.service.print(run, capturedWithEvidence(row[0], row[1], row[2], null)));
      }
      assertEquals(before, requests.size());
   }



   /***************************************************************************
    ** The check-digit/number-system rules match known-good GS1 examples.
    ***************************************************************************/
   @Test
   void retailValidationMatchesKnownGs1Examples()
   {
      assertTrue(EchoService.Scan.validRetailValue("ean13", "5901234123457"));
      assertTrue(EchoService.Scan.validRetailValue("ean8", "12345670"));
      assertTrue(EchoService.Scan.validRetailValue("upca", "036000291452"));
      // one expansion rule each: last digit 0-2, 3, 4 and 5-9
      for(String upce : List.of("04252614", "01234505", "01234531", "01234543", "01234565"))
      {
         assertTrue(EchoService.Scan.validRetailValue("upce", upce), upce);
         assertFalse(EchoService.Scan.validRetailValue("upce", upce.substring(0, 7) + (upce.charAt(7) == '0' ? '1' : '0')), upce);
      }
      assertFalse(EchoService.Scan.validRetailValue("upce", "11234565"));
      assertFalse(EchoService.Scan.validRetailValue("code128", "5901234123457"));
   }



   /***************************************************************************
    ** Only the qualified printable ASCII profile is admitted; anything else is
    ** refused untouched before an intent is stored or generation is called.
    ***************************************************************************/
   @Test
   void nonAsciiPayloadsAreRejectedBeforeIntentOrGeneration() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      for(String type : List.of("CODE128", "QRCODE", "CODE39", "DATAMATRIX", "PDF417", "AZTEC"))
      {
         for(String value : List.of("café", "中文", "A\u007fB", "😀", "A B", "\u0080"))
         {
            var failure = assertThrows(QException.class, () -> config.service.print(run, captured(type, value)));
            assertTrue(failure.getMessage().contains("printable ASCII"));
         }
      }
      assertTrue(requests.isEmpty());
      try(Connection connection = dataSource.getConnection(); var query = connection.createStatement(); var rows = query.executeQuery("SELECT COUNT(*) FROM echo_scan"))
      {
         assertTrue(rows.next());
         assertEquals(0, rows.getInt(1));
      }
      config.service.print(run, captured("CODE128", "A ~"));
      assertEquals(1, requests.size());
      try(Connection connection = dataSource.getConnection(); var query = connection.createStatement(); var rows = query.executeQuery("SELECT barcode FROM echo_scan"))
      {
         assertTrue(rows.next());
         assertEquals("A ~", rows.getString("barcode"));
         assertFalse(rows.next());
      }
   }



   /***************************************************************************
    ** A failure before the pin made no external call, so the same event retries
    ** once and then returns its single queue receipt.
    ***************************************************************************/
   @Test
   void transientPrePinFailureRetriesTheSameEventOnce() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      Map<String, Serializable> layout = captured("CODE128", "retry-layout");
      tooSmall = true;
      assertThrows(QException.class, () -> config.service.print(run, layout));
      assertEquals("ATTENTION", scanRow(layout)[0]);
      tooSmall = false;
      var first = config.service.print(run, layout);
      assertEquals(1, requests.size());
      assertEquals(first, config.service.print(run, layout));
      assertEquals(1, requests.size());
      assertEquals("QUEUED", scanRow(layout)[0]);

      Map<String, Serializable> authorization = captured("QRCODE", "retry-authorization");
      destinationAvailable = false;
      assertThrows(QException.class, () -> config.service.print(run, authorization));
      assertEquals(1, requests.size());
      destinationAvailable = true;
      assertNotNull(config.service.print(run, authorization).printJobId());
      assertEquals(2, requests.size());
   }



   /***************************************************************************
    ** If the pin cannot be won (row missing, or another attempt pinned first)
    ** the generator is never reached, and a pinned event never generates again.
    ***************************************************************************/
   @Test
   void missingOrConflictingPinNeverReachesTheGenerator() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      Map<String, Serializable> missing = captured("CODE128", "pin-missing");
      tooSmall = true;
      assertThrows(QException.class, () -> config.service.print(run, missing));
      tooSmall = false;
      planHook = () -> sql("DELETE FROM echo_scan WHERE id='" + missing.get("scanId") + "'");
      assertThrows(QException.class, () -> config.service.print(run, missing));
      assertTrue(requests.isEmpty());
      config.service.close(run);

      String second = config.service.start("printer", "4x6", 7);
      Map<String, Serializable> conflicting = captured("CODE128", "pin-conflict");
      tooSmall = true;
      assertThrows(QException.class, () -> config.service.print(second, conflicting));
      tooSmall = false;
      planHook = () -> sql("UPDATE echo_scan SET state='IN_FLIGHT',templateId=99,templateRevisionId=99,format='PDF',topMicrons=0,rightMicrons=0,bottomMicrons=0,leftMicrons=0 WHERE id='"
         + conflicting.get("scanId") + "'");
      assertThrows(QException.class, () -> config.service.print(second, conflicting));
      assertTrue(requests.isEmpty());
      planHook = null;
      assertThrows(QException.class, () -> config.service.print(second, conflicting));
      assertTrue(requests.isEmpty());
   }



   /***************************************************************************
    ** Two simultaneous retries of one unpinned event: the pin compare-and-set
    ** lets at most one reach the external generator.
    ***************************************************************************/
   @Test
   void simultaneousSameEventRetriesMakeAtMostOneExternalRequest() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      Map<String, Serializable> context = captured("CODE128", "simultaneous");
      tooSmall = true;
      assertThrows(QException.class, () -> config.service.print(run, context));
      tooSmall = false;
      planGate = new java.util.concurrent.CyclicBarrier(2);
      List<java.util.concurrent.CompletableFuture<Object>> attempts = new ArrayList<>();
      for(int index = 0; index < 2; index++)
      {
         attempts.add(java.util.concurrent.CompletableFuture.supplyAsync(() ->
         {
            mobile.bind();
            try
            {
               return config.service.print(run, context);
            }
            catch(QException failure)
            {
               return failure;
            }
            finally
            {
               EchoMobileFixture.clear();
            }
         }));
      }
      int successes = 0;
      for(var attempt : attempts)
      {
         if(attempt.get(10, java.util.concurrent.TimeUnit.SECONDS) instanceof EchoService.Acceptance)
         {
            successes++;
         }
      }
      assertEquals(1, successes);
      assertEquals(1, requests.size());
      assertEquals("QUEUED", scanRow(context)[0]);
   }



   /***************************************************************************
    ** Authority lost after the owner accepted the job still records the trusted
    ** queue receipt (not ATTENTION) but never acknowledges or does more work.
    ***************************************************************************/
   @Test
   void authorityLostAfterAcceptanceKeepsTheDurableReceiptWithoutAcknowledgment() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      Map<String, Serializable> context = captured("CODE128", "revoked-after-accept");
      afterAccept = mobile::otherOperator;
      assertThrows(QException.class, () -> config.service.print(run, context));
      assertEquals(1, requests.size());
      String[] row = scanRow(context);
      assertEquals("QUEUED", row[0]);
      assertEquals("job:" + context.get("scanId"), row[1]);
   }



   /***************************************************************************
    ** The read-only recovery path records its trusted receipt before the final
    ** authority recheck, so a late revocation cannot lose it either.
    ***************************************************************************/
   @Test
   void authorityLostDuringLookupRecoveryKeepsTheDurableReceipt() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      Map<String, Serializable> context = captured("CODE128", "revoked-during-lookup");
      uncertain = true;
      assertThrows(QException.class, () -> config.service.print(run, context));
      assertEquals("ATTENTION", scanRow(context)[0]);
      uncertain = false;
      afterLookup = mobile::otherOperator;
      assertThrows(QException.class, () -> config.service.print(run, context));
      assertEquals(1, requests.size());
      String[] row = scanRow(context);
      assertEquals("QUEUED", row[0]);
      assertEquals("job:" + context.get("scanId"), row[1]);
   }



   /***************************************************************************
    ** Direct fixture inspection of the example's own state table.
    ***************************************************************************/
   private String[] scanRow(Map<String, Serializable> context) throws Exception
   {
      try(Connection connection = dataSource.getConnection(); var query = connection.prepareStatement("SELECT state,printJobId FROM echo_scan WHERE id=?"))
      {
         query.setString(1, String.valueOf(context.get("scanId")));
         try(var rows = query.executeQuery())
         {
            assertTrue(rows.next());
            return new String[] {rows.getString("state"), rows.getString("printJobId")};
         }
      }
   }



   /***************************************************************************
    ** Fixture-only state manipulation standing in for a competing attempt.
    ***************************************************************************/
   private void sql(String statement)
   {
      try(Connection connection = dataSource.getConnection(); var command = connection.createStatement())
      {
         command.executeUpdate(statement);
      }
      catch(java.sql.SQLException failure)
      {
         throw new IllegalStateException(failure);
      }
   }



   /***************************************************************************
    ** Setup requires a document that is numeric, authorized and compatible; a
    ** missing, unknown, withdrawn or malformed choice never starts printing.
    ***************************************************************************/
   @Test
   void setupRequiresAnAuthorizedCompatibleDocument() throws Exception
   {
      for(Integer invalid : new Integer[] { 999, 0, -7, null })
      {
         assertThrows(QException.class, () -> config.service.start("printer", "4x6", invalid));
      }
      // the typed INTEGER field accepts only integral values; text forms must be plain digits
      assertEquals(7, EchoSteps.documentId(7));
      assertEquals(7, EchoSteps.documentId(7L));
      assertEquals(7, EchoSteps.documentId("7"));
      for(java.io.Serializable invalid : new java.io.Serializable[] { null, " ", "abc", "7.5", "-7", "0", "1e1", "1".repeat(11), "99999999999", 7.5, 7.0f, 0, -1, Long.MAX_VALUE, true })
      {
         assertThrows(QException.class, () -> EchoSteps.documentId(invalid));
      }
      RunProcessOutput typed = new RunProcessAction().execute(new RunProcessInput().withInputSource(com.kingsrook.qqq.backend.core.model.actions.tables.QInputSource.USER).withProcessName(EchoQBitProducer.PROCESS));
      RunProcessInput garbage = resume(typed, "setup").withValue("printerId", "printer").withValue("mediaId", "4x6").withValue("templateId", "abc");
      assertThrows(QException.class, () -> new RunProcessAction().execute(garbage));
      documentWithdrawn = true;
      assertThrows(QException.class, () -> config.service.start("printer", "4x6", 7));
      documentWithdrawn = false;
      RunProcessOutput setup = new RunProcessAction().execute(new RunProcessInput().withInputSource(com.kingsrook.qqq.backend.core.model.actions.tables.QInputSource.USER).withProcessName(EchoQBitProducer.PROCESS));
      RunProcessInput withoutDocument = resume(setup, "setup").withValue("printerId", "printer").withValue("mediaId", "4x6");
      assertThrows(QException.class, () -> new RunProcessAction().execute(withoutDocument));
      assertTrue(requests.isEmpty());
      var step = (com.kingsrook.qqq.backend.core.model.metadata.processes.QFrontendStepMetaData) QContext.getQInstance().getProcess(EchoQBitProducer.PROCESS).getStep("setup");
      var field = step.getFormFields().stream().filter(candidate -> "templateId".equals(candidate.getName())).findFirst().orElseThrow();
      assertEquals("Document", field.getLabel());
      assertTrue(field.getIsRequired());
      assertEquals(EchoDocumentChoices.NAME, field.getPossibleValueSourceName());
   }



   /***************************************************************************
    ** The native possible-value search returns exactly the printer-and-size
    ** scoped, authorized documents; unknown printers and sizes are refused.
    ***************************************************************************/
   @Test
   void documentChoicesComeFromTheNativePossibleValueSearch() throws Exception
   {
      var all = documentSearch("printer", "4x6", null);
      assertEquals(List.of("7", "8"), all.stream().map(value -> String.valueOf(value.getId())).toList());
      assertEquals(List.of("Label A", "Label B"), all.stream().map(value -> value.getLabel()).toList());
      assertEquals(List.of("8"), documentSearch("printer", "4x6", "Label B").stream().map(value -> String.valueOf(value.getId())).toList());
      assertTrue(all.getFirst().getId() instanceof Integer, "Document ids are true integers.");
      assertEquals(List.of(8), idSearch(List.of("8")));
      assertEquals(List.of(8), idSearch(List.of(8)));
      assertEquals(List.of(), idSearch(List.of("99")));
      assertThrows(QException.class, () -> idSearch(List.of("abc")));
      assertThrows(QException.class, () -> idSearch(List.of("7.5")));
      assertTrue(documentSearch(null, "4x6", null).isEmpty());
      assertTrue(documentSearch("printer", null, null).isEmpty());
      assertThrows(QException.class, () -> documentSearch("forged", "4x6", null));
      assertThrows(QException.class, () -> documentSearch("printer", "9x9", null));
      documentWithdrawn = true;
      assertTrue(documentSearch("printer", "4x6", null).isEmpty());
   }



   /***************************************************************************
    ** Exact-id lookups arrive as strings over HTTP and must coerce strictly.
    ***************************************************************************/
   private List<Object> idSearch(List<Serializable> ids) throws QException
   {
      var input = new com.kingsrook.qqq.backend.core.model.actions.values.SearchPossibleValueSourceInput();
      input.setPossibleValueSourceName(EchoDocumentChoices.NAME);
      input.setOtherValues(new HashMap<>(Map.of("printerId", "printer", "mediaId", "4x6")));
      input.setIdList(ids);
      return new com.kingsrook.qqq.backend.core.actions.values.SearchPossibleValueSourceAction().execute(input).getResults().stream().map(value -> (Object) value.getId()).toList();
   }



   /***************************************************************************
    ** Run the ordinary possible-value search action with dependency values.
    ***************************************************************************/
   private List<com.kingsrook.qqq.backend.core.model.metadata.possiblevalues.QPossibleValue<?>> documentSearch(String printer, String media, String term) throws QException
   {
      var input = new com.kingsrook.qqq.backend.core.model.actions.values.SearchPossibleValueSourceInput();
      input.setPossibleValueSourceName(EchoDocumentChoices.NAME);
      Map<String, Serializable> others = new HashMap<>();
      if(printer != null)
      {
         others.put("printerId", printer);
      }
      if(media != null)
      {
         others.put("mediaId", media);
      }
      input.setOtherValues(others);
      input.setSearchTerm(term);
      return new com.kingsrook.qqq.backend.core.actions.values.SearchPossibleValueSourceAction().execute(input).getResults();
   }



   /***************************************************************************
    ** The document chosen at setup serves every scan in the run; neither a
    ** repeated setup call nor a forged process value can retarget it.
    ***************************************************************************/
   @Test
   void chosenDocumentIsUsedForEveryScanAndCannotBeRetargeted() throws Exception
   {
      RunProcessOutput setup = new RunProcessAction().execute(new RunProcessInput().withInputSource(com.kingsrook.qqq.backend.core.model.actions.tables.QInputSource.USER).withProcessName(EchoQBitProducer.PROCESS));
      RunProcessInput selection = resume(setup, "setup").withValue("printerId", "printer").withValue("mediaId", "4x6").withValue("templateId", 8);
      RunProcessOutput scanning = new RunProcessAction().execute(selection);
      String run = scanning.getValueString("echoRunId");
      RunProcessOutput first = scan(scanning, "CODE128", "first-value");
      assertThrows(QException.class, () -> config.service.select(run, "printer", "4x6", 7));
      RunProcessInput forged = resume(first, "scan");
      forged.getValues().putAll(event("QRCODE", "second-value"));
      forged.addValue("templateId", 7);
      new RunProcessAction().execute(forged);
      assertEquals(2, requests.size());
      assertEquals(List.of(8, 8), plannedDocuments);
      assertEquals(java.util.Set.of(8), acceptedPlans.values().stream().map(plan -> plan.templateId()).collect(java.util.stream.Collectors.toSet()));
      assertEquals(java.util.Set.of(80), acceptedPlans.values().stream().map(plan -> plan.templateRevisionId()).collect(java.util.stream.Collectors.toSet()));
      try(Connection connection = dataSource.getConnection(); var query = connection.createStatement(); var rows = query.executeQuery("SELECT templateId,templateRevisionId FROM echo_run"))
      {
         assertTrue(rows.next());
         assertEquals(8, rows.getInt(1));
         assertEquals(80, rows.getInt(2));
         assertFalse(rows.next());
      }
   }



   /***************************************************************************
    ** A republished or withdrawn document fails visibly on the next scan, never
    ** substituting another, while leaving remains available and a retry resumes.
    ***************************************************************************/
   @Test
   void changedOrWithdrawnDocumentFailsVisiblyWithoutSubstitution() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      config.service.print(run, captured("CODE128", "before-change"));
      Map<String, Serializable> next = captured("CODE128", "after-change");
      documentRevisionShift = 1;
      assertThrows(QException.class, () -> config.service.print(run, next));
      documentRevisionShift = 0;
      documentWithdrawn = true;
      assertThrows(QException.class, () -> config.service.print(run, next));
      assertEquals(1, requests.size());
      assertEquals(List.of(7, 7, 7), plannedDocuments);
      documentWithdrawn = false;
      config.service.print(run, next);
      assertEquals(2, requests.size());
      config.service.close(run);
   }



   /***************************************************************************
    ** QQQ empties a process's stored state (and so its ownership record) when
    ** step code throws. Business refusals are therefore recorded on the step
    ** output: a bad setup choice can be corrected in the same process, a failed
    ** scan leaves it resumable, and Leave still closes the run.
    ***************************************************************************/
   @Test
   void businessRefusalsNeverTrapTheProcessAndLeaveStillWorks() throws Exception
   {
      RunProcessOutput setup = new RunProcessAction().execute(new RunProcessInput().withInputSource(com.kingsrook.qqq.backend.core.model.actions.tables.QInputSource.USER).withProcessName(EchoQBitProducer.PROCESS));
      RunProcessInput bad = resume(setup, "setup").withValue("printerId", "printer").withValue("mediaId", "4x6").withValue("templateId", 999);
      assertThrows(QException.class, () -> new RunProcessAction().execute(bad));
      RunProcessInput good = resume(setup, "setup").withValue("printerId", "printer").withValue("mediaId", "4x6").withValue("templateId", 8);
      RunProcessOutput scanning = new RunProcessAction().execute(good);
      RunProcessOutput first = scan(scanning, "CODE128", "before-failure");
      documentWithdrawn = true;
      assertThrows(QException.class, () -> scan(first, "QRCODE", "refused"));
      documentWithdrawn = false;
      assertEquals(1, requests.size());
      new CancelProcessAction().execute(new RunProcessInput().withInputSource(com.kingsrook.qqq.backend.core.model.actions.tables.QInputSource.USER)
         .withProcessName(EchoQBitProducer.PROCESS).withProcessUUID(scanning.getProcessUUID()));
      try(Connection connection = dataSource.getConnection(); var query = connection.createStatement(); var rows = query.executeQuery("SELECT state FROM echo_run"))
      {
         assertTrue(rows.next());
         assertEquals("CLOSED", rows.getString(1));
         assertFalse(rows.next());
      }
   }



   /***************************************************************************
    ** Re-running the schema script keeps existing runs, which keep a NULL
    ** document and so cannot print until the operator chooses one again.
    ***************************************************************************/
   @Test
   void documentMigrationPreservesExistingRuns() throws Exception
   {
      try(Connection connection = dataSource.getConnection(); var command = connection.createStatement(); var resource = getClass().getResourceAsStream("/db/echo-h2.sql"))
      {
         command.executeUpdate("INSERT INTO echo_run(id,actorId,deviceId,publicSessionId,printerRecordId,mediaId,state) VALUES ('old-run','operator','d','s','printer','4x6','OPEN')");
         for(String statement : new String(resource.readAllBytes(), StandardCharsets.UTF_8).split(";"))
         {
            if(!statement.isBlank())
            {
               command.execute(statement);
            }
         }
         try(var rows = command.executeQuery("SELECT templateId,templateRevisionId FROM echo_run WHERE id='old-run'"))
         {
            assertTrue(rows.next());
            assertEquals(0, rows.getInt(1));
            assertTrue(rows.wasNull());
         }
      }
   }



   /***************************************************************************
    ** Forged IDs and later destination revocation refuse before queue effects.
    ***************************************************************************/
   @Test
   void destinationAuthorityAndRunOwnershipAreRechecked() throws Exception
   {
      assertThrows(QException.class, () -> config.service.start("forged", "4x6", 7));
      String run = config.service.start("printer", "4x6", 7);
      Map<String, Serializable> context = captured("QRCODE", "001234");
      destinationAvailable = false;
      assertThrows(QException.class, () -> config.service.print(run, context));
      destinationAvailable = true;
      mobile.otherOperator();
      assertThrows(QException.class, () -> config.service.print(run, captured("QRCODE", "different")));
      assertTrue(requests.isEmpty());
   }



   /***************************************************************************
    ** Closed runs preserve accepted jobs but cannot admit any more scans.
    ***************************************************************************/
   @Test
   void leaveClosesAdmissionWithoutReprinting() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      config.service.print(run, captured("CODE128", "original"));
      config.service.close(run);
      assertThrows(QException.class, () -> config.service.print(run, captured("CODE128", "after-leave")));
      assertEquals(1, requests.size());
      assertFalse(QContext.getQSession().hasPermission("printing_admin"));
   }



   /***************************************************************************
    ** Core cancellation destroys resumable process state rather than looping.
    ***************************************************************************/
   @Test
   void canceledProcessDoesNotAcceptAnotherScan() throws Exception
   {
      RunProcessOutput setup = new RunProcessAction().execute(new RunProcessInput().withInputSource(com.kingsrook.qqq.backend.core.model.actions.tables.QInputSource.USER).withProcessName(EchoQBitProducer.PROCESS));
      new CancelProcessAction().execute(new RunProcessInput().withInputSource(com.kingsrook.qqq.backend.core.model.actions.tables.QInputSource.USER).withProcessName(EchoQBitProducer.PROCESS).withProcessUUID(setup.getProcessUUID()));
      assertThrows(QException.class, () -> new RunProcessAction().execute(resume(setup, "setup")));
      assertTrue(requests.isEmpty());
   }



   /***************************************************************************
    ** An active configured run is closed by ordinary native process cancel.
    ***************************************************************************/
   @Test
   void canceledConfiguredProcessCannotResumePrinting() throws Exception
   {
      RunProcessOutput setup = new RunProcessAction().execute(new RunProcessInput().withInputSource(com.kingsrook.qqq.backend.core.model.actions.tables.QInputSource.USER).withProcessName(EchoQBitProducer.PROCESS));
      RunProcessInput selection = resume(setup, "setup").withValue("printerId", "printer").withValue("mediaId", "4x6").withValue("templateId", 7);
      RunProcessOutput scanning = new RunProcessAction().execute(selection);
      new CancelProcessAction().execute(new RunProcessInput().withInputSource(com.kingsrook.qqq.backend.core.model.actions.tables.QInputSource.USER).withProcessName(EchoQBitProducer.PROCESS).withProcessUUID(scanning.getProcessUUID()));
      assertThrows(QException.class, () -> scan(scanning, "CODE128", "after-cancel"));
      assertTrue(requests.isEmpty());
   }



   /***************************************************************************
    ** A same-operator alternate run cannot replace protected process identity.
    ***************************************************************************/
   @Test
   void alternateOwnRunCannotRetargetTheProcess() throws Exception
   {
      RunProcessOutput setup = new RunProcessAction().execute(new RunProcessInput().withInputSource(com.kingsrook.qqq.backend.core.model.actions.tables.QInputSource.USER).withProcessName(EchoQBitProducer.PROCESS));
      RunProcessInput selection = resume(setup, "setup").withValue("printerId", "printer").withValue("mediaId", "4x6").withValue("templateId", 7);
      RunProcessOutput scanning = new RunProcessAction().execute(selection);
      String otherRun = config.service.start("printer", "4x6", 7);
      RunProcessInput forged = resume(scanning, "scan").withValue("echoRunId", otherRun);
      forged.getValues().putAll(event("CODE128", "must-not-print"));
      assertThrows(QException.class, () -> new RunProcessAction().execute(forged));
      assertTrue(requests.isEmpty());
   }



   /***************************************************************************
    ** A concurrent same event can only look up; a different event cannot enter.
    ***************************************************************************/
   @Test
   void oneEventInFlightDoesNotHoldTheDatabaseAcrossGeneration() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      var first = captured("CODE128", "first");
      var second = captured("QRCODE", "second");
      entered = new java.util.concurrent.CountDownLatch(1);
      release = new java.util.concurrent.CountDownLatch(1);
      var worker = java.util.concurrent.CompletableFuture.supplyAsync(() ->
      {
         mobile.bind();
         try
         {
            return config.service.print(run, first);
         }
         catch(QException failure)
         {
            throw new java.util.concurrent.CompletionException(failure);
         }
         finally
         {
            EchoMobileFixture.clear();
         }
      });
      try
      {
         assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS));
         assertThrows(QException.class, () -> config.service.print(run, first));
         assertThrows(QException.class, () -> config.service.print(run, second));
         assertEquals(1, requests.size());
      }
      finally
      {
         release.countDown();
      }
      assertNotNull(worker.get(5, java.util.concurrent.TimeUnit.SECONDS));
      assertEquals(1, requests.size());
   }



   /***************************************************************************
    ** Crashed admission recovers only an existing exact owner acceptance.
    ***************************************************************************/
   @Test
   void crashAfterQueueAcceptanceRecoversWithoutAnotherSubmission() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      var context = captured("CODE128", "000001");
      uncertain = true;
      assertThrows(QException.class, () -> config.service.print(run, context));
      try(Connection connection = dataSource.getConnection(); var command = connection.createStatement())
      {
         command.executeUpdate("UPDATE echo_scan SET state='IN_FLIGHT'");
      }
      uncertain = false;
      assertNotNull(config.service.print(run, context).printJobId());
      assertEquals(1, requests.size());
   }



   /***************************************************************************
    ** Driver-profile drift and insufficient geometry are rejected before print.
    ***************************************************************************/
   @Test
   void changedMediaAndTooSmallLayoutCannotPrint() throws Exception
   {
      String driftRun = config.service.start("printer", "4x6", 7);
      mediaRevision = "b".repeat(64);
      assertThrows(QException.class, () -> config.service.print(driftRun, captured("CODE128", "drift")));
      mediaRevision = "a".repeat(64);
      String smallRun = config.service.start("printer", "4x6", 7);
      tooSmall = true;
      assertThrows(QException.class, () -> config.service.print(smallRun, captured("CODE128", "too-small")));
      assertTrue(requests.isEmpty());
   }



   /***************************************************************************
    ** Even another authorized printer cannot silently replace completed setup.
    ***************************************************************************/
   @Test
   void setupReplayCannotRetargetPrinter() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      assertThrows(QException.class, () -> config.service.select(run, "printer2", "4x6", 7));
      config.service.print(run, captured("QRCODE", "still-original"));
      assertEquals(1, requests.size());
   }



   /***************************************************************************
    ** Generation's ordinary source GetAction can read this operator's scan;
    ** another operator cannot read it and nobody receives raw state-write access.
    ***************************************************************************/
   @Test
   void nativeSourceReadHonorsActualActorSecurityLock() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      var acceptedScan = config.service.print(run, captured("CODE128", "000001"));
      var own = source(acceptedScan.scanId());
      assertNotNull(own);
      assertEquals("operator", own.getValueString("actorId"));

      // core's capability/discovery READ probe is the exact base input; writes and unknown subclasses stay refused
      var probe = new com.kingsrook.qqq.backend.core.model.actions.AbstractActionInput();
      assertTrue(com.kingsrook.qqq.backend.core.actions.permissions.PermissionsHelper.hasTablePermission(probe, EchoQBitProducer.SCAN_TABLE,
         com.kingsrook.qqq.backend.core.actions.permissions.TablePermissionSubType.READ));
      var scanTable = QContext.getQInstance().getTable(EchoQBitProducer.SCAN_TABLE);
      var checker = new EchoSourceReadPermissions();
      checker.checkPermissionsThrowing(probe, scanTable);
      checker.checkPermissionsThrowing(null, scanTable);
      checker.checkPermissionsThrowing(new com.kingsrook.qqq.backend.core.model.actions.metadata.MetaDataInput(), scanTable);
      checker.checkPermissionsThrowing(new com.kingsrook.qqq.backend.core.model.actions.metadata.TableMetaDataInput(), scanTable);
      assertThrows(QException.class, () -> checker.checkPermissionsThrowing(new com.kingsrook.qqq.backend.core.model.actions.AbstractActionInput()
      {
      }, scanTable));
      assertThrows(QException.class, () -> checker.checkPermissionsThrowing(new com.kingsrook.qqq.backend.core.model.actions.tables.insert.InsertInput(), scanTable));
      assertThrows(QException.class, () -> checker.checkPermissionsThrowing(new com.kingsrook.qqq.backend.core.model.actions.tables.update.UpdateInput(), scanTable));
      assertThrows(QException.class, () -> checker.checkPermissionsThrowing(new com.kingsrook.qqq.backend.core.model.actions.tables.delete.DeleteInput(), scanTable));
      assertThrows(QException.class, () -> new com.kingsrook.qqq.backend.core.actions.tables.UpdateAction().execute(
         new com.kingsrook.qqq.backend.core.model.actions.tables.update.UpdateInput().withTableName(EchoQBitProducer.SCAN_TABLE)
            .withRecord(new com.kingsrook.qqq.backend.core.model.data.QRecord().withValue("id", acceptedScan.scanId()).withValue("barcode", "forged"))));
      assertEquals("000001", source(acceptedScan.scanId()).getValueString("barcode"));
      assertThrows(QException.class, () -> new com.kingsrook.qqq.backend.core.actions.tables.InsertAction().execute(
         new com.kingsrook.qqq.backend.core.model.actions.tables.insert.InsertInput().withTableName(EchoQBitProducer.SCAN_TABLE)
            .withRecord(new com.kingsrook.qqq.backend.core.model.data.QRecord().withValue("id", "forged"))));
      mobile.otherOperator();
      QContext.getQSession().withSecurityKeyValue("qqq.session.userId", "operator");
      assertEquals(null, source(acceptedScan.scanId()));
      assertTrue(com.kingsrook.qqq.backend.core.actions.permissions.PermissionsHelper.hasTablePermission(new com.kingsrook.qqq.backend.core.model.actions.AbstractActionInput(),
         EchoQBitProducer.SCAN_TABLE, com.kingsrook.qqq.backend.core.actions.permissions.TablePermissionSubType.READ));
   }



   /***************************************************************************
    ** Leaving capture does not remove the original actor's ordinary source-read
    ** right, and a desktop read cannot acquire process or capture authority.
    ***************************************************************************/
   @Test
   void desktopOriginalActorCanReadRetainedSourceWithoutScannerAuthority() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      Map<String, Serializable> context = captured("CODE128", "000001");
      var acceptedScan = config.service.print(run, context);
      config.service.close(run);
      desktop("operator", true);
      assertEquals("000001", source(acceptedScan.scanId()).getValueString("barcode"));
      var metadataInput = new com.kingsrook.qqq.backend.core.model.actions.metadata.ProcessMetaDataInput();
      metadataInput.setProcessName(EchoQBitProducer.PROCESS);
      var processView = new com.kingsrook.qqq.backend.core.actions.metadata.ProcessMetaDataAction().execute(metadataInput);
      assertTrue(processView.getProcess().getHasPermission());
      assertThrows(QException.class, () -> new RunProcessAction().execute(new RunProcessInput()
         .withInputSource(com.kingsrook.qqq.backend.core.model.actions.tables.QInputSource.USER).withProcessName(EchoQBitProducer.PROCESS)));
      assertThrows(QException.class, () -> config.service.begin(UUID.randomUUID().toString()));
      assertThrows(QException.class, () -> config.service.print(run, context));
      assertThrows(QException.class, () -> new EchoPermissions().checkPermissionsThrowing(
         new RunProcessInput().withProcessName(EchoQBitProducer.PROCESS), QContext.getQInstance().getProcess(EchoQBitProducer.PROCESS)));
      assertThrows(QException.class, () -> new com.kingsrook.qqq.backend.core.actions.tables.UpdateAction().execute(
         new com.kingsrook.qqq.backend.core.model.actions.tables.update.UpdateInput().withTableName(EchoQBitProducer.SCAN_TABLE)
            .withRecord(new com.kingsrook.qqq.backend.core.model.data.QRecord().withValue("id", acceptedScan.scanId()).withValue("barcode", "forged"))));
      assertThrows(QException.class, () -> new com.kingsrook.qqq.backend.core.actions.tables.DeleteAction().execute(
         new com.kingsrook.qqq.backend.core.model.actions.tables.delete.DeleteInput().withTableName(EchoQBitProducer.SCAN_TABLE)
            .withPrimaryKey(acceptedScan.scanId())));
      assertEquals("000001", source(acceptedScan.scanId()).getValueString("barcode"));
   }



   /***************************************************************************
    ** Current grants and actual actor identity govern each retained source read;
    ** an old operator identity or spoofed security key cannot restore access.
    ***************************************************************************/
   @Test
   void desktopRevokedOrDifferentActorCannotReadRetainedSource() throws Exception
   {
      String run = config.service.start("printer", "4x6", 7);
      var acceptedScan = config.service.print(run, captured("CODE128", "000001"));
      config.service.close(run);
      desktop("operator", false);
      assertThrows(QException.class, () -> source(acceptedScan.scanId()));
      assertFalse(com.kingsrook.qqq.backend.core.actions.permissions.PermissionsHelper.hasTablePermission(new com.kingsrook.qqq.backend.core.model.actions.AbstractActionInput(),
         EchoQBitProducer.SCAN_TABLE, com.kingsrook.qqq.backend.core.actions.permissions.TablePermissionSubType.READ));
      desktop("other-operator", true);
      QContext.getQSession().withSecurityKeyValue("qqq.session.userId", "operator");
      assertEquals(null, source(acceptedScan.scanId()));
      desktop("operator", true);
      QContext.getQSession().setUser(null);
      assertThrows(QException.class, () -> source(acceptedScan.scanId()));
   }



   /***************************************************************************
    ** A fresh desktop session deliberately has no approved-device request scope
    ** or mobile.scan grant; it contains only the current native actor's rights.
    ***************************************************************************/
   private void desktop(String actor, boolean allowed)
   {
      QInstance instance = QContext.getQInstance();
      EchoMobileFixture.clear();
      var session = new com.kingsrook.qqq.backend.core.model.session.QSession()
         .withUser(new com.kingsrook.qqq.backend.core.model.session.QUser().withIdReference(actor));
      session.setUuid(UUID.randomUUID().toString());
      if(allowed)
      {
         session.withPermission(EchoQBitProducer.PERMISSION);
      }
      QContext.init(instance, session);
   }



   /***************************************************************************
    ** Match the generation service's enforced source-read boundary exactly.
    ***************************************************************************/
   private com.kingsrook.qqq.backend.core.model.data.QRecord source(String id) throws QException
   {
      var input = new com.kingsrook.qqq.backend.core.model.actions.tables.get.GetInput();
      input.setTableName(EchoQBitProducer.SCAN_TABLE);
      input.setPrimaryKey(id);
      input.setPermissionEnforcement(com.kingsrook.qqq.backend.core.actions.permissions.PermissionEnforcement.ENFORCE);
      return new com.kingsrook.qqq.backend.core.actions.tables.GetAction().execute(input).getRecord();
   }



   /***************************************************************************
    ** Native submitted values are bound by the real mobile persistence façade.
    ***************************************************************************/
   private Map<String, Serializable> captured(String type, String value) throws QException
   {
      return MobileScannerActions.capture(new RunBackendStepInput().withProcessName(EchoQBitProducer.PROCESS)
         .withValues(event(type, value)), EchoQBitProducer.APP);
   }



   /***************************************************************************
    ** Same as captured, with scanner-supplied optional AIM and raw-byte evidence.
    ***************************************************************************/
   private Map<String, Serializable> capturedWithEvidence(String type, String value, String aim, byte[] raw) throws QException
   {
      Map<String, Serializable> values = event(type, value);
      if(aim != null)
      {
         values.put("aimIdentifier", aim);
      }
      if(raw != null)
      {
         values.put("rawDataBase64", java.util.Base64.getEncoder().encodeToString(raw));
      }
      return MobileScannerActions.capture(new RunBackendStepInput().withProcessName(EchoQBitProducer.PROCESS).withValues(values), EchoQBitProducer.APP);
   }



   /***************************************************************************
    ** Resume uses the same server process UUID, as Android recreation does.
    ***************************************************************************/
   private RunProcessInput resume(RunProcessOutput previous, String step)
   {
      RunProcessInput input = new RunProcessInput().withInputSource(com.kingsrook.qqq.backend.core.model.actions.tables.QInputSource.USER).withProcessName(EchoQBitProducer.PROCESS)
         .withProcessUUID(previous.getProcessUUID()).withStartAfterStep(step);
      input.getValues().putAll(previous.getValues());
      return input;
   }



   /***************************************************************************
    ** Scans preserve setup/run identity and replace the transient event payload.
    ***************************************************************************/
   private RunProcessOutput scan(RunProcessOutput previous, String type, String value) throws QException
   {
      RunProcessInput input = resume(previous, "scan");
      input.getValues().putAll(event(type, value));
      return new RunProcessAction().execute(input);
   }



   /***************************************************************************
    ** Synthetic public barcode values keep leading zeros without number parsing.
    ***************************************************************************/
   private Map<String, Serializable> event(String type, String value)
   {
      return new HashMap<>(Map.of("barcode", value, "symbology", type, "scanSource", "zebra-emdk",
         "eventId", UUID.randomUUID().toString(), "capturedAt", "2026-11-01T17:00:00Z"));
   }
}


