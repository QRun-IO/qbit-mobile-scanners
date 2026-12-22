/*
 * Copyright (c) 2026 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

package com.kingsrook.examples.echo.demo;


import java.net.HttpCookie;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import com.kingsrook.examples.echo.EchoDestinations;
import com.kingsrook.examples.echo.EchoQBitProducer;
import com.kingsrook.examples.echo.EchoTemplatePublisher;
import com.kingsrook.qbits.documentgeneration.DocumentDefinitionService;
import com.kingsrook.qbits.documentgeneration.DocumentGenerationQBitConfig;
import com.kingsrook.qbits.documentgeneration.GenerationPorts;
import com.kingsrook.qbits.recordfiles.RecordFilesTables;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.permissions.TableFeaturePermissionsMetaData;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;


/*******************************************************************************
 ** Complete composed-host acceptance over a fresh private file database: an
 ** authenticated, approved scanner runs the real Echo process, which drives the
 ** real Generation, Record Files retention and Printing job acceptance. Only two
 ** inputs are controlled: the renderer returns fixed synthetic ZPL, and the
 ** "printer" is a Printing device enrolled and inventoried through the owner's
 ** public service API. No Docker, physical printer, agent or device is touched,
 ** so this qualifies composition and contracts, not physical output.
 *******************************************************************************/
class EchoDemoAcceptanceTest
{
   private static final String TOKEN = UUID.randomUUID() + "-" + UUID.randomUUID();
   private static final String TENANT = "echo-accept";
   private static final String MEDIA = "echo-4x6-300";
   private static final String REVISION = "c".repeat(64);
   private static final String QUEUE = "EchoAcceptanceQueue";
   /** A nondefault renderer cap: Generation's own default (20 MiB) is larger, so a host that leaves it unset is refused. */
   private static final int RENDERER_CAP = 262144;
   private static final String CODE_VALUE = "001234567890";
   private static final String QR_VALUE = "QR-VALUE-0099";
   /** EchoPermissions.checkPermissionsThrowing: the refusal for any actor without a currently approved scanner. */
   private static final String ECHO_DEVICE_REFUSAL = "Echo requires an approved scanner and current Echo access.";
   private static final Set<Integer> PROTECTED = Set.of(57832, 51631, 18081, 18086, 18443, 19443, 18447, 18448, 18547, 18549, 18593);

   @TempDir
   Path root;

   /** A second, separate temporary directory: the only place the snapshot is written to or read from. */
   @TempDir
   Path snapshotDirectory;

   private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
   private String origin;
   private String deviceId;
   private String deviceToken;



   /***************************************************************************
    ** Fixed synthetic output, derived only from the exact context the real
    ** Generation service hands the renderer. It records every call and, like the
    ** owner bridge, refuses a request whose maximum exceeds its own configured cap.
    ***************************************************************************/
   private static final class ControlledRenderer implements GenerationPorts.IsolatedRenderer
   {
      private final List<GenerationPorts.RenderRequest> renders = new CopyOnWriteArrayList<>();
      private final AtomicInteger validations = new AtomicInteger();
      private final int cap;



      /***********************************************************************
       ** The renderer's configured maximum output bytes.
       ***********************************************************************/
      private ControlledRenderer(int cap)
      {
         this.cap = cap;
      }



      /***********************************************************************
       ** Catalog text with the owner's required heading.
       ***********************************************************************/
      @Override
      public String barcodeReference() throws QException
      {
         return "# Barcode catalog: qqq-barcodes-9 (controlled synthetic test renderer)";
      }



      /***********************************************************************
       ** Accept the published revision; the call is counted.
       ***********************************************************************/
      @Override
      public void validate(String actor, GenerationPorts.Revision revision) throws QException
      {
         validations.incrementAndGet();
      }



      /***********************************************************************
       ** Return fixed ZPL naming the exact symbology and value received.
       ***********************************************************************/
      @Override
      public GenerationPorts.Content render(GenerationPorts.RenderRequest request) throws QException
      {
         // like the owner bridge, an absent maximum means the renderer's own configured cap
         int requestedMaximum = request.maximumBytes() == null ? cap : request.maximumBytes();
         if(requestedMaximum < 1 || requestedMaximum > cap)
         {
            throw new QException("Isolated renderer rejected or could not complete the request.");
         }
         renders.add(request);
         byte[] output = zpl((Map<?, ?>) request.context().get("record")).getBytes(StandardCharsets.US_ASCII);
         if(output.length > requestedMaximum)
         {
            throw new QException("Isolated renderer rejected or could not complete the request.");
         }
         return new GenerationPorts.Content(output);
      }
   }


   /***************************************************************************
    ** Generation requests exactly the renderer's configured cap: an explicit
    ** nondefault value is propagated, and a host given no cap keeps the owner
    ** default, which the bounded renderer would refuse (the live failure).
    ***************************************************************************/
   @Test
   void generationRequestsTheConfiguredRendererCap() throws Exception
   {
      EchoDemoSettings settings = new EchoDemoSettings(root, freePort(), TENANT, TOKEN, true, null, null);
      try(EchoDemo demo = new EchoDemo(settings, new ControlledRenderer(RENDERER_CAP), RENDERER_CAP))
      {
         demo.initializeDatabase(UUID.randomUUID().toString(), UUID.randomUUID().toString());
         assertEquals(RENDERER_CAP, generationConfig(demo.defineQInstance()).getMaximumOutputBytes());
      }
      com.kingsrook.qqq.backend.module.rdbms.jdbc.ConnectionManager.resetConnectionProviders();
      Path other = Files.createDirectory(root.resolve("owner-default"));
      EchoDemoSettings unconfigured = new EchoDemoSettings(other, freePort(), TENANT, TOKEN, true, null, null);
      try(EchoDemo demo = new EchoDemo(unconfigured, new ControlledRenderer(RENDERER_CAP)))
      {
         demo.initializeDatabase(UUID.randomUUID().toString(), UUID.randomUUID().toString());
         Integer requested = generationConfig(demo.defineQInstance()).getMaximumOutputBytes();
         assertTrue(requested > RENDERER_CAP, "The owner default exceeds the nondefault cap, so an unset host is refused.");
      }
   }



   /***************************************************************************
    ** The Generation configuration the host installed in the instance.
    ***************************************************************************/
   private static DocumentGenerationQBitConfig generationConfig(QInstance instance)
   {
      return instance.getQBits().values().stream().map(bit -> bit.getConfig()).filter(DocumentGenerationQBitConfig.class::isInstance)
         .map(DocumentGenerationQBitConfig.class::cast).findFirst().orElseThrow();
   }



   /***************************************************************************
    ** The synthetic label for one scanned record context.
    ***************************************************************************/
   private static String zpl(Map<?, ?> record)
   {
      return "^XA^FO48,48^FD" + record.get("rendererSymbology") + "|" + record.get("barcode") + "^FS^XZ";
   }



   /***************************************************************************
    ** The RDBMS connection providers are cached per backend name for the whole
    ** JVM, and every composed host here names its backend "mobileDb". Drop any
    ** provider left by another test so this run never depends on test order.
    ***************************************************************************/
   @BeforeEach
   @AfterEach
   void isolateConnectionProviders()
   {
      com.kingsrook.qqq.backend.module.rdbms.jdbc.ConnectionManager.resetConnectionProviders();
   }



