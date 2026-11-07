/*
 * Copyright (c) 2026 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

package com.kingsrook.examples.echo.demo;


import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import com.kingsrook.qbits.documentgeneration.GenerationPorts;
import com.kingsrook.qbits.recordfiles.files.IntakeRequest;
import com.kingsrook.qbits.recordfiles.files.RetainedFileService;
import com.kingsrook.qbits.recordfiles.review.FileReviewService;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import com.kingsrook.qqq.backend.core.model.session.QUser;
import com.kingsrook.qqq.backend.core.modules.authentication.implementations.TableBasedAuthenticationModule;
import com.kingsrook.qqq.middleware.javalin.specs.extensions.MiddlewareSpecExtensionsMetaData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;


/*******************************************************************************
 ** Real HTTP startup of the public launcher class over an isolated file database.
 ** The renderer refuses every call, no printer is enrolled and no template exists,
 ** so this test cannot render or print. It proves composition, schema, accounts
 ** and route registration only.
 *******************************************************************************/
class EchoDemoStartupTest
{
   private static final String TOKEN = UUID.randomUUID() + "-" + UUID.randomUUID();
   private static final String SCANNER_PASSWORD = "scanner-test-password-1";
   private static final String ADMIN_PASSWORD = "admin-test-password-1";
   private static final Set<Integer> PROTECTED = Set.of(57832, 51631, 18081, 18086, 18443, 19443, 18447, 18448, 18547, 18549, 18593);

   @TempDir
   Path root;

   private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
      .cookieHandler(new java.net.CookieManager(null, java.net.CookiePolicy.ACCEPT_ALL)).build();



   /***************************************************************************
    ** Counts calls so the test can show nothing was ever rendered.
    ***************************************************************************/
   private static final class RefusingRenderer implements GenerationPorts.IsolatedRenderer
   {
      private final AtomicInteger calls = new AtomicInteger();



      /***********************************************************************
       ** Never provides a reference.
       ***********************************************************************/
      @Override
      public String barcodeReference() throws QException
      {
         calls.incrementAndGet();
         throw new QException("The startup test renderer refuses every call.");
      }



      /***********************************************************************
       ** Never validates.
       ***********************************************************************/
      @Override
      public void validate(String actor, GenerationPorts.Revision revision) throws QException
      {
         calls.incrementAndGet();
         throw new QException("The startup test renderer refuses every call.");
      }



      /***********************************************************************
       ** Never renders.
       ***********************************************************************/
      @Override
      public GenerationPorts.Content render(GenerationPorts.RenderRequest request) throws QException
      {
         calls.incrementAndGet();
         throw new QException("The startup test renderer refuses every call.");
      }
   }



   /***************************************************************************
    ** A fresh port that is neither privileged nor a protected local runtime.
    ***************************************************************************/
   private static int freePort() throws Exception
   {
      while(true)
      {
         try(ServerSocket socket = new ServerSocket(0))
         {
            if(socket.getLocalPort() >= 1024 && !PROTECTED.contains(socket.getLocalPort()))
            {
               return socket.getLocalPort();
            }
         }
      }
   }



   /***************************************************************************
    ** The RDBMS connection providers are cached per backend name for the whole
    ** JVM, and every composed host here names its backend "mobileDb". Drop any
    ** provider left by an earlier test so this host reads its own database.
    ***************************************************************************/
   @BeforeEach
   @AfterEach
   void isolateConnectionProviders()
   {
      com.kingsrook.qqq.backend.module.rdbms.jdbc.ConnectionManager.resetConnectionProviders();
   }