   /***************************************************************************
    ** Setup through owner APIs, then scanner scans over real native HTTP.
    ***************************************************************************/
   @Test
   void approvedScannerScansBecomeRetainedOriginalsAndPrintingJobs() throws Exception
   {
      ControlledRenderer renderer = new ControlledRenderer(RENDERER_CAP);
      int setupPort = freePort();
      int port = freePort();
      EchoDemoSettings setup = new EchoDemoSettings(root, setupPort, TENANT, TOKEN, true, null, null);
      String scannerPassword = UUID.randomUUID().toString();
      String adminPassword = UUID.randomUUID().toString();
      String printerRowId;
      Integer templateA;
      Integer templateB;
      Integer templateOther;
      try(EchoDemo demo = new EchoDemo(setup, renderer, RENDERER_CAP))
      {
         demo.initializeDatabase(scannerPassword, adminPassword);
         printerRowId = enrollPrinter(demo, setup);
         demo.start(setupPort);
         origin = "http://127.0.0.1:" + setupPort;
         String adminSession = login("admin", adminPassword);
         // two compatible published documents for the one reported size, and one for a different size
         templateA = publishTemplate(demo, printerRowId, adminSession, "Echo label A", MEDIA, REVISION, 101600, 152400, 300);
         templateB = publishTemplate(demo, printerRowId, adminSession, "Echo label B", MEDIA, REVISION, 101600, 152400, 300);
         templateOther = publishTemplate(demo, printerRowId, adminSession, "Echo other size", "echo-2x1", "d".repeat(64), 50800, 25400, 203);
      }
      assertTrue(renderer.validations.get() > 0, "Publishing must validate the exact template in the renderer.");

      EchoDemoSettings settings = new EchoDemoSettings(root, port, TENANT, TOKEN, true, null, null);
      origin = "http://127.0.0.1:" + port;
      try(EchoDemo demo = new EchoDemo(settings, renderer, RENDERER_CAP))
      {
         assertNotNull(TableFeaturePermissionsMetaData.of(demo.defineQInstance()), "Host enrichment must register record-feature permissions.");
         assertEquals(RENDERER_CAP, generationConfig(demo.defineQInstance()).getMaximumOutputBytes(), "Generation must request the renderer's configured cap.");
         demo.start(port);
         String scanner = login("scanner", scannerPassword);
         String admin = login("admin", adminPassword);
         enrollAndApproveDevice(scanner, admin);

         // the Document choice is real native possible values, dependent on the chosen printer and size
         Set<Integer> offered = new HashSet<>();
         for(Object option : documentChoices(scanner, new JSONObject().put("printerId", printerRowId).put("mediaId", MEDIA)))
         {
            Object id = ((JSONObject) option).get("id");
            assertTrue(id instanceof Integer || id instanceof Long, "Document ids are JSON integers.");
            offered.add(((Number) id).intValue());
         }
         assertEquals(Set.of(templateA, templateB), offered, "Exactly the compatible published documents for this printer and size are offered.");
         assertEquals(0, documentChoices(scanner, new JSONObject().put("printerId", printerRowId)).length());

         // missing, unknown, malformed and wrong-size documents never start a run
         for(Object invalid : new Object[] { null, 999999, "abc", templateOther })
         {
            JSONObject attempt = echo(form("/qqq/v1/processes/echoPrint/init", scanner, new JSONObject(), true), scanner);
            JSONObject values = new JSONObject().put("printerId", printerRowId).put("mediaId", MEDIA);
            if(invalid != null)
            {
               values.put("templateId", invalid);
            }
            assertTrue(rejected(form("/qqq/v1/processes/echoPrint/" + attempt.getString("processUUID") + "/step/setup", scanner, values, true), scanner),
               "An invalid document choice must be refused.");
            // the refusal does not trap the operator: Leave still closes that attempt
            assertEquals(200, form("/qqq/v1/processes/echoPrint/" + attempt.getString("processUUID") + "/cancel", scanner, new JSONObject(), true).statusCode(),
               "Leave must work after an invalid setup choice.");
         }
         assertEquals(0, renderer.renders.size());

         JSONObject launched = echo(form("/qqq/v1/processes/echoPrint/init", scanner, new JSONObject(), true), scanner);
         assertEquals("setup", launched.getString("nextStep"));
         String process = launched.getString("processUUID");
         JSONObject selected = echo(form("/qqq/v1/processes/echoPrint/" + process + "/step/setup", scanner,
            new JSONObject().put("printerId", printerRowId).put("mediaId", MEDIA).put("templateId", templateB), true), scanner);
         assertEquals("scan", selected.getString("nextStep"));
         assertTrue(rejected(form("/qqq/v1/processes/echoPrint/" + process + "/step/setup", scanner,
            new JSONObject().put("printerId", printerRowId).put("mediaId", MEDIA).put("templateId", templateA), true), scanner),
            "Setup cannot be replayed to retarget the document.");

         JSONObject firstEvent = event("LABEL-TYPE-CODE128", CODE_VALUE);
         JSONObject first = echo(form("/qqq/v1/processes/echoPrint/" + process + "/step/scan", scanner, firstEvent, true), scanner).getJSONObject("values");
         assertEquals("QUEUED", first.getString("printStatus"));
         String firstJob = first.getString("printJobId");
         assertFalse(firstJob.isBlank());
         JSONObject retry = echo(form("/qqq/v1/processes/echoPrint/" + process + "/step/scan", scanner, firstEvent, true), scanner).getJSONObject("values");
         assertEquals(firstJob, retry.getString("printJobId"));
         // a forged document value on a later scan cannot retarget the run's chosen document
         JSONObject secondResult = echo(form("/qqq/v1/processes/echoPrint/" + process + "/step/scan", scanner,
            event("QRCODE", QR_VALUE).put("templateId", templateA), true), scanner);
         assertEquals("scan", secondResult.getString("nextStep"));
         String secondJob = secondResult.getJSONObject("values").getString("printJobId");
         assertFalse(secondJob.isBlank());
         assertFalse(firstJob.equals(secondJob), "Each scan is its own accepted job.");

         String firstZpl = "^XA^FO48,48^FDcode128|" + CODE_VALUE + "^FS^XZ";
         String secondZpl = "^XA^FO48,48^FDqr|" + QR_VALUE + "^FS^XZ";
         assertEquals(2, renderer.renders.size(), "A retry must not render again.");
         for(GenerationPorts.RenderRequest render : renderer.renders)
         {
            assertEquals(GenerationPorts.Format.ZPL, render.format());
            assertEquals(EchoQBitProducer.SCAN_TABLE, render.source().tableName());
            assertEquals(templateB, render.revision().templateId(), "Every scan uses the document chosen at setup.");
         }
         Map<?, ?> firstRecord = (Map<?, ?>) renderer.renders.get(0).context().get("record");
         Map<?, ?> secondRecord = (Map<?, ?>) renderer.renders.get(1).context().get("record");
         assertEquals("code128", firstRecord.get("rendererSymbology"));
         assertEquals(CODE_VALUE, firstRecord.get("barcode"));
         assertEquals("qr", secondRecord.get("rendererSymbology"));
         assertEquals(QR_VALUE, secondRecord.get("barcode"));

         JSONArray scans = query(EchoQBitProducer.SCAN_TABLE, scanner);
         assertEquals(2, scans.length());
         Set<String> accepted = new HashSet<>();
         for(Object item : scans)
         {
            JSONObject values = ((JSONObject) item).getJSONObject("values");
            assertEquals("QUEUED", values.getString("state"));
            accepted.add(values.getString("rendererSymbology") + "|" + values.getString("barcode") + "|" + values.getString("printJobId"));
         }
         assertEquals(Set.of("code128|" + CODE_VALUE + "|" + firstJob, "qr|" + QR_VALUE + "|" + secondJob), accepted);

         List<List<String>> jobs = sql(setup, "SELECT id, printer_row_id, printer_id, format, content_base64 FROM printing_job", 5);
         assertEquals(2, jobs.size(), "Exactly one accepted Printing job per scan.");
         Set<String> jobIds = new HashSet<>();
         Set<String> content = new HashSet<>();
         for(List<String> job : jobs)
         {
            jobIds.add(job.get(0));
            assertEquals(printerRowId, job.get(1), "Both scans use the one selected destination.");
            assertEquals(QUEUE, job.get(2));
            assertEquals("ZPL", job.get(3));
            content.add(new String(Base64.getDecoder().decode(job.get(4)), StandardCharsets.US_ASCII));
         }
         assertEquals(Set.of(firstJob, secondJob), jobIds);
         assertEquals(Set.of(firstZpl, secondZpl), content);

         Set<String> retained = new HashSet<>();
         try(Stream<Path> files = Files.walk(root.resolve("objects")))
         {
            for(Path file : files.filter(Files::isRegularFile).filter(path -> !path.getFileName().toString().endsWith(".json")).toList())
            {
               retained.add(Files.readString(file, StandardCharsets.US_ASCII));
            }
         }
         assertEquals(Set.of(firstZpl, secondZpl), retained, "Record Files retained exactly the two generated originals.");

         assertEquals(200, form("/qqq/v1/processes/echoPrint/" + process + "/cancel", scanner, new JSONObject(), true).statusCode());
         // the successful run is the only one with a selected printer; the four refused setups never selected one
         assertEquals(List.of(List.of("CLOSED", printerRowId, MEDIA)), sql(setup, "SELECT state, printerRecordId, mediaId FROM echo_run WHERE printerRecordId <> ''", 3));
         assertEquals(List.of(List.of("CLOSED"), List.of("CLOSED"), List.of("CLOSED"), List.of("CLOSED")), sql(setup, "SELECT state FROM echo_run WHERE printerRecordId = ''", 1));
         assertEquals(List.of(), sql(setup, "SELECT id FROM echo_run WHERE state IN ('OPEN','SETUP')", 1), "No run is left open after explicit Leave.");
      }
   }



   /***************************************************************************
    ** The shared X-QQQ-Device-* headers belong to two independent registries.
    ** A real native Printing agent enrollment and session must work on its own
    ** channel, while a printer proof never satisfies scanner authentication and
    ** the channel marker alone never replaces it.
    ***************************************************************************/
   @Test
   void printerDeviceProofIsAuthorizedByPrintingAndNeverByScannerAuthentication() throws Exception
   {
      int port = freePort();
      EchoDemoSettings settings = new EchoDemoSettings(root, port, TENANT, TOKEN, true, null, null);
      String scannerPassword = UUID.randomUUID().toString();
      String adminPassword = UUID.randomUUID().toString();
      origin = "http://127.0.0.1:" + port;
      try(EchoDemo demo = new EchoDemo(settings, new ControlledRenderer(RENDERER_CAP), RENDERER_CAP))
      {
         demo.initializeDatabase(scannerPassword, adminPassword);
         String code = demo.printing().createEnrollment("default", "Printer agent").getString("enrollmentCode");
         demo.start(port);
         String scanner = login("scanner", scannerPassword);
         String admin = login("admin", adminPassword);
         enrollAndApproveDevice(scanner, admin);
         String scannerId = deviceId;
         String scannerToken = deviceToken;
         String agent = "api/qqq-print-agent";

         HttpResponse<String> enrolled = as(agent, "POST", "/qqq/v1/qbit/printing/devices/enroll", admin,
            new JSONObject().put("enrollmentCode", code).put("deviceName", "Printer agent").put("agentVersion", "acceptance-1").toString(), null, null);
         assertEquals(200, enrolled.statusCode(), "Printing enrollment must not be intercepted by scanner device binding.");
         String printerId = new JSONObject(enrolled.body()).getString("deviceId");
         String printerToken = new JSONObject(enrolled.body()).getString("deviceToken");
         assertFalse(printerId.equals(scannerId), "Printing and scanner devices are separate registries.");

         assertEquals(200, as(agent, "POST", "/qqq/v1/qbit/printing/device/bind", admin, "{}", printerId, printerToken).statusCode());
         HttpResponse<String> session = as(agent, "GET", "/qqq/v1/qbit/printing/session", admin, null, printerId, printerToken);
         assertEquals(200, session.statusCode(), "The Printing session with its own device proof must succeed.");
         assertEquals(printerId, new JSONObject(session.body()).getString("deviceId"));

         assertEquals(403, as(agent, "GET", "/qqq/v1/qbit/printing/session", admin, null, printerId, "wrong-proof").statusCode());
         assertEquals(403, as(agent, "GET", "/qqq/v1/qbit/printing/session", scanner, null, printerId, printerToken).statusCode(),
            "A different actor cannot use the printer proof.");

         // scanner operations always verify the scanner registry, whatever channel the request claims
         assertEquals(403, as("android/qqq-mobile", "POST", "/qqq/v1/processes/echoPrint/init", scanner, "{}", printerId, printerToken).statusCode());
         assertEquals(403, as(agent, "POST", "/qqq/v1/processes/echoPrint/init", scanner, "{}", printerId, printerToken).statusCode());
         assertEquals(403, as(agent, "POST", "/qqq/v1/processes/echoPrint/init", scanner, "{}", scannerId, "wrong-proof").statusCode());
         assertEquals(403, as(agent, "GET", "/qqq/v1/qbit/mobile-scanners/devices/current", scanner, null, printerId, printerToken).statusCode());
         // Android keeps scanner verification even on another extension's routes
         assertEquals(403, as("android/qqq-mobile", "GET", "/qqq/v1/qbit/printing/session", admin, null, printerId, printerToken).statusCode());
         // and the scanner's own proof still works on its own channel and routes
         assertEquals(200, as("android/qqq-mobile", "GET", "/qqq/v1/metaData", scanner, null, scannerId, scannerToken).statusCode());
      }
   }