   /***************************************************************************
    ** Compose, initialize and serve; then observe over real HTTP and JDBC.
    ***************************************************************************/
   @Test
   void startsComposedHostOverIsolatedDatabaseWithoutOutput() throws Exception
   {
      int port = freePort();
      EchoDemoSettings settings = new EchoDemoSettings(root, port, "echo-test", TOKEN, false, null, null);
      RefusingRenderer renderer = new RefusingRenderer();
      try(EchoDemo demo = new EchoDemo(settings, renderer))
      {
         demo.initializeDatabase(SCANNER_PASSWORD, ADMIN_PASSWORD);
         demo.start(port);

         QInstance instance = demo.defineQInstance();
         seedPreviewPhotos(instance, ADMIN_PASSWORD);
         assertNotNull(instance.getApp("echo"));
         assertNotNull(instance.getProcess("echoPrint"));
         assertNotNull(instance.getTable("echoScan"));
         assertNotNull(instance.getTable("printing_printer"));
         assertNotNull(MiddlewareSpecExtensionsMetaData.ofOrWithNew(instance).getExtensions().get("printing"));
         assertTrue(Files.isDirectory(root.resolve("objects")));

         QSession scanner = EchoDemoAuthentication.grant(instance, new QSession().withUser(new QUser().withIdReference("scanner")));
         QSession admin = EchoDemoAuthentication.grant(instance, new QSession().withUser(new QUser().withIdReference("admin")));
         QSession stranger = EchoDemoAuthentication.grant(instance, new QSession().withUser(new QUser().withIdReference("other")));
         assertTrue(scanner.hasPermission("printing_operator") && scanner.hasPermission("echo.use"));
         assertFalse(scanner.hasPermission("printing_admin") || scanner.hasPermission("document-generation.publish"));
         assertTrue(admin.hasPermission("printing_admin") && admin.hasPermission("document-generation.publish"));
         assertFalse(stranger.hasPermission("echo.use") || stranger.hasPermission("printing_operator"));
         assertTrue(admin.hasPermission("record-files.release"));
         assertFalse(scanner.hasPermission("record-files.release") || stranger.hasPermission("record-files.release"));
         assertFalse(admin.hasPermission("record-files.configure") || admin.hasPermission("record-files.review"));
         // Revalidation keeps the role derived from the validated user, never widening or dropping it.
         assertTrue(EchoDemoAuthentication.grant(instance, admin).hasPermission("record-files.release"));
         assertFalse(EchoDemoAuthentication.grant(instance, scanner).hasPermission("record-files.release"));

         HttpResponse<String> version = send(port, "/printing/v1/version", null, null);
         assertEquals(200, version.statusCode());
         assertTrue(version.body().contains("protocolVersion"));
         assertNotEquals(200, send(port, "/qqq/v1/metaData", null, null).statusCode());
         assertEquals(200, login(port, "scanner", SCANNER_PASSWORD).statusCode());
         HttpResponse<String> metadata = send(port, "/qqq/v1/metaData/table/testOrder", null, null);
         assertEquals(200, metadata.statusCode());
         assertTrue(metadata.body().contains("Order overview") && metadata.body().contains("associatedTableName"));
         HttpResponse<String> page = send(port, "/qqq/v1/table/testOrder/query", null,
            "{\"filter\":{\"skip\":25,\"limit\":25,\"orderBys\":[{\"fieldName\":\"id\",\"isAscending\":true}]}}");
         assertEquals(200, page.statusCode());
         assertTrue(page.body().contains("TEST-000026"));
         assertFalse(page.body().contains("TEST-000001"));
         HttpResponse<String> children = send(port, "/qqq/v1/table/testOrderItem/query", null,
            "{\"filter\":{\"limit\":10,\"criteria\":[{\"fieldName\":\"orderId\",\"operator\":\"EQUALS\",\"values\":[26]}]}}");
         assertEquals(200, children.statusCode());
         assertTrue(children.body().contains("ITEM-000301"));
         assertFalse(children.body().contains("ITEM-000001"));
         assertNotEquals(200, login(port, "scanner", "not-the-password-1").statusCode());

         assertEquals(0, renderer.calls.get());
         try(var connection = DriverManager.getConnection(EchoDemo.jdbcUrl(settings), "sa", ""); var statement = connection.createStatement();
            var rows = statement.executeQuery("SELECT COUNT(*) FROM printing_job"))
         {
            rows.next();
            assertEquals(0, rows.getInt(1));
         }
      }
      finally
      {
         try(var connection = DriverManager.getConnection(EchoDemo.jdbcUrl(settings), "sa", ""); var statement = connection.createStatement())
         {
            statement.execute("SHUTDOWN");
         }
      }
   }



   /***************************************************************************
    ** A Basic-authenticated native login, exactly as the existing fixtures do.
    ***************************************************************************/
   private HttpResponse<String> login(int port, String user, String password) throws Exception
   {
      String basic = Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
      return send(port, "/qqq/v1/manageSession", "Basic " + basic, "{}");
   }



   /***************************************************************************
    ** Disposable real-server fixture for native record browsing acceptance.
    ** Requires a fresh temporary directory; never accepts a database to adopt.
    ***************************************************************************/
   public static void main(String[] args) throws Exception
   {
      if(!"rich-records-e2e".equals(System.getenv("ECHO_FIXTURE_TYPE")))
      {
         throw new IllegalArgumentException("An isolated record fixture is required.");
      }
      int port = Integer.parseInt(args[0]);
      if(port < 1024 || PROTECTED.contains(port))
      {
         throw new IllegalArgumentException("Protected runtime port.");
      }
      System.setProperty("qqq.logger.logSessionId.disabled", "true");
      Path directory = Files.createTempDirectory("qqq-rich-records-");
      EchoDemoSettings settings = new EchoDemoSettings(directory, port, "rich-records-test", TOKEN, false, null, null);
      EchoDemo demo = new EchoDemo(settings, new RefusingRenderer());
      Runtime.getRuntime().addShutdownHook(new Thread(demo::close));
      demo.initializeDatabase(System.getenv("ECHO_FIXTURE_SCANNER_PASSWORD"), System.getenv("ECHO_FIXTURE_ADMIN_PASSWORD"));
      seedPreviewPhotos(demo.defineQInstance(), System.getenv("ECHO_FIXTURE_ADMIN_PASSWORD"));
      demo.start(port);
   }



   /***************************************************************************
    ** Synthetic approved images exist only in the disposable native fixture.
    ** A second parent's image makes accidental unscoped gallery reads detectable.
    ***************************************************************************/
   private static void seedPreviewPhotos(QInstance instance, String password) throws Exception
   {
      QContext.setQInstance(instance);
      String basic = Base64.getEncoder().encodeToString(("admin:" + password).getBytes(StandardCharsets.UTF_8));
      QSession session = new EchoDemoAuthentication().createSession(instance, Map.of(TableBasedAuthenticationModule.BASIC_AUTH_KEY, basic))
         .withPermission("record-files.release").withSecurityKeyValue("qqq.session.userId", "admin");
      QContext.init(instance, session);
      try(ByteArrayOutputStream output = new ByteArrayOutputStream())
      {
         ImageIO.write(new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), "jpg", output);
         byte[] bytes = output.toByteArray();
         String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
         for(int parent : new int[] {26, 27})
         {
            var file = new RetainedFileService().intake(new IntakeRequest("preview-" + parent, MobileTestData.ORDERS, parent,
               "Preview example " + parent + ".jpg", hash).withContentType("image/jpeg"), new ByteArrayInputStream(bytes));
            new FileReviewService().release(file.id(), "Synthetic native preview fixture");
         }
      }
      finally
      {
         QContext.clear();
      }
   }



   /***************************************************************************
    ** One loopback request; a body makes it a JSON POST.
    ***************************************************************************/
   private HttpResponse<String> send(int port, String path, String authorization, String body) throws Exception
   {
      HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(20))
         .header("X-QQQ-Client", "android/qqq-mobile").header("Origin", "http://127.0.0.1:" + port);
      if(authorization != null)
      {
         request.header("Authorization", authorization);
      }
      if(body == null)
      {
         request.GET();
      }
      else
      {
         request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
      }
      return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
   }
}