   /***************************************************************************
    ** One request with an explicit client channel and optional device proof.
    ***************************************************************************/
   private HttpResponse<String> as(String channel, String method, String path, String session, String body, String id, String token) throws Exception
   {
      HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(origin + path)).timeout(Duration.ofSeconds(20)).header("X-QQQ-Client", channel)
         .header("Origin", origin).header("Content-Type", "application/json");
      if(session != null)
      {
         request.header("Cookie", "sessionUUID=" + session);
      }
      if(id != null)
      {
         request.header("X-QQQ-Device-Id", id).header("X-QQQ-Device-Token", token);
      }
      return client.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build(),
         HttpResponse.BodyHandlers.ofString());
   }



   /***************************************************************************
    ** A document republished by its owner after setup is a different revision
    ** from the one the run pinned: the next scan fails visibly, nothing is
    ** generated or printed and no other document is substituted, Leave still
    ** works, and a fresh run can choose the republished document again.
    ***************************************************************************/
   @Test
   void republishedDocumentFailsVisiblyWithoutReplacementAndLeaveStillWorks() throws Exception
   {
      ControlledRenderer renderer = new ControlledRenderer(RENDERER_CAP);
      int port = freePort();
      EchoDemoSettings settings = new EchoDemoSettings(root, port, TENANT, TOKEN, true, null, null);
      String scannerPassword = UUID.randomUUID().toString();
      String adminPassword = UUID.randomUUID().toString();
      origin = "http://127.0.0.1:" + port;
      try(EchoDemo demo = new EchoDemo(settings, renderer, RENDERER_CAP))
      {
         demo.initializeDatabase(scannerPassword, adminPassword);
         String printerRowId = enrollPrinter(demo, settings);
         demo.start(port);
         String scanner = login("scanner", scannerPassword);
         String admin = login("admin", adminPassword);
         Integer templateA = publishTemplate(demo, printerRowId, admin, "Echo label A", MEDIA, REVISION, 101600, 152400, 300);
         Integer templateB = publishTemplate(demo, printerRowId, admin, "Echo label B", MEDIA, REVISION, 101600, 152400, 300);
         enrollAndApproveDevice(scanner, admin);

         JSONObject launched = echo(form("/qqq/v1/processes/echoPrint/init", scanner, new JSONObject(), true), scanner);
         String process = launched.getString("processUUID");
         echo(form("/qqq/v1/processes/echoPrint/" + process + "/step/setup", scanner,
            new JSONObject().put("printerId", printerRowId).put("mediaId", MEDIA).put("templateId", templateA), true), scanner);
         echo(form("/qqq/v1/processes/echoPrint/" + process + "/step/scan", scanner, event("LABEL-TYPE-CODE128", CODE_VALUE), true), scanner);
         assertEquals(1, renderer.renders.size());

         republishTemplate(demo, admin, templateA);

         JSONObject changed = event("QRCODE", QR_VALUE);
         assertTrue(rejected(form("/qqq/v1/processes/echoPrint/" + process + "/step/scan", scanner, changed, true), scanner),
            "A republished document must fail visibly on the next scan.");
         assertTrue(rejected(form("/qqq/v1/processes/echoPrint/" + process + "/step/scan", scanner, changed, true), scanner),
            "Retrying the same scan must not silently use the new revision or another document.");
         assertEquals(1, renderer.renders.size(), "No replacement document may be generated.");
         assertEquals(1, sql(settings, "SELECT id FROM printing_job", 1).size(), "No replacement print job may be accepted.");
         assertEquals(templateA, renderer.renders.get(0).revision().templateId());
         assertEquals(200, form("/qqq/v1/processes/echoPrint/" + process + "/cancel", scanner, new JSONObject(), true).statusCode(), "Leave must still work.");
         assertEquals(List.of(List.of("CLOSED")), sql(settings, "SELECT state FROM echo_run", 1));

         // a new run offers the republished document again and pins its new revision
         assertEquals(Set.of(templateA, templateB), documentIds(scanner, printerRowId));
         JSONObject again = echo(form("/qqq/v1/processes/echoPrint/init", scanner, new JSONObject(), true), scanner);
         echo(form("/qqq/v1/processes/echoPrint/" + again.getString("processUUID") + "/step/setup", scanner,
            new JSONObject().put("printerId", printerRowId).put("mediaId", MEDIA).put("templateId", templateA), true), scanner);
         echo(form("/qqq/v1/processes/echoPrint/" + again.getString("processUUID") + "/step/scan", scanner, event("QRCODE", QR_VALUE), true), scanner);
         assertEquals(2, renderer.renders.size());
         assertEquals(templateA, renderer.renders.get(1).revision().templateId());
      }
   }



   /***************************************************************************
    ** The published searchProcessPossibleValues contract, as the native client
    ** sends it: POST JSON {values, processValues, useCase}.
    ***************************************************************************/
   private JSONArray documentChoices(String session, JSONObject values) throws Exception
   {
      HttpResponse<String> response = request("POST", "/qqq/v1/processes/echoPrint/possibleValues/templateId", session,
         new JSONObject().put("values", values).put("processValues", new JSONObject()).put("useCase", "form").toString(), true);
      assertEquals(200, response.statusCode(), "Document possible-value search failed.");
      // the semantic API may omit optional empty options
      JSONArray options = new JSONObject(response.body()).optJSONArray("options");
      return options == null ? new JSONArray() : options;
   }



   /***************************************************************************
    ** The integer ids currently offered for the fixture printer and size.
    ***************************************************************************/
   private Set<Integer> documentIds(String session, String printerRowId) throws Exception
   {
      Set<Integer> ids = new HashSet<>();
      for(Object option : documentChoices(session, new JSONObject().put("printerId", printerRowId).put("mediaId", MEDIA)))
      {
         ids.add(((JSONObject) option).getInt("id"));
      }
      return ids;
   }



   /***************************************************************************
    ** Republish through the owner's definition service as the admin: a changed
    ** (still compatible) draft becomes a new published revision of the template.
    ***************************************************************************/
   private void republishTemplate(EchoDemo demo, String adminSessionId, Integer templateId) throws Exception
   {
      QInstance instance = demo.defineQInstance();
      DocumentGenerationQBitConfig config = instance.getQBits().values().stream().map(bit -> bit.getConfig())
         .filter(DocumentGenerationQBitConfig.class::isInstance).map(DocumentGenerationQBitConfig.class::cast).findFirst().orElseThrow();
      QContext.init(instance, null);
      try
      {
         QContext.init(instance, new EchoDemoAuthentication().createSession(instance, Map.of("sessionUUID", adminSessionId, "sessionId", adminSessionId)));
         DocumentDefinitionService definitions = new DocumentDefinitionService(config);
         var draft = definitions.loadDraft(templateId);
         JSONObject scene = new JSONObject(draft.draft().zplSource());
         scene.getJSONArray("elements").getJSONObject(0).put("quiet", 11);
         definitions.saveSources(templateId, draft.stockId(), null, scene.toString(), draft.fingerprint());
         definitions.publish(templateId, definitions.loadDraft(templateId).fingerprint());
      }
      finally
      {
         QContext.clear();
      }
   }



   /***************************************************************************
    ** A real Printing device and one ready ZPL queue with one reported media
    ** profile, enabled, through the owner's public service. Returns the row id.
    ***************************************************************************/
   private static String enrollPrinter(EchoDemo demo, EchoDemoSettings setup) throws Exception
   {
      var printing = demo.printing();
      String code = printing.createEnrollment("echo-facility", "Echo acceptance host").getString("enrollmentCode");
      String device = printing.enroll(new JSONObject().put("enrollmentCode", code).put("deviceName", "Echo acceptance host").put("agentVersion", "acceptance-1"))
         .getString("deviceId");
      JSONObject media = new JSONObject().put("id", MEDIA).put("revision", REVISION).put("name", "4 x 6 in").put("widthMicrons", 101600)
         .put("heightMicrons", 152400).put("dpiX", 300).put("dpiY", 300).put("source", "WINDOWS_QUEUE_DEFAULT").put("applyMode", "DRIVER_DEFAULT");
      printing.inventory(device, new JSONArray().put(new JSONObject().put("printerId", QUEUE).put("name", QUEUE)
         .put("formats", new JSONArray().put("ZPL")).put("status", "READY").put("mediaProfiles", new JSONArray().put(media))));
      printing.enablePrinter(device, QUEUE, true);
      return sql(setup, "SELECT id FROM printing_printer WHERE device_id='" + device + "'", 1).getFirst().getFirst();
   }



   /***************************************************************************
    ** Publish the ZPL template for the reported media as the authenticated admin.
    ** The session is the demo authentication module's own session for the stored
    ** native login (not a fabricated user), so core session validation and the
    ** admin's real grants apply. The renderer validates the template.
    ***************************************************************************/
   private Integer publishTemplate(EchoDemo demo, String printerRowId, String adminSessionId, String name, String mediaId, String mediaRevision,
      int widthMicrons, int heightMicrons, int dpi) throws Exception
   {
      QInstance instance = demo.defineQInstance();
      DocumentGenerationQBitConfig config = instance.getQBits().values().stream().map(bit -> bit.getConfig())
         .filter(DocumentGenerationQBitConfig.class::isInstance).map(DocumentGenerationQBitConfig.class::cast).findFirst().orElseThrow();
      // The module's session resume runs a real query, so the instance must be in the context first
      // (the module sets the resumed session itself). Resume and publish share one cleared scope.
      QContext.init(instance, null);
      try
      {
         QSession admin = new EchoDemoAuthentication().createSession(instance, Map.of("sessionUUID", adminSessionId, "sessionId", adminSessionId));
         QContext.init(instance, admin);
         return EchoTemplatePublisher.publish(new DocumentDefinitionService(config),
            new EchoDestinations.Destination(printerRowId, mediaId, mediaRevision, widthMicrons, heightMicrons, dpi, dpi), name);
      }
      finally
      {
         QContext.clear();
      }
   }



   /***************************************************************************
    ** Read rows over JDBC from the private file database, as strings.
    ***************************************************************************/
   private static List<List<String>> sql(EchoDemoSettings settings, String statement, int columns) throws Exception
   {
      List<List<String>> rows = new ArrayList<>();
      try(var connection = DriverManager.getConnection(EchoDemo.jdbcUrl(settings), "sa", ""); var query = connection.createStatement();
         var result = query.executeQuery(statement))
      {
         while(result.next())
         {
            List<String> row = new ArrayList<>();
            for(int column = 1; column <= columns; column++)
            {
               row.add(result.getString(column));
            }
            rows.add(row);
         }
      }
      return rows;
   }



   /***************************************************************************
    ** The scanner enrolls its device through the native route and the admin
    ** approves it with the native approval process.
    ***************************************************************************/
   private void enrollAndApproveDevice(String scanner, String admin) throws Exception
   {
      HttpResponse<String> enrolled = request("POST", "/qqq/v1/qbit/mobile-scanners/devices/enroll", scanner,
         new JSONObject().put("installationId", UUID.randomUUID().toString()).toString(), false);
      assertTrue(enrolled.statusCode() == 200 || enrolled.statusCode() == 201, "Device enrollment returned " + enrolled.statusCode() + ": " + enrolled.body());
      JSONObject device = new JSONObject(enrolled.body());
      deviceId = device.getString("deviceId");
      deviceToken = device.getString("deviceToken");
      JSONObject approval = complete(form("/qqq/v1/processes/mobileDeviceApprove/init", admin,
         new JSONObject().put("recordsParam", "recordIds").put("recordIds", deviceId).put("tableName", "mobileDevice"), false), "mobileDeviceApprove", admin, false);
      complete(form("/qqq/v1/processes/mobileDeviceApprove/" + approval.getString("processUUID") + "/step/input", admin, new JSONObject(), false),
         "mobileDeviceApprove", admin, false);
      assertEquals(200, request("GET", "/qqq/v1/metaData", scanner, null, true).statusCode());
   }



   /***************************************************************************
    ** A fresh port that is neither privileged nor a protected local runtime.
    ***************************************************************************/
   private static int freePort() throws Exception
   {
      while(true)
      {
         try(ServerSocket socket = new ServerSocket(0, 0, InetAddress.getLoopbackAddress()))
         {
            if(socket.getLocalPort() >= 1024 && !PROTECTED.contains(socket.getLocalPort()))
            {
               return socket.getLocalPort();
            }
         }
      }
   }



   /***************************************************************************
    ** QQQ validates Basic credentials; secrets never appear in assertion output.
    ***************************************************************************/
   private String login(String username, String password) throws Exception
   {
      String basic = Base64.getEncoder().encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
      HttpResponse<String> response = client.send(headers("/qqq/v1/manageSession", null, false).header("Authorization", "Basic " + basic)
         .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
      assertEquals(200, response.statusCode(), "Native login failed.");
      return response.headers().allValues("Set-Cookie").stream().flatMap(value -> HttpCookie.parse(value).stream())
         .filter(cookie -> "sessionUUID".equals(cookie.getName())).findFirst().orElseThrow().getValue();
   }



   /***************************************************************************
    ** Observations use ordinary authorized QQQ table queries as the scanner.
    ***************************************************************************/
   private JSONArray query(String table, String session) throws Exception
   {
      HttpResponse<String> response = request("POST", "/qqq/v1/table/" + table + "/query", session,
         new JSONObject().put("filter", new JSONObject().put("limit", 20)).toString(), true);
      assertEquals(200, response.statusCode(), "Native inspection failed.");
      return new JSONObject(response.body()).getJSONArray("records");
   }



   /***************************************************************************
    ** Echo process step as the scanner with the approved device headers.
    ***************************************************************************/
   private JSONObject echo(HttpResponse<String> response, String session) throws Exception
   {
      return complete(response, EchoQBitProducer.PROCESS, session, true);
   }



   /***************************************************************************
    ** Poll an async setup step: true when the server refuses it (a non-200
    ** status, an error body, or no advance to the scan step).
    ***************************************************************************/
   private boolean rejected(HttpResponse<String> response, String session) throws Exception
   {
      if(response.statusCode() != 200)
      {
         return true;
      }
      JSONObject body = new JSONObject(response.body());
      String processId = body.optString("processUUID");
      String jobId = body.optString("jobUUID");
      long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
      while("JOB_STARTED".equals(body.optString("type")) || "RUNNING".equals(body.optString("type")))
      {
         assertTrue(System.nanoTime() < deadline, "Native process timed out.");
         Thread.sleep(25);
         response = request("GET", "/qqq/v1/processes/" + EchoQBitProducer.PROCESS + "/" + processId + "/status/" + jobId, session, null, true);
         if(response.statusCode() != 200)
         {
            return true;
         }
         body = new JSONObject(response.body());
      }
      return body.has("error") || !"scan".equals(body.optString("nextStep"));
   }



   /***************************************************************************
    ** Poll an async process step to completion; an error body fails the test.
    ***************************************************************************/
   private JSONObject complete(HttpResponse<String> response, String process, String session, boolean device) throws Exception
   {
      assertEquals(200, response.statusCode(), "Native process request failed.");
      JSONObject body = new JSONObject(response.body());
      String processId = body.optString("processUUID");
      String jobId = body.optString("jobUUID");
      long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
      while("JOB_STARTED".equals(body.optString("type")) || "RUNNING".equals(body.optString("type")))
      {
         assertTrue(System.nanoTime() < deadline, "Native process timed out.");
         Thread.sleep(25);
         response = request("GET", "/qqq/v1/processes/" + process + "/" + processId + "/status/" + jobId, session, null, device);
         assertEquals(200, response.statusCode());
         body = new JSONObject(response.body());
      }
      assertFalse(body.has("error"), "Native process returned an error: " + body.optString("error"));
      return body;
   }



   /***************************************************************************
    ** The same multipart JSON-values body as the native QQQ process client.
    ***************************************************************************/
   private HttpResponse<String> form(String path, String session, JSONObject values, boolean device) throws Exception
   {
      String boundary = "echo-accept-" + UUID.randomUUID();
      String body = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"values\"\r\n\r\n" + values
         + "\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"stepTimeoutMillis\"\r\n\r\n1\r\n";
      for(String key : new String[] { "recordsParam", "recordIds", "filterJSON" })
      {
         if(values.has(key))
         {
            body += "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + key + "\"\r\n\r\n" + values.getString(key) + "\r\n";
         }
      }
      body += "--" + boundary + "--\r\n";
      return client.send(headers(path, session, device).header("Content-Type", "multipart/form-data; boundary=" + boundary)
         .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
   }



   /***************************************************************************
    ** All requests target this test's loopback origin.
    ***************************************************************************/
   private HttpResponse<String> request(String method, String path, String session, String body, boolean device) throws Exception
   {
      return client.send(headers(path, session, device).header("Content-Type", "application/json")
         .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
   }



   /***************************************************************************
    ** Credentials and device tokens remain request headers, never process values.
    ***************************************************************************/
   private HttpRequest.Builder headers(String path, String session, boolean device)
   {
      HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(origin + path)).timeout(Duration.ofSeconds(20)).header("X-QQQ-Client", "android/qqq-mobile")
         .header("Origin", origin);
      if(session != null)
      {
         request.header("Cookie", "sessionUUID=" + session);
      }
      if(device)
      {
         request.header("X-QQQ-Device-Id", deviceId).header("X-QQQ-Device-Token", deviceToken);
      }
      return request;
   }



   /***************************************************************************
    ** Everything a restore must give back exactly, read straight from the private
    ** database and object directory rather than through the application.
    ** retainedFiles are the Record Files owner's own rows (RecordFilesTables.FILE):
    ** id, source table, source record, attachment, size.
    ***************************************************************************/
   private record Capture(List<List<String>> echoScans, List<List<String>> mobileScans, List<List<String>> retainedFiles, Map<String, String> objects)
   {
   }

   /***************************************************************************
    ** The status and error text of a refused request; see refusal().
    ***************************************************************************/
   private record Refusal(int status, String message)
   {
   }



   /***************************************************************************
    ** Bounded backup/restore qualification of the composed host, on private
    ** temporary paths only. A synthetic approved device scans an exact
    ** leading-zero value through real HTTP and the real Record Files service
    ** retains the generated original (the owner's retained-file row names the scan
    ** as its source table and record). With every server stopped and the H2 files
    ** closed, the database and object directory are copied together. A second scan
    ** and file, a revocation and an ended session are then made, and only the two
    ** temporary directories are restored. The restored state must equal the
    ** snapshot and the later changes must be gone. The reverted approval is
    ** trusted until the existing Revoke and End Session processes re-audit it,
    ** after which a run opened before the revocation, and a new sign-in, are
    ** refused by the host's own authorization. The renderer is controlled and the
    ** printer is a database fixture: no job is printed, and no normal demo
    ** database, service or external provider is touched. Retained files are read
    ** from the owner's table, not through its service, and this does not qualify
    ** production storage.
    ***************************************************************************/
   @Test
   void restoredSnapshotKeepsScanAndRetainedFileAndRevertedApprovalStateIsReaudited() throws Exception
   {
      String scannerPassword = UUID.randomUUID().toString();
      String adminPassword = UUID.randomUUID().toString();
      String firstZpl = "^XA^FO48,48^FDcode128|" + CODE_VALUE + "^FS^XZ";
      String secondZpl = "^XA^FO48,48^FDqr|" + QR_VALUE + "^FS^XZ";
      String printerRowId;
      Integer template;
      String staleCookie;
      String sessionId;
      String firstEventId;
      Capture atSnapshot;

      // 1. Enroll, approve and scan through the real host; the original is retained by the real service.
      int firstPort = freePort();
      EchoDemoSettings first = new EchoDemoSettings(root, firstPort, TENANT, TOKEN, true, null, null);
      origin = "http://127.0.0.1:" + firstPort;
      try(EchoDemo demo = new EchoDemo(first, new ControlledRenderer(RENDERER_CAP), RENDERER_CAP))
      {
         demo.initializeDatabase(scannerPassword, adminPassword);
         printerRowId = enrollPrinter(demo, first);
         demo.start(firstPort);
         String admin = login("admin", adminPassword);
         staleCookie = login("scanner", scannerPassword);
         template = publishTemplate(demo, printerRowId, admin, "Echo recovery label", MEDIA, REVISION, 101600, 152400, 300);
         enrollAndApproveDevice(staleCookie, admin);
         HttpResponse<String> heartbeat = request("POST", "/qqq/v1/qbit/mobile-scanners/sessions/heartbeat", staleCookie, "{\"foreground\":true,\"screenAvailable\":false}", true);
         assertEquals(200, heartbeat.statusCode(), "The approved device must open a session.");
         sessionId = new JSONObject(heartbeat.body()).getString("sessionId");
         JSONObject firstEvent = event("LABEL-TYPE-CODE128", CODE_VALUE);
         firstEventId = firstEvent.getString("eventId");
         assertEquals("QUEUED", scanInNewRun(staleCookie, printerRowId, template, firstEvent).getString("printStatus"));
         atSnapshot = capture(first);
      }
      finally
      {
         stopDatabase(first);
      }
      assertEquals(1, atSnapshot.echoScans().size());
      List<String> scan = atSnapshot.echoScans().getFirst();
      assertEquals(firstEventId, scan.get(1));
      assertEquals(CODE_VALUE, scan.get(3), "The exact leading-zero text must be stored.");
      assertEquals("LABEL-TYPE-CODE128", scan.get(4));
      assertEquals("code128", scan.get(5));
      assertEquals(1, atSnapshot.mobileScans().size());
      assertEquals(scan.get(2), atSnapshot.mobileScans().getFirst().get(0), "The Echo scan must name its mobile scan.");
      assertEquals(firstEventId, atSnapshot.mobileScans().getFirst().get(1));
      assertEquals(CODE_VALUE, atSnapshot.mobileScans().getFirst().get(2));
      assertEquals("scanner", atSnapshot.mobileScans().getFirst().get(3), "Attribution is derived by the server.");
      assertEquals(deviceId, atSnapshot.mobileScans().getFirst().get(4));
      assertEquals(Set.of(firstZpl), retainedOriginals(), "Record Files retained exactly the generated original.");
      // the owner's retained-file row: source table and record are this exact scan, and the size is that of the original
      assertEquals(1, atSnapshot.retainedFiles().size(), "Exactly one retained-file row exists for the one scan.");
      List<String> file = atSnapshot.retainedFiles().getFirst();
      assertEquals(EchoQBitProducer.SCAN_TABLE, file.get(1), "The retained file's source table is the Echo scan table.");
      assertEquals(scan.get(0), file.get(2), "The retained file's source record is this exact scan.");
      assertNotNull(file.get(3), "The retained file references its standard attachment.");
      assertEquals(String.valueOf(firstZpl.length()), file.get(4), "The retained size is that of the generated original.");

      // 2. Snapshot the closed database and the object directory together, into the other temporary directory.
      takeSnapshot();

      // 3. Change state after the snapshot, then stop.
      int secondPort = freePort();
      EchoDemoSettings second = new EchoDemoSettings(root, secondPort, TENANT, TOKEN, true, null, null);
      origin = "http://127.0.0.1:" + secondPort;
      try(EchoDemo demo = new EchoDemo(second, new ControlledRenderer(RENDERER_CAP), RENDERER_CAP))
      {
         demo.start(secondPort);
         String admin = login("admin", adminPassword);
         scanInNewRun(staleCookie, printerRowId, template, event("QRCODE", QR_VALUE));
         runSelected("mobileDeviceRevoke", "mobileDevice", deviceId, new JSONObject(), admin);
         runSelected("mobileSessionEnd", "mobileSession", sessionId, new JSONObject().put("reason", "post-snapshot change"), admin);
         awaitSessionEnded(second, sessionId, staleCookie);
         assertEquals(List.of(List.of("REVOKED")), sql(second, "SELECT status FROM mobileDevice WHERE id = '" + deviceId + "'", 1));
         assertEquals(2, sql(second, "SELECT id FROM echo_scan", 1).size());
         assertEquals(2, sql(second, "SELECT id FROM record_files_file", 1).size());
         assertEquals(Set.of(firstZpl, secondZpl), retainedOriginals());
      }
      finally
      {
         stopDatabase(second);
      }

      // 4. Restore only the two temporary directories, then read them with no application running.
      restoreSnapshot();
      int thirdPort = freePort();
      EchoDemoSettings third = new EchoDemoSettings(root, thirdPort, TENANT, TOKEN, true, null, null);
      try
      {
         assertEquals(atSnapshot, capture(third), "The restored scan rows, retained-file row and object bytes must equal the snapshot.");
         assertEquals(List.of(List.of("APPROVED")), sql(third, "SELECT status FROM mobileDevice WHERE id = '" + deviceId + "'", 1),
            "The restore reverts the later revocation, so the device is approved again.");
         assertEquals(List.of(List.of("ACTIVE")), sql(third, "SELECT status FROM mobileSession WHERE id = '" + sessionId + "'", 1),
            "The restore reverts the later session end.");
         assertEquals(1, sql(third, "SELECT id FROM demoSession WHERE id = '" + staleCookie + "'", 1).size(), "The earlier sign-in session is restored too.");
         assertEquals(1, sql(third, "SELECT id FROM printing_job", 1).size());
         assertEquals(Set.of(firstZpl), retainedOriginals(), "No object from after the snapshot may remain.");
      }
      finally
      {
         stopDatabase(third);
      }

      // 5. Restart on a new ephemeral port: the restored scan is served, stale authority works until re-audit, and then is refused.
      ControlledRenderer renderer = new ControlledRenderer(RENDERER_CAP);
      origin = "http://127.0.0.1:" + thirdPort;
      try(EchoDemo demo = new EchoDemo(third, renderer, RENDERER_CAP))
      {
         demo.start(thirdPort);
         JSONArray scans = query(EchoQBitProducer.SCAN_TABLE, staleCookie);
         assertEquals(1, scans.length());
         assertEquals(CODE_VALUE, scans.getJSONObject(0).getJSONObject("values").getString("barcode"));
         HttpResponse<String> current = request("GET", "/qqq/v1/qbit/mobile-scanners/devices/current", staleCookie, null, true);
         assertEquals(200, current.statusCode());
         assertEquals("APPROVED", new JSONObject(current.body()).getString("status"), "Reopening without a re-audit would trust the reverted approval.");

         // a real run, opened while the restored approval is still trusted and parked at its scan step
         String run = openRun(staleCookie, printerRowId, template);
         JSONObject lateScan = event("QRCODE", "STALE-SUBMIT-0001");

         String admin = login("admin", adminPassword);
         runSelected("mobileDeviceRevoke", "mobileDevice", deviceId, new JSONObject(), admin);
         assertEquals(List.of(List.of("REVOKED")), sql(third, "SELECT status FROM mobileDevice WHERE id = '" + deviceId + "'", 1));
         // the sign-in session is still valid, so this refusal is the host's device authorization, not authentication
         assertEquals(200, request("GET", "/qqq/v1/qbit/mobile-scanners/devices/current", staleCookie, null, true).statusCode());
         assertAuthorizationRefused(refusal(form("/qqq/v1/processes/echoPrint/" + run + "/step/scan", staleCookie, lateScan, true), staleCookie));
         assertAuthorizationRefused(refusal(form("/qqq/v1/processes/echoPrint/init", staleCookie, new JSONObject(), true), staleCookie));

         runSelected("mobileSessionEnd", "mobileSession", sessionId, new JSONObject().put("reason", "restore re-audit"), admin);
         awaitSessionEnded(third, sessionId, staleCookie);
         assertEquals(401, request("GET", "/qqq/v1/metaData", staleCookie, null, true).statusCode(), "The ended session must no longer authenticate.");
         assertEquals(401, form("/qqq/v1/processes/echoPrint/" + run + "/step/scan", staleCookie, lateScan, true).statusCode(),
            "The same run cannot be continued with the ended session.");

         String freshCookie = login("scanner", scannerPassword);
         assertAuthorizationRefused(refusal(form("/qqq/v1/processes/echoPrint/init", freshCookie, new JSONObject(), true), freshCookie));
         assertEquals(0, renderer.renders.size(), "Nothing may be generated after the restore.");
         assertEquals(1, sql(third, "SELECT id FROM echo_scan", 1).size());
         assertEquals(1, sql(third, "SELECT id FROM mobileScan", 1).size());
         assertEquals(1, sql(third, "SELECT id FROM printing_job", 1).size());
         assertEquals(atSnapshot.objects(), objectHashes(), "Refused submissions must not change retained files.");
      }
      finally
      {
         stopDatabase(third);
      }
   }



   /***************************************************************************
    ** A new Echo run, then one scan in it, as the approved scanner device.
    ***************************************************************************/
   private JSONObject scanInNewRun(String scanner, String printerRowId, Integer template, JSONObject event) throws Exception
   {
      String process = openRun(scanner, printerRowId, template);
      return echo(form("/qqq/v1/processes/echoPrint/" + process + "/step/scan", scanner, event, true), scanner).getJSONObject("values");
   }



   /***************************************************************************
    ** A new Echo run chosen through setup, ready for its scan step.
    ***************************************************************************/
   private String openRun(String scanner, String printerRowId, Integer template) throws Exception
   {
      String process = echo(form("/qqq/v1/processes/echoPrint/init", scanner, new JSONObject(), true), scanner).getString("processUUID");
      assertEquals("scan", echo(form("/qqq/v1/processes/echoPrint/" + process + "/step/setup", scanner,
         new JSONObject().put("printerId", printerRowId).put("mediaId", MEDIA).put("templateId", template), true), scanner).getString("nextStep"));
      return process;
   }



   /***************************************************************************
    ** Run an existing administrator process on one selected record, from its
    ** Actions menu, exactly as the browser and native client do.
    ***************************************************************************/
   private void runSelected(String process, String table, String recordId, JSONObject input, String admin) throws Exception
   {
      JSONObject selection = new JSONObject().put("recordsParam", "recordIds").put("recordIds", recordId).put("tableName", table);
      JSONObject launched = complete(form("/qqq/v1/processes/" + process + "/init", admin, selection, false), process, admin, false);
      assertEquals("input", launched.getString("nextStep"));
      complete(form("/qqq/v1/processes/" + process + "/" + launched.getString("processUUID") + "/step/input", admin, input, false), process, admin, false);
   }



   /***************************************************************************
    ** The End Session process commits the tombstone, then removes the stored
    ** authentication session asynchronously; wait for both, within a bound.
    ***************************************************************************/
   private static void awaitSessionEnded(EchoDemoSettings settings, String sessionId, String cookie) throws Exception
   {
      long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
      List<List<String>> state;
      List<List<String>> remaining;
      boolean done;
      do
      {
         state = sql(settings, "SELECT status, authCleanupStatus FROM mobileSession WHERE id = '" + sessionId + "'", 2);
         remaining = sql(settings, "SELECT id FROM demoSession WHERE id = '" + cookie + "'", 1);
         done = List.of(List.of("ENDED", "REQUESTED")).equals(state) && remaining.isEmpty();
         if(!done)
         {
            Thread.sleep(50);
         }
      }
      while(!done && System.nanoTime() < deadline);
      assertEquals(List.of(List.of("ENDED", "REQUESTED")), state, "The session must be ended with cleanup requested.");
      assertTrue(remaining.isEmpty(), "The stored authentication session must be removed.");
   }



   /***************************************************************************
    ** Follow an Echo process request to its outcome: the immediate HTTP status,
    ** or, when the step went asynchronous, the final status body. Returns the
    ** HTTP status and the "error" text, with no assertion about either.
    ***************************************************************************/
   private Refusal refusal(HttpResponse<String> response, String cookie) throws Exception
   {
      long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
      JSONObject body = new JSONObject(response.body());
      while(response.statusCode() == 200 && ("JOB_STARTED".equals(body.optString("type")) || "RUNNING".equals(body.optString("type"))))
      {
         assertTrue(System.nanoTime() < deadline, "Native process timed out.");
         Thread.sleep(25);
         response = request("GET", "/qqq/v1/processes/" + EchoQBitProducer.PROCESS + "/" + body.getString("processUUID") + "/status/" + body.getString("jobUUID"), cookie, null, true);
         body = new JSONObject(response.body());
      }
      return new Refusal(response.statusCode(), body.optString("error"));
   }



   /***************************************************************************
    ** The exact refusal of a revoked device under a still-valid sign-in: the
    ** Echo process permission checker's own message (EchoPermissions), as a 403
    ** or as the process error, and never a success or any other failure.
    ***************************************************************************/
   private static void assertAuthorizationRefused(Refusal refusal)
   {
      assertTrue(refusal.status() == 403 || refusal.status() == 200, "Unexpected status " + refusal.status() + ": " + refusal.message());
      assertEquals(ECHO_DEVICE_REFUSAL, refusal.message(), "The refusal must be Echo's own device authorization message.");
   }



   /***************************************************************************
    ** Read the durable state straight from the closed-to-the-app database and
    ** the object directory.
    ***************************************************************************/
   private Capture capture(EchoDemoSettings settings) throws Exception
   {
      List<List<String>> echoScans = sql(settings, "SELECT id, eventId, mobileScanId, barcode, symbology, rendererSymbology, printJobId, state FROM echo_scan ORDER BY id", 8);
      List<List<String>> mobileScans = sql(settings, "SELECT id, eventId, barcode, userId, deviceId FROM mobileScan ORDER BY id", 5);
      List<List<String>> retainedFiles = sql(settings, "SELECT id, table_name, record_id, attachment_id, size_bytes FROM " + RecordFilesTables.FILE + " ORDER BY id", 5);
      return new Capture(echoScans, mobileScans, retainedFiles, objectHashes());
   }



   /***************************************************************************
    ** The SHA-256 of every file under the object directory, by relative path,
    ** including each object's metadata file.
    ***************************************************************************/
   private Map<String, String> objectHashes() throws Exception
   {
      Path objects = root.resolve("objects");
      Map<String, String> hashes = new TreeMap<>();
      try(Stream<Path> files = Files.walk(objects))
      {
         for(Path file : files.filter(Files::isRegularFile).toList())
         {
            hashes.put(objects.relativize(file).toString().replace('\\', '/'), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))));
         }
      }
      return hashes;
   }



   /***************************************************************************
    ** The content of every retained original (an object that is not metadata).
    ***************************************************************************/
   private Set<String> retainedOriginals() throws Exception
   {
      Set<String> retained = new HashSet<>();
      try(Stream<Path> files = Files.walk(root.resolve("objects")))
      {
         for(Path file : files.filter(Files::isRegularFile).filter(path -> !path.getFileName().toString().endsWith(".json")).toList())
         {
            retained.add(Files.readString(file, StandardCharsets.US_ASCII));
         }
      }
      return retained;
   }



   /***************************************************************************
    ** Close the private file database so its files are complete and unlocked.
    ** The server is already stopped when this runs.
    ***************************************************************************/
   private static void stopDatabase(EchoDemoSettings settings) throws Exception
   {
      QContext.clear();
      try(Connection connection = DriverManager.getConnection(EchoDemo.jdbcUrl(settings), "sa", ""); Statement statement = connection.createStatement())
      {
         statement.execute("SHUTDOWN");
      }
      com.kingsrook.qqq.backend.module.rdbms.jdbc.ConnectionManager.resetConnectionProviders();
   }



   /***************************************************************************
    ** Copy the closed database and object directory, together, to the snapshot
    ** directory.
    ***************************************************************************/
   private void takeSnapshot() throws Exception
   {
      for(String name : List.of("db", "objects"))
      {
         copyTree(root.resolve(name), snapshotDirectory.resolve(name));
      }
      try(Stream<Path> files = Files.list(snapshotDirectory.resolve("db")))
      {
         List<String> names = files.map(path -> path.getFileName().toString()).toList();
         assertTrue(names.stream().anyMatch(name -> name.endsWith(".mv.db")), "The snapshot must contain the database file: " + names);
         assertFalse(names.stream().anyMatch(name -> name.endsWith(".lock.db")), "The database must be closed before the snapshot.");
      }
   }



   /***************************************************************************
    ** Replace only this test's database and object directories from the snapshot.
    ***************************************************************************/
   private void restoreSnapshot() throws Exception
   {
      Path liveRoot = root.toAbsolutePath().normalize();
      Path snapshotRoot = snapshotDirectory.toAbsolutePath().normalize();
      assertFalse(snapshotRoot.startsWith(liveRoot) || liveRoot.startsWith(snapshotRoot), "The two temporary directories must be separate.");
      for(String name : List.of("db", "objects"))
      {
         Path live = liveRoot.resolve(name).normalize();
         assertTrue(live.startsWith(liveRoot), "Only paths inside this test's temporary directory may be replaced.");
         assertTrue(Files.isDirectory(snapshotRoot.resolve(name)));
         deleteTree(live);
         copyTree(snapshotRoot.resolve(name), live);
      }
   }



   /***************************************************************************
    ** Copy a directory tree, creating directories and preserving file times.
    ***************************************************************************/
   private static void copyTree(Path from, Path to) throws Exception
   {
      try(Stream<Path> paths = Files.walk(from))
      {
         for(Path source : paths.toList())
         {
            Path target = to.resolve(from.relativize(source).toString());
            if(Files.isDirectory(source))
            {
               Files.createDirectories(target);
            }
            else
            {
               Files.copy(source, target, StandardCopyOption.COPY_ATTRIBUTES);
            }
         }
      }
   }



   /***************************************************************************
    ** Delete a directory tree, children first.
    ***************************************************************************/
   private static void deleteTree(Path tree) throws Exception
   {
      try(Stream<Path> paths = Files.walk(tree))
      {
         for(Path path : paths.sorted(Comparator.reverseOrder()).toList())
         {
            Files.delete(path);
         }
      }
   }



   /***************************************************************************
    ** One scan event with a unique id and the exact scanned text.
    ***************************************************************************/
   private static JSONObject event(String type, String value)
   {
      return new JSONObject().put("barcode", value).put("symbology", type).put("scanSource", "zebra-emdk")
         .put("eventId", UUID.randomUUID().toString()).put("capturedAt", "2026-11-01T18:00:00Z");
   }
}
